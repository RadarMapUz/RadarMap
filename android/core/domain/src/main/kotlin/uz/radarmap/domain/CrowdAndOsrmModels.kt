package uz.radarmap.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

// --- Краудсорсинг: /api/mobile, /api/road, /api/cng ---

@Serializable
data class MobileReportsResponse(
    val reports: List<MobileReportDto> = emptyList(),
)

@Serializable
data class MobileReportDto(
    val id: Int,
    val lat: Double,
    val lon: Double,
    val created: Long = 0L,
    val expires: Long = 0L,
    val up: Int = 0,
    val down: Int = 0,
    val type: String = "radar",
    val confirmed: Boolean = true,
    val course: Double? = null,
    @SerialName("last_confirmed") val lastConfirmed: Long? = null,
    val trust: Int? = null,
    val doubted: Int = 0,
    val confirmers: Int = 0,
) {
    fun toCamera(clockSkewSeconds: Long = 0L): Camera {
        val rawType = when (type) {
            "tripod" -> "Тренога"
            "post" -> "Пост ДПС"
            "accident" -> "ДТП"
            else -> "Передвижной радар"
        }
        return Camera(
            id = (AppConfig.MOBILE_CAMERA_ID_OFFSET + id).toInt(),
            region = "",
            city = "",
            location = "",
            lat = lat,
            lon = lon,
            type = rawType,
            dir = course?.takeIf { it.isFinite() && it >= 0.0 }?.roundToInt()?.rem(360),
            mobileConfirmed = confirmed,
            mobileExpiresEpochSec = if (expires > 0L) expires - clockSkewSeconds else null,
            mobileFresh = TripodFreshnessInfo(
                confirmedEpochSec = lastConfirmed?.takeIf { it > 0L }?.let { it - clockSkewSeconds },
                createdEpochSec = if (created > 0L) created - clockSkewSeconds else null,
                trust = trust,
                doubted = doubted,
                confirmed = confirmed,
            ),
        )
    }
}

@Serializable
data class RoadEvent(
    val id: Int,
    val lat: Double,
    val lon: Double,
    val type: String, // "closure" | "roadwork"
    val confirmed: Boolean = false,
    val confirmers: Int = 0,
    val course: Double? = null,
    val expiresEpochSec: Long = 0L,
) {
    val coordinate: GeoPoint get() = GeoPoint(lat, lon)
    val avoidsRouting: Boolean get() = type == "closure" && confirmers >= 2
}

@Serializable
data class CngStationsResponse(
    val stations: List<CngStationDto> = emptyList(),
)

@Serializable
data class CngStationDto(
    val lat: Double,
    val lon: Double,
    val status: String? = null, // "gas" | "nogas" | null
    @SerialName("status_age") val statusAge: Int? = null,
    val queue: Int? = null,     // 15 | 30 | 60 | null
    @SerialName("queue_age") val queueAge: Int? = null,
    val confirmed: Boolean = false,
)

@Serializable
data class ReportSubmitResponse(
    val id: Int = 0,
    val merged: Boolean = false,
    val amended: Boolean = false,
    val own: Boolean = false,
    val confirmed: Boolean = false,
    val replay: Boolean = false,
)

@Serializable
data class VoteResponse(
    val ok: Boolean = false,
    val up: Int = 0,
    val down: Int = 0,
    val active: Boolean = true,
)

// --- Пробки и Погода ---

@Serializable
data class TrafficEdge(
    val lat1: Double,
    val lon1: Double,
    val lat2: Double,
    val lon2: Double,
    val level: Int, // 1=slow, 2=jam, 3=stand (or 0=free)
    val speedKmh: Double,
    val modelKmh: Double,
)

data class TrafficSnapshot(
    val generatedEpochSec: Long,
    val edges: List<TrafficEdge>,
)

@Serializable
data class TripodHotspotsFile(
    val version: Int = 1,
    val spots: List<TripodHotspot> = emptyList(),
)

@Serializable
data class TripodHotspot(
    val lat: Double,
    val lon: Double,
    val n: Int = 0,
    val days: Int = 0,
    val peak: Int = -1, // 0..3 Tashkent 6h quarters, -1 = all day
    val src: Int = 0,
    val pdays: Int = 0,
) {
    val coordinate: GeoPoint get() = GeoPoint(lat, lon)
    val isStrongHabit: Boolean get() = src >= 3 && pdays >= 3 && peak in 0..3
}

@Serializable
data class RoadWeatherFeed(
    val v: Int = 1,
    val generated: Long = 0L,
    val points: List<Point> = emptyList(),
) {
    @Serializable
    data class Point(
        val id: String,
        val group: String = "",
        val kind: String = "",
        val lat: Double,
        val lon: Double,
        val r: Double = 0.0,
        val name: Map<String, String> = emptyMap(),
        val where: Map<String, String> = emptyMap(),
        val hazards: List<Hazard> = emptyList(),
    )

    @Serializable
    data class Hazard(
        val k: String, // "ice" | "snow" | "fog" | "wind"
        val from: Long = 0L,
        val to: Long = 0L,
    )
}

@Serializable
data class WeatherTodayFeed(
    val v: Int = 1,
    val gen: Long = 0L,
    val points: List<Point> = emptyList(),
) {
    @Serializable
    data class Point(
        val id: String,
        @SerialName("name_ru") val nameRu: String = "",
        @SerialName("name_uz") val nameUz: String = "",
        val lat: Double,
        val lon: Double,
        val now: Current? = null,
        val today: DayRange? = null,
        val hazards: List<Hazard> = emptyList(),
    )

    @Serializable
    data class Current(val code: Int = 0, val t: Double = 0.0)

    @Serializable
    data class DayRange(val tmin: Double = 0.0, val tmax: Double = 0.0)

    @Serializable
    data class Hazard(
        val k: String,
        val lvl: Int = 1,
        val from: Long = 0L,
        val to: Long = 0L,
        val vis: Double? = null,
        val gust: Double? = null,
        val t: Double? = null,
        val src: String? = null,
    )
}

