package uz.radarmap.domain

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Доменная логика навигации и камеры поездки:
 * `NavigationFlow`, `OffRouteSprt`, `RerouteGate`, `ArrivalClock`, `ArrivalFinish`,
 * `ManeuverRule`, `RouteCorridor`, `RouteProjection`, `RouteCut`, `DriveCamera`, `StyleReloadPolicy`.
 */
object NavigationFlow {
    enum class Phase { FREE, CHOOSING, GUIDING }
    enum class TripEnd { MANUAL, AUTO, PASSENGER }
    enum class CarChoice { NONE, SHOW, CLOSE }

    fun phase(hasRoute: Boolean, isTripActive: Boolean): Phase =
        if (!hasRoute) Phase.FREE else if (isTripActive) Phase.GUIDING else Phase.CHOOSING

    fun keepsRoute(after: TripEnd): Boolean = after != TripEnd.MANUAL

    fun carChoice(
        from: Phase?,
        to: Phase,
        showing: Boolean,
        building: Boolean,
        moving: Boolean = false,
    ): CarChoice {
        if (building) return CarChoice.NONE
        if (showing) {
            if (to == Phase.FREE) return CarChoice.CLOSE
            if (to == Phase.GUIDING && from == Phase.CHOOSING) return CarChoice.CLOSE
            return CarChoice.NONE
        }
        if (to == Phase.CHOOSING && from != Phase.CHOOSING) {
            return if (moving) CarChoice.NONE else CarChoice.SHOW
        }
        return CarChoice.NONE
    }

    fun carGuides(phase: Phase, choosing: Boolean, yielded: Boolean = false): Boolean =
        phase == Phase.GUIDING && !choosing && !yielded

    fun speaksGuidance(yielded: Boolean): Boolean = !yielded

    class Yield {
        private var routeId: String? = null
        private var sinceSec: Double? = null

        fun isYielded(currentRouteId: String?, routeActive: Boolean, nowSec: Double): Boolean {
            if (!routeActive || routeId == null || currentRouteId == null || routeId != currentRouteId) return false
            val since = sinceSec ?: return false
            val age = nowSec - since
            return age >= 0.0 && age < AppConfig.GUIDANCE_YIELD_MAX_SECONDS
        }

        fun systemCancelled(currentRouteId: String?, nowSec: Double) {
            if (currentRouteId == null) {
                end()
                return
            }
            routeId = currentRouteId
            sinceSec = nowSec
        }

        fun carry(fromRouteId: String?, toRouteId: String?) {
            if (sinceSec != null && routeId != null && fromRouteId != null && routeId == fromRouteId && toRouteId != null) {
                routeId = toRouteId
            }
        }

        fun end(): Boolean {
            if (sinceSec == null) return false
            routeId = null
            sinceSec = null
            return true
        }

        fun settle(currentRouteId: String?, routeActive: Boolean, nowSec: Double) {
            if (sinceSec != null && !isYielded(currentRouteId, routeActive, nowSec)) end()
        }
    }
}

class OffRouteSprt(val params: Params = Params.STANDARD) {
    data class Params(
        val sigmaMin: Double,
        val shift: Double,
        val clip: Double,
        val fixMax: Double,
        val alpha: Double,
        val beta: Double,
        val minSpeedKmh: Double,
        val courseScale: Double,
    ) {
        val upper: Double get() = ln((1.0 - beta) / alpha)
        val lower: Double get() = ln(beta / (1.0 - alpha))

        companion object {
            val STANDARD = Params(
                sigmaMin = AppConfig.OFF_ROUTE_SIGMA_MIN_METERS,
                shift = AppConfig.OFF_ROUTE_SHIFT_METERS,
                clip = AppConfig.OFF_ROUTE_CLIP,
                fixMax = AppConfig.OFF_ROUTE_FIX_MAX,
                alpha = AppConfig.OFF_ROUTE_ALPHA,
                beta = AppConfig.OFF_ROUTE_BETA,
                minSpeedKmh = AppConfig.OFF_ROUTE_MIN_SPEED_KMH,
                courseScale = AppConfig.OFF_ROUTE_COURSE_SCALE_DEGREES,
            )
        }
    }

    data class Motion(
        val accuracy: Double? = null,
        val speedKmh: Double,
        val courseError: Double? = null,
    )

    var score: Double = params.lower
        private set

    val isOff: Boolean get() = score >= params.upper

    fun note(deviation: Double, motion: Motion): Boolean {
        if (motion.speedKmh < params.minSpeedKmh || !deviation.isFinite()) return isOff
        score = max(params.lower, score + evidence(deviation, motion, params))
        return isOff
    }

    fun reset() {
        score = params.lower
    }

    companion object {
        fun sigma(accuracy: Double?, params: Params): Double =
            if (accuracy != null && accuracy.isFinite()) max(accuracy, params.sigmaMin) else params.sigmaMin

        fun lateral(deviation: Double, sigma: Double, params: Params): Double {
            val d = abs(deviation)
            val s = params.shift
            val raw = (d * s - s * s / 2.0) / (sigma * sigma)
            val cap = min(params.fixMax, params.clip * max(1.0, d / s))
            return min(cap, max(-params.clip, raw))
        }

        fun course(error: Double, params: Params): Double {
            if (!error.isFinite()) return 0.0
            val e = min(180.0, abs(error))
            val scale = params.courseScale
            return min(params.clip, max(0.0, ln(scale / 180.0) + e / scale))
        }

        fun evidence(deviation: Double, motion: Motion, params: Params): Double {
            val side = lateral(deviation, sigma(motion.accuracy, params), params)
            val err = motion.courseError
            if (err == null || abs(deviation) < params.shift) return side
            return min(params.fixMax, side + course(err, params))
        }
    }
}

