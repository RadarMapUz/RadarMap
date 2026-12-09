package uz.radarmap.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.floor

/** Стрелка полосы движения из словаря OSRM / `LaneOverlay`. */
enum class LaneArrow {
    STRAIGHT, LEFT, SLIGHT_LEFT, SHARP_LEFT, RIGHT, SLIGHT_RIGHT, SHARP_RIGHT, UTURN;

    companion object {
        fun fromOsrm(raw: String): LaneArrow? = when (raw.trim().lowercase()) {
            "straight", "through", "none" -> STRAIGHT
            "left" -> LEFT
            "slight left", "slight_left" -> SLIGHT_LEFT
            "sharp left", "sharp_left" -> SHARP_LEFT
            "right" -> RIGHT
            "slight right", "slight_right" -> SLIGHT_RIGHT
            "sharp right", "sharp_right" -> SHARP_RIGHT
            "uturn", "reverse" -> UTURN
            else -> null
        }
    }
}

data class LaneHint(
    val arrows: List<LaneArrow>,
    val isValid: Boolean,
)

enum class TurnSide { LEFT, RIGHT }

enum class ManeuverKind {
    STRAIGHT, LEFT, SLIGHT_LEFT, SHARP_LEFT, RIGHT, SLIGHT_RIGHT, SHARP_RIGHT, UTURN, ROUNDABOUT, ARRIVE;

    val side: TurnSide?
        get() = when (this) {
            LEFT, SLIGHT_LEFT, SHARP_LEFT -> TurnSide.LEFT
            RIGHT, SLIGHT_RIGHT, SHARP_RIGHT -> TurnSide.RIGHT
            else -> null
        }

    companion object {
        fun fromOsrm(type: String?, modifier: String?): ManeuverKind {
            val t = type?.lowercase().orEmpty()
            val m = modifier?.lowercase().orEmpty()
            if (t == "arrive") return ARRIVE
            if (t == "roundabout" || t == "rotary" || t == "roundabout turn") return ROUNDABOUT
            return when (m) {
                "left" -> LEFT
                "slight left" -> SLIGHT_LEFT
                "sharp left" -> SHARP_LEFT
                "right" -> RIGHT
                "slight right" -> SLIGHT_RIGHT
                "sharp right" -> SHARP_RIGHT
                "uturn" -> UTURN
                else -> STRAIGHT
            }
        }
    }
}

/**
 * Подписанный слой полос (`LaneOverlay.swift`): закрывает перекрёстки, где OSRM не вернул `turn:lanes`.
 */
