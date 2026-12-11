//
//  LimitSignPlanTests.swift
//  RadarMapTests
//
//  Когда считать знаки лимита: обзор — область с запасом, поездка — путь
//  впереди; пересчёт по сдвигу области или пути, а не на каждом фиксе.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class LimitSignPlanTests: XCTestCase {

    private let origin = CLLocationCoordinate2D(latitude: 41.3, longitude: 69.24)

    private func at(_ x: Double, _ y: Double) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: origin.latitude + y / 111_320,
                               longitude: origin.longitude + x / (111_320 * cos(origin.latitude * .pi / 180)))
    }

    private func view(around center: CLLocationCoordinate2D, meters: Double = 1_500) -> LimitSigns.Box {
        let dLat = meters / 2 / 111_320, dLon = meters / 2 / (111_320 * cos(center.latitude * .pi / 180))
        return LimitSigns.Box(minLatitude: center.latitude - dLat, maxLatitude: center.latitude + dLat,
                              minLongitude: center.longitude - dLon, maxLongitude: center.longitude + dLon)
    }

    private func situation(index: Bool = true, revision: Int = 1, center: CLLocationCoordinate2D? = nil,
                           viewMeters: Double = 1_500, zoom: Double = 16, following: Bool = true,
                           driving: Bool = false, route: [CLLocationCoordinate2D] = [], progress: Double = 0,
                           at coordinate: CLLocationCoordinate2D? = nil, course: Double = 0)
        -> LimitSignPlan.Situation {
        LimitSignPlan.Situation(hasIndex: index, revision: revision,
                                view: view(around: center ?? origin, meters: viewMeters), zoom: zoom,
                                following: following, driving: driving, routeKey: LimitSignPlan.routeKey(route),
                                routeProgress: progress, coordinate: coordinate ?? origin, course: course)
    }

    private var route: [CLLocationCoordinate2D] { [at(0, 0), at(0, 3_000)] }

    // MARK: - Режим

    func testMode() {
        XCTAssertEqual(LimitSignPlan.mode(situation(index: false)), .none, "лимиты выключены или плитка")
        XCTAssertEqual(LimitSignPlan.mode(situation(zoom: AppConfig.limitSignMinZoom - 1, driving: true)), .none,
                       "мелкий масштаб")
        XCTAssertEqual(LimitSignPlan.mode(situation(zoom: AppConfig.limitSignMinZoom - AppConfig.limitSignZoomLead, driving: true)),
                       .road, "у порога в поездке уже считаем")
        XCTAssertEqual(LimitSignPlan.mode(situation()), .none, "вне поездки карта чиста от знаков")
        XCTAssertEqual(LimitSignPlan.mode(situation(driving: true, route: route)), .route)
        XCTAssertEqual(LimitSignPlan.mode(situation(driving: true)), .road, "без маршрута — дорога по курсу")
        XCTAssertEqual(LimitSignPlan.mode(situation(driving: true, course: -1)), .none, "без курса не гадаем")
        XCTAssertEqual(LimitSignPlan.mode(situation(following: false, driving: true, route: route)), .none,
                       "осмотр пальцем не засыпает карту знаками")
        XCTAssertEqual(LimitSignPlan.mode(situation(viewMeters: AppConfig.limitSignMaxViewMeters * 2)), .none)
        XCTAssertEqual(LimitSignPlan.mode(situation(driving: true, route: [at(0, 0)])), .road,
                       "точка — не маршрут")
    }

    // MARK: - Пересчёт

    func testFirstComputeAndNoneMode() {
        XCTAssertTrue(LimitSignPlan.needsRecompute(nil, situation(), mode: .view))
        XCTAssertFalse(LimitSignPlan.needsRecompute(nil, situation(index: false), mode: .none))
    }

    func testViewRecomputesOnlyWhenLeavingTheFrame() {
        let basis = LimitSignPlan.basis(for: situation(), mode: .view)
        XCTAssertFalse(LimitSignPlan.needsRecompute(basis, situation(center: at(300, 300)), mode: .view),
                       "сдвиг в пределах запаса")
        XCTAssertTrue(LimitSignPlan.needsRecompute(basis, situation(center: at(1_200, 0)), mode: .view))
        XCTAssertTrue(LimitSignPlan.needsRecompute(basis, situation(viewMeters: 3_200), mode: .view),
                      "отдалили — область шире посчитанной")
        XCTAssertTrue(LimitSignPlan.needsRecompute(basis, situation(revision: 2), mode: .view), "новый индекс")
        XCTAssertTrue(LimitSignPlan.needsRecompute(basis, situation(driving: true, route: route), mode: .route),
                      "смена режима")
    }

    func testRouteRecomputesByProgressAndNewRoute() {
        let start = situation(driving: true, route: route, progress: 500)
        let basis = LimitSignPlan.basis(for: start, mode: .route)
        XCTAssertNil(basis.frame)
        XCTAssertFalse(LimitSignPlan.needsRecompute(basis, situation(driving: true, route: route, progress: 600),
                                                    mode: .route), "не на фиксе")
        XCTAssertTrue(LimitSignPlan.needsRecompute(basis, situation(driving: true, route: route, progress: 650),
                                                   mode: .route))
        XCTAssertTrue(LimitSignPlan.needsRecompute(basis, situation(driving: true, route: [at(0, 0), at(500, 3_000)],
                                                                    progress: 500), mode: .route), "перестроили")
    }

    func testRoadRecomputesByDistanceAndTurn() {
        let basis = LimitSignPlan.basis(for: situation(driving: true), mode: .road)
        XCTAssertFalse(LimitSignPlan.needsRecompute(basis, situation(driving: true, at: at(0, 100)), mode: .road))
        XCTAssertTrue(LimitSignPlan.needsRecompute(basis, situation(driving: true, at: at(0, 160)), mode: .road))
        XCTAssertTrue(LimitSignPlan.needsRecompute(basis, situation(driving: true, course: 90), mode: .road),
                      "повернули на другую улицу")
        XCTAssertFalse(LimitSignPlan.needsRecompute(basis, situation(driving: true, course: 20), mode: .road))
    }
}
