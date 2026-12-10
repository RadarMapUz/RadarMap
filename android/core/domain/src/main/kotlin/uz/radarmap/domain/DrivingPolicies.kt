package uz.radarmap.domain

import kotlin.math.max
import kotlin.math.min

/**
 * Кольцо превышения скорости вокруг значка «я» (зеркало `SpeedRing.swift`):
 * красное кольцо появляется после выдержки [AppConfig.SPEED_RING_APPEAR_SECONDS]
 * и гаснет через [AppConfig.SPEED_RING_CLEAR_SECONDS], но при устаревшем сигнале
 * или скрытом курсоре гаснет мгновенно без выдержки.
 */
object SpeedRingGate {
    fun verdict(allowed: Boolean, stale: Boolean, over: Boolean): Boolean? =
        if (!allowed || stale) null else over

    fun radiusDp(cursorWidthDp: Double, cursorHeightDp: Double): Double =
        max(cursorWidthDp, cursorHeightDp) * AppConfig.SPEED_RING_RADIUS_SCALE

    class Gate(
        private val appearSec: Double = AppConfig.SPEED_RING_APPEAR_SECONDS,
        private val clearSec: Double = AppConfig.SPEED_RING_CLEAR_SECONDS,
    ) {
        var isOn: Boolean = false
            private set

        private var differingSince: Double? = null

        fun update(over: Boolean?, visible: Boolean, nowSec: Double): Boolean {
            if (!visible || over == null) {
                reset()
                return false
            }
            if (over == isOn) {
                differingSince = null
                return isOn
            }
            val since = differingSince ?: nowSec
            differingSince = since
            val hold = if (over) appearSec else clearSec
            if (nowSec - since >= hold) {
                isOn = over
                differingSince = null
            }
            return isOn
        }

        fun secondsToChange(nowSec: Double): Double? {
            val since = differingSince ?: return null
            val hold = if (isOn) clearSec else appearSec
            return max(0.0, since + hold - nowSec)
        }

        fun reset() {
            isOn = false
            differingSince = null
        }
    }
}

/**
 * Ореол точности GPS вокруг значка «я» (зеркало `AccuracyHalo.swift`):
 * мягкий круг показывается только при погрешности выше 25 м (с потолком 150 м);
 * при устаревшем сигнале — потолок 150 м.
 */
object AccuracyHalo {
    fun meters(
        allowed: Boolean,
        fixAccuracy: Double,
        isCoarse: Boolean,
        coarseAccuracy: Double,
        isStale: Boolean,
    ): Double? {
        if (!allowed) return null
        if (isStale) return AppConfig.ACCURACY_HALO_MAX_METERS
        val acc = if (isCoarse) coarseAccuracy else fixAccuracy
        if (!acc.isFinite() || acc <= AppConfig.ACCURACY_HALO_THRESHOLD_METERS) return null
        return min(acc, AppConfig.ACCURACY_HALO_MAX_METERS)
    }

    fun scale(longestDp: Double): Double {
        if (!longestDp.isFinite() || longestDp <= 0.0) return 1.0
        val clamped = longestDp.coerceIn(AppConfig.ACCURACY_HALO_MIN_DP, AppConfig.ACCURACY_HALO_MAX_DP)
        return clamped / longestDp
    }
}

/**
 * Курс камеры по линии маршрута, когда живого курса GPS нет (зеркало `RouteHeading.swift`).
 */
object RouteHeading {
    fun bearing(
        points: List<GeoPoint>,
        cumulative: DoubleArray,
        along: Double,
        car: GeoPoint? = null,
        ahead: Double = AppConfig.ROUTE_HEADING_AHEAD_METERS,
        maxOffset: Double = AppConfig.ROUTE_HEADING_MAX_OFFSET_METERS,
        maxTurn: Double = AppConfig.ROUTE_HEADING_MAX_TURN_DEGREES,
    ): Double? {
        if (points.size < 2 || cumulative.size != points.size || !along.isFinite()) return null
        val length = cumulative.last()
        if (!length.isFinite() || length <= 0.0 || !ahead.isFinite() || ahead <= 0.0) return null

        val start = along.coerceIn(0.0, length)
        val end = min(start + ahead, length)
        val from = interpolate(points, cumulative, start)
        val to = interpolate(points, cumulative, end)
        if (GeoMath.fastDistance(from, to) < 1.0) return null
        if (car != null && GeoMath.fastDistance(car, from) > maxOffset) return null

        val path = ArrayList<GeoPoint>()
        path.add(from)
        for (i in points.indices) {
            val d = cumulative[i]
            if (d > start && d < end) path.add(points[i])
        }
        path.add(to)

        val pieces = ArrayList<Double>(path.size)
        for (i in 1 until path.size) {
            if (GeoMath.fastDistance(path[i - 1], path[i]) < 1.0) continue
            val piece = GeoMath.bearing(path[i - 1], path[i])
            for (prev in pieces) {
                if (GeoMath.angleDifference(prev, piece) > maxTurn) return null
            }
            pieces.add(piece)
        }

        val result = GeoMath.bearing(from, to)
        return if (result.isFinite()) result else null
    }