class RerouteGate {
    data class Heading(val along: Double, val against: Boolean)

    var offRouteTicks: Int = 0
        private set
    var driftTicks: Int = 0
        private set
    var wrongWayTicks: Int = 0
        private set
    private var wrongWayFrom: Double = 0.0
    private var wrongWayAlong: Double = 0.0
    private var lastRebuildAtSec: Double = Double.NEGATIVE_INFINITY
    val sprt: OffRouteSprt = OffRouteSprt()
    var failures: Int = 0
        private set

    val isWrongWay: Boolean
        get() = wrongWayTicks >= AppConfig.REROUTE_WRONG_WAY_TICKS &&
            (wrongWayFrom - wrongWayAlong) >= AppConfig.REROUTE_WRONG_WAY_BACK_METERS

    val isConfirmedOff: Boolean
        get() = offRouteTicks >= AppConfig.REROUTE_CONFIRM_TICKS ||
            driftTicks >= AppConfig.REROUTE_DRIFT_TICKS ||
            isWrongWay ||
            sprt.isOff

    fun note(
        deviation: Double,
        nowSec: Double,
        limit: Double = AppConfig.REROUTE_DEVIATION_METERS,
        drift: Double? = null,
        heading: Heading? = null,
        motion: OffRouteSprt.Motion? = null,
        pause: Double = AppConfig.REROUTE_COOLDOWN_SECONDS,
    ): Boolean = observe(deviation, limit, drift, heading, motion) && fire(nowSec, pause)

    fun observe(
        deviation: Double,
        limit: Double = AppConfig.REROUTE_DEVIATION_METERS,
        drift: Double? = null,
        heading: Heading? = null,
        motion: OffRouteSprt.Motion? = null,
    ): Boolean {
        if (motion != null) sprt.note(deviation, motion)
        offRouteTicks = if (deviation > limit) offRouteTicks + 1 else 0
        driftTicks = if (drift != null && deviation > drift) driftTicks + 1 else 0
        if (heading != null && heading.against) {
            if (wrongWayTicks == 0) wrongWayFrom = heading.along
            wrongWayTicks++
            wrongWayAlong = heading.along
        } else {
            wrongWayTicks = 0
        }
        return isConfirmedOff
    }

    fun fire(nowSec: Double, pause: Double = AppConfig.REROUTE_COOLDOWN_SECONDS): Boolean {
        val backoff = AppConfig.REROUTE_COOLDOWN_SECONDS * 2.0.pow(min(failures, 4).toDouble())
        if (!isConfirmedOff || (nowSec - lastRebuildAtSec) <= max(pause, backoff)) return false
        resetTicks()
        lastRebuildAtSec = nowSec
        return true
    }

    fun noteFailure() { failures++ }
    fun noteSuccess() { failures = 0 }

    fun resetTicks() {
        offRouteTicks = 0
        driftTicks = 0
        wrongWayTicks = 0
        sprt.reset()
    }

    fun reset() {
        resetTicks()
        failures = 0
    }

    companion object {
        fun isAgainst(course: Double, speedKmh: Double, routeCourse: Double?): Boolean {
            if (course < 0.0 || !course.isFinite() || speedKmh < AppConfig.DIRECTIONAL_MIN_SPEED_KMH) return false
            if (routeCourse == null || routeCourse < 0.0 || !routeCourse.isFinite()) return false
            return GeoMath.angleDifference(course, routeCourse) > AppConfig.REROUTE_WRONG_WAY_DEGREES
        }

        fun driftLimit(accuracy: Double?): Double =
            if (accuracy == null) AppConfig.REROUTE_DRIFT_METERS
            else AppConfig.REROUTE_DRIFT_METERS + RoadCorridor.accuracyAllowance(LocationGates.accuracyOrPoorest(accuracy))

        fun courseError(course: Double, routeCourse: Double?): Double? {
            if (course < 0.0 || !course.isFinite() || routeCourse == null || routeCourse < 0.0 || !routeCourse.isFinite()) return null
            return GeoMath.angleDifference(course, routeCourse)
        }

        fun switchesLine(newTime: Double, backTime: Double?): Boolean {
            if (backTime == null || !backTime.isFinite() || !newTime.isFinite()) return true
            val gain = max(AppConfig.REROUTE_SWITCH_MIN_GAIN_SECONDS, AppConfig.REROUTE_SWITCH_MIN_GAIN_SHARE * backTime)
            return backTime - newTime >= gain
        }
    }
}

object ArrivalClock {
    fun rounded(epochSec: Double): Double = round(epochSec / 60.0) * 60.0
    fun raw(nowSec: Double, remainingSec: Double): Double = nowSec + max(0.0, remainingSec)
    fun clockMinute(nowSec: Double): Double = floor(nowSec / 60.0) * 60.0

    fun next(
        shownSec: Double?,
        rawSec: Double?,
        sameRoute: Boolean,
        hold: Double = AppConfig.ARRIVAL_CLOCK_HOLD_SECONDS,
    ): Double? {
        if (rawSec == null) return null
        if (sameRoute && shownSec != null && abs(rawSec - shownSec) < hold) return shownSec
        return rounded(rawSec)
    }

