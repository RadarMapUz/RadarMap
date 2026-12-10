//
//  JunctionInsetTests.swift
//  RadarMapTests
//
//  Врезка сложной развязки (план 25.10): какой узел сложный — только по
//  данным маршрута; когда врезка видна — окно подъезда, без мигания; какой
//  кусок линии и в каком масштабе на ней лежит.
//

import CoreLocation
import MapKit
import XCTest
@testable import RadarMap

final class JunctionInsetTests: XCTestCase {

    private typealias J = JunctionInset
    private typealias OSRM = RouteService.OSRMResponse

    /// Узел: подъезд с юга (курс 0), дорога подъезда — 180.
    private func facts(_ type: String, after: Double, bearings: [Int], out: Int,
                       ringExits: Int? = nil, multiLevel: Bool? = nil) -> J.Facts {
        J.Facts(type: type,
                node: ManeuverRule.node(bearingBefore: 0, bearingAfter: after, bearings: bearings, entry: nil,
                                        inIndex: bearings.firstIndex(of: 180), outIndex: out),
                roads: bearings.count, ringExits: ringExits, multiLevel: multiLevel)
    }

    // MARK: - Сложный ли узел

    func testRampsAndForksAreComplex() {
        XCTAssertEqual(J.reason(facts: facts("off ramp", after: 20, bearings: [0, 20, 180], out: 1), kind: .slightRight),
                       .ramp)
        XCTAssertEqual(J.reason(facts: facts("fork", after: -15, bearings: [345, 15, 180], out: 0), kind: .slightLeft),
                       .ramp)
        XCTAssertEqual(J.reason(facts: facts("on ramp", after: 30, bearings: [0, 30, 180], out: 1), kind: .slightRight),
                       .ramp)
    }

    func testPlainTurnOnACrossIsNotComplex() {
        let cross = facts("turn", after: 270, bearings: [0, 90, 180, 270], out: 3)
        XCTAssertNil(J.reason(facts: cross, kind: .left), "налево на крестовине видно и без картинки")
        XCTAssertNil(J.reason(facts: facts("turn", after: 90, bearings: [0, 90, 180, 270], out: 1), kind: .right))
    }

    func testStraightThroughIsNeverComplex() {
        XCTAssertNil(J.reason(facts: facts("turn", after: 0, bearings: [0, 60, 120, 180, 240, 300], out: 0),
                              kind: .straight))
    }

    func testTeeJunctionIsNotComplex() {
        XCTAssertNil(J.reason(facts: facts("turn", after: 270, bearings: [90, 180, 270], out: 2), kind: .left),
                     "две другие дороги — меньше трёх")
    }

    func testFiveLegsMakeAnyTurnComplex() {
        XCTAssertEqual(J.reason(facts: facts("turn", after: 270, bearings: [0, 60, 120, 180, 270], out: 4),
                                kind: .left), .crossroads)
    }

    func testRivalNextToOurExitMakesTurnComplex() {
        // Наш выход 80°, рядом дорога на 105° — на крестовине без картинки не понять.
        XCTAssertEqual(J.reason(facts: facts("turn", after: 80, bearings: [0, 80, 105, 180], out: 1), kind: .right),
                       .crossroads)
    }

    func testSharpSlightAndUturnOnACrossAreComplex() {
        let cross = [0, 90, 180, 270]
        XCTAssertEqual(J.reason(facts: facts("turn", after: 90, bearings: cross, out: 1), kind: .sharpRight),
                       .crossroads)
        XCTAssertEqual(J.reason(facts: facts("turn", after: 90, bearings: cross, out: 1), kind: .slightRight),
                       .crossroads)
        XCTAssertEqual(J.reason(facts: facts("continue", after: 180, bearings: cross, out: 2), kind: .uturn),
                       .crossroads)
    }

    func testRoundaboutNeedsThreeExits() {
        let ring = facts("roundabout", after: 90, bearings: [0, 90, 180], out: 1, ringExits: 3)
        XCTAssertEqual(J.reason(facts: ring, kind: .roundabout), .roundabout)
        let small = facts("roundabout", after: 90, bearings: [0, 90, 180], out: 1, ringExits: 2)
        XCTAssertNil(J.reason(facts: small, kind: .roundabout))
        let unknown = facts("rotary", after: 90, bearings: [0, 90, 180], out: 1, ringExits: nil)
        XCTAssertNil(J.reason(facts: unknown, kind: .roundabout), "съездов не знаем — врезки нет")
    }

    func testRingExitsAreALowerBound() {
        XCTAssertEqual(J.ringExits(exit: 1, ringNodes: 3), 3)
        XCTAssertEqual(J.ringExits(exit: 4, ringNodes: 1), 4)
        XCTAssertNil(J.ringExits(exit: nil, ringNodes: 0))
    }

