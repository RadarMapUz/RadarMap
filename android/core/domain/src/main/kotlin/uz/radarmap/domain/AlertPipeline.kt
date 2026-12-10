package uz.radarmap.domain

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Политика оповещений, движок приближения, арбитр голоса, трекер проездов,
 * метрика охвата AlertRecall, направление, устойчивость превышения, удержание ближайшей,
 * смена лимита и пробка впереди.
 */
object AlertPolicy {

    enum class VoiceMode(val wire: String) {
        OFF("off"),
        SMART("smart"),
        ALWAYS("always"),
    }

    /** Динамический радиус оповещения по скорости, контексту и базовому радиусу пользователя. */
    fun effectiveRadius(speedKmh: Double, baseRadiusMeters: Double, context: AlertContext): Double {
        val base = max(200.0, baseRadiusMeters)
        if (!speedKmh.isFinite() || speedKmh <= 0.0) return base
        val mps = speedKmh / 3.6
        val leadSeconds = when {
            context == AlertContext.HIGHWAY && speedKmh >= AppConfig.ALERT_LEAD_RAMP_TO_KMH ->
                AppConfig.ALERT_LEAD_TIME_HIGHWAY_SECONDS
            speedKmh <= AppConfig.ALERT_LEAD_RAMP_FROM_KMH ->
                AppConfig.ALERT_LEAD_TIME_SECONDS
            else -> {
                val t = (speedKmh - AppConfig.ALERT_LEAD_RAMP_FROM_KMH) /
                    (AppConfig.ALERT_LEAD_RAMP_TO_KMH - AppConfig.ALERT_LEAD_RAMP_FROM_KMH)
                AppConfig.ALERT_LEAD_TIME_SECONDS +
                    (AppConfig.ALERT_LEAD_TIME_HIGHWAY_SECONDS - AppConfig.ALERT_LEAD_TIME_SECONDS) * t.coerceIn(0.0, 1.0)
            }
        }
        val dynamic = mps * leadSeconds
        return max(base, min(AppConfig.MAX_DYNAMIC_RADIUS_METERS, dynamic))
    }

    /** Округление дистанции для голоса: до 400 м — шаг 50 м, дальше — шаг 100 м. */
    fun spokenDistanceMeters(distanceMeters: Double): Int {
        if (!distanceMeters.isFinite() || distanceMeters <= 0.0) return 50
        val step = if (distanceMeters < 400.0) 50.0 else 100.0
        return max(50, ((distanceMeters / step).roundToInt() * step).toInt())
    }

    /** Классификация контекста (город/трасса) с выдержкой 180 с от мигания. */
    class ContextDetector {
        var current: AlertContext = AlertContext.CITY
            private set
        private var candidateSinceSec: Double? = null

        fun update(
            roadLimitKmh: Int?,
            avgSpeedKmh: Double,
            nearbyCameraCount: Int,
            nowSec: Double,
        ): AlertContext {
            val suggested = when {
                roadLimitKmh != null && roadLimitKmh >= AppConfig.HIGHWAY_LIMIT_KMH -> AlertContext.HIGHWAY
                roadLimitKmh != null && roadLimitKmh <= AppConfig.CITY_LIMIT_KMH -> AlertContext.CITY
                nearbyCameraCount >= AppConfig.CITY_CAMERA_DENSITY -> AlertContext.CITY
                avgSpeedKmh >= AppConfig.HIGHWAY_AVG_SPEED_KMH -> AlertContext.HIGHWAY
                avgSpeedKmh <= AppConfig.CITY_AVG_SPEED_KMH -> AlertContext.CITY
                else -> current
            }
            if (suggested == current) {
                candidateSinceSec = null
                return current
            }
            val since = candidateSinceSec
            if (since == null) {
                candidateSinceSec = nowSec
            } else if ((nowSec - since) >= AppConfig.ALERT_CONTEXT_SWITCH_SECONDS) {
                current = suggested
                candidateSinceSec = null
            }
            return current
        }

        fun reset() {
            current = AlertContext.CITY
            candidateSinceSec = null
        }
    }
}

/**
 * Арбитр голоса за рулём (`VoiceDirector.swift`).
 * Правило: камера впереди перебивает отдельную фразу о превышении.
 */
object VoiceDirector {
    data class Situation(
        val mode: AlertPolicy.VoiceMode = AlertPolicy.VoiceMode.SMART,
        val context: AlertContext = AlertContext.CITY,
        val isSudden: Boolean = false,
        val isFamiliar: Boolean = false,
        val overKmh: Double? = null,
        val limitKmh: Int? = null,
        val isCrawling: Boolean = false,
        val isFirst: Boolean = true,
        val isNight: Boolean = false,
        val toleranceKmh: Double = FineSchedule.TOLERANCE_KMH,
    )

    enum class Voice(val counterName: String) {
        NONE("silent"),
        BRIEF("brief"),
        CALM("calm"),
        URGENT("urgent"),
    }

