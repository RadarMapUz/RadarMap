//
//  OfflineRouteGraph.swift
//  RadarMap
//
//  Маршрут без сети (план 19.10, 12б.10; М7 плана 03.12). Междугородние
//  дороги (motorway…secondary) одним подписанным файлом в формате дорожных
//  тайлов (server/build_route_graph.py): узлы графа — общие точки линий
//  (одинаковые координаты 1e-5), рёбра — их соседние точки. Вес — длина /
//  типичная скорость класса плюс цена поворота в развилке.
//
//  Поиск: с ориентирами из сборки (OfflineLandmarks) — двунаправленный ALT,
//  без них — прежний A* с прямой на скорости трассы. Маршрут честно подписан
//  «без сети, приблизительно», и когда сеть вернётся, его молча заменяет
//  серверный (RouteService).
//
//  Чистая логика — OfflineRouteGraphTests.
//

import Foundation
import CoreLocation

nonisolated struct OfflineRouteGraph: Sendable {
    /// Координаты узлов, в 1e-5°.
    let lat: [Int32]
    let lon: [Int32]
    /// Исходящие рёбра узла v — индексы outStart[v]..<outStart[v+1].
    let outStart: [Int32]
    let outTo: [Int32]
    let outMeters: [Float]
    let outSeconds: [Float]
    /// Код класса дороги ребра (1 motorway … 4 secondary, 5 прочее).
    let outCode: [UInt8]
    /// Курс ребра, градусы 0…360 — для цены поворота без тригонометрии в поиске.
    let outBearing: [Float]
    /// Входящие рёбра узла v — inStart[v]..<inStart[v+1]: номер исходящего
    /// ребра и откуда оно.
    let inStart: [Int32]
    let inEdge: [Int32]
    let inFrom: [Int32]
    /// Разных соседей в обе стороны (до 255): развилка — от трёх.
    let degree: [UInt8]
    /// Сеточный индекс 0.05° → узлы с рёбрами (входящими или исходящими) —
    /// для «ближайшего узла» без перебора. Конец односторонней — тоже узел,
    /// хоть из него и некуда ехать: в него приезжают.
    let grid: [Int: [Int32]]
    /// Ориентиры ALT из сборки графа; nil — прежняя эвристика.
    var landmarks: OfflineLandmarks?

    struct Arc: Sendable {
        let from: Int32
        let to: Int32
        let meters: Float
        let seconds: Float
        let code: UInt8
    }

    /// Развилка на маршруте — сырьё для шага манёвра (RouteService.offlineSteps):
    /// курсы в градусах 0…360, как у перекрёстка OSRM.
    struct Turn: Sendable, Equatable {
        /// Метры от начала маршрута.
        let along: Double
        let bearingBefore: Double
        let bearingAfter: Double
        /// Курсы всех дорог узла — от узла наружу.
        let bearings: [Int]
        /// Можно ли выехать по этой дороге.
        let entry: [Bool]
        let inIndex: Int
        let outIndex: Int
    }

    struct Path: Sendable {
        let points: [CLLocationCoordinate2D]
        let distance: CLLocationDistance
        let travelTime: TimeInterval
        var turns: [Turn] = []
        /// Раскрыто узлов поиском — для замеров и тестов.
        var expanded = 0
    }

    var nodeCount: Int { lat.count }

    /// Типичная скорость класса на трассе, км/ч — для веса ребра. Не лимит
    /// и не обещание: порядок «трасса быстрее второстепенной».
    static func speedKmh(_ kind: RoadClass) -> Double {
        switch kind {
        case .motorway: return 90
        case .trunk: return 80
        case .primary: return 65
        case .secondary: return 50
        default: return 40
        }
    }

    static func classCode(_ kind: RoadClass) -> UInt8 {
        switch kind {
        case .motorway: return 1
        case .trunk: return 2
        case .primary: return 3
        case .secondary: return 4
        default: return 5
        }
    }

    static func cellKey(lat: Double, lon: Double) -> Int {
        Int(floor((lat + 90) / 0.05)) * 10_000 + Int(floor((lon + 180) / 0.05))
    }

    /// Граф из линий формата тайлов: соседние точки — ребро, одинаковые
    /// точки разных линий — один узел. Одностороннее — только по ходу линии.
    /// Номер узла — порядок первого появления точки: тот же счёт ведёт
    /// сборка ориентиров на сервере.
    static func build(_ lines: [RoadLine]) -> OfflineRouteGraph {
        var index: [Int64: Int32] = [:]
        var lat: [Int32] = [], lon: [Int32] = []
        var arcs: [Arc] = []
        func node(_ point: CLLocationCoordinate2D) -> Int32 {
            let la = Int32((point.latitude * 100_000).rounded()), lo = Int32((point.longitude * 100_000).rounded())
            let key = Int64(la) << 32 | Int64(UInt32(bitPattern: lo))
            if let id = index[key] { return id }
            let id = Int32(lat.count)
            index[key] = id
            lat.append(la); lon.append(lo)
            return id
        }
        for line in lines where line.points.count >= 2 {
            let speed = speedKmh(line.kind) / 3.6
            let code = classCode(line.kind)
            var previous = node(line.points[0])
            var previousPoint = line.points[0]
            for point in line.points.dropFirst() {
                let current = node(point)
                guard current != previous else { continue }
                let meters = GeoMath.fastDistance(previousPoint.latitude, previousPoint.longitude,
                                                  point.latitude, point.longitude)
                arcs.append(Arc(from: previous, to: current, meters: Float(meters),
                                seconds: Float(meters / speed), code: code))
                // Кольцо в OSM одностороннее по ходу точек, хотя рисуем мы его
                // без шевронов (isOneWay у кольца снят ради картинки).
                if !(line.isOneWay || line.isRing) {
                    arcs.append(Arc(from: current, to: previous, meters: Float(meters),
                                    seconds: Float(meters / speed), code: code))
                }
                previous = current
                previousPoint = point
            }
        }
        return make(lat: lat, lon: lon, arcs: arcs)
    }

    /// Граф из готовых рёбер (сборка и тесты).
    static func make(lat: [Int32], lon: [Int32], arcs: [Arc]) -> OfflineRouteGraph {
        let n = lat.count
        var outStart = [Int32](repeating: 0, count: n + 1)
        var inStart = [Int32](repeating: 0, count: n + 1)
        for arc in arcs {
            outStart[Int(arc.from) + 1] += 1
            inStart[Int(arc.to) + 1] += 1
        }
        for v in 0..<n {
            outStart[v + 1] += outStart[v]
            inStart[v + 1] += inStart[v]
        }
        var outTo = [Int32](repeating: 0, count: arcs.count)
        var outMeters = [Float](repeating: 0, count: arcs.count)
        var outSeconds = [Float](repeating: 0, count: arcs.count)
        var outCode = [UInt8](repeating: 0, count: arcs.count)
        var inEdge = [Int32](repeating: 0, count: arcs.count)
        var inFrom = [Int32](repeating: 0, count: arcs.count)
        var outFill = Array(outStart.dropLast()), inFill = Array(inStart.dropLast())
        for arc in arcs {
            let slot = Int(outFill[Int(arc.from)])
            outFill[Int(arc.from)] += 1
            outTo[slot] = arc.to
            outMeters[slot] = arc.meters
            outSeconds[slot] = arc.seconds
            outCode[slot] = arc.code
            let back = Int(inFill[Int(arc.to)])
            inFill[Int(arc.to)] += 1
            inEdge[back] = Int32(slot)
            inFrom[back] = arc.from
        }
        var outBearing = [Float](repeating: 0, count: arcs.count)
        for v in 0..<n {
            for e in Int(outStart[v])..<Int(outStart[v + 1]) {
                outBearing[e] = Float(bearing(lat: lat, lon: lon, Int32(v), outTo[e]))
            }
        }
        var degree = [UInt8](repeating: 0, count: n)
        var grid: [Int: [Int32]] = [:]
        var seen: [Int32] = []
        for v in 0..<n {
            seen.removeAll(keepingCapacity: true)
            for e in Int(outStart[v])..<Int(outStart[v + 1]) where !seen.contains(outTo[e]) { seen.append(outTo[e]) }
            for e in Int(inStart[v])..<Int(inStart[v + 1]) where !seen.contains(inFrom[e]) { seen.append(inFrom[e]) }
            degree[v] = UInt8(min(seen.count, 255))
            if !seen.isEmpty {
                grid[cellKey(lat: Double(lat[v]) / 100_000, lon: Double(lon[v]) / 100_000), default: []]
                    .append(Int32(v))
            }
        }
        return OfflineRouteGraph(lat: lat, lon: lon, outStart: outStart, outTo: outTo, outMeters: outMeters,
                                 outSeconds: outSeconds, outCode: outCode, outBearing: outBearing, inStart: inStart, inEdge: inEdge,
                                 inFrom: inFrom, degree: degree, grid: grid, landmarks: nil)
    }

    func coordinate(_ id: Int32) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: Double(lat[Int(id)]) / 100_000, longitude: Double(lon[Int(id)]) / 100_000)
    }

    /// Разные соседи узла в обе стороны.
    func neighbors(_ v: Int32) -> [Int32] {
        var result: [Int32] = []
        for e in Int(outStart[Int(v)])..<Int(outStart[Int(v) + 1]) where !result.contains(outTo[e]) {
            result.append(outTo[e])
        }
        for e in Int(inStart[Int(v)])..<Int(inStart[Int(v) + 1]) where !result.contains(inFrom[e]) {
            result.append(inFrom[e])
        }
        return result
    }

    /// Самое быстрое ребро a → b; nil — его нет.
    func arc(from a: Int32, to b: Int32) -> Int? {
        var best: Int?
        for e in Int(outStart[Int(a)])..<Int(outStart[Int(a) + 1]) where outTo[e] == b {
            if best == nil || outSeconds[e] < outSeconds[best!] { best = e }
        }
        return best
    }

    /// Ближайший узел с рёбрами не дальше `maxMeters` (по 3×3 клеткам сетки).
    func nearestNode(to point: CLLocationCoordinate2D, maxMeters: Double) -> Int32? {
        let row = Int(floor((point.latitude + 90) / 0.05)), column = Int(floor((point.longitude + 180) / 0.05))
        var best: (id: Int32, meters: Double)?
        for dr in -1...1 {
            for dc in -1...1 {
                for id in grid[(row + dr) * 10_000 + column + dc] ?? [] {
                    let c = coordinate(id)
                    let meters = GeoMath.fastDistance(point.latitude, point.longitude, c.latitude, c.longitude)
                    if meters <= maxMeters, best == nil || meters < best!.meters { best = (id, meters) }
                }
            }
        }
        return best?.id
    }

    // MARK: - Повороты

    /// Курс a → b, градусы 0…360 (плоская проекция — для углов в узле хватает).
    func bearing(_ a: Int32, _ b: Int32) -> Double {
        Self.bearing(lat: lat, lon: lon, a, b)
    }

    static func bearing(lat: [Int32], lon: [Int32], _ a: Int32, _ b: Int32) -> Double {
        let la = Double(lat[Int(a)]) / 100_000
        let dLat = Double(lat[Int(b)] - lat[Int(a)])
        let dLon = Double(lon[Int(b)] - lon[Int(a)]) * cos(la * .pi / 180)
        let degrees = atan2(dLon, dLat) * 180 / .pi
        return degrees < 0 ? degrees + 360 : degrees
    }

    /// Цена поворота a → v → b, с: как в профиле OSRM (car_radarmap.lua) —
    /// разворот и левый поворот через главную. Считается только в развилке
    /// (у дороги без ответвлений поворачивать некуда). Все дороги графа —
    /// trunk…secondary, то есть «главные» в смысле профиля; съездов граф не
    /// отличает — это приближение.
    func turnCost(from a: Int32, via v: Int32, to b: Int32) -> Double {
        guard a >= 0, b >= 0, degree[Int(v)] >= 3 else { return 0 }
        if a == b { return AppConfig.offlineUturnSeconds }
        return Self.turnCost(heading: bearing(a, v), out: bearing(v, b))
    }

    /// Цена по курсам подъезда и выезда (узел — уже развилка).
    static func turnCost(heading: Double, out: Double) -> Double {
        let deviation = ManeuverRule.signed(out - heading)
        if abs(deviation) >= AppConfig.offlineUturnDegrees { return AppConfig.offlineUturnSeconds }
        if deviation <= -AppConfig.offlineLeftTurnMinDegrees { return AppConfig.offlineLeftTurnMajorSeconds }
        return 0
    }

    // MARK: - Поиск

    /// Маршрут между узлами. С ориентирами — двунаправленный ALT, без них —
    /// A* с прямой на скорости трассы. `turnCosts` — цена поворотов в
    /// развилках (выключают тесты, сверяющие с Дейкстрой).
    func route(from start: Int32, to goal: Int32, turnCosts: Bool = true) -> Path? {
        guard Int(start) < nodeCount, Int(goal) < nodeCount, start >= 0, goal >= 0 else { return nil }
        if start == goal { return Path(points: [coordinate(start)], distance: 0, travelTime: 0) }
        if let landmarks {
            var potential = landmarks.potential(graph: self, source: start, target: goal)
            guard let found = bidirectional(start, goal, turnCosts: turnCosts, potential: { potential.average($0) })
            else { return nil }
            return path(found.nodes, turnCosts: turnCosts, expanded: found.expanded)
        }
        let goalPoint = coordinate(goal)
        let fastest = Self.speedKmh(.motorway) / 3.6
        guard let found = forward(start, goal, turnCosts: turnCosts, potential: { id in
            let c = coordinate(id)
            return GeoMath.fastDistance(c.latitude, c.longitude, goalPoint.latitude, goalPoint.longitude) / fastest
        }) else { return nil }
        return path(found.nodes, turnCosts: turnCosts, expanded: found.expanded)
    }

    /// Однонаправленный поиск с потенциалом (0 — Дейкстра, прямая — A*).
    func forward(_ start: Int32, _ goal: Int32, turnCosts: Bool,
                 potential: (Int32) -> Double) -> (nodes: [Int32], expanded: Int)? {
        let n = nodeCount
        var cost = [Double](repeating: .infinity, count: n)
        var parent = [Int32](repeating: -1, count: n)
        var closed = [Bool](repeating: false, count: n)
        var heap = OfflineHeap()
        cost[Int(start)] = 0
        heap.push(potential(start), start)
        var expanded = 0
        while let (_, current) = heap.pop() {
            let u = Int(current)
            if closed[u] { continue }
            closed[u] = true
            expanded += 1
            if current == goal { break }
            let fork = turnCosts && parent[u] >= 0 && degree[u] >= 3
            let heading = fork ? bearing(parent[u], current) : 0
            for e in Int(outStart[u])..<Int(outStart[u + 1]) {
                let next = outTo[e]
                guard !closed[Int(next)] else { continue }
                var value = cost[u] + Double(outSeconds[e])
                if fork { value += Self.turnCost(heading: heading, out: Double(outBearing[e])) }
                if value < cost[Int(next)] {
                    cost[Int(next)] = value
                    parent[Int(next)] = current
                    heap.push(value + potential(next), next)
                }
            }
        }
        guard cost[Int(goal)] < .infinity else { return nil }
        var nodes: [Int32] = [goal]
        while parent[Int(nodes[nodes.count - 1])] >= 0 { nodes.append(parent[Int(nodes[nodes.count - 1])]) }
        return (nodes.reversed(), expanded)
    }

    /// Двунаправленный поиск со средним потенциалом p (Goldberg—Harrelson):
    /// прямой ключ d_f + p, обратный d_r − p, стоп при сумме вершин двух
    /// очередей ≥ лучшего найденного μ. Цена поворота добавляется по предку
    /// в своём дереве и на стыке — это не точный поиск по рёбрам, а
    /// приближение (у развилки с поворотом ответ может быть не оптимален).
    func bidirectional(_ start: Int32, _ goal: Int32, turnCosts: Bool,
                       potential: (Int32) -> Double) -> (nodes: [Int32], expanded: Int)? {
        let n = nodeCount
        var costF = [Double](repeating: .infinity, count: n), costR = costF
        var parentF = [Int32](repeating: -1, count: n), parentR = parentF
        var closedF = [Bool](repeating: false, count: n), closedR = closedF
        var heapF = OfflineHeap(), heapR = OfflineHeap()
        costF[Int(start)] = 0
        costR[Int(goal)] = 0
        heapF.push(potential(start), start)
        heapR.push(-potential(goal), goal)
        var best = Double.infinity
        var meet: Int32 = -1
        var expanded = 0
        func offer(_ v: Int32, _ total: Double) {
            if total < best { best = total; meet = v }
        }
        while true {
            let topF = heapF.top ?? .infinity, topR = heapR.top ?? .infinity
            if topF == .infinity && topR == .infinity { break }
            if topF + topR >= best { break }
            if topF <= topR {
                guard let (_, current) = heapF.pop() else { break }
                let u = Int(current)
                if closedF[u] { continue }
                closedF[u] = true
                expanded += 1
                if costR[u] < .infinity {
                    offer(current, costF[u] + costR[u]
                          + (turnCosts ? turnCost(from: parentF[u], via: current, to: parentR[u]) : 0))
                }
                let fork = turnCosts && parentF[u] >= 0 && degree[u] >= 3
                let heading = fork ? bearing(parentF[u], current) : 0
                for e in Int(outStart[u])..<Int(outStart[u + 1]) {
                    let next = outTo[e], w = Int(next)
                    guard !closedF[w] else { continue }
                    var value = costF[u] + Double(outSeconds[e])
                    if fork { value += Self.turnCost(heading: heading, out: Double(outBearing[e])) }
                    if value < costF[w] {
                        costF[w] = value
                        parentF[w] = current
                        heapF.push(value + potential(next), next)
                        if costR[w] < .infinity {
                            offer(next, value + costR[w]
                                  + (turnCosts ? turnCost(from: current, via: next, to: parentR[w]) : 0))
                        }
                    }
                }
            } else {
                guard let (_, current) = heapR.pop() else { break }
                let u = Int(current)
                if closedR[u] { continue }
                closedR[u] = true
                expanded += 1
                if costF[u] < .infinity {
                    offer(current, costF[u] + costR[u]
                          + (turnCosts ? turnCost(from: parentF[u], via: current, to: parentR[u]) : 0))
                }
                let fork = turnCosts && parentR[u] >= 0 && degree[u] >= 3
                let leaving = fork ? bearing(current, parentR[u]) : 0
                for k in Int(inStart[u])..<Int(inStart[u + 1]) {
                    let previous = inFrom[k], w = Int(previous)
                    guard !closedR[w] else { continue }
                    var value = costR[u] + Double(outSeconds[Int(inEdge[k])])
                    if fork { value += Self.turnCost(heading: Double(outBearing[Int(inEdge[k])]), out: leaving) }
                    if value < costR[w] {
                        costR[w] = value
                        parentR[w] = current
                        heapR.push(value - potential(previous), previous)
                        if costF[w] < .infinity {
                            offer(previous, costF[w] + value
                                  + (turnCosts ? turnCost(from: parentF[w], via: previous, to: current) : 0))
                        }
                    }
                }
            }
        }
        guard meet >= 0 else { return nil }
        var head: [Int32] = [meet]
        while parentF[Int(head[head.count - 1])] >= 0 { head.append(parentF[Int(head[head.count - 1])]) }
        var nodes = Array(head.reversed())
        var cursor = meet
        while parentR[Int(cursor)] >= 0 {
            cursor = parentR[Int(cursor)]
            nodes.append(cursor)
        }
        return (nodes, expanded)
    }

    /// Путь по узлам: длина, время (с ценой поворотов на самом пути) и развилки.
    func path(_ nodes: [Int32], turnCosts: Bool, expanded: Int) -> Path? {
        guard nodes.count >= 2 else { return nil }
        var meters = 0.0, seconds = 0.0
        var along = [0.0]
        for i in 1..<nodes.count {
            guard let e = arc(from: nodes[i - 1], to: nodes[i]) else { return nil }
            meters += Double(outMeters[e])
            seconds += Double(outSeconds[e])
            along.append(meters)
            if turnCosts, i >= 2 { seconds += turnCost(from: nodes[i - 2], via: nodes[i - 1], to: nodes[i]) }
        }
        return Path(points: nodes.map(coordinate), distance: meters, travelTime: seconds,
                    turns: turns(nodes, along: along), expanded: expanded)
    }

    /// Развилки пути: курс подъезда и выезда по линии пути, курсы прочих дорог —
    /// по их цепочке на `offlineTurnBearingMeters` (10-метровые куски
    /// упрощённой линии дают шум в угле).
    func turns(_ nodes: [Int32], along: [Double]) -> [Turn] {
        guard nodes.count >= 3 else { return [] }
        let reach = AppConfig.offlineTurnBearingMeters
        var result: [Turn] = []
        for i in 1..<(nodes.count - 1) where degree[Int(nodes[i])] >= 3 {
            let v = nodes[i]
            var back = i - 1
            while back > 0, along[i] - along[back] < reach { back -= 1 }
            var ahead = i + 1
            while ahead < nodes.count - 1, along[ahead] - along[i] < reach { ahead += 1 }
            let roads = neighbors(v)
            guard let inIndex = roads.firstIndex(of: nodes[i - 1]),
                  let outIndex = roads.firstIndex(of: nodes[i + 1]) else { continue }
            var bearings: [Int] = [], entry: [Bool] = []
            for (index, road) in roads.enumerated() {
                let far = index == inIndex ? nodes[back] : index == outIndex ? nodes[ahead] : farNode(from: v, via: road)
                bearings.append(Int(bearing(v, far).rounded()) % 360)
                entry.append(arc(from: v, to: road) != nil)
            }
            result.append(Turn(along: along[i], bearingBefore: bearing(nodes[back], v),
                               bearingAfter: bearing(v, nodes[ahead]), bearings: bearings, entry: entry,
                               inIndex: inIndex, outIndex: outIndex))
        }
        return result
    }

    /// Точка дороги v → via на `offlineTurnBearingMeters` дальше — по цепочке
    /// без развилок.
    private func farNode(from v: Int32, via first: Int32) -> Int32 {
        var previous = v, current = first
        var meters = GeoMath.fastDistance(Double(lat[Int(v)]) / 100_000, Double(lon[Int(v)]) / 100_000,
                                          Double(lat[Int(first)]) / 100_000, Double(lon[Int(first)]) / 100_000)
        while meters < AppConfig.offlineTurnBearingMeters, degree[Int(current)] == 2,
              let next = neighbors(current).first(where: { $0 != previous }), next != v {
            let a = coordinate(current), b = coordinate(next)
            meters += GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude)
            previous = current
            current = next
        }
        return current
    }

    /// Маршрут между точками: обе — к ближайшему узлу трассы. nil — точки
    /// дальше `snapMeters` от графа (в городе без офлайн-улиц) или пути нет.
    func route(from: CLLocationCoordinate2D, to: CLLocationCoordinate2D,
               snapMeters: Double = AppConfig.offlineRouteSnapMeters) -> Path? {
        guard let start = nearestNode(to: from, maxMeters: snapMeters),
              let goal = nearestNode(to: to, maxMeters: snapMeters),
              let path = route(from: start, to: goal) else { return nil }
        // Подъезд к графу и от него — прямыми: честнее, чем делать вид, что
        // знаем улицы города.
        let head = GeoMath.fastDistance(from.latitude, from.longitude,
                                        path.points[0].latitude, path.points[0].longitude)
        let tail = GeoMath.fastDistance(to.latitude, to.longitude,
                                        path.points[path.points.count - 1].latitude,
                                        path.points[path.points.count - 1].longitude)
        let slow = Self.speedKmh(.unknown) / 3.6
        let turns = path.turns.map {
            Turn(along: $0.along + head, bearingBefore: $0.bearingBefore, bearingAfter: $0.bearingAfter,
                 bearings: $0.bearings, entry: $0.entry, inIndex: $0.inIndex, outIndex: $0.outIndex)
        }
        return Path(points: [from] + path.points + [to],
                    distance: path.distance + head + tail,
                    travelTime: path.travelTime + (head + tail) / slow,
                    turns: turns, expanded: path.expanded)
    }
}

/// Двоичная куча по приоритету — для поиска.
nonisolated struct OfflineHeap {
    private var items: [(Double, Int32)] = []

    var top: Double? { items.first?.0 }

    mutating func push(_ priority: Double, _ value: Int32) {
        items.append((priority, value))
        var child = items.count - 1
        while child > 0 {
            let parent = (child - 1) / 2
            guard items[child].0 < items[parent].0 else { break }
            items.swapAt(child, parent)
            child = parent
        }
    }

    mutating func pop() -> (Double, Int32)? {
        guard !items.isEmpty else { return nil }
        items.swapAt(0, items.count - 1)
        let top = items.removeLast()
        var parent = 0
        while true {
            let left = 2 * parent + 1, right = left + 1
            var smallest = parent
            if left < items.count, items[left].0 < items[smallest].0 { smallest = left }
            if right < items.count, items[right].0 < items[smallest].0 { smallest = right }
            guard smallest != parent else { break }
            items.swapAt(parent, smallest)
            parent = smallest
        }
        return top
    }
}
