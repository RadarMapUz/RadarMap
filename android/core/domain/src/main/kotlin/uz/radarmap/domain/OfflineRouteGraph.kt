package uz.radarmap.domain

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Граф междугородних трасс для оффлайн-маршрутизации + двунаправленный ALT A* (`OfflineRouteGraph.swift` + `OfflineLandmarks.swift`).
 *
 * ВАЖНО: порядок индексации узлов (по первому появлению точки в файле графа) обязан совпадать
 * с `server/build_route_graph.py`, иначе не сойдётся FNV-1a `anchorHash` ориентиров `RMAL`.
 */
class OfflineRouteGraph private constructor(
    val lat: IntArray,
    val lon: IntArray,
    val outStart: IntArray,
    val outTo: IntArray,
    val outMeters: FloatArray,
    val outSeconds: FloatArray,
    val outCode: ByteArray,
    val outBearing: FloatArray,
    val inStart: IntArray,
    val inEdge: IntArray,
    val inFrom: IntArray,
    val degree: IntArray,
    private val grid: Map<Int, IntArray>,
    var landmarks: OfflineLandmarks? = null,
) {
    data class Arc(
        val from: Int,
        val to: Int,
        val meters: Float,
        val seconds: Float,
        val code: Byte,
    )

    data class Turn(
        val along: Double,
        val bearingBefore: Double,
        val bearingAfter: Double,
        val bearings: List<Int>,
        val entry: List<Boolean>,
        val inIndex: Int,
        val outIndex: Int,
    )

    data class Path(
        val points: List<GeoPoint>,
        val distance: Double,
        val travelTime: Double,
        val turns: List<Turn> = emptyList(),
        val expanded: Int = 0,
    )

    val nodeCount: Int get() = lat.size

    fun coordinate(id: Int): GeoPoint = GeoPoint(lat[id] / 100_000.0, lon[id] / 100_000.0)

    fun neighbors(v: Int): List<Int> {
        val out = ArrayList<Int>()
        for (e in outStart[v] until outStart[v + 1]) {
            val n = outTo[e]
            if (n !in out) out.add(n)
        }
        for (k in inStart[v] until inStart[v + 1]) {
            val n = inFrom[k]
            if (n !in out) out.add(n)
        }
        return out
    }

    fun arc(from: Int, to: Int): Int? {
        var best = -1
        for (e in outStart[from] until outStart[from + 1]) {
            if (outTo[e] == to && (best < 0 || outSeconds[e] < outSeconds[best])) {
                best = e
            }
        }
        return if (best >= 0) best else null
    }

    fun nearestNode(to: GeoPoint, maxMeters: Double): Int? {
        val row = floor((to.lat + 90.0) / 0.05).toInt()
        val col = floor((to.lon + 180.0) / 0.05).toInt()
        var bestId = -1
        var bestDist = Double.MAX_VALUE
        for (dr in -1..1) {
            for (dc in -1..1) {
                val bucket = grid[(row + dr) * 10_000 + col + dc] ?: continue
                for (id in bucket) {
                    val d = GeoMath.fastDistance(to.lat, to.lon, lat[id] / 100_000.0, lon[id] / 100_000.0)
                    if (d <= maxMeters && d < bestDist) {
                        bestDist = d
                        bestId = id
                    }
                }
            }
        }
        return if (bestId >= 0) bestId else null
    }

    fun bearing(a: Int, b: Int): Double = bearing(lat, lon, a, b)

    fun turnCost(from: Int, via: Int, to: Int): Double {
        if (from < 0 || to < 0 || degree[via] < 3) return 0.0
        if (from == to) return AppConfig.OFFLINE_UTURN_SECONDS
        return turnCost(bearing(from, via), bearing(via, to))
    }

    fun route(from: GeoPoint, to: GeoPoint, snapMeters: Double = AppConfig.OFFLINE_ROUTE_SNAP_METERS): Path? {
        val s = nearestNode(from, snapMeters) ?: return null
        val g = nearestNode(to, snapMeters) ?: return null
        val core = route(s, g) ?: return null
        val head = GeoMath.fastDistance(from, core.points.first())
        val tail = GeoMath.fastDistance(to, core.points.last())
        val slow = speedKmh(RoadClass.UNKNOWN) / 3.6
        val shiftedTurns = core.turns.map { it.copy(along = it.along + head) }
        return Path(
            points = buildList(core.points.size + 2) {
                add(from)
                addAll(core.points)
                add(to)
            },
            distance = core.distance + head + tail,
            travelTime = core.travelTime + (head + tail) / slow,
            turns = shiftedTurns,
            expanded = core.expanded,
        )
    }

    fun route(start: Int, goal: Int, turnCosts: Boolean = true): Path? {
        if (start !in 0 until nodeCount || goal !in 0 until nodeCount) return null
        if (start == goal) return Path(listOf(coordinate(start)), 0.0, 0.0)
        val lm = landmarks
        if (lm != null) {
            val pot = lm.potential(this, start, goal)
            val found = bidirectional(start, goal, turnCosts) { pot.average(it) } ?: return null
            return buildPath(found.first, turnCosts, found.second)
        }
        val goalPt = coordinate(goal)
        val fastest = speedKmh(RoadClass.MOTORWAY) / 3.6
        val found = forward(start, goal, turnCosts) { id ->
            GeoMath.fastDistance(lat[id] / 100_000.0, lon[id] / 100_000.0, goalPt.lat, goalPt.lon) / fastest
        } ?: return null
        return buildPath(found.first, turnCosts, found.second)
    }

    fun forward(start: Int, goal: Int, turnCosts: Boolean, potential: (Int) -> Double): Pair<IntArray, Int>? {
        val n = nodeCount
        val cost = DoubleArray(n) { Double.POSITIVE_INFINITY }
        val parent = IntArray(n) { -1 }
        val closed = BooleanArray(n)
        val heap = OfflineHeap()
        cost[start] = 0.0
        heap.push(potential(start), start)
        var expanded = 0

        while (heap.isNotEmpty) {
            val u = heap.popNode()
            if (closed[u]) continue
            closed[u] = true
            expanded++
            if (u == goal) break
            val fork = turnCosts && parent[u] >= 0 && degree[u] >= 3
            val heading = if (fork) bearing(parent[u], u) else 0.0
            for (e in outStart[u] until outStart[u + 1]) {
                val next = outTo[e]
                if (closed[next]) continue
                var v = cost[u] + outSeconds[e]
                if (fork) v += turnCost(heading, outBearing[e].toDouble())
                if (v < cost[next]) {
                    cost[next] = v
                    parent[next] = u
                    heap.push(v + potential(next), next)
                }
            }
        }
        if (cost[goal].isInfinite()) return null
        val rev = ArrayList<Int>()
        var cur = goal
        while (cur >= 0) {
            rev.add(cur)
            cur = parent[cur]
        }
        rev.reverse()
        return rev.toIntArray() to expanded
    }

    fun bidirectional(start: Int, goal: Int, turnCosts: Boolean, potential: (Int) -> Double): Pair<IntArray, Int>? {
        val n = nodeCount
        val costF = DoubleArray(n) { Double.POSITIVE_INFINITY }
        val costR = DoubleArray(n) { Double.POSITIVE_INFINITY }
        val parentF = IntArray(n) { -1 }
        val parentR = IntArray(n) { -1 }
        val closedF = BooleanArray(n)
        val closedR = BooleanArray(n)
        val heapF = OfflineHeap()
        val heapR = OfflineHeap()
        costF[start] = 0.0
        costR[goal] = 0.0
        heapF.push(potential(start), start)
        heapR.push(-potential(goal), goal)
        var best = Double.POSITIVE_INFINITY
        var meet = -1
        var expanded = 0

        fun offer(v: Int, total: Double) {
            if (total < best) {
                best = total
                meet = v
            }
        }

        while (true) {
            val topF = heapF.topPriority
            val topR = heapR.topPriority
            if (topF.isInfinite() && topR.isInfinite()) break
            if (topF + topR >= best) break
            if (topF <= topR) {
                val u = heapF.popNode()
                if (closedF[u]) continue
                closedF[u] = true
                expanded++
                if (!costR[u].isInfinite()) {
                    offer(u, costF[u] + costR[u] + if (turnCosts) turnCost(parentF[u], u, parentR[u]) else 0.0)
                }
                val fork = turnCosts && parentF[u] >= 0 && degree[u] >= 3
                val heading = if (fork) bearing(parentF[u], u) else 0.0
                for (e in outStart[u] until outStart[u + 1]) {
                    val w = outTo[e]
                    if (closedF[w]) continue
                    var v = costF[u] + outSeconds[e]
                    if (fork) v += turnCost(heading, outBearing[e].toDouble())
                    if (v < costF[w]) {
                        costF[w] = v
                        parentF[w] = u
                        heapF.push(v + potential(w), w)
                        if (!costR[w].isInfinite()) {
                            offer(w, v + costR[w] + if (turnCosts) turnCost(u, w, parentR[w]) else 0.0)
                        }
                    }
                }
            } else {
                val u = heapR.popNode()
                if (closedR[u]) continue
                closedR[u] = true
                expanded++
                if (!costF[u].isInfinite()) {
                    offer(u, costF[u] + costR[u] + if (turnCosts) turnCost(parentF[u], u, parentR[u]) else 0.0)
                }
                val fork = turnCosts && parentR[u] >= 0 && degree[u] >= 3
                val leaving = if (fork) bearing(u, parentR[u]) else 0.0
                for (k in inStart[u] until inStart[u + 1]) {
                    val w = inFrom[k]
                    if (closedR[w]) continue
                    val edge = inEdge[k]
                    var v = costR[u] + outSeconds[edge]
                    if (fork) v += turnCost(outBearing[edge].toDouble(), leaving)
                    if (v < costR[w]) {
                        costR[w] = v
                        parentR[w] = u
                        heapR.push(v - potential(w), w)
                        if (!costF[w].isInfinite()) {
                            offer(w, costF[w] + v + if (turnCosts) turnCost(parentF[w], w, u) else 0.0)
                        }
                    }
                }
            }
        }
        if (meet < 0) return null
        val head = ArrayList<Int>()
        var c = meet
        while (c >= 0) {
            head.add(c)
            c = parentF[c]
        }
        head.reverse()
        var tail = parentR[meet]
        while (tail >= 0) {
            head.add(tail)
            tail = parentR[tail]
        }
        return head.toIntArray() to expanded
    }

    private fun buildPath(nodes: IntArray, turnCosts: Boolean, expanded: Int): Path? {
        if (nodes.size < 2) return null
        var meters = 0.0
        var seconds = 0.0
        val along = DoubleArray(nodes.size)
        for (i in 1 until nodes.size) {
            val e = arc(nodes[i - 1], nodes[i]) ?: return null
            meters += outMeters[e]
            seconds += outSeconds[e]
            along[i] = meters
            if (turnCosts && i >= 2) seconds += turnCost(nodes[i - 2], nodes[i - 1], nodes[i])
        }
        val pts = List(nodes.size) { coordinate(nodes[it]) }
        return Path(pts, meters, seconds, buildTurns(nodes, along), expanded)
    }

    private fun buildTurns(nodes: IntArray, along: DoubleArray): List<Turn> {
        if (nodes.size < 3) return emptyList()
        val reach = AppConfig.OFFLINE_TURN_BEARING_METERS
        val out = ArrayList<Turn>()
        for (i in 1 until nodes.size - 1) {
            val v = nodes[i]
            if (degree[v] < 3) continue
            var back = i - 1
            while (back > 0 && along[i] - along[back] < reach) back--
            var ahead = i + 1
            while (ahead < nodes.size - 1 && along[ahead] - along[i] < reach) ahead++
            val roads = neighbors(v)
            val inIdx = roads.indexOf(nodes[i - 1])
            val outIdx = roads.indexOf(nodes[i + 1])
            if (inIdx < 0 || outIdx < 0) continue
            val bearings = ArrayList<Int>(roads.size)
            val entries = ArrayList<Boolean>(roads.size)
            for (rIdx in roads.indices) {
                val road = roads[rIdx]
                val far = when (rIdx) {
                    inIdx -> nodes[back]
                    outIdx -> nodes[ahead]
                    else -> farNode(v, road)
                }
                bearings.add(bearing(v, far).roundToInt() % 360)
                entries.add(arc(v, road) != null)
            }
            out.add(
                Turn(
                    along = along[i],
                    bearingBefore = bearing(nodes[back], v),
                    bearingAfter = bearing(v, nodes[ahead]),
                    bearings = bearings,
                    entry = entries,
                    inIndex = inIdx,
                    outIndex = outIdx,
                ),
            )
        }
        return out
    }

    private fun farNode(v: Int, first: Int): Int {
        var prev = v
        var cur = first
        var meters = GeoMath.fastDistance(lat[v] / 100_000.0, lon[v] / 100_000.0, lat[first] / 100_000.0, lon[first] / 100_000.0)
        while (meters < AppConfig.OFFLINE_TURN_BEARING_METERS && degree[cur] == 2) {
            val next = neighbors(cur).firstOrNull { it != prev } ?: break
            if (next == v) break
            meters += GeoMath.fastDistance(lat[cur] / 100_000.0, lon[cur] / 100_000.0, lat[next] / 100_000.0, lon[next] / 100_000.0)
            prev = cur
            cur = next
        }
        return cur
    }

    companion object {
        fun speedKmh(kind: RoadClass): Double = when (kind) {
            RoadClass.MOTORWAY -> 90.0
            RoadClass.TRUNK -> 80.0
            RoadClass.PRIMARY -> 65.0
            RoadClass.SECONDARY -> 50.0
            else -> 40.0
        }

        fun classCode(kind: RoadClass): Byte = when (kind) {
            RoadClass.MOTORWAY -> 1
            RoadClass.TRUNK -> 2
            RoadClass.PRIMARY -> 3
            RoadClass.SECONDARY -> 4
            else -> 5
        }

        fun cellKey(lat: Double, lon: Double): Int =
            floor((lat + 90.0) / 0.05).toInt() * 10_000 + floor((lon + 180.0) / 0.05).toInt()

        fun bearing(lat: IntArray, lon: IntArray, a: Int, b: Int): Double {
            val la = lat[a] / 100_000.0
            val dLat = (lat[b] - lat[a]).toDouble()
            val dLon = (lon[b] - lon[a]).toDouble() * cos(la * PI / 180.0)
            val deg = atan2(dLon, dLat) * 180.0 / PI
            return if (deg < 0.0) deg + 360.0 else deg
        }

        fun turnCost(heading: Double, out: Double): Double {
            val dev = GeoMath.signedAngleDifference(out - heading)
            if (abs(dev) >= AppConfig.OFFLINE_UTURN_DEGREES) return AppConfig.OFFLINE_UTURN_SECONDS
            if (dev <= -AppConfig.OFFLINE_LEFT_TURN_MIN_DEGREES) return AppConfig.OFFLINE_LEFT_TURN_MAJOR_SECONDS
            return 0.0
        }

        fun build(lines: List<RoadLine>): OfflineRouteGraph {
            val index = HashMap<Long, Int>()
            val latList = ArrayList<Int>()
            val lonList = ArrayList<Int>()
            val arcs = ArrayList<Arc>()

            fun node(pt: GeoPoint): Int {
                val la = (pt.lat * 100_000.0).roundToInt()
                val lo = (pt.lon * 100_000.0).roundToInt()
                val key = (la.toLong() shl 32) or (lo.toLong() and 0xFFFF_FFFFL)
                index[key]?.let { return it }
                val id = latList.size
                index[key] = id
                latList.add(la)
                lonList.add(lo)
                return id
            }

            for (line in lines) {
                if (line.points.size < 2) continue
                val speed = speedKmh(line.kind) / 3.6
                val code = classCode(line.kind)
                var prev = node(line.points[0])
                var prevPt = line.points[0]
                for (i in 1 until line.points.size) {
                    val pt = line.points[i]
                    val cur = node(pt)
                    if (cur == prev) continue
                    val meters = GeoMath.fastDistance(prevPt, pt).toFloat()
                    val secs = (meters / speed).toFloat()
                    arcs.add(Arc(prev, cur, meters, secs, code))
                    if (!(line.isOneWay || line.isRing)) {
                        arcs.add(Arc(cur, prev, meters, secs, code))
                    }
                    prev = cur
                    prevPt = pt
                }
            }
            return make(latList.toIntArray(), lonList.toIntArray(), arcs)
        }

        fun make(lat: IntArray, lon: IntArray, arcs: List<Arc>): OfflineRouteGraph {
            val n = lat.size
            val outStart = IntArray(n + 1)
            val inStart = IntArray(n + 1)
            for (arc in arcs) {
                outStart[arc.from + 1]++
                inStart[arc.to + 1]++
            }
            for (v in 0 until n) {
                outStart[v + 1] += outStart[v]
                inStart[v + 1] += inStart[v]
            }
            val m = arcs.size
            val outTo = IntArray(m)
            val outMeters = FloatArray(m)
            val outSeconds = FloatArray(m)
            val outCode = ByteArray(m)
            val inEdge = IntArray(m)
            val inFrom = IntArray(m)
            val outFill = outStart.copyOf(n)
            val inFill = inStart.copyOf(n)
            for (arc in arcs) {
                val slot = outFill[arc.from]++
                outTo[slot] = arc.to
                outMeters[slot] = arc.meters
                outSeconds[slot] = arc.seconds
                outCode[slot] = arc.code
                val back = inFill[arc.to]++
                inEdge[back] = slot
                inFrom[back] = arc.from
            }
            val outBearing = FloatArray(m)
            for (v in 0 until n) {
                for (e in outStart[v] until outStart[v + 1]) {
                    outBearing[e] = bearing(lat, lon, v, outTo[e]).toFloat()
                }
            }
            val degree = IntArray(n)
            val tmpGrid = HashMap<Int, ArrayList<Int>>()
            val seen = ArrayList<Int>()
            for (v in 0 until n) {
                seen.clear()
                for (e in outStart[v] until outStart[v + 1]) {
                    if (outTo[e] !in seen) seen.add(outTo[e])
                }
                for (k in inStart[v] until inStart[v + 1]) {
                    if (inFrom[k] !in seen) seen.add(inFrom[k])
                }
                degree[v] = min(seen.size, 255)
                if (seen.isNotEmpty()) {
                    val ck = cellKey(lat[v] / 100_000.0, lon[v] / 100_000.0)
                    tmpGrid.getOrPut(ck) { ArrayList() }.add(v)
                }
            }
            val frozenGrid = HashMap<Int, IntArray>(tmpGrid.size)
            for ((k, list) in tmpGrid) frozenGrid[k] = list.toIntArray()
            return OfflineRouteGraph(
                lat, lon, outStart, outTo, outMeters, outSeconds, outCode, outBearing,
                inStart, inEdge, inFrom, degree, frozenGrid,
            )
        }
    }
}

