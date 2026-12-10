package uz.radarmap.domain

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Фильтрация GPS-фиксов, стоянка, сглаживание скорости, прижим к дороге,
 * тиры GPS, план геозон, тихий фон и гейты оповещений.
 * Зеркало `LocationFilter.swift`, `Standstill.swift`, `SpeedSmoother.swift`,
 * `RoadSnapper.swift`, `GPSTiers.swift`, `GeofencePlan.swift`,
 * `QuietAlertGate.swift`, `LocationGates.swift`.
 */
class LocationFilter {

    data class Fix(
        val lat: Double,
        val lon: Double,
        val horizontalAccuracy: Double,
        /** Скорость, м/с (< 0 — нет). */
        val speed: Double = -1.0,
        /** Погрешность скорости, м/с (< 0 — неизвестна). */
        val speedAccuracy: Double = -1.0,
        /** Курс, градусы 0..<360 (< 0 — нет). */
        val course: Double = -1.0,
        /** Погрешность курса, градусы (< 0 — неизвестна). */
        val courseAccuracy: Double = -1.0,
        /** Время фикса, секунды с эпохи. */
        val timestampSec: Double,
    ) {
        val coordinate: GeoPoint get() = GeoPoint(lat, lon)
    }

    enum class RejectReason {
        INVALID_ACCURACY,
        POOR_ACCURACY,
        STALE,
        OUT_OF_ORDER,
        TELEPORT,
    }

    sealed class Outcome {
        data class Accepted(
            val fix: Fix,
            /** Достоверный курс (≥ 0) или -1, если курсу верить нельзя. */
            val trustedCourse: Double,
            /** Принятая скорость, м/с (≥ 0) или -1, если скорости нет / она ненадёжна. */
            val trustedSpeedMps: Double,
        ) : Outcome()

        data class Rejected(val reason: RejectReason) : Outcome()
    }

    private data class Anchor(val lat: Double, val lon: Double, val acc: Double, val atSec: Double)

    private var lastAccepted: Fix? = null
    private var lastTrustedCourse: Double = -1.0
    private var lastTrustedCourseAt: Double = Double.NEGATIVE_INFINITY
    private var lastRawCourse: Double = -1.0
    private var lastRawCourseAt: Double = Double.NEGATIVE_INFINITY
    private val anchors = ArrayDeque<Anchor>()

    fun process(fix: Fix, nowSec: Double = fix.timestampSec): Outcome {
        if (!fix.lat.isFinite() || !fix.lon.isFinite() || fix.horizontalAccuracy <= 0.0) {
            return Outcome.Rejected(RejectReason.INVALID_ACCURACY)
        }
        if (fix.horizontalAccuracy > AppConfig.MAX_HORIZONTAL_ACCURACY_METERS) {
            return Outcome.Rejected(RejectReason.POOR_ACCURACY)
        }
        val age = nowSec - fix.timestampSec
        if (age > AppConfig.MAX_FIX_AGE_SECONDS) {
            return Outcome.Rejected(RejectReason.STALE)
        }

        val prev = lastAccepted
        if (prev != null) {
            val dt = fix.timestampSec - prev.timestampSec
            if (dt < 0.0) return Outcome.Rejected(RejectReason.OUT_OF_ORDER)
            if (dt in 0.001..AppConfig.JUMP_CHECK_MAX_SECONDS) {
                val dist = GeoMath.fastDistance(prev.lat, prev.lon, fix.lat, fix.lon)
                val maxDist = AppConfig.MAX_PLAUSIBLE_JUMP_METERS + AppConfig.MAX_PLAUSIBLE_SPEED_MPS * dt +
                    prev.horizontalAccuracy + fix.horizontalAccuracy
                if (dist > maxDist) {
                    return Outcome.Rejected(RejectReason.TELEPORT)
                }
            }
        }

        // Скорость
        val trustedSpeed = when {
            fix.speed < 0.0 || !fix.speed.isFinite() -> -1.0
            fix.speed > AppConfig.MAX_PLAUSIBLE_SPEED_MPS -> -1.0
            fix.speedAccuracy >= 0.0 && fix.speedAccuracy > AppConfig.MAX_SPEED_ACCURACY_MPS -> -1.0
            else -> fix.speed
        }

        // Курс: сначала проверяем аппаратный курс, затем синтезируем из смещения, затем краткое удержание.
        val hardwareCourse = evaluateHardwareCourse(fix, prev)
        val derivedCourse = deriveCourse(fix)
        var trustedCourse = when {
            hardwareCourse >= 0.0 -> hardwareCourse
            derivedCourse >= 0.0 -> derivedCourse
            lastTrustedCourse >= 0.0 &&
                (fix.timestampSec - lastTrustedCourseAt) <= AppConfig.COURSE_HOLD_SECONDS -> {
                if (derivedCourse >= 0.0 && GeoMath.angleDifference(lastTrustedCourse, derivedCourse) > AppConfig.COURSE_HOLD_MAX_TURN_DEGREES) {
                    -1.0
                } else {
                    lastTrustedCourse
                }
            }
            else -> -1.0
        }

        if (hardwareCourse >= 0.0 || derivedCourse >= 0.0) {
            lastTrustedCourse = trustedCourse
            lastTrustedCourseAt = fix.timestampSec
        }
        if (fix.course >= 0.0 && fix.course.isFinite()) {
            lastRawCourse = fix.course
            lastRawCourseAt = fix.timestampSec
        }

        anchors.addLast(Anchor(fix.lat, fix.lon, fix.horizontalAccuracy, fix.timestampSec))
        while (anchors.size > AppConfig.DERIVED_COURSE_ANCHOR_LIMIT) {
            anchors.removeFirst()
        }
        lastAccepted = fix
        return Outcome.Accepted(fix, trustedCourse, trustedSpeed)
    }