    fun course(live: Double, route: Double?): Double =
        if (live.isFinite() && live >= 0.0) live else (route ?: -1.0)

    private fun interpolate(points: List<GeoPoint>, cumulative: DoubleArray, at: Double): GeoPoint {
        var low = 1
        var high = cumulative.size - 1
        while (low < high) {
            val mid = (low + high) ushr 1
            if (cumulative[mid] < at) low = mid + 1 else high = mid
        }
        val a = MercatorPoint.from(points[low - 1])
        val b = MercatorPoint.from(points[low])
        val span = cumulative[low] - cumulative[low - 1]
        val t = if (span > 0.0) (at - cumulative[low - 1]) / span else 0.0
        return MercatorPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t).toGeoPoint()
    }
}

/**
 * Зоны замера камер на линии маршрута (зеркало `CameraZone.swift`):
 * красная жила [along - 80 м, along] для каждой скоростной камеры маршрута,
 * без наложений и с приоритетом камеры-цели.
 */
object CameraZonePolicy {
    data class RouteZone(val cameraId: Int, val from: Double, val to: Double)
    data class RouteSpan(val from: Double, val to: Double, val isTarget: Boolean)

    fun routeZones(
        camerasAlongRoute: List<Pair<Camera, Double>>,
        length: Double = AppConfig.CAMERA_ZONE_METERS,
    ): List<RouteZone> = camerasAlongRoute
        .asSequence()
        .filter { (cam, along) -> cam.kind.recordsPasses && along.isFinite() && along > 0.0 }
        .map { (cam, along) -> RouteZone(cam.id, max(0.0, along - length), along) }
        .sortedBy { it.to }
        .toList()

    fun routeTarget(
        zones: List<RouteZone>,
        progressMeters: Double,
        alertCameraId: Int?,
        passedSlack: Double = AppConfig.CAMERA_ZONE_PASSED_METERS,
    ): Int? {
        if (zones.isEmpty() || !progressMeters.isFinite()) return null
        val from = progressMeters - passedSlack
        var lo = 0
        var hi = zones.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (zones[mid].to < from) lo = mid + 1 else hi = mid
        }
        if (lo >= zones.size) return null
        if (alertCameraId != null) {
            for (i in lo until zones.size) {
                if (zones[i].cameraId == alertCameraId) return alertCameraId
            }
        }
        return zones[lo].cameraId
    }

    fun mergeSpans(zones: List<RouteZone>, targetCameraId: Int?): List<RouteSpan> {
        if (zones.isEmpty()) return emptyList()
        val valid = zones.filter { it.to > it.from }
        if (valid.isEmpty()) return emptyList()

        val edges = HashSet<Double>(valid.size * 2)
        for (z in valid) {
            edges.add(z.from)
            edges.add(z.to)
        }
        val points = edges.sorted()
        val byStart = valid.sortedBy { it.from }
        var next = 0
        val open = ArrayList<RouteZone>()
        val out = ArrayList<RouteSpan>()

        for (i in 0 until points.size - 1) {
            val lo = points[i]
            val hi = points[i + 1]
            val middle = (lo + hi) * 0.5
            while (next < byStart.size && byStart[next].from <= middle) {
                open.add(byStart[next])
                next++
            }
            open.removeAll { it.to < middle }
            if (open.isEmpty()) continue
            val isTarget = targetCameraId != null && open.any { it.cameraId == targetCameraId }
            val lastIdx = out.lastIndex
            if (lastIdx >= 0 && out[lastIdx].to == lo && out[lastIdx].isTarget == isTarget) {
                out[lastIdx] = out[lastIdx].copy(to = hi)
            } else {
                out.add(RouteSpan(from = lo, to = hi, isTarget = isTarget))
            }
        }
        return out
    }
}

/**
 * Догадка «Куда едем?» — точка старта посадки и критерий «уже на месте»
 * (зеркало `DestinationGuess.swift`, единая для телефона и Android Auto).
 */
object DestinationGuess {
    data class Boarding(
        val isTripActive: Boolean,
        val current: GeoPoint?,
        val seatedAt: GeoPoint? = null,
        val connectedAtSec: Double? = null,
        val tripStartedAtSec: Double? = null,
        val tripStart: GeoPoint? = null,
        val lastStop: GeoPoint? = null,
        val previousTripEnd: GeoPoint? = null,
    )

