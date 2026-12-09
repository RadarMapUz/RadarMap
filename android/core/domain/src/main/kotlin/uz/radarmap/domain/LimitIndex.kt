package uz.radarmap.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Индекс скоростных лимитов OSM (зеркало `LimitIndex` в `SpeedLimitService.swift`).
 * Плоский буфер точек `MercatorPoint` + 0.01° сетка + AABB отсечение + штраф класса дороги.
 */
class LimitIndex private constructor(
    val segments: List<Segment>,
    private val pointsX: DoubleArray,
    private val pointsY: DoubleArray,
    private val grid: Map<Int, IntArray>,
) {
    data class Segment(
        val limit: Int,
        val cls: RoadClass,
        val start: Int,
        val count: Int,
        val minX: Double,
        val minY: Double,
        val maxX: Double,
        val maxY: Double,
    ) {
        fun mayReach(px: Double, py: Double, reach: Double): Boolean =
            px >= minX - reach && px <= maxX + reach && py >= minY - reach && py <= maxY + reach
    }

    data class RoadHit(
        val limit: Int,
        val cls: RoadClass = RoadClass.UNKNOWN,
        val coordinate: GeoPoint,
        val bearingDegrees: Double,
        val distanceMeters: Double,
    )

    val segmentCount: Int get() = segments.size

    /** Лимит дороги в точке с учётом курса (±40°, обе стороны, радиус 35 м). */
    fun match(coordinate: GeoPoint, courseDegrees: Double): Int? =
        matchHit(coordinate, courseDegrees)?.limit

    fun matchHit(coordinate: GeoPoint, courseDegrees: Double): RoadHit? =
        nearestRoad(
            coordinate = coordinate,
            withinMeters = 35.0,
            prefersMajorRoads = true,
        ) { dx, dy ->
            val segBrg = ((atan2(dx, -dy) * 180.0 / PI) + 360.0) % 360.0
            var diff = abs(segBrg - courseDegrees) % 360.0
            if (diff > 180.0) diff = 360.0 - diff
            min(diff, 180.0 - diff) <= 40.0
        }

    /** Лимит ближайшей дороги без курса (карточка камеры, радиус 45 м). */
    fun limitNear(coordinate: GeoPoint): Int? =
        nearestRoad(coordinate = coordinate, withinMeters = 45.0, prefersMajorRoads = false) { _, _ -> true }?.limit

    private fun candidates(coordinate: GeoPoint): Set<Int> {
        val found = HashSet<Int>()
        for (dLat in -1..1) {
            for (dLon in -1..1) {
                val key = cellKey(coordinate.lat + dLat * 0.01, coordinate.lon + dLon * 0.01)
                val bucket = grid[key] ?: continue
                for (idx in bucket) found.add(idx)
            }
        }
        return found
    }

    private inline fun nearestRoad(
        coordinate: GeoPoint,
        withinMeters: Double,
        prefersMajorRoads: Boolean,
        accepts: (dx: Double, dy: Double) -> Boolean,
    ): RoadHit? {
        val cand = candidates(coordinate)
        if (cand.isEmpty()) return null
        val p = MercatorPoint.from(coordinate)
        val unit = MercatorPoint.pointsPerMeterAtLatitude(coordinate.lat)
        val reach = withinMeters * unit
        val reachSq = reach * reach

        var bestScore = Double.MAX_VALUE
        var bestLimit = 0
        var bestCls = RoadClass.UNKNOWN
        var bestX = 0.0
        var bestY = 0.0
        var bestDx = 0.0
        var bestDy = 0.0
        var bestDist = 0.0
        var foundAny = false

        for (idx in cand) {
            val seg = segments[idx]
            if (!seg.mayReach(p.x, p.y, reach)) continue
            if (prefersMajorRoads && seg.cls == RoadClass.PEDESTRIAN) continue

            var localSq = reachSq
            var lx = 0.0
            var ly = 0.0
            var ldx = 0.0
            var ldy = 0.0
            var foundLocal = false

            val end = seg.start + seg.count - 1
            for (i in seg.start until end) {
                val ax = pointsX[i]
                val ay = pointsY[i]
                val dx = pointsX[i + 1] - ax
                val dy = pointsY[i + 1] - ay
                val len2 = dx * dx + dy * dy
                if (len2 <= 0.0) continue
                val t = (((p.x - ax) * dx + (p.y - ay) * dy) / len2).coerceIn(0.0, 1.0)
                val cx = ax + t * dx
                val cy = ay + t * dy
                val ox = cx - p.x
                val oy = cy - p.y
                val sq = ox * ox + oy * oy
                if (sq >= localSq) continue
                if (!accepts(dx, dy)) continue
                localSq = sq
                lx = cx
                ly = cy
                ldx = dx
                ldy = dy
                foundLocal = true
            }
            if (!foundLocal) continue
            val dist = sqrt(localSq)
            val score = dist + if (prefersMajorRoads) classPenalty(seg.cls) * unit else 0.0
            if (score >= bestScore) continue
            bestScore = score
            bestLimit = seg.limit
            bestCls = seg.cls
            bestX = lx
            bestY = ly
            bestDx = ldx
            bestDy = ldy
            bestDist = dist
            foundAny = true
        }
        if (!foundAny) return null
        val coord = MercatorPoint(bestX, bestY).toGeoPoint()
        val brg = ((atan2(bestDx, -bestDy) * 180.0 / PI) + 360.0) % 360.0
        return RoadHit(
            limit = bestLimit,
            cls = bestCls,
            coordinate = coord,
            bearingDegrees = brg,
            distanceMeters = bestDist * MercatorPoint.metersPerPointAtLatitude(coord.lat),
        )
    }

    companion object {
        private fun cellKey(lat: Double, lon: Double): Int =
            ((lat + 90.0) * 100.0).toInt() * 40_000 + ((lon + 180.0) * 100.0).toInt()

        private fun classPenalty(cls: RoadClass): Double = when (cls) {
            RoadClass.MOTORWAY, RoadClass.TRUNK, RoadClass.PRIMARY, RoadClass.SECONDARY, RoadClass.UNKNOWN -> 0.0
            RoadClass.TERTIARY, RoadClass.RESIDENTIAL -> AppConfig.LIMIT_MINOR_ROAD_PENALTY_METERS
            RoadClass.SERVICE, RoadClass.PEDESTRIAN -> AppConfig.LIMIT_SERVICE_ROAD_PENALTY_METERS
        }

        /** Разбирает `speed_limits.json` формата 1 (`[limit, flat]`) и формата 2 (`[limit, cls, flat]`). */
        fun build(data: ByteArray): LimitIndex? {
            val root = try {
                Json.parseToJsonElement(data.toString(Charsets.UTF_8)) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null
            val rawSegs = root["segments"] as? JsonArray ?: return null

            val segments = ArrayList<Segment>(rawSegs.size)
            val xs = ArrayList<Double>(rawSegs.size * 8)
            val ys = ArrayList<Double>(rawSegs.size * 8)
            val tmpGrid = HashMap<Int, ArrayList<Int>>()

            for (elem in rawSegs) {
                val arr = elem as? JsonArray ?: continue
                if (arr.size != 2 && arr.size != 3) continue
                val limitNum = (arr[0] as? JsonPrimitive)?.doubleOrNull ?: continue
                if (abs(limitNum) >= 1000.0) continue
                val limit = limitNum.toInt()
                if (limit !in AppConfig.PLAUSIBLE_SPEED_LIMIT_MIN..AppConfig.PLAUSIBLE_SPEED_LIMIT_MAX) continue

                val cls = if (arr.size == 3) {
                    val code = (arr[1] as? JsonPrimitive)?.doubleOrNull ?: 0.0
                    RoadClass.fromCode(if (abs(code) < 1000.0) code.toInt() else 0)
                } else {
                    RoadClass.UNKNOWN
                }
                val flat = arr[arr.size - 1] as? JsonArray ?: continue
                if (flat.size < 4 || flat.size % 2 != 0) continue

                var validGeom = true
                val coords = DoubleArray(flat.size)
                for (i in 0 until flat.size) {
                    val v = (flat[i] as? JsonPrimitive)?.doubleOrNull
                    if (v == null || !v.isFinite()) {
                        validGeom = false
                        break
                    }
                    coords[i] = v
                }
                if (!validGeom) continue
                var i = 0
                while (i < coords.size) {
                    if (abs(coords[i]) > 90.0 || abs(coords[i + 1]) > 180.0) {
                        validGeom = false
                        break
                    }
                    i += 2
                }
                if (!validGeom) continue

                val start = xs.size
                val segIdx = segments.size
                val cells = HashSet<Int>()
                var minX = Double.MAX_VALUE
                var minY = Double.MAX_VALUE
                var maxX = -Double.MAX_VALUE
                var maxY = -Double.MAX_VALUE
                var prevLat = Double.NaN
                var prevLon = Double.NaN

                i = 0
                while (i < coords.size) {
                    val lat = coords[i]
                    val lon = coords[i + 1]
                    val mp = MercatorPoint.from(lat, lon)
                    xs.add(mp.x)
                    ys.add(mp.y)
                    if (mp.x < minX) minX = mp.x
                    if (mp.x > maxX) maxX = mp.x
                    if (mp.y < minY) minY = mp.y
                    if (mp.y > maxY) maxY = mp.y
                    cells.add(cellKey(lat, lon))
                    if (!prevLat.isNaN()) {
                        val steps = (max(abs(lat - prevLat), abs(lon - prevLon)) / 0.005).toInt()
                        if (steps > 1) {
                            for (s in 1 until steps) {
                                val f = s.toDouble() / steps
                                cells.add(cellKey(prevLat + (lat - prevLat) * f, prevLon + (lon - prevLon) * f))
                            }
                        }
                    }
                    prevLat = lat
                    prevLon = lon
                    i += 2
                }
                segments.add(Segment(limit, cls, start, xs.size - start, minX, minY, maxX, maxY))
                for (c in cells) tmpGrid.getOrPut(c) { ArrayList() }.add(segIdx)
            }
            if (segments.isEmpty()) return null
            val px = DoubleArray(xs.size) { xs[it] }
            val py = DoubleArray(ys.size) { ys[it] }
            val frozen = HashMap<Int, IntArray>(tmpGrid.size)
            for ((k, v) in tmpGrid) frozen[k] = v.toIntArray()
            return LimitIndex(segments, px, py, frozen)
        }
    }
}