    private fun evaluateHardwareCourse(fix: Fix, prev: Fix?): Double {
        if (fix.course < 0.0 || !fix.course.isFinite()) return -1.0
        if (fix.courseAccuracy >= 0.0 && fix.courseAccuracy > AppConfig.COURSE_MAX_ACCURACY_DEGREES) return -1.0
        // Защита от «залипшего» аппаратного курса: одинаковый курс за >0.5 с без движения
        if (prev != null && abs(fix.course - lastRawCourse) < 1e-6) {
            val dt = fix.timestampSec - lastRawCourseAt
            if (dt > AppConfig.COURSE_REPEAT_MAX_SECONDS) {
                val moved = GeoMath.fastDistance(prev.lat, prev.lon, fix.lat, fix.lon)
                val expected = max(0.0, fix.speed) * dt
                if (expected > 2.0 && moved < expected * AppConfig.COURSE_REPEAT_MOVE_SHARE) {
                    return -1.0
                }
            }
        }
        return ((fix.course % 360.0) + 360.0) % 360.0
    }

    private fun deriveCourse(fix: Fix): Double {
        for (a in anchors.reversed()) {
            val dt = fix.timestampSec - a.atSec
            if (dt <= 0.0) continue
            if (dt > AppConfig.DERIVED_COURSE_MAX_SECONDS) break
            val dist = GeoMath.fastDistance(a.lat, a.lon, fix.lat, fix.lon)
            val needed = max(
                AppConfig.DERIVED_COURSE_MIN_METERS,
                (a.acc + fix.horizontalAccuracy) * AppConfig.DERIVED_COURSE_ACCURACY_FACTOR,
            )
            if (dist >= needed) {
                return GeoMath.bearing(a.lat, a.lon, fix.lat, fix.lon)
            }
        }
        return -1.0
    }

    fun reset() {
        lastAccepted = null
        lastTrustedCourse = -1.0
        lastTrustedCourseAt = Double.NEGATIVE_INFINITY
        lastRawCourse = -1.0
        lastRawCourseAt = Double.NEGATIVE_INFINITY
        anchors.clear()
    }
}

class Standstill {
    var isStopped: Boolean = false
        private set
    var anchor: GeoPoint? = null
        private set
    var anchorCourse: Double = -1.0
        private set

    private var slowSinceSec: Double? = null
    private var slowStart: GeoPoint? = null
    private var startedBlind: Boolean = false
    private var fastFixes: Int = 0
    private var movingFixes: Int = 0
    private var lastCourse: Double = -1.0

    private data class Sample(val atSec: Double, val coordinate: GeoPoint, val kmh: Double, val zeroish: Boolean)
    private val calm = ArrayList<Sample>()