    fun origin(
        b: Boarding,
        previousEndRadiusMeters: Double = AppConfig.DESTINATION_PREVIOUS_END_RADIUS_METERS,
    ): GeoPoint? {
        if (!b.isTripActive) return b.seatedAt ?: b.current
        if (b.lastStop != null) return b.lastStop
        val seat = b.seatedAt
        val connected = b.connectedAtSec
        if (seat != null && connected != null &&
            (b.tripStartedAtSec == null || connected <= b.tripStartedAtSec)
        ) {
            return seat
        }
        val start = b.tripStart ?: b.current
        val prevEnd = b.previousTripEnd
        if (start != null && prevEnd != null &&
            GeoMath.fastDistance(start.lat, start.lon, prevEnd.lat, prevEnd.lon) <= previousEndRadiusMeters
        ) {
            return prevEnd
        }
        return b.tripStart ?: b.seatedAt ?: b.current
    }

    fun isReached(
        here: GeoPoint?,
        target: GeoPoint,
        radiusMeters: Double = AppConfig.PLACE_AT_RADIUS_METERS,
    ): Boolean = here != null && GeoMath.fastDistance(here, target) <= radiusMeters

    fun seatFixUsable(
        isCoarse: Boolean,
        lastAcceptedSec: Double?,
        connectedSec: Double?,
    ): Boolean = !isCoarse && lastAcceptedSec != null && connectedSec != null && lastAcceptedSec > connectedSec
}

/**
 * Геометрия и правила видимости экрана поездки на телефоне (зеркало `TripScreenLayout` в `MapMode.swift`).
 */
object TripScreenLayout {
    fun phoneMeY(
        viewHeight: Double,
        clearTop: Double,
        clearBottom: Double,
        cursorHalf: Double,
        gap: Double = AppConfig.PHONE_CAR_GAP_POINTS,
    ): Double {
        if (!viewHeight.isFinite() || viewHeight <= 0.0) return AppConfig.MAP_ME_Y
        val top = clearTop.coerceIn(0.0, 1.0) * viewHeight
        val bottom = (1.0 - clearBottom.coerceIn(0.0, 1.0)) * viewHeight
        val half = max(0.0, cursorHalf)
        val wanted = bottom - half - gap
        val lowest = top + half + gap
        val y = if (wanted >= lowest) wanted else max(wanted, (top + bottom) * 0.5)
        return (y / viewHeight).coerceIn(0.0, 1.0)
    }

    fun whereToRow(
        wasShown: Boolean,
        frameParked: Boolean,
        speedKmh: Double,
        leaveKmh: Double = AppConfig.VOICE_MIN_SPEED_KMH,
    ): Boolean = speedKmh < leaveKmh && (wasShown || frameParked)

    fun showsTripDestinations(
        isFreeDriveTrip: Boolean,
        standing: Boolean,
        promptShown: Boolean,
    ): Boolean = isFreeDriveTrip && standing && !promptShown

    fun showsCameraChip(
        distanceMeters: Double?,
        isAlerting: Boolean,
        isSignalStale: Boolean,
    ): Boolean = isSignalStale || isAlerting ||
        (distanceMeters != null && distanceMeters.isFinite() && distanceMeters <= AppConfig.TRIP_CAMERA_CHIP_METERS)

    fun familyMarkOnTop(
        tripBarShown: Boolean,
        promptMorphsBar: Boolean,
    ): Boolean = !tripBarShown || promptMorphsBar

    fun frameClearBottom(
        baseBottom: Double,
        rowHeight: Double,
        viewHeight: Double,
        rowShown: Boolean,
    ): Double {
        if (!rowShown || !viewHeight.isFinite() || viewHeight <= 0.0) return baseBottom
        return baseBottom + max(0.0, rowHeight) / viewHeight
    }

    fun rowLift(rowShown: Boolean, measured: Double): Double =
        if (rowShown && measured.isFinite() && measured > 0.0) measured else 0.0

    fun columnRoomSlots(
        topPx: Double,
        bottomPx: Double,
        tripRowExtraPx: Double = 0.0,
        slotHeightPx: Double = AppConfig.MAP_COLUMN_SLOT_HEIGHT,
        spacingPx: Double = AppConfig.MAP_COLUMN_SPACING,
    ): Int {
        if (!topPx.isFinite() || !bottomPx.isFinite() || !slotHeightPx.isFinite() || slotHeightPx <= 0.0) return 0
        val room = bottomPx - max(0.0, tripRowExtraPx) - topPx
        if (room <= 0.0) return 0
        return max(0, ((room + max(0.0, spacingPx)) / slotHeightPx).toInt())
    }
}
