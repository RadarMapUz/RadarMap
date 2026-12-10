package uz.radarmap.domain

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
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
 * Камера поездки (`DriveCamera.swift`, 55° трёхступенчатая модель):
 * - единый угол слежения [AppConfig.DRIVE_FOLLOW_PITCH_DEGREES] (55°) в движении и стоя;
 * - три ступени зума по скорости (город / быстрая / магистраль) с выдержкой и гистерезисом (`TierTracker`);
 * - стоянка (`Parking`) замораживает масштаб и место машины, оставляя наклон живым;
 * - манёвр только приближает и держит до выхода из поворота;
 * - удержание ближайшей камеры в конусе впереди не мельче следующей ступени;
 * - компенсация плоского наклона (город на телефоне не мельче z16.5);
 * - плавное сглаживание без мёртвых зон (`Smoother`, τ = 2 с).
 */
object DriveCamera {
    enum class Screen { PHONE, CAR }

    data class Frame(
        val zoom: Double,
        val pitchDegrees: Double,
        val carShare: Double,
    )

    data class Keep(
        val forward: Double,
        val right: Double,
        val anyDirection: Boolean = false,
        val id: Int? = null,
    ) {
        val distance: Double get() = sqrt(forward * forward + right * right)

        companion object {
            fun offset(from: GeoPoint, to: GeoPoint, bearing: Double?, id: Int? = null): Keep {
                val k = cos(Math.toRadians(from.lat)) * 111_320.0
                val east = (to.lon - from.lon) * k
                val north = (to.lat - from.lat) * 111_320.0
                if (bearing == null || !bearing.isFinite() || bearing < 0.0) {
                    return Keep(sqrt(east * east + north * north), 0.0, anyDirection = true, id = id)
                }
                val a = Math.toRadians(bearing)
                return Keep(east * sin(a) + north * cos(a), east * cos(a) - north * sin(a), id = id)
            }
        }
    }

    data class Clear(
        val top: Double = 0.0,
        val bottom: Double = 0.0,
        val width: Double = 0.0,
        val side: Double = 0.0,
        val topKeepPoints: Double = 0.0,
        val cornerTop: Double = 0.0,
        val cornerWidth: Double = 0.0,
        val cornerLeftWidth: Double = 0.0,
    ) {
        fun inCorner(row: Double, viewHeight: Double): Boolean =
            (cornerWidth > 0.0 || cornerLeftWidth > 0.0) &&
                (0.5 + row) * viewHeight + KEEP_MARGIN_POINTS >= cornerTop * viewHeight
    }

    enum class Tier(val enterKmh: Double) {
        CITY(0.0),
        FAST(AppConfig.DRIVE_TIER_FAST_KMH),
        HIGHWAY(AppConfig.DRIVE_TIER_HIGHWAY_KMH),
        ;

        val faster: Tier?
            get() = entries.getOrNull(ordinal + 1)

        val slower: Tier?
            get() = entries.getOrNull(ordinal - 1)

        companion object {
            fun plain(speedKmh: Double): Tier {
                val v = if (speedKmh.isFinite()) speedKmh else 0.0
                return entries.lastOrNull { v > it.enterKmh || it == CITY } ?: CITY
            }
        }
    }

    const val FIELD_OF_VIEW: Double = 0.6435011087932844
    const val LANE_ZOOM: Double = 17.0
    const val PHONE_CAR_SHARE: Double = 0.72
    const val STANDING_PITCH: Double = AppConfig.DRIVE_FOLLOW_PITCH_DEGREES
    const val MANEUVER_LEAD_SECONDS: Double = 15.0
    const val MANEUVER_WINDOW_MIN: Double = 150.0
    const val MANEUVER_WINDOW_MAX: Double = 450.0
    const val MANEUVER_CLOSE_METERS: Double = 80.0
    const val MANEUVER_MIN_ZOOM: Double = 17.3
    const val MANEUVER_MARGIN_METERS: Double = 40.0
    const val KEEP_AHEAD_MAX_METERS: Double = AppConfig.DRIVE_KEEP_AHEAD_MAX_METERS
    const val KEEP_MARGIN_POINTS: Double = 28.0