    fun update(
        coordinate: GeoPoint,
        rawKmh: Double,
        speedAccuracyKmh: Double = -1.0,
        accuracy: Double,
        course: Double,
        motionStationary: Boolean = false,
        atSec: Double,
    ) {
        val zeroish = isZeroish(rawKmh, speedAccuracyKmh)
        if (isStopped) {
            val anc = anchor ?: run { leave(); return }
            val moved = GeoMath.fastDistance(anc.lat, anc.lon, coordinate.lat, coordinate.lon)
            val sigma = max(speedAccuracyKmh, 0.0)
            val fast = rawKmh >= max(AppConfig.STANDSTILL_EXIT_KMH, 2.0 * sigma) && !zeroish
            val sure = fast && speedAccuracyKmh >= 0.0 && rawKmh >= AppConfig.STANDSTILL_EXIT_SIGMAS * speedAccuracyKmh
            fastFixes = if (fast) fastFixes + 1 else 0
            movingFixes = if (rawKmh >= AppConfig.STANDSTILL_ENTER_KMH && !zeroish) movingFixes + 1 else 0
            if (sure || fastFixes >= 2 || moved > max(AppConfig.STANDSTILL_EXIT_METERS, accuracy) ||
                (movingFixes >= 2 && moved > max(AppConfig.STANDSTILL_EXIT_METERS / 2.0, accuracy))
            ) {
                leave()
            }
            return
        }

        if (course >= 0.0) lastCourse = course
        rememberCalm(coordinate, rawKmh, zeroish, atSec)
        noiseStop(motionStationary)?.let { start ->
            stop(start)
            return
        }

        val slow: Boolean
        var blind = false
        if (rawKmh >= 0.0) {
            slow = rawKmh < AppConfig.STANDSTILL_ENTER_KMH
        } else if (slowStart != null) {
            val s = slowStart!!
            slow = GeoMath.fastDistance(s.lat, s.lon, coordinate.lat, coordinate.lon) < AppConfig.STANDSTILL_EXIT_METERS
        } else {
            slow = true
            blind = true
        }
        if (!slow) {
            slowSinceSec = null
            slowStart = null
            startedBlind = false
            return
        }
        if (slowSinceSec == null) {
            slowSinceSec = atSec
            slowStart = coordinate
            startedBlind = blind
        } else if (rawKmh >= 0.0) {
            startedBlind = false
        }
        val needed = if (startedBlind) AppConfig.STANDSTILL_BLIND_ENTER_SECONDS else AppConfig.STANDSTILL_ENTER_SECONDS
        val since = slowSinceSec
        if (since != null && (atSec - since) >= needed) {
            stop(slowStart ?: coordinate)
        }
    }

    private fun rememberCalm(coordinate: GeoPoint, rawKmh: Double, zeroish: Boolean, atSec: Double) {
        if (rawKmh < 0.0 || rawKmh >= AppConfig.STANDSTILL_NOISE_MAX_KMH) {
            calm.clear()
            return
        }
        calm.add(Sample(atSec, coordinate, rawKmh, zeroish))
        val horizon = AppConfig.STANDSTILL_ENTER_SECONDS * 2.0
        calm.removeAll { (atSec - it.atSec) > horizon }
    }

    private fun noiseStop(motionStationary: Boolean): GeoPoint? {
        val last = calm.lastOrNull() ?: return null
        val from = calm.indexOfLast { (last.atSec - it.atSec) >= AppConfig.STANDSTILL_ENTER_SECONDS }
        if (from < 0 || calm.size - from < 3) return null
        val window = calm.subList(from, calm.size)
        val first = window.first()
        val net = GeoMath.fastDistance(first.coordinate.lat, first.coordinate.lon, last.coordinate.lat, last.coordinate.lon)
        if (net < AppConfig.STANDSTILL_NOISE_STILL_METERS && (motionStationary || window.all { it.zeroish })) {
            return first.coordinate
        }
        if (net >= AppConfig.STANDSTILL_NOISE_NET_METERS) return null
        var promised = 0.0
        for (i in 0 until window.size - 1) {
            val a = window[i]
            val b = window[i + 1]
            promised += (a.kmh + b.kmh) / 2.0 / 3.6 * (b.atSec - a.atSec)
        }
        return if (net < AppConfig.STANDSTILL_NOISE_NET_SHARE * promised) first.coordinate else null
    }

    private fun stop(at: GeoPoint) {
        isStopped = true
        anchor = at
        anchorCourse = lastCourse
        fastFixes = 0
        movingFixes = 0
        calm.clear()
    }

    fun stopIfIdle(at: GeoPoint?) {
        if (isStopped || at == null) return
        stop(at)
    }

    fun reset() = leave()

    private fun leave() {
        isStopped = false
        anchor = null
        slowSinceSec = null
        slowStart = null
        startedBlind = false
        fastFixes = 0
        movingFixes = 0
        calm.clear()
    }

    companion object {
        fun isZeroish(rawKmh: Double, speedAccuracyKmh: Double): Boolean =
            rawKmh >= 0.0 && speedAccuracyKmh >= 0.0 && rawKmh <= speedAccuracyKmh
    }
}

class SpeedSmoother {
    private var value: Double? = null
    private var lastAtSec: Double? = null

    fun update(rawKmh: Double, speedAccuracyKmh: Double = -1.0, atSec: Double): Double {
        val adjRaw = if (rawKmh < AppConfig.STANDSTILL_NOISE_MAX_KMH && Standstill.isZeroish(rawKmh, speedAccuracyKmh)) {
            0.0
        } else {
            rawKmh
        }
        val prev = value
        val last = lastAtSec
        lastAtSec = atSec
        if (prev == null || last == null || (atSec - last) >= STALE_AFTER_SECONDS) {
            val fresh = floored(adjRaw)
            value = fresh
            return fresh
        }
        if (abs(adjRaw - prev) > SNAP_DELTA_KMH) {
            val fresh = floored(adjRaw)
            value = fresh
            return fresh
        }
        val dt = max(0.0, atSec - last)
        val alpha = 1.0 - exp(-dt / TAU)
        val smoothed = floored(prev + (adjRaw - prev) * alpha)
        value = smoothed
        return smoothed
    }