    fun secondsUntil(
        arrivalSec: Double,
        nowSec: Double,
        margin: Double = AppConfig.ARRIVAL_CLOCK_CAR_MARGIN_SECONDS,
    ): Double = max(0.0, arrivalSec - clockMinute(nowSec)) + margin

    fun carMaySend(nowSec: Double, guardSeconds: Double = AppConfig.ARRIVAL_CLOCK_CAR_SEND_GUARD_SECONDS): Boolean =
        (nowSec - clockMinute(nowSec)) < 60.0 - guardSeconds

    fun minutesUntil(arrivalSec: Double, nowSec: Double): Int =
        max(0, round((arrivalSec - clockMinute(nowSec)) / 60.0).toInt())
}

object ArrivalFinish {
    data class Arrival(
        val atSec: Double,
        val destination: GeoPoint?,
        val point: GeoPoint?,
        val carDisconnected: Boolean = false,
    )

    data class Situation(
        val arrival: Arrival,
        val nowSec: Double,
        val isTripActive: Boolean,
        val startsByItself: Boolean,
        val hasNewRoute: Boolean,
        val speedKmh: Double,
        val lastMovementAtSec: Double,
        val here: GeoPoint?,
    )

    enum class Reason { PARKED, CAR_DISCONNECTED }

    sealed class Decision {
        data class Wait(val recheckInSec: Double) : Decision()
        data class Finish(val reason: Reason) : Decision()
        data object Drop : Decision()
    }

    fun decide(s: Situation): Decision {
        if (!s.isTripActive || !s.startsByItself || s.hasNewRoute) return Decision.Drop
        val here = s.here ?: return Decision.Wait(AppConfig.ARRIVAL_AUTO_FINISH_RECHECK_SECONDS)
        val meters = metersFromArrival(here, s.arrival) ?: return Decision.Wait(AppConfig.ARRIVAL_AUTO_FINISH_RECHECK_SECONDS)
        if (meters > AppConfig.ARRIVAL_AUTO_FINISH_RADIUS_METERS) return Decision.Drop
        if (s.speedKmh >= AppConfig.MOVEMENT_SEEN_SPEED_KMH) return Decision.Wait(AppConfig.ARRIVAL_AUTO_FINISH_SECONDS)
        if (s.arrival.carDisconnected) return Decision.Finish(Reason.CAR_DISCONNECTED)
        val parked = s.nowSec - max(s.arrival.atSec, s.lastMovementAtSec)
        if (parked >= AppConfig.ARRIVAL_AUTO_FINISH_SECONDS) return Decision.Finish(Reason.PARKED)
        return Decision.Wait(max(1.0, AppConfig.ARRIVAL_AUTO_FINISH_SECONDS - parked))
    }

    fun metersFromArrival(here: GeoPoint, arrival: Arrival): Double? =
        listOfNotNull(arrival.destination, arrival.point)
            .minOfOrNull { GeoMath.fastDistance(here.lat, here.lon, it.lat, it.lon) }
}

object ManeuverRule {
    enum class Grade { KEEP, SLIGHT, TURN, SHARP }
    enum class Side { LEFT, RIGHT }

    sealed class Verdict {
        data object Engine : Verdict()
        data object Silent : Verdict()
        data class Announce(val grade: Grade, val side: Side) : Verdict()
    }

    data class Node(val deviation: Double, val rivals: List<Double>)

    fun node(
        bearingBefore: Double?,
        bearingAfter: Double?,
        bearings: List<Int>?,
        entry: List<Boolean>?,
        inIndex: Int?,
        outIndex: Int?,
    ): Node? {
        if (bearings == null || inIndex == null || outIndex == null) return null
        if (inIndex !in bearings.indices || outIndex !in bearings.indices || inIndex == outIndex) return null
        val before = bearingBefore ?: (bearings[inIndex].toDouble() + 180.0)
        val after = bearingAfter ?: bearings[outIndex].toDouble()
        val rivals = ArrayList<Double>()
        for (i in bearings.indices) {
            if (i == inIndex || i == outIndex) continue
            if (entry != null && i in entry.indices && !entry[i]) continue
            rivals.add(signed(bearings[i].toDouble() - before))
        }
        return Node(signed(after - before), rivals)
    }

    fun decide(
        type: String,
        modifier: String?,
        node: Node?,
        sameName: Boolean,
        lineBend: Double? = null,
    ): Verdict {
        val isStay = type == "continue" || type == "new name"
        val candidate = when (type) {
            "continue", "new name" -> modifier != "uturn"
            "turn", "end of road", "fork" -> modifier == null || modifier == "straight"
            else -> false
        }
        if (!candidate || node == null) return Verdict.Engine
        if (isObvious(node, sameName)) return Verdict.Silent

        val dev = node.deviation
        val g = grade(abs(dev))
        if (g != Grade.KEEP && isStay && sameName && lineBend != null && abs(lineBend) < AppConfig.MANEUVER_OBVIOUS_MAX_DEGREES) {
            return Verdict.Silent
        }
        val side = if (g == Grade.KEEP) {
            val nearest = node.rivals.minByOrNull { abs(it - dev) }
            if (nearest != null && nearest != dev) {
                if (nearest > dev) Side.LEFT else Side.RIGHT
            } else {
                if (dev < 0.0) Side.LEFT else Side.RIGHT
            }
        } else {
            if (dev < 0.0) Side.LEFT else Side.RIGHT
        }
        return Verdict.Announce(g, side)
    }

