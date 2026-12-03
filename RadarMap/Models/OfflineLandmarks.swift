//
//  OfflineLandmarks.swift
//  RadarMap
//
//  Ориентиры ALT для маршрута без сети (М7 плана 03.12; Goldberg & Harrelson,
//  «A*, Landmarks, Triangle inequality»). Сервер (build_route_graph.py)
//  выбирает K узлов «самый далёкий от уже выбранных» и считает время от
//  каждого до всех узлов-развилок и обратно. Оценка остатка пути —
//  неравенство треугольника: d(v,t) ≥ d(L,t) − d(L,v) и ≥ d(v,L) − d(t,L).
//
//  Числа лежат только у «якорей» (развилки, концы линий): у узла в середине
//  дороги без ответвлений оценка — через ближайшие якоря его цепочки, плюс
//  точное расстояние по цепочке, если цель на ней же. Так оценка остаётся
//  допустимой и согласованной, а файл — в разы меньше.
//
//  Файл (LE): "RMAL", UInt16 версия, UInt16 K, UInt32 узлов, UInt32 якорей,
//  UInt32 FNV-1a координат якорей, UInt16 секунд в единице, UInt16 0,
//  якоря UInt32 × A (по возрастанию), d(L,a) UInt16 × A·K, d(a,L) UInt16 × A·K
//  (по узлу подряд K чисел; 0xFFFF — нет пути).
//
//  Чистая логика — OfflineRouteGraphTests.
//

import Foundation