    data class Plan(
        val voice: Voice = Voice.NONE,
        val speaksLimit: Boolean = false,
        val postpone: Boolean = false,
    ) {
        val beeps: Boolean get() = voice == Voice.URGENT
        val escalates: Boolean get() = voice == Voice.URGENT
        val isBrief: Boolean get() = voice == Voice.BRIEF

        companion object {
            val SILENT = Plan()
        }
    }

    fun decide(s: Situation): Plan {
        if (s.mode == AlertPolicy.VoiceMode.OFF) return Plan.SILENT
        if (s.isSudden) return Plan(voice = Voice.URGENT, speaksLimit = s.limitKmh != null)
        if (s.overKmh != null && s.overKmh > s.toleranceKmh) {
            return Plan(voice = Voice.URGENT, speaksLimit = s.limitKmh != null)
        }
        if (s.mode == AlertPolicy.VoiceMode.SMART) return Plan.SILENT
        if (s.isCrawling) return Plan(voice = Voice.NONE, postpone = true)
        if (s.isFamiliar) return Plan.SILENT
        return if (s.context == AlertContext.HIGHWAY && !s.isNight) {
            Plan(voice = Voice.CALM, speaksLimit = s.limitKmh != null)
        } else {
            Plan(voice = Voice.BRIEF)
        }
    }

    fun announcesOverspeedAlone(cameraAhead: Boolean, plan: Plan): Boolean =
        !(cameraAhead && plan.voice != Voice.NONE)
}

/**
 * Кольцевой буфер замедления скорости за последние 3 с:
 * позволяет отличить водителя, который уже активно сбрасывает скорость перед камерой,
 * от водителя, который продолжает лететь с превышением.
 */
class SpeedDecelerationTracker {
    private data class Sample(val atSec: Double, val speedKmh: Double)

    private val samples = ArrayDeque<Sample>(MAX_SAMPLES)

    fun record(speedKmh: Double, nowSec: Double) {
        if (!speedKmh.isFinite() || speedKmh < 0.0 || !nowSec.isFinite()) return
        if (samples.isNotEmpty()) {
            val lastAt = samples.last().atSec
            if (nowSec < lastAt) {
                samples.clear()
            } else if (nowSec == lastAt) {
                samples.removeLast()
            }
        }
        samples.addLast(Sample(atSec = nowSec, speedKmh = speedKmh))
        val cutoff = nowSec - WINDOW_SECONDS - EPS
        while (samples.isNotEmpty() && samples.first().atSec < cutoff) {
            samples.removeFirst()
        }
        while (samples.size > MAX_SAMPLES) {
            samples.removeFirst()
        }
    }

    /**
     * Темп замедления в км/ч за секунду (> 0 при торможении, 0.0 при постоянной скорости,
     * разгоне или нехватке окна наблюдений < 0.8 с).
     */
    fun decelerationKmhPerSec(nowSec: Double): Double {
        if (!nowSec.isFinite() || samples.size < 2) return 0.0
        val cutoff = nowSec - WINDOW_SECONDS - EPS
        var firstAt = Double.NaN
        var lastAt = Double.NaN
        var count = 0
        var sumT = 0.0
        var sumV = 0.0
        for (s in samples) {
            if (s.atSec < cutoff || s.atSec > nowSec + EPS) continue
            if (count == 0) firstAt = s.atSec
            lastAt = s.atSec
            sumT += s.atSec
            sumV += s.speedKmh
            count++
        }
        if (count < 2) return 0.0
        val span = lastAt - firstAt
        if (span < MIN_SPAN_SECONDS) return 0.0

        val meanT = sumT / count
        val meanV = sumV / count
        var num = 0.0
        var den = 0.0
        for (s in samples) {
            if (s.atSec < cutoff || s.atSec > nowSec + EPS) continue
            val dt = s.atSec - meanT
            num += dt * (s.speedKmh - meanV)
            den += dt * dt
        }
        if (den <= 1e-9) return 0.0
        val slope = num / den
        return max(0.0, -slope)
    }

    fun reset() {
        samples.clear()
    }

    companion object {
        const val WINDOW_SECONDS: Double = 3.0
        const val MIN_SPAN_SECONDS: Double = 0.8
        private const val MAX_SAMPLES: Int = 64
        private const val EPS: Double = 1e-9
    }
}

/**
 * Политика звукового бипа и тактильной вибрации при эскалации L1 → L2 → L3 перед камерой:
 * - в пределах лимита (+ допуск) — ноль бипов и ноль захвата AudioFocus (музыка не прерывается);
 * - при превышении на L1 — немедленный бип;
 * - на L2/L3 — эскалация бипом, если водитель НЕ тормозит достаточно быстро к лимиту.
 */
object CameraBeepPolicy {
    const val L2_BRAKING_DECEL_KMH_PER_SEC: Double = 3.5
    const val L2_BRAKING_MAX_MARGIN_KMH: Double = 8.0
    const val L3_BRAKING_DECEL_KMH_PER_SEC: Double = 5.0
    const val L3_BRAKING_MAX_MARGIN_KMH: Double = 3.0