    fun zoom(tier: Tier, screen: Screen): Double = when (screen) {
        Screen.PHONE -> when (tier) {
            Tier.CITY -> AppConfig.DRIVE_TIER_ZOOM_PHONE_CITY
            Tier.FAST -> AppConfig.DRIVE_TIER_ZOOM_PHONE_FAST
            Tier.HIGHWAY -> AppConfig.DRIVE_TIER_ZOOM_PHONE_HIGHWAY
        }
        Screen.CAR -> when (tier) {
            Tier.CITY -> AppConfig.DRIVE_TIER_ZOOM_CAR_CITY
            Tier.FAST -> AppConfig.DRIVE_TIER_ZOOM_CAR_FAST
            Tier.HIGHWAY -> AppConfig.DRIVE_TIER_ZOOM_CAR_HIGHWAY
        }
    }

    fun keepFloor(tier: Tier, screen: Screen): Double {
        val next = tier.faster
        if (next != null) return zoom(next, screen)
        return 2.0 * zoom(Tier.HIGHWAY, screen) - zoom(Tier.FAST, screen)
    }

    val lowestKeepZoom: Double
        get() = min(keepFloor(Tier.HIGHWAY, Screen.PHONE), keepFloor(Tier.HIGHWAY, Screen.CAR))

    fun maneuverWindow(speedKmh: Double): Double {
        val mps = max(0.0, if (speedKmh.isFinite()) speedKmh else 0.0) / 3.6
        return min(MANEUVER_WINDOW_MAX, max(MANEUVER_WINDOW_MIN, mps * MANEUVER_LEAD_SECONDS))
    }

    fun steppedBias(bias: Double, zoomIn: Boolean, limit: Double): Double =
        (bias + if (zoomIn) 1.0 else -1.0).coerceIn(-limit, limit)

    /**
     * Сброс ручной поправки зума «+ / −»:
     * - на экране машины (`isCar = true`) — только на старте новой поездки (`isTrip && !wasTrip`);
     * - на телефоне (`isCar = false`) — на любом переходе в поездку и из поездки (`wasTrip != isTrip`).
     */
    fun biasResets(wasTrip: Boolean, isTrip: Boolean, isCar: Boolean = true): Boolean =
        if (isCar) (isTrip && !wasTrip) else (wasTrip != isTrip)

    fun phoneBiasResets(wasTrip: Boolean, isTrip: Boolean): Boolean = wasTrip != isTrip

    fun isPassed(keep: Keep): Boolean {
        if (keep.anyDirection) return false
        val cone = tan(Math.toRadians(AppConfig.DRIVE_KEEP_MOVING_CONE_DEGREES))
        return keep.forward <= 0.0 || abs(keep.right) > keep.forward * cone
    }

    fun keep(
        cameraId: Int,
        at: GeoPoint,
        familiar: Set<Int>,
        from: GeoPoint,
        bearing: Double?,
    ): Keep? {
        if (cameraId in familiar) return null
        return Keep.offset(from = from, to = at, bearing = bearing, id = cameraId)
    }

    class TierTracker {
        var tier: Tier? = null
            private set
        var changes: Int = 0
            private set

        private var changedAtSec: Double? = null
        private val aboveSince = arrayOfNulls<Double>(Tier.entries.size)
        private val belowSince = arrayOfNulls<Double>(Tier.entries.size)