    fun isObvious(node: Node, sameName: Boolean): Boolean {
        val ours = abs(node.deviation)
        val straightestRival = node.rivals.minOfOrNull { abs(it) } ?: Double.POSITIVE_INFINITY
        if (ours < AppConfig.MANEUVER_OBVIOUS_MAX_DEGREES &&
            (straightestRival - ours) >= AppConfig.MANEUVER_RIVAL_MARGIN_DEGREES
        ) return true
        if (!sameName) return false
        val closest = node.rivals.minOfOrNull { abs(signed(it - node.deviation)) } ?: Double.POSITIVE_INFINITY
        return closest >= AppConfig.MANEUVER_RIVAL_MARGIN_DEGREES && ours <= straightestRival
    }

    fun grade(angle: Double): Grade = when {
        angle < AppConfig.MANEUVER_OBVIOUS_MAX_DEGREES -> Grade.KEEP
        angle < AppConfig.MANEUVER_SLIGHT_MAX_DEGREES -> Grade.SLIGHT
        angle <= AppConfig.MANEUVER_TURN_MAX_DEGREES -> Grade.TURN
        else -> Grade.SHARP
    }

    fun osrmWords(grade: Grade, side: Side): Pair<String, String> {
        val way = if (side == Side.LEFT) "left" else "right"
        return when (grade) {
            Grade.KEEP -> "fork" to "slight $way"
            Grade.SLIGHT -> "turn" to "slight $way"
            Grade.TURN -> "turn" to way
            Grade.SHARP -> "turn" to "sharp $way"
        }
    }

    fun signed(angle: Double): Double {
        val v = (((angle + 540.0) % 360.0) + 360.0) % 360.0 - 180.0
        return if (v == -180.0) 180.0 else v
    }
}

object RouteCorridor {
    fun isLong(meters: Double): Boolean = meters > AppConfig.CORRIDOR_LONG_ROUTE_METERS

    fun routeKey(destination: GeoPoint): String =
        String.format(java.util.Locale.US, "%.3f,%.3f", destination.lat, destination.lon)

    fun samples(route: List<GeoPoint>, step: Double = AppConfig.CORRIDOR_SAMPLE_METERS): List<GeoPoint> {
        val first = route.firstOrNull() ?: return emptyList()
        val out = ArrayList<GeoPoint>()
        out.add(first)
        if (route.size < 2 || step <= 0.0) return out
        for (i in 1 until route.size) {
            val a = route[i - 1]
            val b = route[i]
            val len = GeoMath.fastDistance(a.lat, a.lon, b.lat, b.lon)
            val parts = max(1, ceil(len / step).toInt())
            for (k in 1..parts) {
                val t = k.toDouble() / parts.toDouble()
                out.add(GeoPoint(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t))
            }
        }
        return out
    }

    fun box(around: GeoPoint, buffer: Double): Pair<GeoPoint, GeoPoint> {
        val dLat = buffer / 111_320.0
        val dLon = buffer / (111_320.0 * max(0.01, cos(Math.toRadians(around.lat))))
        return GeoPoint(around.lat - dLat, around.lon - dLon) to GeoPoint(around.lat + dLat, around.lon + dLon)
    }

    fun regions(
        route: List<GeoPoint>,
        catalog: RegionCatalog,
        buffer: Double = AppConfig.CORRIDOR_REGION_BUFFER_METERS,
        step: Double = AppConfig.CORRIDOR_SAMPLE_METERS,
    ): List<RegionCatalog.Region> {
        val seenCells = HashSet<Long>()
        val found = HashSet<String>()
        val ordered = ArrayList<RegionCatalog.Region>()
        for (sample in samples(route, step)) {
            val (sw, ne) = box(sample, buffer)
            val low = RegionCatalog.cellOf(GeoPoint(ne.lat, sw.lon), catalog.cellZoom)
            val high = RegionCatalog.cellOf(GeoPoint(sw.lat, ne.lon), catalog.cellZoom)
            for (y in low.second..max(low.second, high.second)) {
                for (x in low.first..max(low.first, high.first)) {
                    val key = (y.toLong() shl 32) or (x.toLong() and 0xFFFF_FFFFL)
                    if (!seenCells.add(key)) continue
                    val reg = catalog.regions.firstOrNull { it.contains(x, y) } ?: continue
                    if (found.add(reg.id)) ordered.add(reg)
                }
            }
        }
        return ordered
    }

    fun shortName(title: String): String {
        var name = title.trim()
        for (suffix in listOf(" область", " viloyati", " respublikasi")) {
            if (name.lowercase().endsWith(suffix)) name = name.dropLast(suffix.length)
        }
        if (name.lowercase().startsWith("республика ")) name = name.drop("республика ".length)
        return name.ifEmpty { title }
    }

    fun shortNames(titles: List<String>): List<String> {
        val shorts = titles.map(::shortName)
        val counts = HashMap<String, Int>()
        for (s in shorts) counts[s.lowercase()] = (counts[s.lowercase()] ?: 0) + 1
        return titles.zip(shorts) { full, cut -> if ((counts[cut.lowercase()] ?: 0) > 1) full else cut }
    }
}

/** Проекция точки на полилинию маршрута (Web Mercator, с учётом курса для петель). */
object RouteProjection {
    data class Result(val along: Double, val deviationMeters: Double, val segmentIndex: Int, val segmentBearing: Double)