    fun reset() {
        value = null
        lastAtSec = null
    }

    companion object {
        const val TAU: Double = 0.7
        const val SNAP_DELTA_KMH: Double = 6.0
        const val STALE_AFTER_SECONDS: Double = 5.0
        private fun floored(kmh: Double): Double = if (kmh < 1.0) 0.0 else kmh
    }
}

object SpeedBound {
    const val GRACE_SECONDS: Double = 1.5
    const val FLOOR_KMH: Double = 3.0
    const val NO_FILTER_HOLD_SECONDS: Double = 8.0
    const val LOW_KMH: Double = 15.0
    const val LOW_SILENCE_SECONDS: Double = 2.5
    const val LOW_SILENCE_SLACK: Double = 1.5

    fun capped(
        kmh: Double,
        distanceFilter: Double,
        secondsSinceFix: Double,
        secondsSinceSpeed: Double? = null,
        movedSinceSpeed: Double = 0.0,
        accuracy: Double = 0.0,
        motionStationary: Boolean = false,
    ): Double {
        if (kmh <= 0.0) return kmh
        if (kmh < LOW_KMH) {
            val still = movedSinceSpeed <= max(AppConfig.STANDSTILL_EXIT_METERS, accuracy)
            val quiet = if (still) max(secondsSinceFix, secondsSinceSpeed ?: secondsSinceFix) else secondsSinceFix
            if (motionStationary && quiet > GRACE_SECONDS) return 0.0
            if (distanceFilter <= 0.0 || kmh < AppConfig.STANDSTILL_NOISE_MAX_KMH) {
                if (quiet >= LOW_SILENCE_SECONDS) return 0.0
            } else if (quiet >= max(LOW_SILENCE_SECONDS, distanceFilter / (kmh / 3.6) * LOW_SILENCE_SLACK)) {
                return 0.0
            }
        }
        if (secondsSinceFix <= GRACE_SECONDS) return kmh
        if (distanceFilter <= 0.0) return if (secondsSinceFix >= NO_FILTER_HOLD_SECONDS) 0.0 else kmh
        val bound = distanceFilter / secondsSinceFix * 3.6
        val v = min(kmh, bound)
        return if (v < FLOOR_KMH) 0.0 else v
    }
}

class RoadSnapper {
    data class Snapped(val coordinate: GeoPoint, val courseDegrees: Double?)

    var isSnapped: Boolean = false
        private set

    fun update(course: Double, hit: LimitIndex.RoadHit?): Snapped? {
        if (hit == null) {
            isSnapped = false
            return null
        }
        val limit = if (isSnapped) HOLD_METERS else ENGAGE_METERS
        if (hit.distanceMeters > limit) {
            isSnapped = false
            return null
        }
        isSnapped = true
        var roadCourse: Double? = null
        if (course >= 0.0) {
            val ahead = hit.bearingDegrees
            val back = (ahead + 180.0) % 360.0
            val candidate = if (GeoMath.angleDifference(course, ahead) <= GeoMath.angleDifference(course, back)) ahead else back
            if (GeoMath.angleDifference(course, candidate) <= COURSE_BLEND_MAX_ANGLE) {
                roadCourse = candidate
            }
        }
        return Snapped(hit.coordinate, roadCourse)
    }

    fun reset() {
        isSnapped = false
    }

    companion object {
        const val ENGAGE_METERS: Double = 22.0
        const val HOLD_METERS: Double = 35.0
        const val COURSE_BLEND_MAX_ANGLE: Double = 20.0
    }
}

/**
 * Адаптивное сглаживание курса автомобиля для курсора и камеры карты:
 * - замораживает курс на стоянке и при ползании (< 6 км/ч);
 * - отсекает мелкую дрожь ±2° на малых городских скоростях (< 25 км/ч);
 * - сильно демпфирует шум GPS на 6–20 км/ч, но быстро догоняет реальные повороты (≥ 40°).
 */
class HeadingSmoother {
    var smoothedCourse: Double = -1.0
        private set

    fun update(
        rawCourse: Double,
        speedKmh: Double,
        isStopped: Boolean,
        isSnappedToRoad: Boolean = false,
    ): Double {
        if (!rawCourse.isFinite() || rawCourse < 0.0) return smoothedCourse
        val raw = ((rawCourse % 360.0) + 360.0) % 360.0
        if (smoothedCourse < 0.0) {
            smoothedCourse = raw
            return smoothedCourse
        }
        if (isStopped || !speedKmh.isFinite() || speedKmh < FREEZE_SPEED_KMH) {
            return smoothedCourse
        }

        var delta = (raw - smoothedCourse) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta <= -180.0) delta += 360.0

        if (abs(delta) < DEADBAND_DEGREES && speedKmh < DEADBAND_MAX_SPEED_KMH) {
            return smoothedCourse
        }