/** Двоичная мин-куча без боксинга для поиска путей. */
class OfflineHeap(initialCapacity: Int = 64) {
    private var prios = DoubleArray(initialCapacity)
    private var nodes = IntArray(initialCapacity)
    private var size = 0

    val isNotEmpty: Boolean get() = size > 0
    val topPriority: Double get() = if (size > 0) prios[0] else Double.POSITIVE_INFINITY

    fun push(priority: Double, node: Int) {
        if (size == prios.size) {
            prios = prios.copyOf(prios.size * 2)
            nodes = nodes.copyOf(nodes.size * 2)
        }
        var child = size++
        prios[child] = priority
        nodes[child] = node
        while (child > 0) {
            val parent = (child - 1) ushr 1
            if (prios[child] >= prios[parent]) break
            swap(child, parent)
            child = parent
        }
    }

    fun popNode(): Int {
        val top = nodes[0]
        size--
        if (size > 0) {
            prios[0] = prios[size]
            nodes[0] = nodes[size]
            var parent = 0
            while (true) {
                val left = (parent shl 1) + 1
                val right = left + 1
                var smallest = parent
                if (left < size && prios[left] < prios[smallest]) smallest = left
                if (right < size && prios[right] < prios[smallest]) smallest = right
                if (smallest == parent) break
                swap(parent, smallest)
                parent = smallest
            }
        }
        return top
    }