    func testMultiLevelNeedsATurn() {
        let tee = facts("turn", after: 90, bearings: [90, 180, 270], out: 0, multiLevel: true)
        XCTAssertEqual(J.reason(facts: tee, kind: .right), .multiLevel)
        XCTAssertNil(J.reason(facts: tee, kind: .straight), "под эстакадой прямо — не манёвр")
    }

    func testNoDataNoInset() {
        XCTAssertNil(J.reason(facts: nil, kind: .left))
        XCTAssertNil(J.reason(facts: facts("turn", after: 90, bearings: [0, 90, 180, 270, 300], out: 1), kind: nil))
        XCTAssertNil(J.reason(facts: J.Facts(type: "turn", node: nil, roads: nil), kind: .sharpLeft),
                     "дорог узла не знаем — сложность не выдумываем")
        XCTAssertNil(J.reason(facts: facts("arrive", after: 0, bearings: [0, 180], out: 0), kind: .arrive))
    }

    func testCrossWithoutGeometryIsTreatedAsObvious() {
        XCTAssertNil(J.reason(facts: J.Facts(type: "turn", node: nil, roads: 4), kind: .left))
        XCTAssertEqual(J.reason(facts: J.Facts(type: "turn", node: nil, roads: 5), kind: .left), .crossroads)
    }

    func testMultiLevelComesOnlyFromDetailedRoads() {
        let p = [CLLocationCoordinate2D(latitude: 41.3, longitude: 69.25),
                 CLLocationCoordinate2D(latitude: 41.301, longitude: 69.25)]
        let ground = RoadLine(points: p, kind: .primary, level: 0, isDetailed: true)
        let bridge = RoadLine(points: p, kind: .trunk, level: 1, isDetailed: true)
        let guess = RoadLine(points: p)
        XCTAssertEqual(J.multiLevel(roads: [ground, bridge]), true)
        XCTAssertEqual(J.multiLevel(roads: [ground, ground]), false)
        XCTAssertNil(J.multiLevel(roads: [guess, guess]), "индекс лимитов уровней не знает")
        XCTAssertNil(J.multiLevel(roads: []))
    }

    func testFactsFromAnOSRMStep() throws {
        let ring = OSRM.Step(distance: 120, name: "",
                             maneuver: OSRM.Maneuver(type: "roundabout", modifier: "right", exit: 2,
                                                     bearingBefore: 0, bearingAfter: 90),
                             intersections: [OSRM.Intersection(lanes: nil, bearings: [0, 180], inIndex: 1, outIndex: 0),
                                             OSRM.Intersection(lanes: nil, bearings: [0, 90, 200]),
                                             OSRM.Intersection(lanes: nil, bearings: [0, 90, 270]),
                                             OSRM.Intersection(lanes: nil, bearings: [0, 90, 270])])
        let built = try XCTUnwrap(RouteService.maneuverStep(ring, at: 400, language: "ru"))
        XCTAssertEqual(built.junction?.ringExits, 3)
        XCTAssertEqual(built.junctionReason, .roundabout)

        let ramp = OSRM.Step(distance: 300, name: "",
                             maneuver: OSRM.Maneuver(type: "off ramp", modifier: "slight right", exit: nil,
                                                     bearingBefore: 0, bearingAfter: 20),
                             intersections: [OSRM.Intersection(lanes: nil, bearings: [0, 20, 180],
                                                               inIndex: 2, outIndex: 1)])
        XCTAssertEqual(try XCTUnwrap(RouteService.maneuverStep(ramp, at: 900, language: "ru")).junctionReason, .ramp)
    }

    // MARK: - Когда видна

    private func input(_ distance: Double, speed: Double = 50, along: Double? = 1_000,
                       reason: J.Reason? = .ramp, onRoute: Bool = true, cool: Bool = true,
                       alerting: Bool = false) -> J.Input {
        J.Input(stepAlong: along, reason: reason, distance: distance, speedKmh: speed,
                onRoute: onRoute, cool: cool, alerting: alerting)
    }

    func testShowsOnlyInsideTheApproachWindow() {
        // 50 км/ч → окно 15 с ≈ 208 м, врезка — с опережением 60 м.
        XCTAssertEqual(J.next(.idle, input(900)), .idle)
        XCTAssertEqual(J.next(.idle, input(400)), .prepare(1_000), "снимок готовится заранее")
        XCTAssertEqual(J.next(.idle, input(260)), .show(1_000), "до окна камеры поездки — на свою кромку")
        XCTAssertEqual(J.next(.idle, input(290)), .prepare(1_000))
        XCTAssertEqual(J.next(.idle, input(30)), .prepare(1_000), "у самого узла не выскакивает")
    }