    fun project(
        point: GeoPoint,
        coords: List<GeoPoint>,
        mercator: List<MercatorPoint>,
        cumulative: DoubleArray,
        hintSegment: Int = 0,
        allowFullScan: Boolean = true,
        course: Double = -1.0,
    ): Result {
        if (coords.size < 2) return Result(0.0, Double.POSITIVE_INFINITY, 0, 0.0)
        val p = MercatorPoint.from(point)
        val segCount = coords.size - 1
        val startSeg = if (allowFullScan) 0 else max(0, hintSegment - 20)
        val endSeg = if (allowFullScan) segCount - 1 else min(segCount - 1, hintSegment + 40)

        var bestScore = Double.POSITIVE_INFINITY
        var bestResult = Result(0.0, Double.POSITIVE_INFINITY, 0, 0.0)

        for (i in startSeg..endSeg) {
            val a = mercator[i]
            val b = mercator[i + 1]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 0.0) (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0.0, 1.0) else 0.0
            val projGeo = MercatorPoint(a.x + dx * t, a.y + dy * t).toGeoPoint()
            val dev = GeoMath.fastDistance(point.lat, point.lon, projGeo.lat, projGeo.lon)
            val segBearing = GeoMath.bearing(coords[i].lat, coords[i].lon, coords[i + 1].lat, coords[i + 1].lon)
            // Штрафуем встречную ветку на петлях
            val coursePenalty = if (course >= 0.0 && GeoMath.angleDifference(course, segBearing) > 120.0) 80.0 else 0.0
            val score = dev + coursePenalty
            if (score < bestScore) {
                bestScore = score
                val along = cumulative[i] + (cumulative[i + 1] - cumulative[i]) * t
                bestResult = Result(along, dev, i, segBearing)
            }
        }
        return bestResult
    }
}

object RouteCut {
    class Line(val coordinates: List<GeoPoint>, bendDegrees: Double = AppConfig.MARKER_PATH_TURN_DEGREES) {
        val points: List<MercatorPoint> = coordinates.map { MercatorPoint.from(it) }
        val cumulative: DoubleArray
        val bends: DoubleArray

        init {
            cumulative = DoubleArray(coordinates.size)
            var sum = 0.0
            for (i in 1 until coordinates.size) {
                sum += GeoMath.fastDistance(coordinates[i - 1].lat, coordinates[i - 1].lon, coordinates[i].lat, coordinates[i].lon)
                cumulative[i] = sum
            }
            val bendList = ArrayList<Double>()
            var prevBearing: Double? = null
            for (i in 1 until coordinates.size) {
                val a = coordinates[i - 1]
                val b = coordinates[i]
                if (GeoMath.fastDistance(a.lat, a.lon, b.lat, b.lon) < 1.0) continue
                val bearing = GeoMath.bearing(a.lat, a.lon, b.lat, b.lon)
                val pb = prevBearing
                if (pb != null && GeoMath.angleDifference(pb, bearing) > bendDegrees) {
                    bendList.add(cumulative[i - 1])
                }
                prevBearing = bearing
            }
            bends = bendList.toDoubleArray()
        }

        val length: Double get() = if (cumulative.isEmpty()) 0.0 else cumulative.last()

        fun nextBend(after: Double): Double? {
            var lo = 0
            var hi = bends.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (bends[mid] <= after + 0.01) lo = mid + 1 else hi = mid
            }
            return if (lo < bends.size) bends[lo] else null
        }

        fun segment(at: Double): Int {
            if (cumulative.size <= 1) return 0
            var lo = 1
            var hi = cumulative.size - 1
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (cumulative[mid] < at) lo = mid + 1 else hi = mid
            }
            return lo - 1
        }

        fun pose(at: Double): Pair<GeoPoint, Double> {
            if (coordinates.size <= 1) return (coordinates.firstOrNull() ?: GeoPoint(0.0, 0.0)) to 0.0
            val clamped = at.coerceIn(0.0, length)
            val i = segment(clamped)
            val a = points[i]
            val b = points[i + 1]
            val span = cumulative[i + 1] - cumulative[i]
            val t = if (span > 0.0) (clamped - cumulative[i]) / span else 0.0
            val pt = MercatorPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t).toGeoPoint()
            return pt to GeoMath.bearing(coordinates[i].lat, coordinates[i].lon, coordinates[i + 1].lat, coordinates[i + 1].lon)
        }
    }

    data class Window(val start: Double, val end: Double) {
        val length: Double get() = end - start
        fun progress(along: Double): Double = if (length > 0.0) ((along - start) / length).coerceIn(0.0, 1.0) else 0.0
    }

    data class Arrow(val coordinate: GeoPoint, val bearing: Double, val along: Double, val rank: Int)

    fun window(
        current: Window?,
        cut: Double,
        routeLength: Double,
        meters: Double = AppConfig.ROUTE_CUT_WINDOW_METERS,
        reserve: Double = AppConfig.ROUTE_CUT_WINDOW_RESERVE_METERS,
        behind: Double = AppConfig.ROUTE_CUT_WINDOW_BEHIND_METERS,
    ): Window? {
        if (routeLength <= 0.0) return null
        if (current != null && cut >= current.start &&
            (cut <= current.end - reserve || current.end >= routeLength - 0.01)
        ) return current
        val start = max(0.0, min(cut - behind, routeLength - min(meters, routeLength)))
        return Window(start, min(routeLength, start + meters))
    }

    const val ARROW_MAX_RANK: Int = 5
    val ARROW_RANK_ZOOMS: DoubleArray = doubleArrayOf(13.5, 14.6, 16.3, 17.5, 18.6)

    fun arrows(line: Line, spacing: Double = AppConfig.ROUTE_ARROW_SPACING_METERS): List<Arrow> {
        if (line.points.size < 2 || spacing <= 0.0) return emptyList()
        val out = ArrayList<Arrow>()
        var i = 1
        while (i * spacing < line.length) {
            val along = i * spacing
            val (coord, bearing) = line.pose(along)
            val rank = min(ARROW_MAX_RANK, Integer.numberOfTrailingZeros(i))
            out.add(Arrow(coord, bearing, along, rank))
            i++
        }
        return out
    }

    fun arrowMinRank(zoom: Double): Int = ARROW_MAX_RANK - ARROW_RANK_ZOOMS.count { zoom >= it }
}

