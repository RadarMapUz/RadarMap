package uz.radarmap.domain

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Класс дороги OSM (зеркало `RoadClass` в `RoadShape.swift`). */
enum class RoadClass(val stableCode: Int, val osmValue: String) {
    MOTORWAY(1, "motorway"),
    TRUNK(2, "trunk"),
    PRIMARY(3, "primary"),
    SECONDARY(4, "secondary"),
    TERTIARY(5, "tertiary"),
    RESIDENTIAL(6, "residential"),
    SERVICE(7, "service"),
    PEDESTRIAN(8, ""),
    UNKNOWN(0, "");

    val laneMeters: Double
        get() = when (this) {
            MOTORWAY, TRUNK, PRIMARY -> 3.75
            SECONDARY, TERTIARY, RESIDENTIAL, PEDESTRIAN, UNKNOWN -> 3.5
            SERVICE -> 4.5
        }

    fun defaultLanes(isOneWay: Boolean): Int = when (this) {
        MOTORWAY, TRUNK, PRIMARY -> if (isOneWay) 3 else 6
        SECONDARY, TERTIARY -> if (isOneWay) 2 else 4
        RESIDENTIAL, PEDESTRIAN, UNKNOWN -> if (isOneWay) 1 else 2
        SERVICE -> 1
    }

    val maxLanes: Int
        get() = when (this) {
            MOTORWAY, TRUNK -> 15
            PRIMARY -> 12
            SECONDARY, TERTIARY -> 8
            RESIDENTIAL, PEDESTRIAN, UNKNOWN -> 4
            SERVICE -> 2
        }

    val isVehicleRoad: Boolean get() = this != PEDESTRIAN
    val isHighway: Boolean get() = this == MOTORWAY || this == TRUNK
    val isMajor: Boolean get() = this == MOTORWAY || this == TRUNK || this == PRIMARY || this == SECONDARY
    val isCityStreet: Boolean get() = this == RESIDENTIAL || this == SERVICE

    /** Предполагаемый лимит по ПДД РУз при отсутствии `maxspeed` в OSM. */
    fun assumedLimitKmh(inSettlement: Boolean): Int? = when (this) {
        MOTORWAY -> 110
        TRUNK, PRIMARY, SECONDARY, TERTIARY, RESIDENTIAL -> if (inSettlement) 70 else 100
        SERVICE, PEDESTRIAN, UNKNOWN -> null
    }

    val assumedLimitKmhOffline: Int? get() = assumedLimitKmh(inSettlement = !isHighway)

    val minimumLanes: Int
        get() = when (this) {
            MOTORWAY, TRUNK, PRIMARY -> 2
            else -> 1
        }

    val assumedLanes: Int
        get() = when (this) {
            MOTORWAY, TRUNK, PRIMARY -> 4
            SECONDARY, TERTIARY, RESIDENTIAL, PEDESTRIAN, UNKNOWN -> 2
            SERVICE -> 1
        }

    companion object {
        fun fromOsm(raw: String?): RoadClass = when (raw) {
            "motorway", "motorway_link" -> MOTORWAY
            "trunk", "trunk_link" -> TRUNK
            "primary", "primary_link" -> PRIMARY
            "secondary", "secondary_link" -> SECONDARY
            "tertiary", "tertiary_link" -> TERTIARY
            "residential", "living_street", "unclassified" -> RESIDENTIAL
            "service", "track" -> SERVICE
            "footway", "path", "cycleway", "steps", "pedestrian", "platform", "bus_stop" -> PEDESTRIAN
            else -> UNKNOWN
        }

        fun fromCode(code: Int): RoadClass = when (code) {
            1 -> MOTORWAY
            2 -> TRUNK
            3 -> PRIMARY
            4 -> SECONDARY
            5 -> TERTIARY
            6 -> RESIDENTIAL
            7 -> SERVICE
            8 -> PEDESTRIAN
            else -> UNKNOWN
        }
    }
}

/** Геометрия одной дороги из дорожных тайлов или индекса лимитов. */
data class RoadLine(
    val points: List<GeoPoint>,
    val kind: RoadClass = RoadClass.UNKNOWN,
    val level: Int = 0,
    val isOneWay: Boolean = false,
    val isDetailed: Boolean = false,
    val isRing: Boolean = false,
    val name: String = "",
    val lanes: Int = 0,
)

/** Кусок проезжей части вокруг камеры (распакован из `Camera.road` в 1e-6°). */
class RoadShape private constructor(val points: List<GeoPoint>) {