nonisolated struct OfflineLandmarks: Sendable {
    let count: Int
    /// Секунд в единице хранения.
    let unit: Double
    /// Номер якоря у узла; −1 — не якорь.
    let anchorOf: [Int32]
    /// d(L,a) и d(a,L) в единицах, по якорю подряд `count` чисел.
    let forward: [UInt16]
    let backward: [UInt16]
    /// Цепочка узла без ответвлений; −1 — якорь или узел вне цепочек.
    let chainOf: [Int32]
    /// Секунды от начала цепочки по её ходу.
    let offset: [Float]
    let chainStart: [Int32]
    let chainEnd: [Int32]
    let chainTotal: [Float]
    /// Можно ехать по цепочке от начала к концу / от конца к началу.
    let chainForward: [Bool]
    let chainBackward: [Bool]

    static let unknown = UInt16.max
    static let magic: [UInt8] = Array("RMAL".utf8)
    static let formatVersion: UInt16 = 1
    static let headerBytes = 24

    enum Failure: Error, Equatable {
        case header, size, nodeCount, anchors, coordinates, structure
    }

    /// Ориентиры поверх графа; nil — якоря не покрывают граф (узел-развилка
    /// без чисел или цепочка со сменой односторонности).
    init?(graph: OfflineRouteGraph, anchors: [Int32], count: Int, unit: Double,
          forward: [UInt16], backward: [UInt16]) {
        let n = graph.nodeCount
        guard count > 0, unit > 0, forward.count == anchors.count * count,
              backward.count == anchors.count * count else { return nil }
        var anchorOf = [Int32](repeating: -1, count: n)
        for (index, node) in anchors.enumerated() {
            guard node >= 0, Int(node) < n else { return nil }
            anchorOf[Int(node)] = Int32(index)
        }
        var chainOf = [Int32](repeating: -1, count: n)
        var offset = [Float](repeating: 0, count: n)
        var starts: [Int32] = [], ends: [Int32] = [], totals: [Float] = []
        var forwards: [Bool] = [], backwards: [Bool] = []
        for v in 0..<n where anchorOf[v] < 0 && graph.degree[v] != 0 && graph.degree[v] != 2 { return nil }
        for anchor in anchors {
            for first in graph.neighbors(anchor) where anchorOf[Int(first)] < 0 && chainOf[Int(first)] < 0 {
                let id = Int32(starts.count)
                var previous = anchor, current = first
                var seconds = 0.0
                var pattern: (Bool, Bool)?
                var steps = 0
                var members: [Int32] = []
                while true {
                    let ahead = graph.arc(from: previous, to: current)
                    let back = graph.arc(from: current, to: previous)
                    let step = (ahead != nil, back != nil)
                    if let pattern, pattern != step { return nil }
                    pattern = step
                    seconds += Double(graph.outSeconds[ahead ?? back!])
                    if anchorOf[Int(current)] >= 0 { break }
                    chainOf[Int(current)] = id
                    offset[Int(current)] = Float(seconds)
                    members.append(current)
                    guard let next = graph.neighbors(current).first(where: { $0 != previous }) else { return nil }
                    previous = current
                    current = next
                    steps += 1
                    guard steps <= n else { return nil }
                }
                starts.append(anchor)
                ends.append(current)
                totals.append(Float(seconds))
                forwards.append(pattern?.0 ?? false)
                backwards.append(pattern?.1 ?? false)
            }
        }
        self.count = count
        self.unit = unit
        self.anchorOf = anchorOf
        self.forward = forward
        self.backward = backward
        self.chainOf = chainOf
        self.offset = offset
        self.chainStart = starts
        self.chainEnd = ends
        self.chainTotal = totals
        self.chainForward = forwards
        self.chainBackward = backwards
    }

    // MARK: - Файл

    static func decode(_ data: Data, graph: OfflineRouteGraph) throws(Failure) -> OfflineLandmarks {
        let bytes = [UInt8](data)
        guard bytes.count >= headerBytes, Array(bytes[0..<4]) == magic,
              u16(bytes, 4) == formatVersion else { throw .header }
        let count = Int(u16(bytes, 6)), nodes = Int(u32(bytes, 8)), anchorsCount = Int(u32(bytes, 12))
        let hash = u32(bytes, 16), unit = Double(u16(bytes, 20))
        guard count > 0, unit > 0 else { throw .header }
        guard bytes.count == headerBytes + anchorsCount * 4 + anchorsCount * count * 4 else { throw .size }
        guard nodes == graph.nodeCount else { throw .nodeCount }
        var anchors = [Int32](repeating: 0, count: anchorsCount)
        var previous = -1
        for i in 0..<anchorsCount {
            let node = Int(u32(bytes, headerBytes + i * 4))
            guard node > previous, node < nodes else { throw .anchors }
            anchors[i] = Int32(node)
            previous = node
        }
        guard coordinateHash(graph: graph, anchors: anchors) == hash else { throw .coordinates }
        let table = headerBytes + anchorsCount * 4, values = anchorsCount * count
        var forward = [UInt16](repeating: 0, count: values), backward = forward
        for i in 0..<values {
            forward[i] = u16(bytes, table + i * 2)
            backward[i] = u16(bytes, table + values * 2 + i * 2)
        }
        guard let landmarks = OfflineLandmarks(graph: graph, anchors: anchors, count: count, unit: unit,
                                               forward: forward, backward: backward) else { throw .structure }
        return landmarks
    }

    /// FNV-1a по координатам якорей (Int32 LE широта, долгота): файл
    /// ориентиров от другого графа не пройдёт, даже если число узлов сошлось.
    static func coordinateHash(graph: OfflineRouteGraph, anchors: [Int32]) -> UInt32 {
        var hash: UInt32 = 2_166_136_261
        func mix(_ value: Int32) {
            let raw = UInt32(bitPattern: value)
            for shift in stride(from: 0, to: 32, by: 8) {
                hash = (hash ^ ((raw >> UInt32(shift)) & 0xFF)) &* 16_777_619
            }
        }
        for anchor in anchors {
            mix(graph.lat[Int(anchor)])
            mix(graph.lon[Int(anchor)])
        }
        return hash
    }

    private static func u16(_ bytes: [UInt8], _ at: Int) -> UInt16 {
        UInt16(bytes[at]) | UInt16(bytes[at + 1]) << 8
    }

    private static func u32(_ bytes: [UInt8], _ at: Int) -> UInt32 {
        UInt32(bytes[at]) | UInt32(bytes[at + 1]) << 8 | UInt32(bytes[at + 2]) << 16 | UInt32(bytes[at + 3]) << 24
    }

    // MARK: - Сборка (тесты и замеры; на телефон файл приходит с сервера)

    /// Тот же алгоритм, что build_route_graph.py: якоря — узлы не из середины
    /// цепочки, ориентиры — «самый далёкий от выбранных», Дейкстра туда и обратно.
    static func build(graph: OfflineRouteGraph, count: Int, unit: Double = 2) -> OfflineLandmarks? {
        let n = graph.nodeCount
        var anchors: [Int32] = []
        for v in 0..<n where graph.degree[v] != 0 {
            if graph.degree[v] != 2 { anchors.append(Int32(v)); continue }
            let pair = graph.neighbors(Int32(v))
            let a = (graph.arc(from: pair[0], to: Int32(v)) != nil, graph.arc(from: Int32(v), to: pair[0]) != nil)
            let b = (graph.arc(from: Int32(v), to: pair[1]) != nil, graph.arc(from: pair[1], to: Int32(v)) != nil)
            if a != b { anchors.append(Int32(v)) }
        }
        guard !anchors.isEmpty else { return nil }
        var chosen: [Int32] = []
        var forwardRows: [[Double]] = [], backwardRows: [[Double]] = []
        var nearest = [Double](repeating: .infinity, count: n)
        var seed = dijkstra(graph, from: anchors[0], reverse: false)
        while chosen.count < count {
            var pick: Int32 = -1, far = -1.0
            for anchor in anchors {
                let value = chosen.isEmpty ? seed[Int(anchor)] : nearest[Int(anchor)]
                if value < .infinity, value > far, !chosen.contains(anchor) { far = value; pick = anchor }
            }
            guard pick >= 0 else { break }
            chosen.append(pick)
            let ahead = dijkstra(graph, from: pick, reverse: false)
            forwardRows.append(ahead)
            backwardRows.append(dijkstra(graph, from: pick, reverse: true))
            for v in 0..<n { nearest[v] = min(nearest[v], ahead[v]) }
            seed = []
        }
        let k = chosen.count
        guard k > 0 else { return nil }
        func quantized(_ seconds: Double) -> UInt16 {
            guard seconds < .infinity else { return unknown }
            return UInt16(min(Double(unknown - 1), floor(seconds / unit)))
        }
        var forward = [UInt16](), backward = [UInt16]()
        forward.reserveCapacity(anchors.count * k)
        backward.reserveCapacity(anchors.count * k)
        for anchor in anchors {
            for row in 0..<k {
                forward.append(quantized(forwardRows[row][Int(anchor)]))
                backward.append(quantized(backwardRows[row][Int(anchor)]))
            }
        }
        return OfflineLandmarks(graph: graph, anchors: anchors, count: k, unit: unit,
                                forward: forward, backward: backward)
    }

    /// Время от узла до всех (reverse — от всех до узла), без цены поворотов.
    static func dijkstra(_ graph: OfflineRouteGraph, from source: Int32, reverse: Bool) -> [Double] {
        var cost = [Double](repeating: .infinity, count: graph.nodeCount)
        var heap = OfflineHeap()
        cost[Int(source)] = 0
        heap.push(0, source)
        while let (value, current) = heap.pop() {
            let u = Int(current)
            guard value <= cost[u] else { continue }
            if reverse {
                for k in Int(graph.inStart[u])..<Int(graph.inStart[u + 1]) {
                    let w = Int(graph.inFrom[k])
                    let next = value + Double(graph.outSeconds[Int(graph.inEdge[k])])
                    if next < cost[w] { cost[w] = next; heap.push(next, Int32(w)) }
                }
            } else {
                for e in Int(graph.outStart[u])..<Int(graph.outStart[u + 1]) {
                    let w = Int(graph.outTo[e])
                    let next = value + Double(graph.outSeconds[e])
                    if next < cost[w] { cost[w] = next; heap.push(next, Int32(w)) }
                }
            }
        }
        return cost
    }

    // MARK: - Потенциал

    /// Числа ориентиров у конкретного узла: якорь — из таблицы, середина
    /// цепочки — через её концы (точно: других путей в такой узел нет).
    func values(graph: OfflineRouteGraph, node v: Int32) -> (to: [Double], from: [Double]) {
        var to = [Double](repeating: .infinity, count: count)
        var from = [Double](repeating: .infinity, count: count)
        let anchor = anchorOf[Int(v)]
        if anchor >= 0 {
            let base = Int(anchor) * count
            for k in 0..<count {
                if forward[base + k] != Self.unknown { to[k] = Double(forward[base + k]) * unit }
                if backward[base + k] != Self.unknown { from[k] = Double(backward[base + k]) * unit }
            }
            return (to, from)
        }
        let chain = Int(chainOf[Int(v)])
        guard chain >= 0 else { return (to, from) }
        let off = Double(offset[Int(v)]), total = Double(chainTotal[chain])
        // В узел въезжают с того конца, откуда цепочка ведёт к нему.
        var entries: [(Int32, Double)] = [], exits: [(Int32, Double)] = []
        if chainForward[chain] { entries.append((chainStart[chain], off)); exits.append((chainEnd[chain], total - off)) }
        if chainBackward[chain] { entries.append((chainEnd[chain], total - off)); exits.append((chainStart[chain], off)) }
        for (node, cost) in entries {
            let base = Int(anchorOf[Int(node)]) * count
            for k in 0..<count where forward[base + k] != Self.unknown {
                to[k] = min(to[k], Double(forward[base + k]) * unit + cost)
            }
        }
        for (node, cost) in exits {
            let base = Int(anchorOf[Int(node)]) * count
            for k in 0..<count where backward[base + k] != Self.unknown {
                from[k] = min(from[k], cost + Double(backward[base + k]) * unit)
            }
        }
        return (to, from)
    }

    /// Расстояние по одной цепочке a → b; ∞ — не на одной цепочке или против хода.
    func chainDistance(_ a: Int32, _ b: Int32) -> Double {
        let chain = chainOf[Int(a)]
        guard chain >= 0, chain == chainOf[Int(b)] else { return .infinity }
        let delta = Double(offset[Int(b)]) - Double(offset[Int(a)])
        if delta >= 0 { return chainForward[Int(chain)] ? delta : .infinity }
        return chainBackward[Int(chain)] ? -delta : .infinity
    }

    func potential(graph: OfflineRouteGraph, source: Int32, target: Int32) -> Potential {
        Potential(graph: graph, landmarks: self, source: source, target: target)
    }

    /// Средний потенциал p = (π_t − π_s) / 2 с кэшем по узлу: π_t — нижняя
    /// граница d(v,t), π_s — d(s,v). Обе согласованы, значит и p.
    struct Potential {
        // Массивы — своими полями: в отладочной сборке чтение поля-структуры
        // копирует её целиком (с удержанием всех массивов) на каждом обращении.
        let count: Int
        let unit: Double
        let anchorOf: [Int32]
        let forward: [UInt16], backward: [UInt16]
        let chainOf: [Int32]
        let offset: [Float]
        let chainStart: [Int32], chainEnd: [Int32]
        let chainTotal: [Float]
        let chainForward: [Bool], chainBackward: [Bool]
        let source: Int32
        let target: Int32
        let sourceTo: [Double], sourceFrom: [Double]
        let targetTo: [Double], targetFrom: [Double]
        private var toTarget: [Float]
        private var fromSource: [Float]

        init(graph: OfflineRouteGraph, landmarks: OfflineLandmarks, source: Int32, target: Int32) {
            count = landmarks.count
            unit = landmarks.unit
            anchorOf = landmarks.anchorOf
            forward = landmarks.forward
            backward = landmarks.backward
            chainOf = landmarks.chainOf
            offset = landmarks.offset
            chainStart = landmarks.chainStart
            chainEnd = landmarks.chainEnd
            chainTotal = landmarks.chainTotal
            chainForward = landmarks.chainForward
            chainBackward = landmarks.chainBackward
            self.source = source
            self.target = target
            (sourceTo, sourceFrom) = landmarks.values(graph: graph, node: source)
            (targetTo, targetFrom) = landmarks.values(graph: graph, node: target)
            toTarget = [Float](repeating: .nan, count: graph.nodeCount)
            fromSource = toTarget
        }

        mutating func average(_ v: Int32) -> Double {
            (boundToTarget(v) - boundFromSource(v)) / 2
        }

        /// Граница по таблице у якоря; одна единица хранения — запас на округление.
        /// Через буферы: в отладочной сборке доступ к массиву по индексу в
        /// цикле на порядок дороже (бюджет PerformanceBudgetTests).
        private func anchorBound(_ a: Int32, towardTarget: Bool) -> Double {
            let k = count, unit = self.unit, unknown = OfflineLandmarks.unknown
            let base = Int(anchorOf[Int(a)]) * k
            let to = towardTarget ? targetTo : sourceTo, from = towardTarget ? targetFrom : sourceFrom
            let best = forward.withUnsafeBufferPointer { f in
                backward.withUnsafeBufferPointer { b in
                    to.withUnsafeBufferPointer { to in
                        from.withUnsafeBufferPointer { from in
                            var best = 0.0
                            var i = 0
                            while i < k {
                                let fv = f[base + i], bv = b[base + i]
                                if fv != unknown, to[i] < .infinity {
                                    let gap = towardTarget ? to[i] - Double(fv) * unit : Double(fv) * unit - to[i]
                                    if gap > best { best = gap }
                                }
                                if bv != unknown, from[i] < .infinity {
                                    let gap = towardTarget ? Double(bv) * unit - from[i] : from[i] - Double(bv) * unit
                                    if gap > best { best = gap }
                                }
                                i += 1
                            }
                            return best
                        }
                    }
                }
            }
            return max(0, best - unit)
        }

        mutating func boundToTarget(_ v: Int32) -> Double {
            let cached = toTarget[Int(v)]
            if !cached.isNaN { return Double(cached) }
            var value: Double
            if v == target {
                value = 0
            } else if anchorOf[Int(v)] >= 0 {
                value = anchorBound(v, towardTarget: true)
            } else {
                let chain = Int(chainOf[Int(v)])
                value = chainDistance(v, target)
                if chain >= 0 {
                    let off = Double(offset[Int(v)]), total = Double(chainTotal[chain])
                    if chainForward[chain] {
                        value = min(value, total - off + exitBound(chainEnd[chain]))
                    }
                    if chainBackward[chain] {
                        value = min(value, off + exitBound(chainStart[chain]))
                    }
                }
                // Вне цепочек (изолированная петля): границы нет — ноль.
                if value == .infinity { value = 0 }
            }
            toTarget[Int(v)] = Float(value)
            return value
        }

        mutating func boundFromSource(_ v: Int32) -> Double {
            let cached = fromSource[Int(v)]
            if !cached.isNaN { return Double(cached) }
            var value: Double
            if v == source {
                value = 0
            } else if anchorOf[Int(v)] >= 0 {
                value = anchorBound(v, towardTarget: false)
            } else {
                let chain = Int(chainOf[Int(v)])
                value = chainDistance(source, v)
                if chain >= 0 {
                    let off = Double(offset[Int(v)]), total = Double(chainTotal[chain])
                    if chainForward[chain] {
                        value = min(value, entryBound(chainStart[chain]) + off)
                    }
                    if chainBackward[chain] {
                        value = min(value, entryBound(chainEnd[chain]) + total - off)
                    }
                }
                if value == .infinity { value = 0 }
            }
            fromSource[Int(v)] = Float(value)
            return value
        }

        private func chainDistance(_ a: Int32, _ b: Int32) -> Double {
            let chain = chainOf[Int(a)]
            guard chain >= 0, chain == chainOf[Int(b)] else { return .infinity }
            let delta = Double(offset[Int(b)]) - Double(offset[Int(a)])
            if delta >= 0 { return chainForward[Int(chain)] ? delta : .infinity }
            return chainBackward[Int(chain)] ? -delta : .infinity
        }

        private mutating func exitBound(_ anchor: Int32) -> Double {
            anchor == target ? 0 : boundToTarget(anchor)
        }

        private mutating func entryBound(_ anchor: Int32) -> Double {
            anchor == source ? 0 : boundFromSource(anchor)
        }
    }
}
