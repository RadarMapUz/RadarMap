//
//  OfflineRouteGraphTests.swift
//  RadarMapTests
//
//  Маршрут без сети (12б.10): A* на синтетическом графе — кратчайший по
//  времени, однонаправленные и кольца только по ходу, точка далеко от трасс
//  — маршрута нет, индекс графа без подписи/с чужим размером не принимается.
//

import XCTest
import CoreLocation
@testable import RadarMap

final class OfflineRouteGraphTests: XCTestCase {
    private func p(_ lat: Double, _ lon: Double) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: lat, longitude: lon)
    }

    private func line(_ points: [CLLocationCoordinate2D], _ kind: RoadClass = .primary,
                      oneWay: Bool = false, ring: Bool = false) -> RoadLine {
        RoadLine(points: points, kind: kind, isOneWay: oneWay, isDetailed: true, isRing: ring)
    }

    /// Квадрат 0.1° (~11 км): короткий путь по второстепенной A→B→D, длинный
    /// по трассе A→C→D быстрее.
    func testFastestByTimeNotByLength() throws {
        let a = p(41.0, 69.0), b = p(41.1, 69.0), c = p(41.0, 69.15), d = p(41.1, 69.1)
        let graph = OfflineRouteGraph.build([
            line([a, b], .secondary), line([b, d], .secondary),
            line([a, c], .motorway), line([c, d], .motorway),
        ])
        let path = try XCTUnwrap(graph.route(from: a, to: d, snapMeters: 100))
        XCTAssertTrue(path.points.contains { abs($0.longitude - 69.15) < 1e-6 }, "по трассе через C")
        XCTAssertGreaterThan(path.distance, 18_000)
    }

    func testOneWayAndRingFollowPointOrder() {
        let a = p(41.0, 69.0), b = p(41.05, 69.0)
        let oneway = OfflineRouteGraph.build([line([a, b], oneWay: true)])
        XCTAssertNotNil(oneway.route(from: a, to: b, snapMeters: 100))
        XCTAssertNil(oneway.route(from: b, to: a, snapMeters: 100), "против одностороннего — нет пути")
        let ring = OfflineRouteGraph.build([line([a, b], ring: true)])
        XCTAssertNil(ring.route(from: b, to: a, snapMeters: 100), "кольцо — по ходу точек, хоть шевронов и нет")
    }

    func testSharedPointsJoinWays() {
        let a = p(41.0, 69.0), j = p(41.02, 69.02), b = p(41.04, 69.0)
        let graph = OfflineRouteGraph.build([line([a, j]), line([j, b])])
        XCTAssertNotNil(graph.route(from: a, to: b, snapMeters: 100), "общая точка — узел, линии связаны")
        let apart = OfflineRouteGraph.build([line([a, j]), line([p(41.02001, 69.02), b])])
        XCTAssertNil(apart.route(from: a, to: b, snapMeters: 100), "разные точки — разные узлы")
    }

    func testFarFromHighwaysIsNoRoute() {
        let graph = OfflineRouteGraph.build([line([p(41.0, 69.0), p(41.1, 69.0)])])
        XCTAssertNil(graph.route(from: p(41.0, 69.2), to: p(41.1, 69.0)),
                     "17 км от трассы — без улиц города маршрут был бы враньём")
        let near = graph.route(from: p(41.001, 69.001), to: p(41.099, 69.0))
        XCTAssertEqual(near?.points.first?.latitude, 41.001, "подъезд к графу — от самой точки")
    }

    func testManifestRules() throws {
        func manifest(_ json: String) throws -> RouteGraphManifest {
            try JSONDecoder().decode(RouteGraphManifest.self, from: Data(json.utf8))
        }
        let good = try manifest(#"{"format":1,"version":3,"files":[{"format":1,"name":"route_graph.abcdef0123456789.json","sha256":"\#(String(repeating: "a", count: 64))","bytes":3000000}]}"#)
        XCTAssertNotNil(good.usableFile)
        let huge = try manifest(#"{"format":1,"version":3,"files":[{"format":1,"name":"route_graph.x.json","sha256":"\#(String(repeating: "a", count: 64))","bytes":99000000}]}"#)
        XCTAssertNil(huge.usableFile, "размер вне потолка — не верить")
        let path = try manifest(#"{"format":1,"version":3,"files":[{"format":1,"name":"../etc/passwd","sha256":"\#(String(repeating: "a", count: 64))","bytes":100}]}"#)
        XCTAssertNil(path.usableFile, "имя с путём — не верить")
    }

    /// Порядок величины: граф страны — сотни тысяч узлов. Сетка 200×200
    /// (40 000 узлов) строится и проходится из угла в угол за доли секунды
    /// даже в отладочной сборке — маршрут без сети не повиснет на минуту.
    func testRealisticSizeIsFast() throws {
        let n = 200, step = 0.002
        var lines: [RoadLine] = []
        for row in 0..<n {
            lines.append(line((0..<n).map { p(41.0 + Double(row) * step, 69.0 + Double($0) * step) }, .secondary))
        }
        for column in 0..<n {
            lines.append(line((0..<n).map { p(41.0 + Double($0) * step, 69.0 + Double(column) * step) }, .secondary))
        }
        let started = Date()
        let graph = OfflineRouteGraph.build(lines)
        let path = try XCTUnwrap(graph.route(from: p(41.0, 69.0), to: p(41.0 + Double(n - 1) * step, 69.0 + Double(n - 1) * step)))
        let elapsed = Date().timeIntervalSince(started)
        XCTAssertEqual(graph.nodeCount, n * n)
        XCTAssertGreaterThan(path.points.count, n)
        XCTAssertLessThan(elapsed, 3.0, "сборка и A* на 40 000 узлов: \(elapsed) с")
    }

    // MARK: - ALT, повороты, манёвры (М7 плана 03.12)

    /// Сетка n×n развилок (шаг 0.01°), каждое ребро — `sub` промежуточных
    /// точек, скорость ребра случайная (до 25 м/с — прямая на скорости
    /// трассы остаётся нижней границей), 5 % рёбер односторонние, 10 % нет.
    static func syntheticGrid(n: Int, sub: Int, seed: UInt64) -> OfflineRouteGraph {
        var state = seed
        func random() -> Double {
            state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Double(state >> 11) / Double(UInt64(1) << 53)
        }
        var lat: [Int32] = [], lon: [Int32] = [], arcs: [OfflineRouteGraph.Arc] = []
        func add(_ la: Int32, _ lo: Int32) -> Int32 {
            lat.append(la); lon.append(lo)
            return Int32(lat.count - 1)
        }
        for row in 0..<n {
            for column in 0..<n { _ = add(4_100_000 + Int32(row) * 1000, 6_900_000 + Int32(column) * 1000) }
        }
        func link(_ a: Int32, _ b: Int32) {
            let speed = [25.0, 22.2, 18.0, 13.9][Int(random() * 4)] * (0.5 + 0.5 * random())
            let oneWay = random() < 0.05
            var previous = a
            for k in 1...(sub + 1) {
                let t = Double(k) / Double(sub + 1)
                let node = k == sub + 1 ? b
                    : add(Int32(Double(lat[Int(a)]) + t * Double(lat[Int(b)] - lat[Int(a)])),
                          Int32(Double(lon[Int(a)]) + t * Double(lon[Int(b)] - lon[Int(a)])))
                let meters = GeoMath.fastDistance(Double(lat[Int(previous)]) / 1e5, Double(lon[Int(previous)]) / 1e5,
                                                  Double(lat[Int(node)]) / 1e5, Double(lon[Int(node)]) / 1e5)
                arcs.append(.init(from: previous, to: node, meters: Float(meters), seconds: Float(meters / speed), code: 2))
                if !oneWay {
                    arcs.append(.init(from: node, to: previous, meters: Float(meters), seconds: Float(meters / speed), code: 2))
                }
                previous = node
            }
        }
        for row in 0..<n {
            for column in 0..<n {
                let id = Int32(row * n + column)
                if column + 1 < n, random() < 0.9 { link(id, id + 1) }
                if row + 1 < n, random() < 0.9 { link(id, id + Int32(n)) }
            }
        }
        return OfflineRouteGraph.make(lat: lat, lon: lon, arcs: arcs)
    }

    func testALTMatchesDijkstraAndExpandsFewer() throws {
        var graph = Self.syntheticGrid(n: 50, sub: 2, seed: 42)
        let landmarks = try XCTUnwrap(OfflineLandmarks.build(graph: graph, count: 16))
        XCTAssertEqual(landmarks.count, 16)
        var state: UInt64 = 7
        var dijkstra = 0, aStar = 0, alt = 0, pairs = 0
        while pairs < 10 {
            state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            let s = Int32((state >> 33) % 2500)
            state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            let t = Int32((state >> 33) % 2500)
            guard s != t, let exact = graph.forward(s, t, turnCosts: false, potential: { _ in 0 }) else { continue }
            let reference = try XCTUnwrap(graph.path(exact.nodes, turnCosts: false, expanded: exact.expanded))
            graph.landmarks = nil
            let plain = try XCTUnwrap(graph.route(from: s, to: t, turnCosts: false))
            graph.landmarks = landmarks
            let fast = try XCTUnwrap(graph.route(from: s, to: t, turnCosts: false))
            XCTAssertEqual(plain.travelTime, reference.travelTime, accuracy: 0.01, "A* — кратчайший")
            // Таблицы округлены до единицы хранения (2 с): оценка согласована
            // с точностью до неё, и ALT может уступить Дейкстре доли секунды.
            XCTAssertEqual(fast.travelTime, reference.travelTime, accuracy: 2 * landmarks.unit, "пара \(s)→\(t)")
            XCTAssertGreaterThanOrEqual(fast.travelTime, reference.travelTime - 0.01, "быстрее кратчайшего не бывает")
            dijkstra += exact.expanded; aStar += plain.expanded; alt += fast.expanded
            pairs += 1
        }
        print("раскрыто узлов на 10 парах: Дейкстра \(dijkstra), A* \(aStar), ALT \(alt)")
        XCTAssertLessThan(alt * 4, aStar, "ALT раскрывает в разы меньше A*")
    }

    func testLandmarksFileRoundTripAndForeignGraphRefused() throws {
        let graph = Self.syntheticGrid(n: 8, sub: 1, seed: 3)
        let built = try XCTUnwrap(OfflineLandmarks.build(graph: graph, count: 4))
        let anchors = built.anchorOf.indices.filter { built.anchorOf[$0] >= 0 }.map(Int32.init)
        func file(nodes: Int, hash: UInt32) -> Data {
            var bytes = Array("RMAL".utf8)
            func u16(_ v: UInt16) { bytes += [UInt8(v & 0xFF), UInt8(v >> 8)] }
            func u32(_ v: UInt32) { for shift in [0, 8, 16, 24] { bytes.append(UInt8((v >> UInt32(shift)) & 0xFF)) } }
            u16(1); u16(UInt16(built.count)); u32(UInt32(nodes)); u32(UInt32(anchors.count)); u32(hash)
            u16(UInt16(built.unit)); u16(0)
            anchors.forEach { u32(UInt32($0)) }
            built.forward.forEach(u16)
            built.backward.forEach(u16)
            return Data(bytes)
        }
        let hash = OfflineLandmarks.coordinateHash(graph: graph, anchors: anchors)
        let decoded = try OfflineLandmarks.decode(file(nodes: graph.nodeCount, hash: hash), graph: graph)
        XCTAssertEqual(decoded.forward, built.forward)
        XCTAssertEqual(decoded.chainOf, built.chainOf)
        XCTAssertThrowsError(try OfflineLandmarks.decode(file(nodes: graph.nodeCount + 1, hash: hash), graph: graph))
        XCTAssertThrowsError(try OfflineLandmarks.decode(file(nodes: graph.nodeCount, hash: hash ^ 1), graph: graph),
                             "ориентиры чужого графа — не верить")
        XCTAssertThrowsError(try OfflineLandmarks.decode(Data("RMAL".utf8), graph: graph))
    }

    func testOldIndexWithoutLandmarksStillReads() throws {
        let sha = String(repeating: "a", count: 64)
        let old = try JSONDecoder().decode(RouteGraphManifest.self, from: Data(#"{"format":1,"version":3,"files":[{"format":1,"name":"route_graph.abcdef0123456789.json","sha256":"\#(sha)","bytes":3000000}]}"#.utf8))
        XCTAssertNotNil(old.usableFile)
        XCTAssertNil(old.landmarksFile)
        let new = try JSONDecoder().decode(RouteGraphManifest.self, from: Data(#"{"format":1,"version":3,"files":[{"format":1,"name":"route_graph.abcdef0123456789.json","sha256":"\#(sha)","bytes":3000000},{"format":2,"name":"route_graph.0123456789abcdef.alt","sha256":"\#(sha)","bytes":2000000}]}"#.utf8))
        XCTAssertEqual(new.usableFile?.name, "route_graph.abcdef0123456789.json", "старый файл — по-прежнему первый формата 1")
        XCTAssertEqual(new.landmarksFile?.name, "route_graph.0123456789abcdef.alt")
        // Граф без ориентиров — прежний A*.
        let graph = OfflineRouteGraph.build([line([p(41.0, 69.0), p(41.0, 69.1)])])
        XCTAssertNil(graph.landmarks)
        XCTAssertNotNil(graph.route(from: p(41.0, 69.0), to: p(41.0, 69.1), snapMeters: 100))
    }

    /// a → v на восток, у v ответвление назад-вбок к b и дорога дальше к c.
    /// Через v на 20 с быстрее прямой a → b, но в v — разворот (40 с).
    func testUturnIsPenalized() throws {
        let lat: [Int32] = [4_100_000, 4_100_000, 4_100_000, 4_100_050]
        let lon: [Int32] = [6_900_000, 6_901_000, 6_902_000, 6_900_000]
        func arc(_ a: Int32, _ b: Int32, _ seconds: Float) -> [OfflineRouteGraph.Arc] {
            [.init(from: a, to: b, meters: 1000, seconds: seconds, code: 2),
             .init(from: b, to: a, meters: 1000, seconds: seconds, code: 2)]
        }
        let graph = OfflineRouteGraph.make(lat: lat, lon: lon,
                                           arcs: arc(0, 1, 50) + arc(1, 2, 50) + arc(1, 3, 50) + arc(0, 3, 120))
        XCTAssertEqual(graph.turnCost(from: 0, via: 1, to: 3), AppConfig.offlineUturnSeconds)
        let free = try XCTUnwrap(graph.route(from: 0, to: 3, turnCosts: false))
        XCTAssertEqual(free.points.count, 3, "без цены поворотов — через разворот")
        let priced = try XCTUnwrap(graph.route(from: 0, to: 3))
        XCTAssertEqual(priced.points.count, 2, "с ценой — прямая")
        XCTAssertEqual(priced.travelTime, 120, accuracy: 0.01)
    }

    func testLeftTurnAcrossMainCostsTime() {
        // T-перекрёсток: с запада на восток, у v дорога на север (налево) и на юг (направо).
        let lat: [Int32] = [4_100_000, 4_100_000, 4_100_000, 4_101_000, 4_099_000]
        let lon: [Int32] = [6_900_000, 6_901_000, 6_902_000, 6_901_000, 6_901_000]
        let arcs = [(0, 1), (1, 2), (1, 3), (1, 4)].flatMap { pair -> [OfflineRouteGraph.Arc] in
            [.init(from: Int32(pair.0), to: Int32(pair.1), meters: 1000, seconds: 50, code: 2),
             .init(from: Int32(pair.1), to: Int32(pair.0), meters: 1000, seconds: 50, code: 2)]
        }
        let graph = OfflineRouteGraph.make(lat: lat, lon: lon, arcs: arcs)
        XCTAssertEqual(graph.turnCost(from: 0, via: 1, to: 3), AppConfig.offlineLeftTurnMajorSeconds)
        XCTAssertEqual(graph.turnCost(from: 0, via: 1, to: 4), 0, "направо — без ожидания")
        XCTAssertEqual(graph.turnCost(from: 0, via: 1, to: 2), 0, "прямо — без ожидания")
    }

    /// Шаги офлайн-маршрута — тем же правилом, что шаги OSRM: налево в
    /// развилке — «поверните налево», прямо через перекрёсток — молча.
    func testOfflineManeuvers() throws {
        let graph = OfflineRouteGraph.build([
            line([p(41.0, 69.0), p(41.0, 69.01), p(41.0, 69.02)]),
            line([p(40.99, 69.01), p(41.0, 69.01), p(41.01, 69.01)]),
        ])
        let left = try XCTUnwrap(graph.route(from: p(41.0, 69.0), to: p(41.01, 69.01), snapMeters: 100))
        XCTAssertEqual(left.turns.count, 1)
        let steps = RouteService.offlineSteps(left, language: "ru")
        XCTAssertEqual(steps.map(\.kind), [.left, .arrive])
        XCTAssertEqual(steps[0].distanceAlong, 843, accuracy: 10)
        let straight = try XCTUnwrap(graph.route(from: p(41.0, 69.0), to: p(41.0, 69.02), snapMeters: 100))
        XCTAssertEqual(RouteService.offlineSteps(straight, language: "ru").map(\.kind), [.arrive],
                       "прямо через перекрёсток — без команды")
        let right = try XCTUnwrap(graph.route(from: p(41.0, 69.0), to: p(40.99, 69.01), snapMeters: 100))
        XCTAssertEqual(RouteService.offlineSteps(right, language: "ru").first?.kind, .right)
    }
}