        fun update(speedKmh: Double, atSec: Double): Tier {
            val v = if (speedKmh.isFinite()) max(0.0, speedKmh) else 0.0
            for (t in Tier.entries) {
                if (t == Tier.CITY) continue
                aboveSince[t.ordinal] = if (v > t.enterKmh) (aboveSince[t.ordinal] ?: atSec) else null
                belowSince[t.ordinal] = if (v < t.enterKmh - AppConfig.DRIVE_TIER_DOWN_HYSTERESIS_KMH) {
                    belowSince[t.ordinal] ?: atSec
                } else {
                    null
                }
            }
            val current = tier
            if (current == null) {
                val first = Tier.plain(v)
                tier = first
                return first
            }
            fun held(since: Double?): Boolean =
                since != null && (atSec - since) >= AppConfig.DRIVE_TIER_DWELL_SECONDS

            var wanted: Tier = current
            for (t in Tier.entries) {
                if (t.ordinal > current.ordinal && held(aboveSince[t.ordinal])) {
                    wanted = t
                }
            }
            if (wanted == current) {
                var t: Tier = current
                while (true) {
                    val down = t.slower ?: break
                    if (!held(belowSince[t.ordinal])) break
                    t = down
                }
                wanted = t
            }
            val rested = changedAtSec?.let { (atSec - it) >= AppConfig.DRIVE_TIER_MIN_INTERVAL_SECONDS } ?: true
            if (wanted != current && rested) {
                tier = wanted
                changedAtSec = atSec
                changes++
            }
            return tier ?: current
        }

        fun reset() {
            tier = null
            changes = 0
            changedAtSec = null
            aboveSince.fill(null)
            belowSince.fill(null)
        }
    }

    data class Plan(
        val base: Double,
        val floor: Double,
        val keepZoom: Double?,
        val arrivalZoom: Double?,
        val approachZoom: Double?,
        val atTurn: Boolean = false,
        val pitch: Double,
        val share: Double,
    ) {
        val zoom: Double
            get() {
                if (approachZoom != null) {
                    val turn = max(base, approachZoom)
                    return if (atTurn) turn else min(turn, arrivalZoom ?: Double.POSITIVE_INFINITY)
                }
                return min(keepZoom ?: base, arrivalZoom ?: base)
            }
    }