    fun lateralOffset(from: GeoPoint): Double? {
        if (points.size < 2) return null
        val first = points[0]
        val metersPerLon = GeoMath.METERS_PER_DEGREE_LAT * cos(first.lat * PI / 180.0)
        fun flatX(p: GeoPoint) = (p.lon - first.lon) * metersPerLon
        fun flatY(p: GeoPoint) = (p.lat - first.lat) * GeoMath.METERS_PER_DEGREE_LAT

        val px = flatX(from)
        val py = flatY(from)
        var best = Double.MAX_VALUE
        var bestIndex = 1
        var bestT = 0.0
        for (i in 1 until points.size) {
            val ax = flatX(points[i - 1])
            val ay = flatY(points[i - 1])
            val bx = flatX(points[i])
            val by = flatY(points[i])
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            if (len2 <= 0.0) continue
            val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
            val dist = hypot(px - (ax + t * dx), py - (ay + t * dy))
            if (dist < best) {
                best = dist
                bestIndex = i
                bestT = t
            }
        }
        if (best == Double.MAX_VALUE) return null
        val beyondStart = bestIndex == 1 && bestT <= 0.0
        val beyondEnd = bestIndex == points.size - 1 && bestT >= 1.0
        return if (beyondStart || beyondEnd) null else best
    }

    fun extendedEndOffset(from: GeoPoint): Double? {
        if (points.size < 2) return null
        val atStart = GeoMath.fastDistance(from, points.first()) < GeoMath.fastDistance(from, points.last())
        val ordered = if (atStart) points else points.asReversed()
        val end = ordered[0]
        val metersPerLon = GeoMath.METERS_PER_DEGREE_LAT * cos(end.lat * PI / 180.0)
        fun fx(p: GeoPoint) = (p.lon - end.lon) * metersPerLon
        fun fy(p: GeoPoint) = (p.lat - end.lat) * GeoMath.METERS_PER_DEGREE_LAT

        var ix = 0.0
        var iy = 0.0
        var found = false
        for (i in 1 until ordered.size) {
            val x = fx(ordered[i])
            val y = fy(ordered[i])
            if (hypot(x, y) > 0.5) {
                ix = x
                iy = y
                found = true
                break
            }
        }
        if (!found) return null
        val px = fx(from)
        val py = fy(from)
        return abs(px * iy - py * ix) / hypot(ix, iy)
    }

    fun axis(near: GeoPoint): Double? {
        if (points.size < 2) return null
        var best = Double.MAX_VALUE
        var bestIndex = 1
        for (i in 1 until points.size) {
            val midLat = (points[i - 1].lat + points[i].lat) / 2.0
            val midLon = (points[i - 1].lon + points[i].lon) / 2.0
            val d = GeoMath.fastDistance(near.lat, near.lon, midLat, midLon)
            if (d < best) {
                best = d
                bestIndex = i
            }
        }
        val b = GeoMath.bearing(points[bestIndex - 1], points[bestIndex])
        return b % 180.0
    }

    companion object {
        fun from(camera: Camera): RoadShape? {
            val road = camera.road ?: return null
            if (road.size < 4 || road.size % 2 != 0) return null
            val pts = ArrayList<GeoPoint>(road.size / 2)
            var i = 0
            while (i < road.size) {
                pts.add(GeoPoint(camera.lat + road[i] / 1e6, camera.lon + road[i + 1] / 1e6))
                i += 2
            }
            return RoadShape(pts)
        }
    }
}

object RoadGeometry {
    fun halfWidth(lanes: Int?, roadClass: RoadClass): Double {
        val count = max(roadClass.minimumLanes, lanes ?: roadClass.assumedLanes)
        return (count * AppConfig.LANE_WIDTH_METERS) / 2.0 + AppConfig.ROAD_POSITION_SLACK_METERS
    }
}

object RoadCorridor {
    data class Fix(val along: Double, val across: Double)

    fun fix(from: GeoPoint, courseDeg: Double, to: GeoPoint): Fix {
        val dist = GeoMath.fastDistance(from, to)
        val brg = GeoMath.bearing(from, to)
        val delta = (brg - courseDeg) * PI / 180.0
        return Fix(along = dist * cos(delta), across = abs(dist * sin(delta)))
    }

    fun accuracyAllowance(accuracy: Double): Double =
        AppConfig.CORRIDOR_ACCURACY_FACTOR * max(0.0, accuracy - AppConfig.CORRIDOR_ACCURACY_BASELINE_METERS)

    fun allowedAcross(
        along: Double,
        context: AlertContext,
        nearWidth: Double? = null,
        accuracy: Double = 0.0,
    ): Double = roadAcross(along, context, nearWidth) + accuracyAllowance(accuracy)