    fun shouldBeep(
        mode: AlertPolicy.VoiceMode,
        firedLevel: Int,
        voicePlan: VoiceDirector.Plan,
        isSudden: Boolean,
        overKmh: Double?,
        toleranceKmh: Double,
        decelerationKmhPerSec: Double,
    ): Boolean {
        if (firedLevel <= 0) return false
        val exceedsLimit = overKmh != null && overKmh.isFinite() && overKmh > toleranceKmh
        if (!exceedsLimit) return false

        val decel = if (decelerationKmhPerSec.isFinite()) max(0.0, decelerationKmhPerSec) else 0.0
        return when {
            firedLevel == 1 -> true
            firedLevel == 2 -> !(decel >= L2_BRAKING_DECEL_KMH_PER_SEC && overKmh!! <= toleranceKmh + L2_BRAKING_MAX_MARGIN_KMH)
            else -> !(decel >= L3_BRAKING_DECEL_KMH_PER_SEC && overKmh!! <= toleranceKmh + L3_BRAKING_MAX_MARGIN_KMH)
        }
    }

    fun shouldVibrate(
        mode: AlertPolicy.VoiceMode,
        firedLevel: Int,
        voicePlan: VoiceDirector.Plan,
        exceedsLimit: Boolean,
        isSudden: Boolean,
    ): Boolean {
        if (firedLevel <= 0) return false
        if (firedLevel == 1) return true
        return exceedsLimit || isSudden
    }
}

/**
 * Конечный автомат приближения к камере (`AlertEngine.swift`):
 * уровни 1 → 2 → 3, гистерезис выхода +80 м, подтверждение проезда (2 фикса позади),
 * повторный подход после разворота (U-turn rearm).
 */
class AlertEngine {

    data class Output(
        val approachingCamera: Camera?,
        val distanceMeters: Double,
        /** Уровень тревоги 0 (нет), 1 (вход), 2 (0.6R), 3 (0.3R). */
        val level: Int,
        /** Событие эскалации именно на этом тике (для звука/вибро/голоса). */
        val firedLevel: Int?,
        val isFirstAlertForCamera: Boolean,
        val passedCameraId: Int?,
    )

    private var activeCameraId: Int? = null
    private var activeLevel: Int = 0
    private var closestDistance: Double = Double.POSITIVE_INFINITY
    private var passedConfirmFixes: Int = 0
    private val alertedCameras = HashMap<Int, Double>() // cameraId -> lastAlertEpochSec
    private val passedCameras = HashMap<Int, Double>() // cameraId -> passedAtSec

    fun tick(
        nearestCamera: Camera?,
        distanceMeters: Double,
        effectiveRadius: Double,
        speedKmh: Double,
        course: Double,
        position: GeoPoint,
        nowSec: Double,
        cooldownSec: Double = 60.0,
    ): Output {
        if (nearestCamera == null || !distanceMeters.isFinite()) {
            val prev = activeCameraId
            clearActive()
            return Output(null, Double.POSITIVE_INFINITY, 0, null, false, prev?.takeIf { false })
        }

        // Очистка старых кулдаунов (> 5 мин)
        alertedCameras.entries.removeAll { (nowSec - it.value) > 300.0 }
        passedCameras.entries.removeAll { (nowSec - it.value) > 300.0 }

        val camId = nearestCamera.id

        // Проверка выхода из гистерезиса или разворота для уже активной камеры
        if (activeCameraId != null && activeCameraId != camId) {
            clearActive()
        }

        if (activeCameraId == camId) {
            closestDistance = min(closestDistance, distanceMeters)
            // Проверка «уже проехали»: камера позади на >40 м (или удаляемся после траверза)
            val behind = if (course >= 0.0) {
                val proj = RoadCorridor.fix(position, course, nearestCamera.coordinate)
                proj.along < -AppConfig.ALERT_PASSED_BEHIND_METERS
            } else {
                closestDistance <= AppConfig.ALERT_TRAVERSE_METERS &&
                    distanceMeters > closestDistance + AppConfig.ALERT_PASSED_AHEAD_METERS
            }
            if (behind) {
                passedConfirmFixes++
                if (passedConfirmFixes >= AppConfig.ALERT_PASSED_CONFIRM_FIXES) {
                    passedCameras[camId] = nowSec
                    clearActive()
                    return Output(null, distanceMeters, 0, null, false, passedCameraId = camId)
                }
            } else {
                passedConfirmFixes = 0
            }

            // Выход за радиус + гистерезис
            if (distanceMeters > effectiveRadius + AppConfig.ALERT_EXIT_HYSTERESIS_METERS) {
                clearActive()
                return Output(null, distanceMeters, 0, null, false, null)
            }
        } else {
            // Новая камера — проверяем вход в радиус
            if (distanceMeters > effectiveRadius) {
                return Output(null, distanceMeters, 0, null, false, null)
            }
            // Если камеру недавно проехали и не отошли достаточно для U-turn rearm — ждём кулдаун
            val passedAt = passedCameras[camId]
            if (passedAt != null && (nowSec - passedAt) < cooldownSec &&
                distanceMeters < effectiveRadius * 0.85
            ) {
                return Output(null, distanceMeters, 0, null, false, null)
            }
            // Не срабатываем, если камера уже позади при первом контакте
            if (course >= 0.0 && speedKmh >= AppConfig.DIRECTIONAL_MIN_SPEED_KMH) {
                val proj = RoadCorridor.fix(position, course, nearestCamera.coordinate)
                if (proj.along < -AppConfig.CORRIDOR_BEHIND_TOLERANCE_METERS) {
                    return Output(null, distanceMeters, 0, null, false, null)
                }
            }
            activeCameraId = camId
            activeLevel = 0
            closestDistance = distanceMeters
            passedConfirmFixes = 0
        }

        val desiredLevel = when {
            distanceMeters <= effectiveRadius * AppConfig.ALERT_LEVEL_3_SHARE -> 3
            distanceMeters <= effectiveRadius * AppConfig.ALERT_LEVEL_2_SHARE -> 2
            else -> 1
        }
        val prevAlertAt = alertedCameras[camId]
        val isFirst = activeLevel == 0 && (prevAlertAt == null || (nowSec - prevAlertAt) >= cooldownSec)
        val fired = if (desiredLevel > activeLevel) {
            activeLevel = desiredLevel
            if (desiredLevel == 1) alertedCameras[camId] = nowSec
            desiredLevel
        } else {
            null
        }

        return Output(
            approachingCamera = nearestCamera,
            distanceMeters = distanceMeters,
            level = activeLevel,
            firedLevel = fired,
            isFirstAlertForCamera = isFirst && fired != null,
            passedCameraId = null,
        )
    }

