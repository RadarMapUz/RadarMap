package uz.radarmap.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import uz.radarmap.domain.AppConfig
import uz.radarmap.domain.GeoMath
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.LaneArrow
import uz.radarmap.domain.LaneHint
import uz.radarmap.domain.ManeuverKind
import uz.radarmap.domain.OfflineRouteGraph
import uz.radarmap.domain.OsrmQuery
import uz.radarmap.domain.OsrmRouteDto
import uz.radarmap.domain.OsrmRouteResponse
import java.util.Locale

data class RouteStep(
    val distanceMeters: Double,
    val durationSeconds: Double,
    val streetName: String,
    val maneuverKind: ManeuverKind,
    val location: GeoPoint,
    val bearingBefore: Double,
    val bearingAfter: Double,
    val roundaboutExit: Int? = null,
    val lanes: List<LaneHint> = emptyList(),
    val distanceAlongMeters: Double = 0.0,
)

data class RouteOption(
    val id: String,
    val points: List<GeoPoint>,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val steps: List<RouteStep>,
    val isOffline: Boolean = false,
)

sealed interface RouteFetchResult {
    data class Success(val options: List<RouteOption>) : RouteFetchResult
    data object NoRoute : RouteFetchResult
    data class Error(val message: String) : RouteFetchResult
}

/**
 * Клиент маршрутизации OSRM (`radarmap.uz/radarmap/osrm`) с 4xx legacy-фолбэком
 * и резервным построением по оффлайн-графу `OfflineRouteGraph` (ALT A*).
 */
class RouteClient(
    private val osrmApi: ApiClient = ApiClient(baseUrl = AppConfig.OSRM_BASE_URL).withTimeouts(12, 15),
    private val offlineGraphProvider: () -> OfflineRouteGraph? = { null },
) {
    suspend fun buildRoutes(
        from: GeoPoint,
        to: GeoPoint,
        stop: GeoPoint? = null,
        headingDeg: Double? = null,
        alternatives: Boolean = true,
    ): RouteFetchResult = withContext(Dispatchers.IO) {
        val waypoints = if (stop != null) listOf(from, stop, to) else listOf(from, to)
        val coordPath = waypoints.joinToString(";") {
            String.format(Locale.US, "%.6f,%.6f", it.lon, it.lat)
        }
        val path = "route/v1/driving/$coordPath"

        val online = try {
            val firstParams = OsrmQuery.buildParams(
                alternatives = alternatives && stop == null,
                headingDeg = headingDeg,
                waypoints = waypoints.size,
                legacy = false,
            )
            val first = osrmApi.getRaw(path, firstParams)
            val answer = if (OsrmQuery.retriesLegacy(first.statusCode) && !isNoRouteBody(first.bytes)) {
                val legacyParams = OsrmQuery.buildParams(
                    alternatives = alternatives && stop == null,
                    headingDeg = headingDeg,
                    waypoints = waypoints.size,
                    legacy = true,
                )
                osrmApi.getRaw(path, legacyParams)
            } else {
                first
            }

            if (answer.statusCode !in 200..299) {
                if (isNoRouteBody(answer.bytes)) return@withContext RouteFetchResult.NoRoute
                null
            } else {
                val parsed = osrmApi.json.decodeFromString(OsrmRouteResponse.serializer(), answer.bytes.toString(Charsets.UTF_8))
                if (parsed.code == "NoRoute" || parsed.code == "NoSegment") {
                    return@withContext RouteFetchResult.NoRoute
                }
                parsed.routes.mapIndexedNotNull { idx, dto -> convertRoute(idx, dto) }
                    .takeIf { it.isNotEmpty() }
            }
        } catch (_: Exception) {
            null
        }

        if (online != null) return@withContext RouteFetchResult.Success(online)

        // Оффлайн-фолбэк по подписанному графу трасс (ALT A*)
        val graph = offlineGraphProvider()
        if (graph != null && stop == null) {
            val off = graph.route(from, to)
            if (off != null && off.points.size >= 2) {
                return@withContext RouteFetchResult.Success(
                    listOf(
                        RouteOption(
                            id = "offline-0",
                            points = off.points,
                            distanceMeters = off.distance,
                            durationSeconds = off.travelTime,
                            steps = emptyList(),
                            isOffline = true,
                        ),
                    ),
                )
            }
        }
        RouteFetchResult.Error("Маршрут недоступен")
    }

    private fun isNoRouteBody(bytes: ByteArray): Boolean {
        val obj = runCatching { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject }.getOrNull()
        val code = (obj?.get("code") as? JsonPrimitive)?.contentOrNull
        return code == "NoRoute" || code == "NoSegment"
    }

    private fun convertRoute(index: Int, dto: OsrmRouteDto): RouteOption? {
        val rawCoords = dto.geometry?.coordinates ?: return null
        val points = rawCoords.mapNotNull { pair ->
            if (pair.size >= 2) GeoPoint(pair[1], pair[0]) else null
        }
        if (points.size < 2) return null

        val steps = ArrayList<RouteStep>()
        var along = 0.0
        for (leg in dto.legs) {
            for (step in leg.steps) {
                val m = step.maneuver ?: continue
                val loc = if (m.location.size >= 2) GeoPoint(m.location[1], m.location[0]) else points.first()
                val lanes = step.intersections.firstOrNull()?.lanes?.mapNotNull { lane ->
                    val arrows = lane.indications.mapNotNull { LaneArrow.fromOsrm(it) }
                    if (arrows.isEmpty()) null else LaneHint(arrows, lane.valid)
                }.orEmpty()
                steps.add(
                    RouteStep(
                        distanceMeters = step.distance,
                        durationSeconds = step.duration,
                        streetName = step.name,
                        maneuverKind = ManeuverKind.fromOsrm(m.type, m.modifier),
                        location = loc,
                        bearingBefore = m.bearingBefore,
                        bearingAfter = m.bearingAfter,
                        roundaboutExit = m.exit,
                        lanes = lanes,
                        distanceAlongMeters = along,
                    ),
                )
                along += step.distance
            }
        }

        val totalDist = if (dto.distance > 0.0) dto.distance else polylineLength(points)
        return RouteOption(
            id = "osrm-$index",
            points = points,
            distanceMeters = totalDist,
            durationSeconds = dto.duration,
            steps = steps,
            isOffline = false,
        )
    }

    private fun polylineLength(pts: List<GeoPoint>): Double {
        var total = 0.0
        for (i in 1 until pts.size) total += GeoMath.fastDistance(pts[i - 1], pts[i])
        return total
    }
}