        val alpha = when {
            abs(delta) >= TURN_SNAP_DEGREES -> ALPHA_TURN
            speedKmh < LOW_SPEED_KMH -> if (isSnappedToRoad) ALPHA_LOW_SNAPPED else ALPHA_LOW_RAW
            speedKmh < MID_SPEED_KMH -> if (isSnappedToRoad) ALPHA_MID_SNAPPED else ALPHA_MID_RAW
            else -> ALPHA_FAST
        }
        smoothedCourse = ((smoothedCourse + delta * alpha) % 360.0 + 360.0) % 360.0
        return smoothedCourse
    }

    fun reset() {
        smoothedCourse = -1.0
    }

    companion object {
        const val FREEZE_SPEED_KMH: Double = 6.0
        const val DEADBAND_DEGREES: Double = 2.0
        const val DEADBAND_MAX_SPEED_KMH: Double = 25.0
        const val TURN_SNAP_DEGREES: Double = 40.0
        const val LOW_SPEED_KMH: Double = 20.0
        const val MID_SPEED_KMH: Double = 45.0
        const val ALPHA_TURN: Double = 0.65
        const val ALPHA_LOW_SNAPPED: Double = 0.35
        const val ALPHA_LOW_RAW: Double = 0.22
        const val ALPHA_MID_SNAPPED: Double = 0.48
        const val ALPHA_MID_RAW: Double = 0.36
        const val ALPHA_FAST: Double = 0.58
    }
}

/**
 * Плавное сглаживание поперечного смещения при включении/выключении прижима к дороге (`RoadSnapper`):
 * убирает мгновенные 15–22 м прыжки курсора вбок на перекрёстках, удерживает якорь на стоянке
 * и мгновенно перепрыгивает при телепорте > 60 м.
 */
class DisplayPositionSmoother(
    private val blendFactor: Double = DEFAULT_BLEND_FACTOR,
) {
    private var lastDisplay: GeoPoint? = null
    private var lastRaw: GeoPoint? = null
    private var offsetLat: Double = 0.0
    private var offsetLon: Double = 0.0
    private var stoppedAnchor: GeoPoint? = null

    fun update(
        raw: GeoPoint,
        snapped: GeoPoint?,
        isStopped: Boolean = false,
        anchor: GeoPoint? = null,
    ): GeoPoint {
        if (!raw.isValid) {
            return lastDisplay ?: snapped?.takeIf { it.isValid } ?: raw
        }
        val validSnapped = snapped?.takeIf { it.isValid }
        val target = validSnapped ?: raw
        val desiredLat = target.lat - raw.lat
        val desiredLon = target.lon - raw.lon

        val prevDisplay = lastDisplay
        val prevRaw = lastRaw

        val isTeleport = (prevRaw != null && GeoMath.fastDistance(prevRaw, raw) > TELEPORT_METERS) ||
            (prevDisplay != null && GeoMath.fastDistance(prevDisplay, target) > TELEPORT_METERS)

        if (prevDisplay == null || isTeleport) {
            offsetLat = desiredLat
            offsetLon = desiredLon
            val initial = if (isStopped && prevDisplay == null && validSnapped == null && anchor != null && anchor.isValid) {
                anchor
            } else {
                target
            }
            stoppedAnchor = if (isStopped) initial else null
            lastRaw = raw
            lastDisplay = initial
            return initial
        }

        if (isStopped) {
            val held = stoppedAnchor ?: prevDisplay
            stoppedAnchor = held
            lastRaw = raw
            lastDisplay = held
            return held
        }

        stoppedAnchor = null
        val nextLat = offsetLat + (desiredLat - offsetLat) * blendFactor
        val nextLon = offsetLon + (desiredLon - offsetLon) * blendFactor
        offsetLat = if (abs(desiredLat - nextLat) < CONVERGE_EPS_DEG) desiredLat else nextLat
        offsetLon = if (abs(desiredLon - nextLon) < CONVERGE_EPS_DEG) desiredLon else nextLon

        val blended = GeoPoint(raw.lat + offsetLat, raw.lon + offsetLon)
        lastRaw = raw
        lastDisplay = blended
        return blended
    }

    fun reset() {
        lastDisplay = null
        lastRaw = null
        offsetLat = 0.0
        offsetLon = 0.0
        stoppedAnchor = null
    }

    companion object {
        const val DEFAULT_BLEND_FACTOR: Double = 0.35
        const val TELEPORT_METERS: Double = 60.0
        private const val CONVERGE_EPS_DEG: Double = 1e-6
    }
}

object GpsTiers {
    enum class Accuracy { BEST, TEN_METERS, HUNDRED_METERS }

    data class Situation(
        val nearestTargetMeters: Double,
        val speedKmh: Double,
        val idleSeconds: Double,
    )

    data class Request(
        val accuracy: Accuracy,
        val distanceFilterMeters: Double,
        val intervalMs: Long,
    )

    fun isStanding(speedKmh: Double, idleSeconds: Double): Boolean =
        speedKmh < AppConfig.GPS_STANDSTILL_SPEED_KMH && idleSeconds > AppConfig.GPS_IDLE_AFTER_SECONDS