    private fun clearActive() {
        activeCameraId = null
        activeLevel = 0
        closestDistance = Double.POSITIVE_INFINITY
        passedConfirmFixes = 0
    }

    fun reset() {
        clearActive()
        alertedCameras.clear()
        passedCameras.clear()
    }
}

/**
 * Трекинг проезда камер в зоне измерения 80 м (`PassTracking.swift`):
 * фиксирует минимальную скорость в точке максимального сближения, затем отслеживает
 * `speedAfterKmh` на отходе 60..200 м для анализа «торможение у камеры».
 */
class PassTracker {
    data class ActivePass(
        val camera: Camera,
        var minDistance: Double,
        var speedAtClosestKmh: Double,
        var courseAtClosest: Double?,
        var closestAtSec: Double,
        var limitKmh: Int?,
        var roadLimitKmh: Int?,
        var limitAssumed: Boolean,
        var alerted: Boolean,
    )

    data class AfterWatch(
        val passId: String,
        val cameraLat: Double,
        val cameraLon: Double,
        var maxAfterSpeedKmh: Double? = null,
    )

    private val active = HashMap<Int, ActivePass>()
    private val recentlyRecorded = HashMap<Int, Double>() // cameraId -> recordedAtSec
    private val afterWatches = ArrayList<AfterWatch>()

    data class TickResult(
        val recorded: List<PassedCamera>,
        /** (passId -> maxAfterSpeedKmh) для обновления завершённых проездов. */
        val afterUpdates: List<Pair<String, Double>>,
    )