// --- OSRM Routing ---

object OsrmQuery {
    data class ViaPoint(val point: GeoPoint, val bearing: Int)

    fun buildParams(
        alternatives: Boolean,
        headingDeg: Double?,
        waypoints: Int,
        legacy: Boolean = false,
    ): List<Pair<String, String>> {
        val count = maxOf(waypoints, 2)
        val out = mutableListOf(
            "overview" to "full",
            "geometries" to "geojson",
            "alternatives" to if (!alternatives) "false" else if (legacy) "true" else AppConfig.OSRM_ALTERNATIVES.toString(),
            "steps" to "true",
        )
        if (headingDeg != null && headingDeg.isFinite() && headingDeg >= 0.0 && waypoints >= 2) {
            val deg = headingDeg.roundToInt() % 360
            val rest = List(count - 1) { "" }
            out.add("bearings" to (listOf("$deg,${AppConfig.REROUTE_BEARING_RANGE_DEGREES}") + rest).joinToString(";"))
            out.add("radiuses" to (listOf("${AppConfig.REROUTE_BEARING_RADIUS_METERS}") + List(count - 1) { "unlimited" }).joinToString(";"))
        }
        approaches(count, passThrough = 0, legacy = legacy)?.let { out.add("approaches" to it) }
        if (!legacy) out.add("annotations" to "duration,distance")
        return out
    }

    fun buildViaParams(headingDeg: Double?, via: List<ViaPoint>, legacy: Boolean = false): List<Pair<String, String>> {
        val count = via.size + 2
        val bStart = if (headingDeg != null && headingDeg.isFinite() && headingDeg >= 0.0) {
            "${headingDeg.roundToInt() % 360},${AppConfig.REROUTE_BEARING_RANGE_DEGREES}"
        } else {
            ""
        }
        val rStart = if (headingDeg != null && headingDeg.isFinite() && headingDeg >= 0.0) {
            "${AppConfig.REROUTE_BEARING_RADIUS_METERS}"
        } else {
            "unlimited"
        }
        val bearings = listOf(bStart) + via.map { "${it.bearing},${AppConfig.MY_ROAD_VIA_BEARING_RANGE}" } + listOf("")
        val radiuses = listOf(rStart) + via.map { "${AppConfig.MY_ROAD_VIA_RADIUS_METERS}" } + listOf("unlimited")
        val out = mutableListOf(
            "overview" to "full",
            "geometries" to "geojson",
            "alternatives" to "false",
            "steps" to "true",
            "continue_straight" to "true",
            "waypoints" to "0;${count - 1}",
            "bearings" to bearings.joinToString(";"),
            "radiuses" to radiuses.joinToString(";"),
        )
        approaches(count, passThrough = via.size, legacy = legacy)?.let { out.add("approaches" to it) }
        if (!legacy) out.add("annotations" to "duration,distance")
        return out
    }

    fun retriesLegacy(statusCode: Int): Boolean = statusCode in 400..499

    private fun approaches(count: Int, passThrough: Int, legacy: Boolean): String? {
        if (legacy || !AppConfig.OSRM_ARRIVE_CURB_SIDE || count < 2) return null
        val middle = maxOf(0, count - 2)
        val stops = maxOf(0, middle - passThrough)
        val parts = buildList {
            add("unrestricted")
            repeat(stops) { add("curb") }
            repeat(middle - stops) { add("unrestricted") }
            add("curb")
        }
        return parts.joinToString(";")
    }
}

@Serializable
data class OsrmRouteResponse(
    val code: String = "",
    val routes: List<OsrmRouteDto> = emptyList(),
)

@Serializable
data class OsrmRouteDto(
    val distance: Double = 0.0,
    val duration: Double = 0.0,
    val geometry: OsrmGeometryDto? = null,
    val legs: List<OsrmLegDto> = emptyList(),
)

@Serializable
data class OsrmGeometryDto(
    val type: String = "LineString",
    val coordinates: List<List<Double>> = emptyList(),
)

@Serializable
data class OsrmLegDto(
    val distance: Double = 0.0,
    val duration: Double = 0.0,
    val steps: List<OsrmStepDto> = emptyList(),
    val annotation: OsrmAnnotationDto? = null,
)

@Serializable
data class OsrmAnnotationDto(
    val duration: List<Double> = emptyList(),
    val distance: List<Double> = emptyList(),
)

@Serializable
data class OsrmStepDto(
    val distance: Double = 0.0,
    val duration: Double = 0.0,
    val name: String = "",
    val maneuver: OsrmManeuverDto? = null,
    val intersections: List<OsrmIntersectionDto> = emptyList(),
)

@Serializable
data class OsrmManeuverDto(
    val type: String = "",
    val modifier: String? = null,
    val location: List<Double> = emptyList(),
    @SerialName("bearing_before") val bearingBefore: Double = 0.0,
    @SerialName("bearing_after") val bearingAfter: Double = 0.0,
    val exit: Int? = null,
)

@Serializable
data class OsrmIntersectionDto(
    val location: List<Double> = emptyList(),
    val lanes: List<OsrmLaneDto> = emptyList(),
)

@Serializable
data class OsrmLaneDto(
    val indications: List<String> = emptyList(),
    val valid: Boolean = false,
)

// --- ETA & Семья ---

@Serializable
data class FamilyRecipient(
    val id: String,
    val name: String,
    val emoji: String = "❤️",
    val everyTrip: Boolean = false,
    val enabled: Boolean = true,
)