/**
 * Камера поездки (`DriveCamera.swift`): геометрия MapLibre Native (FOV = 0.6435011 rad),
 * профиль скорости/наклона, подъезд к манёвру, удержание камеры и сглаживание с гистерезисом.
 */
object DriveCamera {
    enum class Screen { PHONE, CAR }

    data class Profile(
        val pitchDegrees: Double,
        val lookaheadSeconds: Double,
        val minZoom: Double,
        val maxZoom: Double,
        val carShare: Double,
    )

    data class Frame(
        val zoom: Double,
        val pitchDegrees: Double,
        val carShare: Double,
    )

    data class Keep(
        val forward: Double,
        val right: Double,
        val anyDirection: Boolean = false,
    ) {
        val distance: Double get() = sqrt(forward * forward + right * right)

        companion object {
            fun offset(from: GeoPoint, to: GeoPoint, bearing: Double?): Keep {
                val k = cos(Math.toRadians(from.lat)) * 111_320.0
                val east = (to.lon - from.lon) * k
                val north = (to.lat - from.lat) * 111_320.0
                if (bearing == null || !bearing.isFinite() || bearing < 0.0) {
                    return Keep(sqrt(east * east + north * north), 0.0, anyDirection = true)
                }
                val a = Math.toRadians(bearing)
                return Keep(east * sin(a) + north * cos(a), east * cos(a) - north * sin(a))
            }
        }
    }

    const val FIELD_OF_VIEW: Double = 0.6435011087932844
    const val LANE_ZOOM: Double = 17.0
    const val STANDING_PITCH: Double = 35.0
    const val MIN_LOOKAHEAD_METERS: Double = 60.0
    const val CAR_MIN_LOOKAHEAD_METERS: Double = 100.0
    const val MANEUVER_LEAD_SECONDS: Double = 15.0
    const val MANEUVER_WINDOW_MIN: Double = 150.0
    const val MANEUVER_WINDOW_MAX: Double = 450.0
    const val MANEUVER_CLOSE_METERS: Double = 80.0
    const val MANEUVER_PITCH: Double = 20.0
    const val MANEUVER_MIN_ZOOM: Double = 17.3
    const val MANEUVER_MARGIN_METERS: Double = 40.0

    private data class Knot(
        val kmh: Double,
        val pitch: Double,
        val seconds: Double,
        val minZoom: Double,
        val maxZoom: Double,
        val share: Double,
    )

    private val pitched = listOf(
        Knot(0.0, STANDING_PITCH, 0.0, 17.0, 18.0, 0.62),
        Knot(5.0, STANDING_PITCH, 8.0 / 3.0, 17.0, 18.0, 0.62),
        Knot(10.0, STANDING_PITCH, 16.0 / 3.0, 17.0, 18.0, 0.62),
        Knot(15.0, 40.0, 8.0, 17.0, 18.0, 0.62),
        Knot(30.0, 50.0, 9.0, 17.0, 17.9, 0.66),
        Knot(50.0, 54.0, 10.0, 17.0, 17.7, 0.70),
        Knot(70.0, 56.0, 11.0, 17.0, 17.5, 0.72),
        Knot(90.0, 57.0, 13.0, 16.4, 17.4, 0.74),
        Knot(110.0, 58.0, 14.0, 16.1, 17.3, 0.75),
        Knot(130.0, 58.0, 15.0, 15.9, 17.2, 0.75),
    )

    private val flat = listOf(
        Knot(0.0, 0.0, 0.0, 17.0, 18.0, 0.62),
        Knot(15.0, 0.0, 8.0, 17.0, 18.0, 0.62),
        Knot(40.0, 0.0, 9.0, 16.4, 17.8, 0.68),
        Knot(70.0, 0.0, 10.0, 15.8, 17.4, 0.72),
        Knot(100.0, 0.0, 11.0, 15.3, 17.0, 0.74),
        Knot(130.0, 0.0, 12.0, 15.0, 16.8, 0.75),
    )

    private val carPitched = listOf(
        Knot(0.0, STANDING_PITCH, 0.0, 17.0, 17.2, AppConfig.CAR_ME_SHARE),
        Knot(5.0, STANDING_PITCH, 10.0 / 3.0, 17.0, 17.2, AppConfig.CAR_ME_SHARE),
        Knot(10.0, STANDING_PITCH, 20.0 / 3.0, 17.0, 17.2, AppConfig.CAR_ME_SHARE),
        Knot(15.0, 38.0, 10.0, 17.0, 17.2, AppConfig.CAR_ME_SHARE),
        Knot(30.0, 48.0, 22.0, 16.4, 17.3, AppConfig.CAR_ME_SHARE),
        Knot(50.0, 53.0, 29.0, 16.0, 17.2, AppConfig.CAR_ME_SHARE),
        Knot(70.0, 55.0, 24.0, 15.7, 17.0, AppConfig.CAR_ME_SHARE),
        Knot(90.0, 57.0, 22.0, 15.5, 16.8, AppConfig.CAR_ME_SHARE),
        Knot(110.0, 58.0, 21.0, 15.3, 16.6, AppConfig.CAR_ME_SHARE),
        Knot(130.0, 58.0, 20.0, 15.1, 16.4, AppConfig.CAR_ME_SHARE),
    )