    fun update(
        position: GeoPoint,
        speedKmh: Double,
        course: Double,
        candidates: List<Pair<Camera, Double>>,
        currentLimitKmh: Int?,
        currentRoadLimitKmh: Int?,
        currentLimitAssumed: Boolean,
        wasAlerted: (Int) -> Boolean,
        nowSec: Double,
        idFactory: () -> String,
    ): TickResult {
        recentlyRecorded.entries.removeAll { (nowSec - it.value) > AppConfig.PASS_DUPLICATE_SECONDS }

        // 1. Обновляем активные проезды и добавляем новые, вошедшие в зону 80 м
        val seenIds = HashSet<Int>()
        for ((cam, dist) in candidates) {
            seenIds.add(cam.id)
            val existing = active[cam.id]
            if (existing != null) {
                if (dist < existing.minDistance) {
                    existing.minDistance = dist
                    existing.speedAtClosestKmh = min(existing.speedAtClosestKmh, speedKmh)
                    existing.courseAtClosest = if (course >= 0.0) course else existing.courseAtClosest
                    existing.closestAtSec = nowSec
                    if (currentLimitKmh != null) {
                        existing.limitKmh = EnforcedLimit.applied(currentLimitKmh)
                        existing.roadLimitKmh = currentRoadLimitKmh
                        existing.limitAssumed = currentLimitAssumed
                    }
                }
                if (wasAlerted(cam.id)) existing.alerted = true
            } else if (dist <= AppConfig.PASS_ZONE_METERS && !recentlyRecorded.containsKey(cam.id)) {
                val limit = currentLimitKmh ?: cam.roadClass.assumedLimitKmhOffline
                val assumed = currentLimitKmh == null && limit != null
                active[cam.id] = ActivePass(
                    camera = cam,
                    minDistance = dist,
                    speedAtClosestKmh = speedKmh,
                    courseAtClosest = if (course >= 0.0) course else null,
                    closestAtSec = nowSec,
                    limitKmh = EnforcedLimit.applied(limit),
                    roadLimitKmh = currentRoadLimitKmh ?: limit,
                    limitAssumed = if (currentLimitKmh != null) currentLimitAssumed else assumed,
                    alerted = wasAlerted(cam.id),
                )
            }
        }

        // 2. Финализируем проезды, когда машина ушла дальше PASS_RELEASE_HYSTERESIS_METERS (120 м)
        val recorded = ArrayList<PassedCamera>()
        val toRemove = ArrayList<Int>()
        for ((camId, ap) in active) {
            val dist = GeoMath.fastDistance(position.lat, position.lon, ap.camera.lat, ap.camera.lon)
            if (dist >= AppConfig.PASS_RELEASE_HYSTERESIS_METERS) {
                val passId = idFactory()
                val pass = PassedCamera(
                    id = passId,
                    cameraId = ap.camera.id,
                    typeRaw = ap.camera.type,
                    location = ap.camera.location,
                    speedKmh = ap.speedAtClosestKmh,
                    dateEpochSec = ap.closestAtSec,
                    lat = ap.camera.lat,
                    lon = ap.camera.lon,
                    limitKmh = ap.limitKmh,
                    roadLimitKmh = if (ap.roadLimitKmh != ap.limitKmh) ap.roadLimitKmh else null,
                    limitAssumed = if (ap.limitAssumed) true else null,
                    courseDegrees = ap.courseAtClosest,
                    silent = if (!ap.alerted) true else null,
                )
                recorded.add(pass)
                recentlyRecorded[camId] = nowSec
                afterWatches.add(AfterWatch(passId, ap.camera.lat, ap.camera.lon))
                toRemove.add(camId)
            }
        }
        for (id in toRemove) active.remove(id)

        // 3. Обновляем наблюдение скорости на отходе (60..200 м)
        val updates = ArrayList<Pair<String, Double>>()
        val iter = afterWatches.iterator()
        while (iter.hasNext()) {
            val w = iter.next()
            val d = GeoMath.fastDistance(position.lat, position.lon, w.cameraLat, w.cameraLon)
            if (d in AppConfig.PASS_AFTER_FROM_METERS..AppConfig.PASS_AFTER_TO_METERS) {
                val nextMax = max(w.maxAfterSpeedKmh ?: 0.0, speedKmh)
                w.maxAfterSpeedKmh = nextMax
            } else if (d > AppConfig.PASS_AFTER_TO_METERS) {
                w.maxAfterSpeedKmh?.let { updates.add(w.passId to it) }
                iter.remove()
            }
        }

        return TickResult(recorded, updates)
    }

    fun reset() {
        active.clear()
        recentlyRecorded.clear()
        afterWatches.clear()
    }
}

class AlertRecall {
    data class Tally(
        val passed: Int = 0,
        val warned: Int = 0,
        val late: Int = 0,
        val silent: Int = 0,
        val unused: Int = 0,
        val notOurs: Int = 0,
    ) {
        val ours: Int get() = max(0, passed - notOurs)
        val recall: Double? get() = if (ours > 0) warned.toDouble() / ours.toDouble() else null
        val isEmpty: Boolean get() = passed == 0 && unused == 0
        operator fun plus(other: Tally) = Tally(
            passed + other.passed,
            warned + other.warned,
            late + other.late,
            silent + other.silent,
            unused + other.unused,
            notOurs + other.notOurs,
        )
    }

    private val firstAlertDistance = HashMap<Int, Double>()
    private val passedIds = HashSet<Int>()
    private val traverseProof = HashMap<Int, Boolean>()

    fun noteAlert(cameraId: Int, distance: Double) {
        if (!firstAlertDistance.containsKey(cameraId)) {
            firstAlertDistance[cameraId] = distance
        }
    }

    fun wasAlerted(cameraId: Int): Boolean = firstAlertDistance.containsKey(cameraId)

    fun notePassed(cameraId: Int) {
        passedIds.add(cameraId)
    }

    fun noteTraverse(cameraId: Int, provenNotOurs: Boolean?) {
        if (provenNotOurs == null) return
        traverseProof[cameraId] = (traverseProof[cameraId] ?: true) && provenNotOurs
    }

    private fun isProvenNotOurs(id: Int): Boolean =
        !firstAlertDistance.containsKey(id) && traverseProof[id] == true

