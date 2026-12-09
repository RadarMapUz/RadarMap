package uz.radarmap.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Декодер дорожных тайлов (`RoadTiles.swift`, контракт `server/build_roads.py`).
 * Формат: `{"version":1|2,"roads":[[clsCode, flags, [lat0, lon0, dlat1, dlon1, ...], optionalName?], ...]}`.
 * Координаты — целые в 1e-5°, дельта-кодированные после первой точки.
 */
object RoadTiles {
    const val FORMAT_V1 = 1
    const val FORMAT_V2 = 2
    const val SCALE = 1e5

    enum class TileSet(val code: String, val loadRank: Int) {
        FAR("f", 0),
        STREETS("s", 1),
        WATER("w", 2),
        GREEN("g", 3),
        RAIL("r", 4),
        BLOCKS("b", 5),
        POINTS_FAR("q", 6),
        PLACES("n", 7),
        POINTS("p", 8),
        YARDS("y", 9),
        SURFACE("d", 10),
        SIDEWALKS("t", 11),
        HOUSES("h", 12),
    }

    fun setKey(tile: String, set: TileSet): String = "${tile}_${set.code}"

    fun fileName(key: String, version: Int): String =
        if (version >= FORMAT_V2) "road2_$key.json" else "tile_$key.json"

    fun tileKey(lat: Double, lon: Double, tileDegrees: Double): String {
        val latIdx = floor((lat + 90.0) / tileDegrees).toInt()
        val lonIdx = floor((lon + 180.0) / tileDegrees).toInt()
        return "${latIdx}_${lonIdx}"
    }

    fun stepsForRadius(meters: Double, tileDegrees: Double, lat: Double, limit: Int = 4): Int {
        val metersPerLon = GeoMath.METERS_PER_DEGREE_LAT * max(0.2, cos(lat * PI / 180.0))
        val side = tileDegrees * min(GeoMath.METERS_PER_DEGREE_LAT, metersPerLon)
        if (side <= 0.0) return 1
        return ceil(meters / side).toInt().coerceIn(1, limit)
    }

    /** Кольцами от центра наружу — сначала качается тайл под машиной. */
    fun coverage(center: GeoPoint, tileDegrees: Double, steps: Int): List<String> {
        val s = max(0, steps)
        val keys = ArrayList<String>((2 * s + 1) * (2 * s + 1))
        for (ring in 0..s) {
            for (dLat in -ring..ring) {
                for (dLon in -ring..ring) {
                    if (max(abs(dLat), abs(dLon)) != ring) continue
                    keys.add(tileKey(center.lat + dLat * tileDegrees, center.lon + dLon * tileDegrees, tileDegrees))
                }
            }
        }
        return keys
    }