    fun plan(
        tier: Tier? = null,
        speedKmh: Double,
        maneuverDistance: Double?,
        framesManeuver: Boolean? = null,
        pitchAllowed: Boolean,
        maxPitch: Double = AppConfig.ENGINE_MAP_PITCH_DEGREES,
        screen: Screen = Screen.PHONE,
        keep: Keep? = null,
        alsoKeep: List<Keep> = emptyList(),
        viewHeight: Double,
        latitude: Double,
        clear: Clear = Clear(),
        carY: (Double) -> Double = { it },
    ): Plan {
        val resolvedTier = tier ?: Tier.plain(speedKmh)
        val pitch = if (pitchAllowed) min(max(0.0, maxPitch), AppConfig.DRIVE_FOLLOW_PITCH_DEGREES) else 0.0
        val cameras = listOfNotNull(keep).filter {
            it.distance.isFinite() && it.distance <= KEEP_AHEAD_MAX_METERS && !isPassed(it)
        }
        val arrivals = alsoKeep.filter { it.distance.isFinite() && it.distance <= KEEP_AHEAD_MAX_METERS }

        var share = if (screen == Screen.CAR) AppConfig.CAR_ME_SHARE else PHONE_CAR_SHARE
        if (screen == Screen.CAR && (cameras.any { it.anyDirection } || arrivals.any { it.anyDirection })) {
            share = min(share, AppConfig.CAR_NO_COURSE_ME_SHARE)
        }
        val y = carY(share)

        var base = zoom(resolvedTier, screen)
        var floor = keepFloor(resolvedTier, screen)
        if (pitch < AppConfig.DRIVE_FOLLOW_PITCH_DEGREES - 1e-9) {
            val wanted = visibleAhead(
                zoom = base,
                pitchDegrees = AppConfig.DRIVE_FOLLOW_PITCH_DEGREES,
                viewHeight = viewHeight,
                carY = y,
                latitude = latitude,
                clearTop = clear.top,
            )
            var flat = zoomShowing(
                metersAhead = wanted,
                pitchDegrees = pitch,
                viewHeight = viewHeight,
                carY = y,
                latitude = latitude,
                clearTop = clear.top,
            )
            if (screen == Screen.PHONE && resolvedTier == Tier.CITY) {
                flat = max(flat, min(base, AppConfig.DRIVE_PHONE_FLAT_CITY_MIN_ZOOM))
            }
            if (flat < base) {
                floor += flat - base
                base = flat
            }
        }

        fun fit(points: List<Keep>): Double? {
            var result: Double? = null
            for (point in points) {
                val cap = maxZoom(
                    keeping = point,
                    pitchDegrees = pitch,
                    viewHeight = viewHeight,
                    carY = y,
                    latitude = latitude,
                    clear = clear,
                )
                if (cap < floor - 1e-9) continue
                result = min(result ?: base, min(base, max(floor, cap)))
            }
            return result
        }

        var approachZoom: Double? = null
        var atTurn = false
        if (maneuverDistance != null && maneuverDistance.isFinite() && maneuverDistance >= 0.0 &&
            (framesManeuver ?: (maneuverDistance < maneuverWindow(speedKmh)))
        ) {
            val showing = zoomShowing(
                metersAhead = maneuverDistance + MANEUVER_MARGIN_METERS,
                pitchDegrees = pitch,
                viewHeight = viewHeight,
                carY = y,
                latitude = latitude,
                clearTop = clear.top,
            )
            approachZoom = min(max(base, MANEUVER_MIN_ZOOM), showing)
            atTurn = maneuverDistance <= MANEUVER_CLOSE_METERS
        }

        return Plan(
            base = base,
            floor = floor,
            keepZoom = fit(cameras),
            arrivalZoom = fit(arrivals),
            approachZoom = approachZoom,
            atTurn = atTurn,
            pitch = pitch,
            share = share,
        )
    }