    fun tally(lateBelowMeters: Double = AppConfig.PASS_ZONE_METERS): Tally {
        var warned = 0
        var late = 0
        var silent = 0
        var notOurs = 0
        for (id in passedIds) {
            val d = firstAlertDistance[id]
            if (d == null) {
                if (isProvenNotOurs(id)) notOurs++ else silent++
            } else if (d < lateBelowMeters) {
                late++
            } else {
                warned++
            }
        }
        val unused = firstAlertDistance.keys.count { it !in passedIds }
        return Tally(passedIds.size, warned, late, silent, unused, notOurs)
    }

    fun reset() {
        firstAlertDistance.clear()
        passedIds.clear()
        traverseProof.clear()
    }

    companion object {
        fun traverseEvidence(verdict: LocationGates.Verdict, accuracy: Double): Boolean? =
            if (accuracy <= AppConfig.COURSE_PROOF_MAX_ACCURACY_METERS) verdict.provenNotOurs else null
    }
}

enum class CameraDirection {
    AHEAD, LEFT, RIGHT, BEHIND_LEFT, BEHIND_RIGHT;

    companion object {
        fun classify(relativeBearing: Double, deadZone: Double = AppConfig.DIRECTION_AHEAD_DEAD_ZONE): CameraDirection {
            val a = ((relativeBearing % 360.0) + 360.0) % 360.0
            if (a < deadZone || a >= 360.0 - deadZone) return AHEAD
            return when {
                a < 135.0 -> RIGHT
                a < 180.0 -> BEHIND_RIGHT
                a < 225.0 -> BEHIND_LEFT
                else -> LEFT
            }
        }

        fun arrowAngle(relativeBearing: Double, deadZone: Double = AppConfig.DIRECTION_AHEAD_DEAD_ZONE): Double =
            if (classify(relativeBearing, deadZone) == AHEAD) 0.0 else ((relativeBearing % 360.0) + 360.0) % 360.0
    }
}

class AngleSmoother(private val factor: Double = 0.35) {
    private var value: Double? = null

    fun update(newAngle: Double): Double {
        val current = value ?: run { value = newAngle; return newAngle }
        var delta = (newAngle - current) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta < -180.0) delta += 360.0
        val next = ((current + delta * factor) % 360.0 + 360.0) % 360.0
        value = next
        return next
    }

    fun reset() {
        value = null
    }
}

class OverspeedRun {
    data class Sample(val atSec: Double, val kmh: Double, val over: Boolean?)
    private val samples = ArrayList<Sample>()

    fun note(kmh: Double, over: Boolean?, atSec: Double) {
        samples.add(Sample(atSec, kmh, over))
        if (samples.size > AppConfig.OVERSPEED_RUN_SAMPLES) samples.removeAt(0)
    }

    fun since(line: Double): Double? {
        var start: Double? = null
        for (i in samples.lastIndex downTo 0) {
            val s = samples[i]
            val isOver = s.over ?: (s.kmh > line)
            if (!isOver) break
            start = s.atSec
        }
        return start
    }

    fun isSustained(line: Double, seconds: Double, nowSec: Double): Boolean {
        val s = since(line) ?: return false
        return (nowSec - s) >= seconds
    }

    fun reset() = samples.clear()
}

class NearestDisplayHold {
    data class Anchor(val cameraId: Int, val course: Double, val atSec: Double)
    var anchor: Anchor? = null
        private set

    fun update(
        candidates: List<LocationGates.Candidate>,
        alertIndex: Int?,
        situation: LocationGates.Situation,
        nowSec: Double,
    ): Int? {
        if (LocationGates.isFilteringActive(situation)) {
            anchor = alertIndex?.let { Anchor(candidates[it].camera.id, situation.course, nowSec) }
            return null
        }
        val held = anchor ?: return null
        if (situation.speedKmh >= AppConfig.DIRECTIONAL_MIN_SPEED_KMH) {
            anchor = null
            return null
        }
        val idx = stillHeld(held, candidates, situation, nowSec)
        if (idx == null) {
            anchor = null
            return null
        }
        return if (idx == alertIndex) null else idx
    }

    fun reset() {
        anchor = null
    }

    companion object {
        fun stillHeld(
            held: Anchor,
            candidates: List<LocationGates.Candidate>,
            situation: LocationGates.Situation,
            nowSec: Double,
        ): Int? {
            val elapsed = nowSec - held.atSec
            if (elapsed < 0.0 || elapsed > AppConfig.NEAREST_DISPLAY_HOLD_SECONDS) return null
            val idx = candidates.indexOfFirst { it.camera.id == held.cameraId }
            if (idx < 0 || candidates[idx].distance > AppConfig.NEAREST_DISPLAY_HOLD_MAX_METERS) return null
            val probe = LocationGates.Situation(
                coordinate = situation.coordinate,
                course = if (situation.course >= 0.0) situation.course else held.course,
                speedKmh = AppConfig.DIRECTIONAL_MIN_SPEED_KMH,
                horizontalAccuracy = situation.horizontalAccuracy,
                context = situation.context,
            )
            val c = candidates[idx]
            return if (LocationGates.isOnOurRoad(c.camera, probe, c.onRoute, c.remainingRouteMeters)) idx else null
        }
    }
}