    func testWindowFollowsSpeedWithinItsBounds() {
        XCTAssertEqual(J.next(.idle, input(500, speed: 130)), .show(1_000), "трасса — окно 450 м")
        XCTAssertEqual(J.next(.idle, input(520, speed: 130)), .prepare(1_000))
        XCTAssertEqual(J.next(.idle, input(230, speed: 10)), .prepare(1_000), "стоя окно не уже 150 м")
        XCTAssertEqual(J.next(.idle, input(200, speed: 10)), .show(1_000))
    }

    func testShownInsetDoesNotBlink() {
        var phase = J.next(.idle, input(400, speed: 110))
        XCTAssertEqual(phase, .show(1_000))
        // Притормозили на подъезде: окно сузилось до 150 м, а врезка остаётся.
        for distance in stride(from: 540.0, through: 20, by: -40) {
            phase = J.next(phase, input(distance, speed: 20))
            XCTAssertEqual(phase, .show(1_000), "на \(distance) м")
        }
    }

    func testHidesAfterTheNodeAndOffRoute() {
        let shown = J.Phase.show(1_000)
        XCTAssertEqual(J.next(shown, input(600, along: 1_600, reason: nil)), .idle,
                       "проехали — ближайшим стал простой манёвр")
        XCTAssertEqual(J.next(shown, input(120, onRoute: false)), .idle, "съехали с маршрута")
        XCTAssertEqual(J.next(shown, input(700)), .idle, "перестроение отодвинуло узел")
        XCTAssertEqual(J.next(shown, input(-5)), .idle)
    }

    func testNextComplexNodeStartsItsOwnApproach() {
        XCTAssertEqual(J.next(.show(1_000), input(380, along: 1_400)), .prepare(1_400),
                       "следующий сложный узел — со своего окна, не сразу")
    }

    func testCameraAlertAndHotPhoneHideIt() {
        XCTAssertEqual(J.next(.show(1_000), input(150, alerting: true)), .prepare(1_000),
                       "предупреждение о камере важнее")
        XCTAssertEqual(J.next(.idle, input(150, alerting: true)), .prepare(1_000))
        XCTAssertEqual(J.next(.prepare(1_000), input(150)), .show(1_000), "камеру проехали — врезка вернулась")
        XCTAssertEqual(J.next(.show(1_000), input(150, cool: false)), .idle, "горячий телефон")
    }

    func testSimpleNodeNeverShows() {
        XCTAssertEqual(J.next(.idle, input(150, reason: nil)), .idle)
        XCTAssertEqual(J.next(.idle, input(150, along: nil)), .idle)
    }

    func testDebugForcedShowsAnyManeuver() {
        var forced = input(2_000, reason: nil, cool: false, alerting: true)
        forced.forced = true
        XCTAssertEqual(J.next(.idle, forced), .show(1_000))
        forced.onRoute = false
        XCTAssertEqual(J.next(.idle, forced), .idle)
    }

    // MARK: - Картинка

    func testStripHeightStaysInItsBounds() {
        XCTAssertEqual(J.stripHeight(width: 361), 361 * AppConfig.junctionInsetHeightShare, accuracy: 0.01)
        XCTAssertEqual(J.stripHeight(width: 200), AppConfig.junctionInsetMinHeight)
        XCTAssertEqual(J.stripHeight(width: 900), AppConfig.junctionInsetMaxHeight)
    }

    func testZoomFitsTheNodeAndIsClamped() {
        let cross = J.zoom(reach: J.reach(.crossroads), halfHeight: 83, latitude: 41.3)
        XCTAssertGreaterThanOrEqual(cross, DriveCamera.laneZoom, "у крестовины видны полосы")
        XCTAssertLessThanOrEqual(cross, AppConfig.junctionInsetMaxZoom)
        let ramp = J.zoom(reach: J.reach(.ramp), halfHeight: 83, latitude: 41.3)
        XCTAssertLessThan(ramp, cross, "съезд длиннее — снимок мельче")
        XCTAssertEqual(J.zoom(reach: 1, halfHeight: 83, latitude: 41.3), AppConfig.junctionInsetMaxZoom)
        XCTAssertEqual(J.zoom(reach: 10_000, halfHeight: 83, latitude: 41.3), AppConfig.junctionInsetMinZoom)
        // Проверка формулы: z17 на 41,3° — около 0,45 м на точку.
        let metersPerPoint = 40_075_016.686 * cos(41.3 * .pi / 180) / 512 / pow(2, 17)
        XCTAssertEqual(J.zoom(reach: metersPerPoint * 100, halfHeight: 100, latitude: 41.3), 17, accuracy: 1e-9)
    }