    fun tier(s: Situation): Int {
        var t = when {
            s.nearestTargetMeters < AppConfig.GPS_PRECISE_APPROACH_METERS -> 0
            s.nearestTargetMeters < AppConfig.GPS_MID_APPROACH_METERS -> 1
            else -> 2
        }
        if (isStanding(s.speedKmh, s.idleSeconds) && s.nearestTargetMeters > AppConfig.GPS_STANDSTILL_NEAR_CAMERA_METERS) {
            t = 3
        }
        return t
    }

    fun tier(s: Situation, lowPower: Boolean): Int {
        val base = tier(s)
        return if (lowPower) max(base, 1) else base
    }

    fun request(tier: Int, watched: Boolean): Request {
        if (watched) {
            return when (tier) {
                0 -> Request(Accuracy.BEST, 0.0, 1000L)
                else -> Request(Accuracy.TEN_METERS, 0.0, 1000L)
            }
        }
        return when (tier) {
            0 -> Request(Accuracy.BEST, 6.0, 1000L)
            1 -> Request(Accuracy.TEN_METERS, 15.0, 2000L)
            2 -> Request(Accuracy.TEN_METERS, 25.0, 3000L)
            else -> Request(Accuracy.HUNDRED_METERS, 30.0, 8000L)
        }
    }

    fun foreground(lowPower: Boolean, idle: Boolean = false): Request = when {
        idle -> Request(Accuracy.TEN_METERS, 30.0, 5000L)
        lowPower -> Request(Accuracy.TEN_METERS, 20.0, 2000L)
        else -> Request(Accuracy.BEST, 10.0, 1000L)
    }

    fun foregroundIdle(
        idleSeconds: Double,
        hasPosition: Boolean,
        nearestCameraMeters: Double = Double.POSITIVE_INFINITY,
    ): Boolean = hasPosition &&
        idleSeconds >= AppConfig.GPS_IDLE_AFTER_SECONDS &&
        nearestCameraMeters > AppConfig.GPS_STANDSTILL_NEAR_CAMERA_METERS
}

class GeofencePlan {
    data class Anchor(val id: Int, val lat: Double, val lon: Double)

    private var armed: Set<Anchor> = emptySet()
    private var radius: Double = 0.0

    val isEmpty: Boolean get() = armed.isEmpty()

    fun needsRearm(cameras: List<Camera>, radius: Double): Boolean =
        this.radius != radius || armed != anchors(cameras)

    fun arm(cameras: List<Camera>, radius: Double) {
        armed = anchors(cameras)
        this.radius = radius
    }

    fun disarm() {
        armed = emptySet()
        radius = 0.0
    }

    companion object {
        fun anchors(cameras: List<Camera>): Set<Anchor> =
            cameras.map { Anchor(it.id, it.lat, it.lon) }.toSet()
    }
}

object QuietAlertGate {
    enum class Motion { AUTOMOTIVE, STATIONARY, ON_FOOT, UNKNOWN }

    data class MotionSample(
        val startSec: Double,
        val automotive: Boolean = false,
        val walking: Boolean = false,
        val running: Boolean = false,
        val cycling: Boolean = false,
        val stationary: Boolean = false,
        val confident: Boolean = true,
    )

    data class Situation(
        val nowSec: Double,
        val cameraLat: Double,
        val cameraLon: Double,
        val radius: Double,
        val fixes: List<LocationFilter.Fix>,
        val motion: Motion,
        val quietZones: List<GeoPoint>,
        val lastNotifiedAtSec: Double?,
        val requiresCarLink: Boolean,
        val carLinked: Boolean,
    )

    enum class Reason(val isFinal: Boolean) {
        REPEAT_CAMERA(true),
        NOT_IN_CAR(true),
        ON_FOOT(true),
        STANDING(true),
        OUTSIDE_REGION(false),
        AT_HOME_OR_WORK(false),
        NO_PROOF(false),
    }

    sealed class Decision {
        data object Notify : Decision()
        data class Silence(val reason: Reason) : Decision()
    }

    fun decide(s: Situation): Decision {
        val last = s.lastNotifiedAtSec
        if (last != null && (s.nowSec - last) < AppConfig.QUIET_ALERT_REPEAT_SECONDS) {
            return Decision.Silence(Reason.REPEAT_CAMERA)
        }
        if (s.requiresCarLink && !s.carLinked) return Decision.Silence(Reason.NOT_IN_CAR)
        when (s.motion) {
            Motion.ON_FOOT -> return Decision.Silence(Reason.ON_FOOT)
            Motion.STATIONARY -> return Decision.Silence(Reason.STANDING)
            Motion.AUTOMOTIVE, Motion.UNKNOWN -> Unit
        }
        freshestPrecise(s.fixes, s.nowSec)?.let { fresh ->
            if (isOutside(fresh, s)) return Decision.Silence(Reason.OUTSIDE_REGION)
        }
        if (s.motion == Motion.AUTOMOTIVE) return Decision.Notify
        s.fixes.lastOrNull()?.let { here ->
            if (isInQuietZone(here, s.quietZones)) return Decision.Silence(Reason.AT_HOME_OR_WORK)
        }
        if (hasDopplerProof(s.fixes, s.nowSec) || hasDisplacementProof(s.fixes, s.nowSec)) {
            return Decision.Notify
        }
        return Decision.Silence(Reason.NO_PROOF)
    }