    fun decodeTile(data: ByteArray, minimumCoordinates: Int = 2): List<RoadLine>? {
        val root = try {
            Json.parseToJsonElement(data.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null

        val version = (root["version"] as? JsonPrimitive)?.intOrNull ?: return null
        if (version != FORMAT_V1 && version != FORMAT_V2) return null
        val rawRoads = root["roads"] as? JsonArray ?: return null

        val out = ArrayList<RoadLine>(rawRoads.size)
        for (elem in rawRoads) {
            val arr = elem as? JsonArray ?: return null
            if (arr.size != 3 && arr.size != 4) return null
            val clsCode = (arr[0] as? JsonPrimitive)?.intOrNull ?: return null
            val flags = (arr[1] as? JsonPrimitive)?.intOrNull ?: return null
            val flat = arr[2] as? JsonArray ?: return null
            if (flat.size < 2 || flat.size % 2 != 0) return null
            if (flat.size < minimumCoordinates * 2) continue // 1-точечный огрызок после квантования

            val pts = ArrayList<GeoPoint>(flat.size / 2)
            var lat = 0
            var lon = 0
            var i = 0
            while (i < flat.size) {
                val a = (flat[i] as? JsonPrimitive)?.intOrNull ?: return null
                val b = (flat[i + 1] as? JsonPrimitive)?.intOrNull ?: return null
                if (i == 0) {
                    lat = a
                    lon = b
                } else {
                    lat += a
                    lon += b
                }
                pts.add(GeoPoint(lat / SCALE, lon / SCALE))
                i += 2
            }
            val name = if (arr.size > 3) (arr[3] as? JsonPrimitive)?.contentOrNull.orEmpty() else ""
            val isRing = (flags and 8) != 0
            out.add(
                RoadLine(
                    points = pts,
                    kind = RoadClass.fromCode(clsCode),
                    level = when {
                        (flags and 2) != 0 -> 1
                        (flags and 4) != 0 -> -1
                        else -> 0
                    },
                    isOneWay = (flags and 1) != 0 && !isRing,
                    isDetailed = true,
                    isRing = isRing,
                    name = name,
                    lanes = (flags ushr 4) and 0x0F,
                ),
            )
        }
        return out
    }
}

/** Иммутабельный сеточный индекс загруженных дорожных тайлов (0.01° ячейки). */
class TileRoadNetwork private constructor(
    val lines: List<RoadLine>,
    private val grid: Map<Int, IntArray>,
) {
    fun roadsNear(coordinate: GeoPoint, radiusMeters: Double): List<RoadLine> {
        val span = max(1, ceil(radiusMeters / 1100.0).toInt())
        val centerLat = ((coordinate.lat + 90.0) * 100.0).toInt()
        val centerLon = ((coordinate.lon + 180.0) * 100.0).toInt()

        val candidates = HashSet<Int>()
        for (latCell in (centerLat - span)..(centerLat + span)) {
            for (lonCell in (centerLon - span)..(centerLon + span)) {
                val bucket = grid[latCell * 40_000 + lonCell] ?: continue
                for (idx in bucket) candidates.add(idx)
            }
        }
        if (candidates.isEmpty()) return emptyList()

        val metersPerLon = GeoMath.METERS_PER_DEGREE_LAT * cos(coordinate.lat * PI / 180.0)
        fun dist(p: GeoPoint) = hypot(
            (p.lat - coordinate.lat) * GeoMath.METERS_PER_DEGREE_LAT,
            (p.lon - coordinate.lon) * metersPerLon,
        )

        val result = ArrayList<RoadLine>()
        for (idx in candidates) {
            val line = lines[idx]
            val first = line.points.indexOfFirst { dist(it) <= radiusMeters }
            if (first < 0) continue
            val last = line.points.indexOfLast { dist(it) <= radiusMeters }
            if (last <= first) continue
            result.add(line.copy(points = line.points.subList(first, last + 1)))
        }
        return result
    }

    private data class LineKey(
        val cls: Int,
        val count: Int,
        val ax: Int,
        val ay: Int,
        val bx: Int,
        val by: Int,
    )

    companion object {
        private fun cellKey(lat: Double, lon: Double): Int =
            ((lat + 90.0) * 100.0).toInt() * 40_000 + ((lon + 180.0) * 100.0).toInt()

        fun build(tileLines: List<List<RoadLine>>): TileRoadNetwork {
            val lines = ArrayList<RoadLine>()
            val tmpGrid = HashMap<Int, ArrayList<Int>>()
            val seen = HashSet<LineKey>()
            for (tile in tileLines) {
                for (line in tile) {
                    if (line.points.size < 2) continue
                    val first = line.points.first()
                    val last = line.points.last()
                    val key = LineKey(
                        cls = line.kind.stableCode,
                        count = line.points.size,
                        ax = (first.lat * RoadTiles.SCALE).toInt(),
                        ay = (first.lon * RoadTiles.SCALE).toInt(),
                        bx = (last.lat * RoadTiles.SCALE).toInt(),
                        by = (last.lon * RoadTiles.SCALE).toInt(),
                    )
                    if (!seen.add(key)) continue
                    val index = lines.size
                    val cells = HashSet<Int>()
                    var prev: GeoPoint? = null
                    for (pt in line.points) {
                        cells.add(cellKey(pt.lat, pt.lon))
                        if (prev != null) {
                            val steps = (max(abs(pt.lat - prev.lat), abs(pt.lon - prev.lon)) / 0.005).toInt()
                            if (steps > 1) {
                                for (s in 1 until steps) {
                                    val f = s.toDouble() / steps
                                    cells.add(cellKey(prev.lat + (pt.lat - prev.lat) * f, prev.lon + (pt.lon - prev.lon) * f))
                                }
                            }
                        }
                        prev = pt
                    }
                    lines.add(line)
                    for (cell in cells) {
                        tmpGrid.getOrPut(cell) { ArrayList() }.add(index)
                    }
                }
            }
            val frozen = HashMap<Int, IntArray>(tmpGrid.size)
            for ((k, list) in tmpGrid) frozen[k] = list.toIntArray()
            return TileRoadNetwork(lines, frozen)
        }
    }
}
