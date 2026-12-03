//
//  RouteTrafficCoverageTests.swift
//  RadarMapTests
//
//  Правило 6.3 (этап Е): цвет линии маршрута по покрытию живыми данными.
//  «Нет данных» — не «свободно»; три набора покрытия — полное, частичное,
//  пустое; время прибытия без цвета при покрытии ниже порога.
//

import CoreLocation
import MapKit
import XCTest
@testable import RadarMap

final class RouteTrafficCoverageTests: XCTestCase {

    private let base = CLLocationCoordinate2D(latitude: 41.3000, longitude: 69.2800)

    private func north(_ meters: Double) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: base.latitude + meters / 111_320, longitude: base.longitude)
    }

    private func edge(_ from: Double, _ to: Double, level: Int, source: TrafficEdge.Source = .live) -> TrafficEdge {
        TrafficEdge(a: north(from), b: north(to), level: level,
                    kmh: level == 3 ? 5 : level == 2 ? 20 : 55, modelKmh: 60, source: source)
    }

    private func snapshot(_ edges: [TrafficEdge]) -> TrafficSnapshot {
        TrafficSnapshot(generated: Date(), edges: edges)
    }

    /// Прямой километр на север.
    private let route: [CLLocationCoordinate2D] = [0.0, 500, 1_000].map {
        CLLocationCoordinate2D(latitude: 41.3000 + $0 / 111_320, longitude: 69.2800)
    }

    private func length(_ piece: RouteTraffic.Piece) -> Double {
        zip(piece.coordinates, piece.coordinates.dropFirst()).reduce(0) {
            $0 + GeoMath.fastDistance($1.0.latitude, $1.0.longitude, $1.1.latitude, $1.1.longitude)
        }
    }

    // MARK: - Шаг

    func testNoDataIsNotFree() {
        for coverage in [RouteTraffic.Coverage.full, .partial, .sparse] {
            let none = RouteTraffic.step(live: nil, usual: nil, coverage: coverage)
            let free = RouteTraffic.step(live: 1, usual: nil, coverage: coverage)
            XCTAssertEqual(none, .noData)
            XCTAssertEqual(free, .free)
            XCTAssertNotEqual(none, free, "нет данных — отдельное состояние, не «свободно»")
            XCTAssertNil(none.paint, "нет данных — линия своего цвета")
            XCTAssertNil(free.paint, "свободно — тоже синяя линия, зелёного нет (33h3)")
        }
        // Различие видно на линии: без живых данных «обычно» ложится, на
        // свободном живом ребре — нет (свежее «свободно» сильнее догадки).
        XCTAssertEqual(RouteTraffic.step(live: nil, usual: 3, coverage: .partial), .usual(3))
        XCTAssertEqual(RouteTraffic.step(live: 1, usual: 3, coverage: .partial), .free)
    }

    func testNeverPaintsFreeLevel() {
        for coverage in [RouteTraffic.Coverage.full, .partial, .sparse] {
            for live in [nil, 1, 2, 3] as [Int?] {
                for usual in [nil, 1, 2, 3] as [Int?] {
                    let paint = RouteTraffic.step(live: live, usual: usual, coverage: coverage).paint
                    XCTAssertNotEqual(paint?.level, 1, "уровень «свободно» линию не красит: \(coverage) \(String(describing: live)) \(String(describing: usual))")
                }
            }
        }
    }

    func testCoverageThresholds() {
        XCTAssertEqual(RouteTraffic.Coverage.of(liveShare: 1), .full)
        XCTAssertEqual(RouteTraffic.Coverage.of(liveShare: 0.6), .full)
        XCTAssertEqual(RouteTraffic.Coverage.of(liveShare: 0.59), .partial)
        XCTAssertEqual(RouteTraffic.Coverage.of(liveShare: 0.2), .partial)
        XCTAssertEqual(RouteTraffic.Coverage.of(liveShare: 0.19), .sparse)
        XCTAssertEqual(RouteTraffic.Coverage.of(liveShare: 0), .sparse)
    }

    // MARK: - Три набора на линии

    /// ≥ 60 %: как до 6.3 — живые «медленно»/«стоим», «обычно» не нужно.
    func testFullCoverageKeepsLiveOnly() {
        let live = snapshot([edge(0, 300, level: 1), edge(300, 600, level: 3), edge(600, 800, level: 2)])
        let usual = snapshot([edge(800, 1_000, level: 3, source: .usual)])
        let result = RouteTraffic.linePieces(along: route, live: live, usual: usual)
        XCTAssertGreaterThanOrEqual(result.liveShare, 0.6)
        XCTAssertEqual(result.pieces.map(\.level), [3, 2])
        XCTAssertFalse(result.pieces.contains { $0.usual }, "при полном покрытии «обычно» на линию не ложится")
        XCTAssertEqual(result.pieces, RouteTraffic.pieces(along: route, snapshot: live),
                       "≥ 60 % — та же линия, что до 6.3")
    }

    /// 20–60 %: живые как есть, «обычно» бледным там, где живых нет; без
    /// данных — синий.
    func testPartialCoverageAddsPaleUsualWhereNoLive() {
        let live = snapshot([edge(0, 200, level: 1), edge(200, 400, level: 2)])
        let usual = snapshot([edge(0, 200, level: 3, source: .usual), edge(600, 800, level: 3, source: .usual)])
        let result = RouteTraffic.linePieces(along: route, live: live, usual: usual)
        XCTAssertEqual(result.liveShare, 0.4, accuracy: 0.03)
        XCTAssertEqual(result.pieces.map(\.level), [2, 3])
        XCTAssertEqual(result.pieces.map(\.usual), [false, true])
        let pale = result.pieces[1]
        XCTAssertEqual(pale.from, 600, accuracy: 30)
        // Ребро ловится в пределах 18 м — шаг по 25 м прихватывает по шагу с краёв.
        XCTAssertEqual(length(pale), 250, accuracy: 30)
        // «Обычно» на 0–200 лежит под свободным живым ребром — линию не красит.
        XCTAssertFalse(result.pieces.contains { $0.usual && $0.from < 200 })
        // 400–600 и 800–1000 — нет данных: не покрашены.
        XCTAssertFalse(result.pieces.contains { $0.to > 440 && $0.from < 560 })
    }

    /// < 20 %: живое «стоим» и бледное «обычно»; живое «медленно» молчит.
    func testSparseCoverageShowsStandingAndPaleUsualOnly() {
        let live = snapshot([edge(0, 40, level: 2), edge(500, 560, level: 3)])
        let usual = snapshot([edge(700, 900, level: 2, source: .usual)])
        let result = RouteTraffic.linePieces(along: route, live: live, usual: usual)
        XCTAssertLessThan(result.liveShare, 0.2)
        XCTAssertEqual(result.pieces.map(\.level), [3, 2])
        XCTAssertEqual(result.pieces.map(\.usual), [false, true])
        XCTAssertEqual(result.pieces[0].from, 500, accuracy: 30)
    }

    /// Пусто: ни живых, ни «обычно» — линия целиком синяя.
    func testEmptyLeavesLineBlue() {
        let result = RouteTraffic.linePieces(along: route, live: snapshot([]), usual: nil)
        XCTAssertTrue(result.pieces.isEmpty)
        XCTAssertEqual(result.liveShare, 0)
        // Только «обычно» уровня «свободно» — тоже синяя: догадка не зеленит.
        let calm = RouteTraffic.linePieces(along: route, live: nil,
                                           usual: snapshot([edge(0, 1_000, level: 1, source: .usual)]))
        XCTAssertTrue(calm.pieces.isEmpty)
    }

    // MARK: - Время прибытия (Е.4)

    private func variant(delay: TimeInterval?, coverage: Double?) -> RouteService.Variant {
        let points = route.map { MKMapPoint($0) }
        var v = RouteService.Variant(id: 0, points: points, polyline: MKPolyline(points: points, count: points.count),
                                     distance: 1_000, travelTime: 600, cameras: [], steps: [])
        v.trafficDelay = delay
        v.trafficSource = .live
        v.trafficLiveDelay = delay
        v.trafficLiveCoverage = coverage
        return v
    }

    func testArrivalTimeTintNeedsCoverage() {
        XCTAssertFalse(RouteTraffic.tintsTime(liveCoverage: nil))
        XCTAssertFalse(RouteTraffic.tintsTime(liveCoverage: 0.19))
        XCTAssertTrue(RouteTraffic.tintsTime(liveCoverage: 0.2))
        // Пробка на 9 минут при покрытии 10 % — время без цвета, и в машине —
        // системный цвет, а подпись задержки остаётся.
        let sparse = variant(delay: 9 * 60, coverage: 0.1)
        XCTAssertNil(sparse.trafficTintDelay)
        XCTAssertEqual(CarPlayTripPreview.timeColor(trafficDelay: sparse.trafficTintDelay), .standard)
        XCTAssertNotNil(sparse.trafficNote)
        let covered = variant(delay: 9 * 60, coverage: 0.7)
        XCTAssertEqual(covered.trafficTintDelay, 9 * 60)
        XCTAssertEqual(CarPlayTripPreview.timeColor(trafficDelay: covered.trafficTintDelay), .orange)
        // Нет данных — системный цвет при любом покрытии.
        XCTAssertEqual(CarPlayTripPreview.timeColor(trafficDelay: variant(delay: nil, coverage: 0.9).trafficTintDelay),
                       .standard)
    }
}