    fun motion(samples: List<MotionSample>, nowSec: Double): Motion {
        val confident = samples.filter { it.confident && it.startSec <= nowSec }.sortedBy { it.startSec }
        val latest = confident.lastOrNull() ?: return Motion.UNKNOWN
        if (latest.automotive) return Motion.AUTOMOTIVE
        if (latest.walking || latest.running || latest.cycling) return Motion.ON_FOOT
        if (latest.stationary) {
            val since = nowSec - AppConfig.QUIET_ALERT_MOTION_WINDOW_SECONDS
            val recentCar = (0 until confident.size - 1).any { i ->
                confident[i].automotive && confident[i + 1].startSec >= since
            }
            return if (recentCar) Motion.AUTOMOTIVE else Motion.STATIONARY
        }
        return Motion.UNKNOWN
    }

    fun freshestPrecise(fixes: List<LocationFilter.Fix>, nowSec: Double): LocationFilter.Fix? =
        fixes.lastOrNull {
            it.horizontalAccuracy > 0.0 &&
                it.horizontalAccuracy <= AppConfig.QUIET_ALERT_DOPPLER_MAX_ACCURACY &&
                age(it, nowSec) <= AppConfig.QUIET_ALERT_FRESH_FIX_SECONDS
        }

    fun isOutside(fix: LocationFilter.Fix, s: Situation): Boolean {
        val dist = GeoMath.fastDistance(fix.lat, fix.lon, s.cameraLat, s.cameraLon)
        val travelled = max(0.0, fix.speed) * age(fix, s.nowSec)
        return dist > s.radius + fix.horizontalAccuracy + travelled + AppConfig.QUIET_ALERT_OUTSIDE_MARGIN_METERS
    }

    fun isInQuietZone(fix: LocationFilter.Fix, zones: List<GeoPoint>): Boolean =
        zones.any { GeoMath.fastDistance(fix.lat, fix.lon, it.lat, it.lon) <= AppConfig.QUIET_ZONE_METERS }

    fun hasDopplerProof(fixes: List<LocationFilter.Fix>, nowSec: Double): Boolean =
        fixes.any { fix ->
            if (fix.speed < 0.0 || fix.horizontalAccuracy <= 0.0 ||
                fix.horizontalAccuracy > AppConfig.QUIET_ALERT_DOPPLER_MAX_ACCURACY ||
                age(fix, nowSec) > AppConfig.QUIET_ALERT_FRESH_FIX_SECONDS
            ) return@any false
            if (fix.speedAccuracy >= 0.0 && fix.speedAccuracy * 3.6 > AppConfig.QUIET_ALERT_MAX_SPEED_ERROR_KMH) {
                return@any false
            }
            fix.speed * 3.6 >= AppConfig.QUIET_ALERT_MIN_SPEED_KMH
        }

    fun hasDisplacementProof(fixes: List<LocationFilter.Fix>, nowSec: Double): Boolean {
        val usable = fixes.filter {
            it.horizontalAccuracy > 0.0 &&
                it.horizontalAccuracy <= AppConfig.QUIET_ALERT_MAX_FIX_ACCURACY &&
                age(it, nowSec) <= AppConfig.QUIET_ALERT_FIX_WINDOW_SECONDS
        }
        val last = usable.lastOrNull() ?: return false
        return usable.dropLast(1).any { first ->
            val dt = last.timestampSec - first.timestampSec
            if (dt < AppConfig.QUIET_ALERT_MIN_FIX_GAP_SECONDS) return@any false
            val d = GeoMath.fastDistance(first.lat, first.lon, last.lat, last.lon)
            val noise = 2.0 * (first.horizontalAccuracy + last.horizontalAccuracy)
            if (d < max(noise, AppConfig.QUIET_ALERT_MIN_DISPLACEMENT_METERS)) return@any false
            val kmh = d / dt * 3.6
            kmh in AppConfig.QUIET_ALERT_MIN_SPEED_KMH..AppConfig.QUIET_ALERT_MAX_SPEED_KMH
        }
    }

    fun pruned(log: Map<Int, Double>, nowSec: Double): Map<Int, Double> =
        log.filterValues { (nowSec - it) < AppConfig.QUIET_ALERT_REPEAT_SECONDS }

    private fun age(fix: LocationFilter.Fix, nowSec: Double): Double = max(0.0, nowSec - fix.timestampSec)
}