object LimitAhead {
    data class Probe(val along: Double, val limit: Int?, val coordinate: GeoPoint)
    data class Notice(val limit: Int, val distance: Double, val at: GeoPoint)

    fun notice(current: Int?, speedKmh: Double, tolerance: Double, probes: List<Probe>): Notice? {
        if (current == null || !speedKmh.isFinite()) return null
        for (i in probes.indices) {
            val p = probes[i]
            val limit = p.limit ?: continue
            if (limit >= current) continue
            if (i + 1 >= probes.size || probes[i + 1].limit != limit) return null
            if (p.along < AppConfig.LIMIT_AHEAD_MIN_METERS || p.along > AppConfig.LIMIT_AHEAD_MAX_METERS) return null
            if (speedKmh <= limit + tolerance) return null
            return Notice(limit, p.along, p.coordinate)
        }
        return null
    }

    fun visual(current: Int?, probes: List<Probe>): Notice? {
        if (current == null) return null
        for (i in probes.indices) {
            val p = probes[i]
            val limit = p.limit ?: continue
            if (limit >= current) continue
            if (i + 1 >= probes.size || probes[i + 1].limit != limit) return null
            if (p.along > AppConfig.LIMIT_AHEAD_MAX_METERS) return null
            return Notice(limit, p.along, p.coordinate)
        }
        return null
    }

    fun badgeMeters(distance: Double): Int {
        if (!distance.isFinite() || distance <= 0.0) return 0
        val step = if (distance < 100.0) 10.0 else 50.0
        return ((distance / step).roundToInt() * step).toInt()
    }

    class Badge {
        private var shown: Notice? = null
        private var closest: Double = Double.POSITIVE_INFINITY

        fun meters(notice: Notice?, distance: Double): Int? {
            if (notice == null || !distance.isFinite()) {
                shown = null
                closest = Double.POSITIVE_INFINITY
                return null
            }
            val s = shown
            if (s == null || s.limit != notice.limit ||
                GeoMath.fastDistance(s.at.lat, s.at.lon, notice.at.lat, notice.at.lon) > AppConfig.LIMIT_AHEAD_SAME_METERS
            ) {
                shown = notice
                closest = Double.POSITIVE_INFINITY
            }
            if (distance > closest + AppConfig.LIMIT_BADGE_PASSED_SLACK_METERS) return null
            closest = min(closest, distance)
            if (distance < AppConfig.LIMIT_BADGE_GONE_METERS) return null
            return badgeMeters(distance)
        }
    }

    class Announcer {
        private var last: Notice? = null
        private var lastAtSec: Double? = null

        fun shouldAnnounce(notice: Notice, atSec: Double): Boolean {
            val lAt = lastAtSec
            if (lAt != null && (atSec - lAt) < AppConfig.LIMIT_AHEAD_GAP_SECONDS) return false
            val l = last
            if (l != null && l.limit == notice.limit &&
                GeoMath.fastDistance(l.at.lat, l.at.lon, notice.at.lat, notice.at.lon) < AppConfig.LIMIT_AHEAD_SAME_METERS
            ) return false
            last = notice
            lastAtSec = atSec
            return true
        }
    }
}

object JamAhead {
    data class Jam(val startsIn: Double, val length: Double, val delay: Double, val start: GeoPoint)