    private fun roadAcross(along: Double, context: AlertContext, nearWidth: Double?): Double {
        val base = nearWidth ?: if (context == AlertContext.HIGHWAY) {
            AppConfig.CORRIDOR_HIGHWAY_METERS
        } else {
            AppConfig.CORRIDOR_CITY_METERS
        }
        val ahead = max(0.0, along)
        if (ahead <= AppConfig.CORRIDOR_NEAR_FIELD_METERS) return base
        val widened = base + (ahead - AppConfig.CORRIDOR_NEAR_FIELD_METERS) * AppConfig.CORRIDOR_FAR_SLOPE
        val ceiling = max(
            base,
            if (context == AlertContext.HIGHWAY) AppConfig.CORRIDOR_HIGHWAY_MAX_METERS else AppConfig.CORRIDOR_CITY_MAX_METERS,
        )
        return min(widened, ceiling)
    }

    fun contains(
        fix: Fix,
        context: AlertContext,
        nearWidth: Double? = null,
        accuracy: Double = 0.0,
    ): Boolean {
        if (fix.along < -AppConfig.CORRIDOR_BEHIND_TOLERANCE_METERS) return false
        return fix.across <= allowedAcross(fix.along, context, nearWidth, accuracy)
    }

    fun contains(
        camera: GeoPoint,
        from: GeoPoint,
        courseDeg: Double,
        context: AlertContext,
        nearWidth: Double? = null,
        accuracy: Double = 0.0,
    ): Boolean = contains(fix(from, courseDeg, camera), context, nearWidth, accuracy)
}

object PassGeometry {
    fun traverseLimit(camera: Camera): Double =
        if (camera.hasTrustedRoadProfile && camera.road != null) {
            AppConfig.PASS_TRAVERSE_MAX_METERS
        } else {
            AppConfig.PASS_TRAVERSE_NO_PROFILE_METERS
        }

    fun offRoadLimit(camera: Camera): Double {
        val width = RoadGeometry.halfWidth(camera.lanes, camera.roadClass)
        return max(AppConfig.PASS_OFF_ROAD_METERS, width * AppConfig.PASS_OFF_ROAD_FACTOR)
    }

    fun isProvenOffRoad(camera: Camera, at: GeoPoint): Boolean {
        if (!camera.hasTrustedRoadProfile) return false
        val shape = RoadShape.from(camera) ?: return false
        val lateral = shape.lateralOffset(at) ?: return false
        return lateral > offRoadLimit(camera)
    }

    fun startedPast(
        camera: Camera,
        closest: Double,
        at: GeoPoint,
        courseDeg: Double,
        speedKmh: Double,
        lagSeconds: Double?,
    ): Boolean {
        val sec = if (lagSeconds != null && lagSeconds > 0.0) {
            min(lagSeconds, AppConfig.PASS_STARTED_PAST_MAX_LAG_SECONDS)
        } else {
            AppConfig.PASS_STARTED_PAST_FIRST_LAG_SECONDS
        }
        val limit = max(AppConfig.PASS_STARTED_PAST_METERS, (speedKmh / 3.6) * sec)
        return closest > limit && RoadCorridor.fix(at, courseDeg, camera.coordinate).along < -limit
    }

    fun axisDeviation(camera: Camera, at: GeoPoint, courseDeg: Double, accuracy: Double): Double? {
        if (courseDeg < 0.0 || accuracy > AppConfig.COURSE_PROOF_MAX_ACCURACY_METERS || !camera.profileMayMute) {
            return null
        }
        val axis = RoadShape.from(camera)?.axis(at) ?: camera.axis?.toDouble() ?: return null
        return GeoMath.axisDifference(courseDeg, axis)
    }

    fun isProvenCrossing(deviations: List<Double>): Boolean {
        if (deviations.isEmpty()) return false
        val sorted = deviations.sorted()
        val mid = sorted.size / 2
        val median = if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
        return median > AppConfig.PASS_CROSSING_MIN_ANGLE
    }

    fun ownRoadOffset(camera: Camera, at: GeoPoint): Double? {
        if (!camera.hasTrustedRoadProfile || camera.needsReview == true) return null
        RoadShape.from(camera)?.let { shape ->
            shape.lateralOffset(at)?.let { return it }
            shape.extendedEndOffset(at)?.let { return it }
        }
        val axis = camera.axis?.toDouble() ?: return null
        return lineOffset(at, camera.coordinate, axis)
    }

    fun lineOffset(coordinate: GeoPoint, through: GeoPoint, bearingDeg: Double): Double {
        val metersPerLon = GeoMath.METERS_PER_DEGREE_LAT * cos(through.lat * PI / 180.0)
        val x = (coordinate.lon - through.lon) * metersPerLon
        val y = (coordinate.lat - through.lat) * GeoMath.METERS_PER_DEGREE_LAT
        val angle = bearingDeg * PI / 180.0
        return abs(x * cos(angle) - y * sin(angle))
    }

    fun reapproachLimit(camera: Camera): Double =
        if (camera.sidesAreProven) {
            offRoadLimit(camera)
        } else {
            max(offRoadLimit(camera), AppConfig.REAPPROACH_UNPROVEN_METERS)
        }
}