    private fun swap(a: Int, b: Int) {
        val tp = prios[a]; prios[a] = prios[b]; prios[b] = tp
        val tn = nodes[a]; nodes[a] = nodes[b]; nodes[b] = tn
    }
}

/**
 * Бинарные ALT-ориентиры (`RMAL` v1, зеркало `OfflineLandmarks.swift`).
 * Header (24B LE): `"RMAL"`, u16 version=1, u16 K, u32 nodeCount, u32 anchorCount (A),
 * u32 anchorHash (FNV-1a), u16 unit, u16 reserved=0.
 */
class OfflineLandmarks private constructor(
    val count: Int,
    val unit: Double,
    val anchorOf: IntArray,
    val forward: IntArray,  // uint16 values 0..65535
    val backward: IntArray, // uint16 values 0..65535
    val chainOf: IntArray,
    val offset: FloatArray,
    val chainStart: IntArray,
    val chainEnd: IntArray,
    val chainTotal: FloatArray,
    val chainForward: BooleanArray,
    val chainBackward: BooleanArray,
) {
    sealed interface DecodeResult {
        data class Success(val landmarks: OfflineLandmarks) : DecodeResult
        data class Failure(val reason: Reason) : DecodeResult
    }

    enum class Reason { HEADER, SIZE, NODE_COUNT, ANCHORS, COORDINATES, STRUCTURE }

    fun values(node: Int): Pair<DoubleArray, DoubleArray> {
        val to = DoubleArray(count) { Double.POSITIVE_INFINITY }
        val from = DoubleArray(count) { Double.POSITIVE_INFINITY }
        val anchor = anchorOf[node]
        if (anchor >= 0) {
            val base = anchor * count
            for (k in 0 until count) {
                val f = forward[base + k]
                val b = backward[base + k]
                if (f != UNKNOWN) to[k] = f * unit
                if (b != UNKNOWN) from[k] = b * unit
            }
            return to to from
        }
        val ch = chainOf[node]
        if (ch < 0) return to to from
        val off = offset[node].toDouble()
        val total = chainTotal[ch].toDouble()
        if (chainForward[ch]) {
            val startBase = anchorOf[chainStart[ch]] * count
            val endBase = anchorOf[chainEnd[ch]] * count
            for (k in 0 until count) {
                val f = forward[startBase + k]
                if (f != UNKNOWN) to[k] = min(to[k], f * unit + off)
                val b = backward[endBase + k]
                if (b != UNKNOWN) from[k] = min(from[k], (total - off) + b * unit)
            }
        }
        if (chainBackward[ch]) {
            val endBase = anchorOf[chainEnd[ch]] * count
            val startBase = anchorOf[chainStart[ch]] * count
            for (k in 0 until count) {
                val f = forward[endBase + k]
                if (f != UNKNOWN) to[k] = min(to[k], f * unit + (total - off))
                val b = backward[startBase + k]
                if (b != UNKNOWN) from[k] = min(from[k], off + b * unit)
            }
        }
        return to to from
    }

    fun potential(graph: OfflineRouteGraph, source: Int, target: Int): Potential =
        Potential(this, graph.nodeCount, source, target)

    class Potential(
        private val lm: OfflineLandmarks,
        nodeCount: Int,
        private val source: Int,
        private val target: Int,
    ) {
        private val sourceTo: DoubleArray
        private val sourceFrom: DoubleArray
        private val targetTo: DoubleArray
        private val targetFrom: DoubleArray
        private val toTarget = FloatArray(nodeCount) { Float.NaN }
        private val fromSource = FloatArray(nodeCount) { Float.NaN }

        init {
            val (sTo, sFrom) = lm.values(source)
            val (tTo, tFrom) = lm.values(target)
            sourceTo = sTo
            sourceFrom = sFrom
            targetTo = tTo
            targetFrom = tFrom
        }

        fun average(v: Int): Double = (boundToTarget(v) - boundFromSource(v)) / 2.0

        private fun anchorBound(a: Int, towardTarget: Boolean): Double {
            val k = lm.count
            val unit = lm.unit
            val base = lm.anchorOf[a] * k
            val to = if (towardTarget) targetTo else sourceTo
            val from = if (towardTarget) targetFrom else sourceFrom
            var best = 0.0
            for (i in 0 until k) {
                val fv = lm.forward[base + i]
                val bv = lm.backward[base + i]
                if (fv != UNKNOWN && !to[i].isInfinite()) {
                    val gap = if (towardTarget) to[i] - fv * unit else fv * unit - to[i]
                    if (gap > best) best = gap
                }
                if (bv != UNKNOWN && !from[i].isInfinite()) {
                    val gap = if (towardTarget) bv * unit - from[i] else from[i] - bv * unit
                    if (gap > best) best = gap
                }
            }
            return max(0.0, best - unit)
        }

        private fun chainDistance(a: Int, b: Int): Double {
            val ch = lm.chainOf[a]
            if (ch < 0 || ch != lm.chainOf[b]) return Double.POSITIVE_INFINITY
            val delta = lm.offset[b].toDouble() - lm.offset[a].toDouble()
            return if (delta >= 0.0) {
                if (lm.chainForward[ch]) delta else Double.POSITIVE_INFINITY
            } else {
                if (lm.chainBackward[ch]) -delta else Double.POSITIVE_INFINITY
            }
        }

        fun boundToTarget(v: Int): Double {
            val cached = toTarget[v]
            if (!cached.isNaN()) return cached.toDouble()
            var value: Double
            if (v == target) {
                value = 0.0
            } else if (lm.anchorOf[v] >= 0) {
                value = anchorBound(v, true)
            } else {
                val ch = lm.chainOf[v]
                value = chainDistance(v, target)
                if (ch >= 0) {
                    val off = lm.offset[v].toDouble()
                    val total = lm.chainTotal[ch].toDouble()
                    if (lm.chainForward[ch]) {
                        val end = lm.chainEnd[ch]
                        value = min(value, total - off + if (end == target) 0.0 else boundToTarget(end))
                    }
                    if (lm.chainBackward[ch]) {
                        val start = lm.chainStart[ch]
                        value = min(value, off + if (start == target) 0.0 else boundToTarget(start))
                    }
                }
                if (value.isInfinite()) value = 0.0
            }
            toTarget[v] = value.toFloat()
            return value
        }

        fun boundFromSource(v: Int): Double {
            val cached = fromSource[v]
            if (!cached.isNaN()) return cached.toDouble()
            var value: Double
            if (v == source) {
                value = 0.0
            } else if (lm.anchorOf[v] >= 0) {
                value = anchorBound(v, false)
            } else {
                val ch = lm.chainOf[v]
                value = chainDistance(source, v)
                if (ch >= 0) {
                    val off = lm.offset[v].toDouble()
                    val total = lm.chainTotal[ch].toDouble()
                    if (lm.chainForward[ch]) {
                        val start = lm.chainStart[ch]
                        value = min(value, (if (start == source) 0.0 else boundFromSource(start)) + off)
                    }
                    if (lm.chainBackward[ch]) {
                        val end = lm.chainEnd[ch]
                        value = min(value, (if (end == source) 0.0 else boundFromSource(end)) + total - off)
                    }
                }
                if (value.isInfinite()) value = 0.0
            }
            fromSource[v] = value.toFloat()
            return value
        }
    }

    companion object {
        const val UNKNOWN: Int = 0xFFFF
        const val HEADER_BYTES: Int = 24
        const val FORMAT_VERSION: Int = 1
        private val MAGIC = byteArrayOf(0x52, 0x4D, 0x41, 0x4C) // "RMAL"

        /** FNV-1a 32-bit по координатам якорей `(lat_i32_LE, lon_i32_LE)`. */
        fun coordinateHash(graph: OfflineRouteGraph, anchors: IntArray): Int {
            var hash: Long = 2_166_136_261L
            fun mix(value: Int) {
                for (shift in 0 until 32 step 8) {
                    val b = ((value ushr shift) and 0xFF).toLong()
                    hash = ((hash xor b) * 16_777_619L) and 0xFFFF_FFFFL
                }
            }
            for (anchor in anchors) {
                mix(graph.lat[anchor])
                mix(graph.lon[anchor])
            }
            return hash.toInt()
        }

        fun decode(data: ByteArray, graph: OfflineRouteGraph): DecodeResult {
            if (data.size < HEADER_BYTES) return DecodeResult.Failure(Reason.HEADER)
            for (i in 0 until 4) if (data[i] != MAGIC[i]) return DecodeResult.Failure(Reason.HEADER)
            val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val version = buf.getShort(4).toInt() and 0xFFFF
            if (version != FORMAT_VERSION) return DecodeResult.Failure(Reason.HEADER)
            val k = buf.getShort(6).toInt() and 0xFFFF
            val nodes = buf.getInt(8)
            val anchorCount = buf.getInt(12)
            val hash = buf.getInt(16)
            val unit = (buf.getShort(20).toInt() and 0xFFFF).toDouble()
            if (k <= 0 || unit <= 0.0 || anchorCount < 0 || nodes < 0) return DecodeResult.Failure(Reason.HEADER)

            val expectedSize = HEADER_BYTES.toLong() + anchorCount.toLong() * 4L + anchorCount.toLong() * k.toLong() * 4L
            if (data.size.toLong() != expectedSize) return DecodeResult.Failure(Reason.SIZE)
            if (nodes != graph.nodeCount) return DecodeResult.Failure(Reason.NODE_COUNT)

            val anchors = IntArray(anchorCount)
            var prev = -1
            for (i in 0 until anchorCount) {
                val node = buf.getInt(HEADER_BYTES + i * 4)
                if (node <= prev || node >= nodes) return DecodeResult.Failure(Reason.ANCHORS)
                anchors[i] = node
                prev = node
            }
            if (coordinateHash(graph, anchors) != hash) return DecodeResult.Failure(Reason.COORDINATES)

            val tableOffset = HEADER_BYTES + anchorCount * 4
            val valuesCount = anchorCount * k
            val forward = IntArray(valuesCount)
            val backward = IntArray(valuesCount)
            for (i in 0 until valuesCount) {
                forward[i] = buf.getShort(tableOffset + i * 2).toInt() and 0xFFFF
                backward[i] = buf.getShort(tableOffset + valuesCount * 2 + i * 2).toInt() and 0xFFFF
            }
            val lm = create(graph, anchors, k, unit, forward, backward)
                ?: return DecodeResult.Failure(Reason.STRUCTURE)
            return DecodeResult.Success(lm)
        }

        fun create(
            graph: OfflineRouteGraph,
            anchors: IntArray,
            count: Int,
            unit: Double,
            forward: IntArray,
            backward: IntArray,
        ): OfflineLandmarks? {
            val n = graph.nodeCount
            if (count <= 0 || unit <= 0.0 || forward.size != anchors.size * count || backward.size != anchors.size * count) {
                return null
            }
            val anchorOf = IntArray(n) { -1 }
            for (i in anchors.indices) {
                val node = anchors[i]
                if (node !in 0 until n) return null
                anchorOf[node] = i
            }
            for (v in 0 until n) {
                if (anchorOf[v] < 0 && graph.degree[v] != 0 && graph.degree[v] != 2) return null
            }
            val chainOf = IntArray(n) { -1 }
            val offset = FloatArray(n)
            val starts = ArrayList<Int>()
            val ends = ArrayList<Int>()
            val totals = ArrayList<Float>()
            val forwards = ArrayList<Boolean>()
            val backwards = ArrayList<Boolean>()

            for (anchor in anchors) {
                for (first in graph.neighbors(anchor)) {
                    if (anchorOf[first] >= 0 || chainOf[first] >= 0) continue
                    val id = starts.size
                    var prev = anchor
                    var cur = first
                    var secs = 0.0
                    var patA: Boolean? = null
                    var patB: Boolean? = null
                    var steps = 0
                    while (true) {
                        val ahead = graph.arc(prev, cur)
                        val back = graph.arc(cur, prev)
                        val stepA = ahead != null
                        val stepB = back != null
                        if (patA != null && (patA != stepA || patB != stepB)) return null
                        patA = stepA
                        patB = stepB
                        secs += graph.outSeconds[ahead ?: back ?: return null].toDouble()
                        if (anchorOf[cur] >= 0) break
                        chainOf[cur] = id
                        offset[cur] = secs.toFloat()
                        val next = graph.neighbors(cur).firstOrNull { it != prev } ?: return null
                        prev = cur
                        cur = next
                        steps++
                        if (steps > n) return null
                    }
                    starts.add(anchor)
                    ends.add(cur)
                    totals.add(secs.toFloat())
                    forwards.add(patA ?: false)
                    backwards.add(patB ?: false)
                }
            }
            return OfflineLandmarks(
                count = count,
                unit = unit,
                anchorOf = anchorOf,
                forward = forward,
                backward = backward,
                chainOf = chainOf,
                offset = offset,
                chainStart = starts.toIntArray(),
                chainEnd = ends.toIntArray(),
                chainTotal = totals.toFloatArray(),
                chainForward = forwards.toBooleanArray(),
                chainBackward = backwards.toBooleanArray(),
            )
        }
    }
}