    fun detect(snapshot: TrafficSnapshot, position: GeoPoint, course: Double): Jam? {
        if (course < 0.0 || !course.isFinite() || snapshot.edges.isEmpty()) return null
        val edges = snapshot.edges
        // Находим своё ребро по расстоянию и курсу
        var own = -1
        var bestDist = AppConfig.JAM_OWN_EDGE_METERS
        for (i in edges.indices) {
            val e = edges[i]
            val bearing = GeoMath.bearing(e.lat1, e.lon1, e.lat2, e.lon2)
            if (GeoMath.angleDifference(course, bearing) > AppConfig.JAM_MAX_TURN_DEGREES) continue
            val d = pointToSegmentMeters(position, e)
            if (d < bestDist) {
                bestDist = d
                own = i
            }
        }
        if (own < 0) return null

        val visited = HashSet<Int>().apply { add(own) }
        var idx = own
        var piece = min(
            GeoMath.fastDistance(position.lat, position.lon, edges[own].lat2, edges[own].lon2),
            GeoMath.fastDistance(edges[own].lat1, edges[own].lon1, edges[own].lat2, edges[own].lon2),
        )
        var walked = 0.0
        var gap = 0.0
        var length = 0.0
        var delay = 0.0
        var beginAlong: Double? = null
        var beginPoint: GeoPoint? = null

        while (true) {
            val e = edges[idx]
            if (e.level >= 2) {
                if (beginAlong == null) {
                    beginAlong = walked
                    beginPoint = if (idx == own) position else GeoPoint(e.lat1, e.lon1)
                }
                length += piece
                delay += max(0.0, piece / (max(3.0, e.speedKmh) / 3.6) - piece / (max(5.0, e.modelKmh) / 3.6))
                gap = 0.0
            } else if (beginAlong != null) {
                gap += piece
            }
            walked += piece
            if (gap > AppConfig.JAM_GAP_METERS || walked >= AppConfig.JAM_LOOK_AHEAD_METERS ||
                (beginAlong == null && walked > AppConfig.JAM_ANNOUNCE_WITHIN_METERS)
            ) break

            val heading = GeoMath.bearing(e.lat1, e.lon1, e.lat2, e.lon2)
            var nextIdx = -1
            var bestTurn = Double.POSITIVE_INFINITY
            var jumpMeters = 0.0
            for (j in edges.indices) {
                if (j in visited) continue
                val cand = edges[j]
                val d = GeoMath.fastDistance(e.lat2, e.lon2, cand.lat1, cand.lon1)
                if (d <= 8.0) {
                    val b = GeoMath.bearing(cand.lat1, cand.lat2, cand.lon1, cand.lon2).let {
                        GeoMath.bearing(cand.lat1, cand.lon1, cand.lat2, cand.lon2)
                    }
                    val turn = GeoMath.angleDifference(b, heading)
                    if (turn <= AppConfig.JAM_MAX_TURN_DEGREES && turn < bestTurn) {
                        bestTurn = turn
                        nextIdx = j
                        jumpMeters = 0.0
                    }
                }
            }
            if (nextIdx < 0) {
                var bestJump = Double.POSITIVE_INFINITY
                for (j in edges.indices) {
                    if (j in visited) continue
                    val cand = edges[j]
                    val d = GeoMath.fastDistance(e.lat2, e.lon2, cand.lat1, cand.lon1)
                    if (d <= 1.0 || d > AppConfig.JAM_GAP_METERS) continue
                    val off = Math.toRadians(GeoMath.bearing(e.lat2, e.lon2, cand.lat1, cand.lon1) - heading)
                    if (cos(off) <= 0.0 || abs(d * sin(off)) > AppConfig.JAM_GAP_SIDE_METERS) continue
                    val cb = GeoMath.bearing(cand.lat1, cand.lon1, cand.lat2, cand.lon2)
                    if (GeoMath.angleDifference(cb, heading) > AppConfig.JAM_MAX_TURN_DEGREES) continue
                    if (d < bestJump) {
                        bestJump = d
                        nextIdx = j
                        jumpMeters = d
                    }
                }
            }
            if (nextIdx < 0) break
            if (jumpMeters > 0.0) {
                if (beginAlong != null) gap += jumpMeters
                walked += jumpMeters
                if (gap > AppConfig.JAM_GAP_METERS) break
            }
            idx = nextIdx
            visited.add(idx)
            piece = GeoMath.fastDistance(edges[idx].lat1, edges[idx].lon1, edges[idx].lat2, edges[idx].lon2)
        }

        val startA = beginAlong ?: return null
        val startP = beginPoint ?: return null
        if (length < AppConfig.JAM_MIN_LENGTH_METERS ||
            delay < AppConfig.JAM_MIN_DELAY_SECONDS ||
            startA > AppConfig.JAM_ANNOUNCE_WITHIN_METERS
        ) return null
        return Jam(startA, length, delay, startP)
    }

    private fun pointToSegmentMeters(p: GeoPoint, e: TrafficEdge): Double {
        val mP = MercatorPoint.from(p)
        val mA = MercatorPoint.from(GeoPoint(e.lat1, e.lon1))
        val mB = MercatorPoint.from(GeoPoint(e.lat2, e.lon2))
        val dx = mB.x - mA.x
        val dy = mB.y - mA.y
        val len2 = dx * dx + dy * dy
        val t = if (len2 > 0.0) (((mP.x - mA.x) * dx + (mP.y - mA.y) * dy) / len2).coerceIn(0.0, 1.0) else 0.0
        val proj = MercatorPoint(mA.x + dx * t, mA.y + dy * t).toGeoPoint()
        return GeoMath.fastDistance(p.lat, p.lon, proj.lat, proj.lon)
    }

    class Announcer {
        private var lastAtSec: Double? = null
        private var lastStart: GeoPoint? = null

        fun shouldAnnounce(jam: Jam, atSec: Double): Boolean {
            val lAt = lastAtSec
            if (lAt != null && (atSec - lAt) < AppConfig.JAM_ANNOUNCE_GAP_SECONDS) return false
            val lStart = lastStart
            if (lStart != null && lAt != null && (atSec - lAt) < AppConfig.JAM_SAME_JAM_SECONDS &&
                GeoMath.fastDistance(lStart.lat, lStart.lon, jam.start.lat, jam.start.lon) < AppConfig.JAM_SAME_JAM_METERS
            ) return false
            lastAtSec = atSec
            lastStart = jam.start
            return true
        }
    }
}