    private val carFlat = listOf(
        Knot(0.0, 0.0, 0.0, 17.0, 17.2, AppConfig.CAR_ME_SHARE),
        Knot(15.0, 0.0, 10.0, 17.0, 17.2, AppConfig.CAR_ME_SHARE),
        Knot(40.0, 0.0, 18.0, 16.0, 17.2, AppConfig.CAR_ME_SHARE),
        Knot(70.0, 0.0, 18.0, 15.4, 16.8, AppConfig.CAR_ME_SHARE),
        Knot(100.0, 0.0, 16.0, 15.0, 16.4, AppConfig.CAR_ME_SHARE),
        Knot(130.0, 0.0, 15.0, 14.8, 16.2, AppConfig.CAR_ME_SHARE),
    )

    fun profile(
        speedKmh: Double,
        pitchAllowed: Boolean,
        maxPitch: Double = AppConfig.ENGINE_MAP_PITCH_DEGREES,
        screen: Screen = Screen.PHONE,
    ): Profile {
        val knots = when (screen) {
            Screen.PHONE -> if (pitchAllowed) pitched else flat
            Screen.CAR -> if (pitchAllowed) carPitched else carFlat
        }
        val v = max(0.0, if (speedKmh.isFinite()) speedKmh else 0.0)
        fun interp(get: (Knot) -> Double): Double {
            if (v <= knots.first().kmh) return get(knots.first())
            if (v >= knots.last().kmh) return get(knots.last())
            for (i in 0 until knots.size - 1) {
                val a = knots[i]
                val b = knots[i + 1]
                if (v <= b.kmh) {
                    val t = if (b.kmh > a.kmh) (v - a.kmh) / (b.kmh - a.kmh) else 0.0
                    return get(a) + (get(b) - get(a)) * t
                }
            }
            return get(knots.last())
        }
        return Profile(
            pitchDegrees = min(max(0.0, maxPitch), interp { it.pitch }),
            lookaheadSeconds = interp { it.seconds },
            minZoom = interp { it.minZoom },
            maxZoom = interp { it.maxZoom },
            carShare = interp { it.share },
        )
    }

    fun metersPerPoint(zoom: Double, latitude: Double): Double =
        40_075_016.686 * cos(Math.toRadians(latitude)) / (512.0 * 2.0.pow(zoom))

    fun span(zoom: Double, viewHeight: Double, latitude: Double): Double =
        metersPerPoint(zoom, latitude) * max(1.0, viewHeight)

    fun groundOffset(spanMeters: Double, share: Double, pitchDegrees: Double): Double {
        val half = tan(FIELD_OF_VIEW / 2.0)
        val distance = spanMeters / 2.0 / half
        val p = Math.toRadians(pitchDegrees)
        val angle = atan(2.0 * share * half)
        val below = p - angle
        if (below >= PI / 2.0 - 0.01) return -distance * 50.0
        return distance * (sin(p) - cos(p) * tan(below))
    }

    fun centreAhead(spanMeters: Double, anchorY: Double, pitchDegrees: Double): Double =
        groundOffset(spanMeters, anchorY - 0.5, pitchDegrees)

    fun visibleAhead(
        zoom: Double,
        pitchDegrees: Double,
        viewHeight: Double,
        carY: Double,
        latitude: Double,
        clearTop: Double = 0.0,
    ): Double {
        val sp = span(zoom, viewHeight, latitude)
        val top = min(max(0.0, clearTop), max(0.0, carY - 0.05))
        val toTop = -groundOffset(sp, top - 0.5, pitchDegrees)
        return toTop + centreAhead(sp, carY, pitchDegrees)
    }

    fun zoomShowing(
        metersAhead: Double,
        pitchDegrees: Double,
        viewHeight: Double,
        carY: Double,
        latitude: Double,
        clearTop: Double = 0.0,
    ): Double {
        val unitAhead = visibleAhead(0.0, pitchDegrees, viewHeight, carY, latitude, clearTop)
        if (unitAhead <= 0.0 || metersAhead <= 0.0) return 17.0
        return ln(unitAhead / metersAhead) / ln(2.0)
    }