class LaneOverlay(
    val junctions: List<Junction>,
    val dropped: Int = 0,
    val generated: Long? = null,
) {
    data class Junction(
        val id: String,
        val lat: Double,
        val lon: Double,
        val bearing: Double,
        val tolerance: Double,
        val lanes: List<List<LaneArrow>>,
    )

    sealed interface DecodeResult {
        data class Success(val overlay: LaneOverlay) : DecodeResult
        data class Failure(val reason: Reason) : DecodeResult
    }

    enum class Reason { JSON, FORMAT, TOO_MANY }

    private val grid: Map<Long, IntArray>

    init {
        val tmp = HashMap<Long, ArrayList<Int>>(junctions.size)
        for (i in junctions.indices) {
            val j = junctions[i]
            val key = cellKey(cell(j.lat), cell(j.lon))
            tmp.getOrPut(key) { ArrayList() }.add(i)
        }
        val frozen = HashMap<Long, IntArray>(tmp.size)
        for ((k, v) in tmp) frozen[k] = v.toIntArray()
        grid = frozen
    }

    val count: Int get() = junctions.size

    fun junctionAt(coordinate: GeoPoint, approachBearing: Double): Junction? {
        if (!approachBearing.isFinite() || approachBearing < 0.0) return null
        val row = cell(coordinate.lat)
        val col = cell(coordinate.lon)
        var bestIdx = -1
        var bestDist = Double.MAX_VALUE
        var bestDelta = Double.MAX_VALUE

        for (dr in -1..1) {
            for (dc in -1..1) {
                val bucket = grid[cellKey(row + dr, col + dc)] ?: continue
                for (idx in bucket) {
                    val j = junctions[idx]
                    val dist = GeoMath.fastDistance(coordinate.lat, coordinate.lon, j.lat, j.lon)
                    if (dist > AppConfig.LANE_OVERLAY_MATCH_METERS) continue
                    val delta = GeoMath.angleDifference(j.bearing, approachBearing)
                    if (delta > j.tolerance) continue
                    if (dist < bestDist || (dist == bestDist && delta < bestDelta)) {
                        bestIdx = idx
                        bestDist = dist
                        bestDelta = delta
                    }
                }
            }
        }
        return if (bestIdx >= 0) junctions[bestIdx] else null
    }

    fun lanesAt(coordinate: GeoPoint, approachBearing: Double, maneuver: ManeuverKind?): List<LaneHint>? {
        val j = junctionAt(coordinate, approachBearing) ?: return null
        return hints(j.lanes, maneuver)
    }

    companion object {
        private fun cell(deg: Double): Int = floor(deg / AppConfig.LANE_OVERLAY_GRID_DEGREES).toInt()
        private fun cellKey(row: Int, col: Int): Long = (row.toLong() shl 32) or (col.toLong() and 0xFFFF_FFFFL)

        fun hints(lanes: List<List<LaneArrow>>, maneuver: ManeuverKind?): List<LaneHint>? {
            if (lanes.isEmpty()) return null
            val valid: List<Boolean> = when (maneuver) {
                null, ManeuverKind.STRAIGHT -> lanes.map { LaneArrow.STRAIGHT in it }
                ManeuverKind.UTURN -> {
                    if (lanes.any { LaneArrow.UTURN in it }) {
                        lanes.map { LaneArrow.UTURN in it }
                    } else {
                        val leftmost = LaneArrow.LEFT in lanes[0] || LaneArrow.SHARP_LEFT in lanes[0]
                        lanes.indices.map { it == 0 && leftmost }
                    }
                }
                ManeuverKind.ROUNDABOUT, ManeuverKind.ARRIVE -> return null
                else -> {
                    val exact = exactArrow(maneuver)
                    val side = if (maneuver.side == TurnSide.LEFT) {
                        setOf(LaneArrow.LEFT, LaneArrow.SLIGHT_LEFT, LaneArrow.SHARP_LEFT)
                    } else {
                        setOf(LaneArrow.RIGHT, LaneArrow.SLIGHT_RIGHT, LaneArrow.SHARP_RIGHT)
                    }
                    if (exact != null && lanes.any { exact in it }) {
                        lanes.map { exact in it }
                    } else {
                        lanes.map { lane -> lane.any { it in side } }
                    }
                }
            }
            if (!valid.any { it }) return null
            return lanes.zip(valid) { arrows, ok -> LaneHint(arrows, ok) }
        }

        private fun exactArrow(kind: ManeuverKind): LaneArrow? = when (kind) {
            ManeuverKind.LEFT -> LaneArrow.LEFT
            ManeuverKind.SLIGHT_LEFT -> LaneArrow.SLIGHT_LEFT
            ManeuverKind.SHARP_LEFT -> LaneArrow.SHARP_LEFT
            ManeuverKind.RIGHT -> LaneArrow.RIGHT
            ManeuverKind.SLIGHT_RIGHT -> LaneArrow.SLIGHT_RIGHT
            ManeuverKind.SHARP_RIGHT -> LaneArrow.SHARP_RIGHT
            ManeuverKind.STRAIGHT -> LaneArrow.STRAIGHT
            ManeuverKind.UTURN -> LaneArrow.UTURN
            ManeuverKind.ROUNDABOUT, ManeuverKind.ARRIVE -> null
        }

        fun decode(data: ByteArray): DecodeResult {
            val root = try {
                Json.parseToJsonElement(data.toString(Charsets.UTF_8)) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return DecodeResult.Failure(Reason.JSON)

            val v = (root["v"] as? JsonPrimitive)?.intOrNull ?: return DecodeResult.Failure(Reason.JSON)
            if (v != LanesManifest.DATA_FORMAT) return DecodeResult.Failure(Reason.FORMAT)
            val generated = (root["generated"] as? JsonPrimitive)?.doubleOrNull?.toLong()
            val rawList = root["junctions"] as? JsonArray ?: return DecodeResult.Failure(Reason.JSON)
            if (rawList.size > AppConfig.LANE_OVERLAY_MAX_JUNCTIONS) return DecodeResult.Failure(Reason.TOO_MANY)

            val out = ArrayList<Junction>(rawList.size)
            for (elem in rawList) {
                val obj = elem as? JsonObject ?: continue
                val j = parseJunction(obj) ?: continue
                out.add(j)
            }
            return DecodeResult.Success(LaneOverlay(out, dropped = rawList.size - out.size, generated = generated))
        }

        private fun parseJunction(obj: JsonObject): Junction? {
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() } ?: return null
            val lat = (obj["lat"] as? JsonPrimitive)?.doubleOrNull ?: return null
            val lon = (obj["lon"] as? JsonPrimitive)?.doubleOrNull ?: return null
            val bearing = (obj["bearing"] as? JsonPrimitive)?.doubleOrNull ?: return null
            val tol = (obj["tolerance"] as? JsonPrimitive)?.doubleOrNull ?: AppConfig.LANE_OVERLAY_DEFAULT_TOLERANCE
            val rawLanes = obj["lanes"] as? JsonArray ?: return null

            if (!lat.isFinite() || !lon.isFinite() || !AppConfig.isInsideUzbekistan(lat, lon)) return null
            if (!bearing.isFinite() || bearing < 0.0 || bearing >= 360.0) return null
            if (!tol.isFinite() || tol <= 0.0 || tol > AppConfig.LANE_OVERLAY_MAX_TOLERANCE) return null
            if (rawLanes.size !in 1..AppConfig.LANE_OVERLAY_MAX_LANES) return null

            val lanes = ArrayList<List<LaneArrow>>(rawLanes.size)
            for (laneEl in rawLanes) {
                val str = (laneEl as? JsonPrimitive)?.contentOrNull ?: return null
                val parts = str.split(';')
                if (parts.isEmpty()) return null
                val arrows = ArrayList<LaneArrow>(parts.size)
                for (part in parts) {
                    val arrow = LaneArrow.fromOsrm(part) ?: return null
                    arrows.add(arrow)
                }
                lanes.add(arrows)
            }
            return Junction(id, lat, lon, bearing, tol, lanes)
        }
    }
}