/**
 * 5 последовательных гейтов «наша ли камера» (`LocationGates.swift`).
 * Принцип: тишина только при доказательстве; нет данных → предупреждаем.
 */
object LocationGates {
    data class Situation(
        val coordinate: GeoPoint,
        val course: Double,
        val speedKmh: Double,
        val horizontalAccuracy: Double,
        val context: AlertContext = AlertContext.CITY,
    )

    data class Candidate(
        val camera: Camera,
        val distance: Double,
        val onRoute: Boolean = false,
        val remainingRouteMeters: Double? = null,
    )

    sealed class Verdict {
        data object Ours : Verdict()
        data class NotOurs(val proven: Boolean, val reason: String) : Verdict()
        data object Abstain : Verdict()

        val isOurs: Boolean get() = this is Ours || this is Abstain
        val provenNotOurs: Boolean?
            get() = when (this) {
                is Ours -> false
                is NotOurs -> if (proven) true else null
                is Abstain -> null
            }
    }

    fun accuracyOrPoorest(accuracy: Double): Double =
        if (accuracy > 0.0 && accuracy.isFinite()) accuracy else AppConfig.MAX_HORIZONTAL_ACCURACY_METERS

    fun isFilteringActive(s: Situation): Boolean =
        s.course >= 0.0 && s.course.isFinite() && s.speedKmh >= AppConfig.DIRECTIONAL_MIN_SPEED_KMH

    fun evaluate(camera: Camera, s: Situation, isOnRoute: Boolean = false, remainingRouteMeters: Double? = null): Verdict {
        if (!isFilteringActive(s)) return Verdict.Abstain
        val acc = accuracyOrPoorest(s.horizontalAccuracy)
        val hasCourseProof = acc <= AppConfig.COURSE_PROOF_MAX_ACCURACY_METERS

        // 1. Направление камеры (если оно известно и доказано)
        val camDir = camera.dir?.toDouble()
        if (camDir != null && camera.allowsDirectionGate) {
            val diff = GeoMath.angleDifference(s.course, camDir)
            if (diff > AppConfig.CAMERA_DIRECTION_MAX_ANGLE) {
                return Verdict.NotOurs(proven = hasCourseProof, reason = "direction")
            }
        }

        // 2. По маршруту: если на маршруте, доверяем маршруту (с защитой от «уже проехали» > 60 м)
        if (isOnRoute) {
            if (remainingRouteMeters != null && remainingRouteMeters < -AppConfig.ROUTE_PASSED_TOLERANCE_METERS) {
                return Verdict.NotOurs(proven = false, reason = "route_passed")
            }
            return Verdict.Ours
        }

        val shape = RoadShape.from(camera)
        // 3. Ось дороги (поперечная улица)
        if (camera.profileMayMute) {
            val axisBearing = shape?.axis(s.coordinate) ?: camera.axis?.toDouble()
            if (axisBearing != null) {
                val axisDiff = GeoMath.axisDifference(s.course, axisBearing)
                if (axisDiff > AppConfig.CAMERA_AXIS_MAX_ANGLE) {
                    return Verdict.NotOurs(proven = hasCourseProof, reason = "road_axis")
                }
            }
            // 4. Встречная проезжая часть (разделённый проспект)
            if (camera.split == true && camDir != null) {
                val dirDiff = GeoMath.angleDifference(s.course, camDir)
                if (dirDiff > AppConfig.CAMERA_DIRECTION_MAX_ANGLE) {
                    return Verdict.NotOurs(proven = hasCourseProof, reason = "divided_carriageway")
                }
            }
        }

        // 5. Коридор по ходу движения (впереди, не позади, в пределах ширины)
        val proj = RoadCorridor.fix(
            from = s.coordinate,
            courseDeg = s.course,
            to = camera.coordinate,
        )
        if (proj.along < -AppConfig.CORRIDOR_BEHIND_TOLERANCE_METERS) {
            return Verdict.NotOurs(proven = false, reason = "behind")
        }
        val nearWidth = if (camera.profileMayMute) RoadGeometry.halfWidth(camera.lanes, camera.roadClass) else null
        val maxLateral = RoadCorridor.allowedAcross(
            along = max(0.0, proj.along),
            context = s.context,
            nearWidth = nearWidth,
            accuracy = acc,
        )
        if (proj.across > maxLateral) {
            return Verdict.NotOurs(proven = false, reason = "corridor")
        }
        return Verdict.Ours
    }

    fun isOnOurRoad(camera: Camera, s: Situation, isOnRoute: Boolean = false, remainingRouteMeters: Double? = null): Boolean =
        evaluate(camera, s, isOnRoute, remainingRouteMeters).isOurs

    fun nearestOursIndex(candidates: List<Candidate>, s: Situation): Int? {
        for (i in candidates.indices) {
            val c = candidates[i]
            if (isOnOurRoad(c.camera, s, c.onRoute, c.remainingRouteMeters)) return i
        }
        return null
    }
}