    /// Линия: 300 м на север, затем 200 м на восток.
    private func lShape() -> (points: [MKMapPoint], cumulative: [Double]) {
        let start = CLLocationCoordinate2D(latitude: 41.30, longitude: 69.25)
        let corner = CLLocationCoordinate2D(latitude: 41.30 + 300 / 111_195, longitude: 69.25)
        let end = CLLocationCoordinate2D(latitude: corner.latitude,
                                         longitude: 69.25 + 200 / (111_195 * cos(41.3027 * .pi / 180)))
        var points: [MKMapPoint] = []
        for i in 0...6 { points.append(MKMapPoint(CLLocationCoordinate2D(
            latitude: start.latitude + (corner.latitude - start.latitude) * Double(i) / 6, longitude: 69.25))) }
        for i in 1...4 { points.append(MKMapPoint(CLLocationCoordinate2D(
            latitude: corner.latitude, longitude: corner.longitude + (end.longitude - corner.longitude) * Double(i) / 4))) }
        var cumulative = [0.0]
        for i in 1..<points.count { cumulative.append(cumulative[i - 1] + points[i - 1].distance(to: points[i])) }
        return (points, cumulative)
    }

    func testGeometryFacesTheApproachAndCarriesTheTurn() throws {
        let line = lShape()
        let corner = line.cumulative[6]
        let g = try XCTUnwrap(J.geometry(along: corner, reason: .crossroads, points: line.points,
                                         cumulative: line.cumulative))
        XCTAssertEqual(GeoMath.angleDifference(g.course, 0), 0, accuracy: 1, "верх картинки — курс подъезда")
        XCTAssertEqual(MKMapPoint(g.node).distance(to: line.points[6]), 0, accuracy: 0.5)
        let arrowEnd = try XCTUnwrap(g.arrow.last)
        XCTAssertGreaterThan(arrowEnd.longitude, g.node.longitude, "стрелка уходит на восток")
        XCTAssertEqual(MKMapPoint(arrowEnd).distance(to: MKMapPoint(g.node)),
                       AppConfig.junctionInsetArrowAheadMeters, accuracy: 0.5)
        let arrowStart = try XCTUnwrap(g.arrow.first)
        XCTAssertEqual(MKMapPoint(arrowStart).distance(to: MKMapPoint(g.node)),
                       AppConfig.junctionInsetArrowBackMeters, accuracy: 0.5)
        XCTAssertGreaterThan(g.path.count, g.arrow.count, "линия длиннее стрелки")
    }

    func testGeometryNeedsAnApproach() {
        let line = lShape()
        XCTAssertNil(J.geometry(along: 5, reason: nil, points: line.points, cumulative: line.cumulative),
                     "подъезда нет — курса нет")
        XCTAssertNil(J.geometry(along: 10_000, reason: nil, points: line.points, cumulative: line.cumulative))
        XCTAssertNil(J.geometry(along: 100, reason: nil, points: [], cumulative: []))
    }

    func testSliceIsClippedToTheLine() {
        let line = lShape()
        let all = J.slice(line.points, line.cumulative, from: -100, to: 10_000)
        XCTAssertEqual(all.count, line.points.count, "за краями линии — сама линия")
        let middle = J.slice(line.points, line.cumulative, from: 70, to: 170)
        XCTAssertEqual(middle.count, 4, "края интерполируются, точки внутри (100 и 150 м) — как есть")
        XCTAssertEqual(middle[0].distance(to: line.points[0]), 70, accuracy: 0.5)
        XCTAssertTrue(J.slice(line.points, line.cumulative, from: 200, to: 100).isEmpty)
    }

    func testKeyIgnoresCourseJitter() throws {
        let line = lShape()
        let g = try XCTUnwrap(J.geometry(along: line.cumulative[6], reason: .ramp, points: line.points,
                                         cumulative: line.cumulative))
        let jittered = J.Geometry(node: g.node, course: g.course + 1.5, path: g.path, arrow: g.arrow)
        XCTAssertEqual(J.Key(geometry: g, reason: .ramp, daylight: true, width: 361, height: 166),
                       J.Key(geometry: jittered, reason: .ramp, daylight: true, width: 361.2, height: 166))
        XCTAssertNotEqual(J.Key(geometry: g, reason: .ramp, daylight: true, width: 361, height: 166),
                          J.Key(geometry: g, reason: .ramp, daylight: false, width: 361, height: 166),
                          "ночью — свой снимок")
    }
}