    fun target(
        speedKmh: Double,
        maneuverDistance: Double?,
        pitchAllowed: Boolean,
        maxPitch: Double = AppConfig.ENGINE_MAP_PITCH_DEGREES,
        screen: Screen = Screen.PHONE,
        viewHeight: Double,
        latitude: Double,
        clearTop: Double = 0.0,
    ): Frame {
        val p = profile(speedKmh, pitchAllowed, maxPitch, screen)
        val mps = max(0.0, if (speedKmh.isFinite()) speedKmh else 0.0) / 3.6
        var pitch = p.pitchDegrees
        var minZ = p.minZoom
        val nearest = if (screen == Screen.CAR) CAR_MIN_LOOKAHEAD_METERS else MIN_LOOKAHEAD_METERS
        var lookahead = max(nearest, mps * p.lookaheadSeconds)

        if (maneuverDistance != null && maneuverDistance.isFinite() && maneuverDistance >= 0.0) {
            val window = min(MANEUVER_WINDOW_MAX, max(MANEUVER_WINDOW_MIN, mps * MANEUVER_LEAD_SECONDS))
            if (maneuverDistance < window) {
                val w = ((window - maneuverDistance) / max(1.0, window - MANEUVER_CLOSE_METERS)).coerceIn(0.0, 1.0)
                pitch += (min(pitch, MANEUVER_PITCH) - pitch) * w
                minZ += (max(minZ, MANEUVER_MIN_ZOOM) - minZ) * w
                lookahead = max(nearest, maneuverDistance + MANEUVER_MARGIN_METERS)
            }
        }

        val z = zoomShowing(lookahead, pitch, viewHeight, p.carShare, latitude, clearTop)
        val maxZ = max(p.maxZoom, minZ)
        return Frame(z.coerceIn(minZ, maxZ), pitch, p.carShare)
    }

    class Smoother {
        var frame: Frame? = null
            private set
        private var timeSec: Double? = null
        private var goal: Double = 0.0
        private var exact: Double = 0.0
        private var direction: Int = 0
        private var directionSinceSec: Double? = null
        private var pendingSinceSec: Double? = null
        private var pendingZoom: Double = 0.0

        fun step(toward: Frame, atSec: Double): Frame {
            val last = timeSec
            val cur = frame
            timeSec = atSec
            if (cur == null || last == null) return jump(toward)
            val dt = atSec - last
            if (dt < 0.0 || dt > MAX_GAP) return jump(toward)
            val k = 1.0 - exp(-dt / TAU)
            decide(toward.zoom, exact, atSec)
            val z = glide(exact, goal, k, dt)
            if (abs(z - exact) > 1e-9) {
                val moved = if (z > exact) 1 else -1
                if (moved != direction) {
                    direction = moved
                    directionSinceSec = atSec
                }
            }
            exact = z
            val roundedZoom = if (z == goal) z else round(z / 0.01) * 0.01
            val next = Frame(
                zoom = roundedZoom,
                pitchDegrees = approach(cur.pitchDegrees, toward.pitchDegrees, k, 0.5, 0.5),
                carShare = approach(cur.carShare, toward.carShare, k, 0.004, 0.002),
            )
            frame = next
            return next
        }

        fun reset() {
            frame = null
            timeSec = null
            goal = 0.0
            exact = 0.0
            direction = 0
            directionSinceSec = null
            pendingSinceSec = null
            pendingZoom = 0.0
        }

        private fun jump(target: Frame): Frame {
            reset()
            frame = target
            goal = target.zoom
            exact = target.zoom
            return target
        }

        private fun decide(wanted: Double, zoom: Double, nowSec: Double) {
            if (wanted == zoom) {
                goal = wanted
                pendingSinceSec = null
                return
            }
            val wantsIn = wanted > zoom
            if (direction == 0 || direction == (if (wantsIn) 1 else -1)) {
                goal = wanted
                pendingSinceSec = null
                return
            }
            goal = zoom
            val band = if (wantsIn) AppConfig.DRIVE_ZOOM_IN_DEADBAND else AppConfig.DRIVE_ZOOM_OUT_DEADBAND
            if (abs(wanted - zoom) <= band) {
                pendingSinceSec = null
                return
            }
            val since = pendingSinceSec
            if (since != null) {
                pendingZoom = if (wantsIn) min(pendingZoom, wanted) else max(pendingZoom, wanted)
                val hold = if (wantsIn) AppConfig.DRIVE_ZOOM_IN_DWELL else AppConfig.DRIVE_ZOOM_OUT_CONFIRM
                val unlocked = directionSinceSec?.let { (nowSec - it) >= AppConfig.DRIVE_ZOOM_REVERSAL_LOCK } ?: true
                if ((nowSec - since) >= hold && unlocked) {
                    goal = pendingZoom
                    pendingSinceSec = null
                }
            } else {
                pendingSinceSec = nowSec
                pendingZoom = wanted
            }
        }

        private fun glide(value: Double, target: Double, k: Double, dt: Double): Double {
            val delta = (target - value) * k
            val limited = delta.coerceIn(-AppConfig.DRIVE_ZOOM_OUT_LEVELS_PER_SECOND * dt, AppConfig.DRIVE_ZOOM_IN_LEVELS_PER_SECOND * dt)
            val next = value + limited
            return if (abs(target - next) < SNAP) target else next
        }

        private fun approach(value: Double, target: Double, k: Double, snap: Double, step: Double): Double {
            val next = value + (target - value) * k
            if (abs(target - next) < snap) return target
            return round(next / step) * step
        }

        companion object {
            const val TAU: Double = 2.0
            const val MAX_GAP: Double = 5.0
            const val SNAP: Double = 0.02
        }
    }
}

object StyleReloadPolicy {
    /** Минимальный интервал между полными перезагрузками JSON-стиля MapLibre. */
    const val MIN_RELOAD_GAP_SECONDS: Double = 2.0

    fun shouldReload(
        currentKey: String?,
        desiredKey: String,
        lastReloadAtSec: Double,
        nowSec: Double,
    ): Boolean = currentKey != desiredKey && (nowSec - lastReloadAtSec) >= MIN_RELOAD_GAP_SECONDS
}