    /** Совместимая перегрузка для существующих вызовов (`RadarMapView`, `CarSurfaceRenderer`). */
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
        val p = plan(
            speedKmh = speedKmh,
            maneuverDistance = maneuverDistance,
            pitchAllowed = pitchAllowed,
            maxPitch = maxPitch,
            screen = screen,
            viewHeight = viewHeight,
            latitude = latitude,
            clear = Clear(top = clearTop),
            carY = { it },
        )
        return Frame(p.zoom, p.pitch, p.share)
    }

    /** Полная перегрузка с `tier`, `keep`, `alsoKeep`, `clear` и пользовательской проекцией `carY`. */
    fun target(
        tier: Tier? = null,
        speedKmh: Double,
        maneuverDistance: Double?,
        pitchAllowed: Boolean,
        maxPitch: Double = AppConfig.ENGINE_MAP_PITCH_DEGREES,
        screen: Screen = Screen.PHONE,
        keep: Keep? = null,
        alsoKeep: List<Keep> = emptyList(),
        viewHeight: Double,
        latitude: Double,
        clear: Clear = Clear(),
        carY: (Double) -> Double,
    ): Frame {
        val p = plan(
            tier = tier,
            speedKmh = speedKmh,
            maneuverDistance = maneuverDistance,
            pitchAllowed = pitchAllowed,
            maxPitch = maxPitch,
            screen = screen,
            keep = keep,
            alsoKeep = alsoKeep,
            viewHeight = viewHeight,
            latitude = latitude,
            clear = clear,
            carY = carY,
        )
        return Frame(p.zoom, p.pitch, p.share)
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

    fun visibleBehind(
        zoom: Double,
        pitchDegrees: Double,
        viewHeight: Double,
        carY: Double,
        latitude: Double,
        clearBottom: Double = 0.0,
    ): Double {
        val bottom = 1.0 - clearBottom.coerceIn(0.0, 1.0)
        if (bottom <= carY + 0.02) return 0.0
        val sp = span(zoom, viewHeight, latitude)
        return groundOffset(sp, bottom - 0.5, pitchDegrees) - groundOffset(sp, carY - 0.5, pitchDegrees)
    }

    fun rowShare(
        forward: Double,
        zoom: Double,
        pitchDegrees: Double,
        viewHeight: Double,
        carY: Double,
        latitude: Double,
    ): Double {
        val sp = span(zoom, viewHeight, latitude)
        val half = tan(FIELD_OF_VIEW / 2.0)
        val distance = sp / 2.0 / half
        val p = Math.toRadians(pitchDegrees)
        val toward = centreAhead(sp, carY, pitchDegrees) - forward
        val below = atan((sin(p) - toward / distance) / cos(p))
        return tan(p - below) / (2.0 * half)
    }

    fun lateralScale(share: Double, pitchDegrees: Double): Double {
        val a = atan(2.0 * share * tan(FIELD_OF_VIEW / 2.0))
        val p = Math.toRadians(pitchDegrees)
        val ratio = cos(p) * cos(a) / cos(p - a)
        return if (ratio.isFinite() && ratio > 0.0) ratio else 1.0
    }

    fun maxZoom(
        keeping: Keep,
        pitchDegrees: Double,
        viewHeight: Double,
        carY: Double,
        latitude: Double,
        clear: Clear,
    ): Double {
        val reference = 17.0
        val perPoint = metersPerPoint(reference, latitude)
        val margin = KEEP_MARGIN_POINTS * perPoint
        var cap = Double.POSITIVE_INFINITY

        fun limit(seen: Double, need: Double) {
            if (seen <= margin || need <= 0.0) return
            cap = min(cap, reference - log2(need / (seen - margin)))
        }

        val ahead = if (clear.topKeepPoints > 0.0) {
            visibleAhead(
                zoom = reference,
                pitchDegrees = pitchDegrees,
                viewHeight = viewHeight,
                carY = carY,
                latitude = latitude,
                clearTop = clear.top + clear.topKeepPoints / max(1.0, viewHeight),
            ) + margin
        } else {
            visibleAhead(
                zoom = reference,
                pitchDegrees = pitchDegrees,
                viewHeight = viewHeight,
                carY = carY,
                latitude = latitude,
                clearTop = clear.top,
            )
        }
        val behind = visibleBehind(reference, pitchDegrees, viewHeight, carY, latitude, clear.bottom)
        val usable = clear.width / 2.0 - clear.side

        fun half(atShare: Double): Double =
            if (usable > 0.0) perPoint * usable * lateralScale(atShare, pitchDegrees) else 0.0

        if (keeping.anyDirection) {
            val sides = listOf(ahead, behind, half(carY - 0.5)).filter { it > margin }
            sides.minOrNull()?.let { limit(it, keeping.distance) }
            return cap
        }

        if (keeping.forward >= 0.0) {
            limit(ahead, keeping.forward)
            val right = abs(keeping.right)
            val lowest = rowShare(keeping.forward, lowestKeepZoom, pitchDegrees, viewHeight, carY, latitude)
            val corner = if (keeping.right > 0.0) clear.cornerWidth else clear.cornerLeftWidth
            val room = if (clear.inCorner(lowest, viewHeight)) {
                min(usable, clear.width / 2.0 - corner)
            } else {
                usable
            }
            if (right > 0.0 && room > 0.0) {
                var scale = 1.0
                for (stepIdx in 0 until 5) {
                    val seen = perPoint * room * scale
                    if (seen <= margin) break
                    val z = reference - log2(right / (seen - margin))
                    cap = min(cap, z)
                    val row = rowShare(keeping.forward, z, pitchDegrees, viewHeight, carY, latitude)
                    val next = min(1.0, lateralScale(row, pitchDegrees))
                    if (next >= scale - 1e-6) break
                    scale = next
                }
            }
        } else {
            limit(behind, -keeping.forward)
            limit(half(0.5 - clear.bottom.coerceIn(0.0, 1.0)), abs(keeping.right))
        }
        return cap
    }

    fun zoomShowing(
        metersAhead: Double,
        pitchDegrees: Double,
        viewHeight: Double,
        carY: Double,
        latitude: Double,
        clearTop: Double = 0.0,
    ): Double {
        val reference = 17.0
        val seen = visibleAhead(reference, pitchDegrees, viewHeight, carY, latitude, clearTop)
        if (seen <= 0.0 || metersAhead <= 0.0) return reference
        return reference + log2(seen / metersAhead)
    }

    class Parking {
        var parked: Boolean = false
            private set
        var heldCourse: Double = -1.0
            private set
        var startedStanding: Boolean = false
            private set

        private var lastCourse: Double = -1.0
        private var slowSinceSec: Double? = null
        private var fastSinceSec: Double? = null
        private var observed: Boolean = false

        fun update(
            speedKmh: Double,
            course: Double,
            atSec: Double,
            standsAtStart: Boolean = false,
        ) {
            val v = if (speedKmh.isFinite()) max(0.0, speedKmh) else 0.0
            val first = !observed
            observed = true
            if (first && standsAtStart && v <= AppConfig.DRIVE_PARK_ENTER_KMH) {
                startedStanding = true
            }
            if (v > AppConfig.DRIVE_PARK_ENTER_KMH || parked) {
                startedStanding = false
            }
            if (parked) {
                if (v >= AppConfig.DRIVE_PARK_EXIT_FAST_KMH) {
                    leave()
                } else if (v >= AppConfig.DRIVE_PARK_EXIT_KMH) {
                    val since = fastSinceSec ?: atSec
                    fastSinceSec = since
                    if (atSec - since >= AppConfig.DRIVE_PARK_EXIT_SECONDS) leave()
                } else {
                    fastSinceSec = null
                }
                return
            }
            if (v > AppConfig.DRIVE_PARK_ENTER_KMH) {
                if (course.isFinite() && course >= 0.0) lastCourse = course
                slowSinceSec = null
                return
            }
            val since = slowSinceSec ?: atSec
            slowSinceSec = since
            if (atSec - since >= AppConfig.DRIVE_PARK_ENTER_SECONDS) {
                parked = true
                startedStanding = false
                heldCourse = lastCourse
                fastSinceSec = null
            }
        }

        fun course(live: Double): Double = if (parked) heldCourse else live

        fun reset() {
            parked = false
            heldCourse = -1.0
            startedStanding = false
            lastCourse = -1.0
            slowSinceSec = null
            fastSinceSec = null
            observed = false
        }

        private fun leave() {
            parked = false
            slowSinceSec = null
            fastSinceSec = null
        }
    }

    class Director {
        val parking: Parking = Parking()
        val tiers: TierTracker = TierTracker()
        private val smoother: Smoother = Smoother()

        private var frozen: Frame? = null
        private var approachDistance: Double? = null
        private var approachZoom: Double? = null
        private var hold: Hold? = null
        private var frozenKeep: Keep? = null

        var zoomBias: Double = 0.0
            private set

        private data class Hold(
            val id: Int?,
            var forward: Double,
            var zoom: Double,
            var seenSec: Double,
            var tickSec: Double,
        )

        data class StepResult(val target: Frame, val frame: Frame)

        val parked: Boolean get() = parking.parked
        val standing: Boolean get() = parking.parked || parking.startedStanding
        val tier: Tier? get() = tiers.tier
        val inApproach: Boolean get() = approachDistance != null
        val currentFrame: Frame? get() = smoother.frame

        fun stepZoomBias(zoomIn: Boolean, limit: Double = 3.0): Double {
            zoomBias = steppedBias(zoomBias, zoomIn, limit)
            return zoomBias
        }

        fun resetZoomBias() {
            zoomBias = 0.0
        }

        fun onTripChanged(wasTrip: Boolean, isTrip: Boolean, isCar: Boolean) {
            if (biasResets(wasTrip = wasTrip, isTrip = isTrip, isCar = isCar)) {
                zoomBias = 0.0
            }
        }

        fun observe(
            speedKmh: Double,
            course: Double,
            atSec: Double,
            standsAtStart: Boolean = false,
        ): Double {
            parking.update(speedKmh, course, atSec, standsAtStart)
            return parking.course(course)
        }

        fun step(
            speedKmh: Double,
            maneuverDistance: Double?,
            pitchAllowed: Boolean,
            maxPitch: Double = AppConfig.ENGINE_MAP_PITCH_DEGREES,
            screen: Screen = Screen.PHONE,
            keep: Keep? = null,
            alsoKeep: List<Keep> = emptyList(),
            viewHeight: Double,
            latitude: Double,
            clear: Clear = Clear(),
            carY: (Double) -> Double = { it },
            atSec: Double,
        ): StepResult {
            val activeTier = tiers.update(speedKmh, atSec)
            val pitch = if (pitchAllowed) min(max(0.0, maxPitch), AppConfig.DRIVE_FOLLOW_PITCH_DEGREES) else 0.0

            val shownUnbiased = smoother.frame?.let { f ->
                Frame(f.zoom - zoomBias, f.pitchDegrees, f.carShare)
            }
            val existingStill = frozen ?: shownUnbiased
            if (parking.parked && existingStill != null) {
                var still = existingStill
                if (frozen == null) {
                    frozen = still
                    frozenKeep = keep
                    smoother.settle()
                } else if (keep != null && (keep.id != frozenKeep?.id || frozenKeep == null)) {
                    val p = plan(
                        tier = activeTier,
                        speedKmh = speedKmh,
                        maneuverDistance = null,
                        framesManeuver = false,
                        pitchAllowed = pitchAllowed,
                        maxPitch = maxPitch,
                        screen = screen,
                        keep = keep,
                        alsoKeep = alsoKeep,
                        viewHeight = viewHeight,
                        latitude = latitude,
                        clear = clear,
                        carY = carY,
                    )
                    if (p.keepZoom != null) {
                        still = Frame(min(still.zoom, p.keepZoom), still.pitchDegrees, p.share)
                    }
                    frozen = still
                    frozenKeep = keep
                }
                // Стоя заморожены масштаб и место машины; наклон остаётся живым.
                val target = Frame(still.zoom + zoomBias, pitch, still.carShare)
                return StepResult(target, smoother.step(target, atSec))
            }

            if (frozen != null) {
                frozen = null
                frozenKeep = null
                smoother.touch(atSec)
            }

            val d = maneuverDistance?.takeIf { it.isFinite() && it >= 0.0 }
            val curAppDist = approachDistance
            if (curAppDist != null && (d == null || d > curAppDist + AppConfig.DRIVE_MANEUVER_EXIT_RISE_METERS)) {
                approachDistance = null
                approachZoom = null
                hold = null
            }

            val framing = approachDistance != null || (d != null && d < maneuverWindow(speedKmh))
            val p = plan(
                tier = activeTier,
                speedKmh = speedKmh,
                maneuverDistance = d,
                framesManeuver = framing,
                pitchAllowed = pitchAllowed,
                maxPitch = maxPitch,
                screen = screen,
                keep = keep,
                alsoKeep = alsoKeep,
                viewHeight = viewHeight,
                latitude = latitude,
                clear = clear,
                carY = carY,
            )
            updateHold(p, keep, framing, speedKmh, atSec)
            val camera = hold?.let { min(max(it.zoom, p.floor), p.base) }
            val unbiasedZoom = if (p.approachZoom != null && d != null) {
                var wanted = max(p.base, p.approachZoom)
                if (!p.atTurn) {
                    if (camera != null) wanted = camera
                    if (p.arrivalZoom != null) wanted = min(wanted, p.arrivalZoom)
                }
                val floorZoom = approachZoom ?: shownUnbiased?.zoom ?: Double.NEGATIVE_INFINITY
                val z = max(floorZoom, wanted)
                approachDistance = min(approachDistance ?: d, d)
                approachZoom = z
                z
            } else {
                min(camera ?: p.base, p.arrivalZoom ?: p.base)
            }
            val target = Frame(unbiasedZoom + zoomBias, p.pitch, p.share)
            return StepResult(target, smoother.step(target, atSec))
        }

        private fun updateHold(p: Plan, keep: Keep?, framing: Boolean, speedKmh: Double, atSec: Double) {
            val id = keep?.id
            val forward = keep?.forward ?: 0.0
            val k = p.keepZoom
            if (k != null) {
                val h = hold
                if (h != null && h.id == id && forward <= h.forward + AppConfig.DRIVE_KEEP_SWITCH_METERS) {
                    if (!framing) h.zoom = min(h.zoom, k)
                    h.zoom = max(h.zoom, p.floor)
                    h.forward = min(h.forward, forward)
                    h.seenSec = atSec
                    h.tickSec = atSec
                } else {
                    hold = if (framing) null else Hold(id, forward, k, atSec, atSec)
                }
            } else {
                val h = hold
                if (h != null && keep != null && h.id == id &&
                    (atSec - h.seenSec) <= AppConfig.DRIVE_KEEP_COAST_SECONDS
                ) {
                    h.forward -= max(0.0, speedKmh) / 3.6 * max(0.0, atSec - h.tickSec)
                    h.tickSec = atSec
                    if (h.forward <= 0.0) hold = null
                } else {
                    hold = null
                }
            }
        }

        fun reset() {
            parking.reset()
            tiers.reset()
            smoother.reset()
            frozen = null
            approachDistance = null
            approachZoom = null
            hold = null
            frozenKeep = null
            zoomBias = 0.0
        }
    }

    class Smoother {
        var frame: Frame? = null
            private set
        private var timeSec: Double? = null
        private var exact: Double = 0.0

        fun step(toward: Frame, atSec: Double): Frame {
            val last = timeSec
            val cur = frame
            timeSec = atSec
            if (cur == null || last == null) return jump(toward)
            val dt = atSec - last
            if (dt < 0.0 || dt > MAX_GAP) return jump(toward)
            val k = 1.0 - exp(-dt / TAU)
            exact = glide(exact, toward.zoom, k, dt)
            val roundedZoom = if (exact == toward.zoom) exact else round(exact / 0.01) * 0.01
            val next = Frame(
                zoom = roundedZoom,
                pitchDegrees = approach(cur.pitchDegrees, toward.pitchDegrees, k, 0.5, 0.5),
                carShare = approach(cur.carShare, toward.carShare, k, 0.004, 0.002),
            )
            frame = next
            return next
        }

        fun settle() {
            frame?.let { exact = it.zoom }
        }

        fun touch(atSec: Double) {
            if (frame != null) timeSec = atSec
        }

        fun reset() {
            frame = null
            timeSec = null
            exact = 0.0
        }

        private fun jump(target: Frame): Frame {
            frame = target
            exact = target.zoom
            return target
        }

        private fun glide(value: Double, target: Double, k: Double, dt: Double): Double {
            val delta = (target - value) * k
            val limited = delta.coerceIn(
                -AppConfig.DRIVE_ZOOM_OUT_LEVELS_PER_SECOND * dt,
                AppConfig.DRIVE_ZOOM_IN_LEVELS_PER_SECOND * dt,
            )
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
