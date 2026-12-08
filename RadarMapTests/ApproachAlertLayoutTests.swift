//
//  ApproachAlertLayoutTests.swift
//  RadarMapTests
//
//  Предупреждение о камере в навигации не закрывает манёвр (аудит 19.10).
//

import XCTest
@testable import RadarMap

final class ApproachAlertLayoutTests: XCTestCase {
    func testNavigationKeepsTheManeuverVisible() {
        XCTAssertEqual(ApproachAlertView.Layout.choose(navigating: true), .bottomCard)
    }

    func testFreeDriveGetsTheFullScreen() {
        XCTAssertEqual(ApproachAlertView.Layout.choose(navigating: false), .fullScreen)
    }

    // MARK: 28.K — камера у старта, маршрут строится медленно

    /// Маршрут построен, поездки нет: «Поехали» внизу обязан остаться виден —
    /// окно уходит наверх карточкой, а не исчезает.
    func testBuiltRouteKeepsGoButtonVisible() {
        let layout = ApproachAlertView.Layout.current(isTripActive: false, hasRoute: true,
                                                      isBuildingRoute: false)
        XCTAssertEqual(layout, .topCard)
        XCTAssertFalse(layout.coversMap, "под карточкой карта рисуется в полную силу")
    }

    /// Маршрут ещё строится — то же место: окно не прыгает с полного экрана
    /// на карточку в момент, когда маршрут приходит.
    func testRouteBeingBuiltAlreadyUsesTheTopCard() {
        XCTAssertEqual(ApproachAlertView.Layout.current(isTripActive: false, hasRoute: false,
                                                        isBuildingRoute: true), .topCard)
    }

    /// Без маршрута — прежний полный экран: смягчение только там, где
    /// под окном есть что нажать.
    func testNoRouteStandingKeepsFullScreen() {
        let layout = ApproachAlertView.Layout.current(isTripActive: false, hasRoute: false,
                                                      isBuildingRoute: false)
        XCTAssertEqual(layout, .fullScreen)
        XCTAssertTrue(layout.coversMap)
    }

    /// Ведение старше выбора: в поездке по маршруту — карточка снизу, даже
    /// если в этот момент идёт перестроение.
    func testNavigationBeatsChoosing() {
        XCTAssertEqual(ApproachAlertView.Layout.current(isTripActive: true, hasRoute: true,
                                                        isBuildingRoute: true), .bottomCard)
    }

    /// Поездка без маршрута, перестроение не в счёт: выбора нет — полный экран.
    func testDrivingWithoutRouteIsFullScreenEvenWhileBuilding() {
        XCTAssertEqual(ApproachAlertView.Layout.current(isTripActive: true, hasRoute: false,
                                                        isBuildingRoute: true), .fullScreen)
    }

    /// Каждая раскладка показывает окно: «не подавлять» — это не флаг, а
    /// отсутствие раскладки «ничего». Перечень исчерпывающий.
    func testEveryCombinationShowsSomething() {
        for trip in [false, true] {
            for route in [false, true] {
                for building in [false, true] {
                    let layout = ApproachAlertView.Layout.current(isTripActive: trip, hasRoute: route,
                                                                  isBuildingRoute: building)
                    XCTAssertTrue([.fullScreen, .bottomCard, .topCard].contains(layout))
                }
            }
        }
    }

    // MARK: - Скелет окна (каркас 6а–6в)

    /// Расстояние — общей функцией: «240 м», «1,2 км» — число и единица отдельно.
    func testDistanceSplitsIntoNumberAndUnit() {
        let near = ApproachAlertView.parts(of: 240)
        XCTAssertEqual(near.number, "240")
        XCTAssertFalse(near.unit.isEmpty)
        let far = ApproachAlertView.parts(of: 1_234)
        XCTAssertTrue(far.number.hasPrefix("1"), far.number)
        XCTAssertNotEqual(far.unit, near.unit, "дальше километра — километры, а не «1234 м»")
    }

    /// Восемь делений: на краю радиуса горит одно (окно уже на экране),
    /// у камеры — все; ближе — больше.
    func testSegmentsFillTowardsTheCamera() {
        XCTAssertEqual(ApproachAlertView.litSegments(distance: 500, radius: 500, count: 8), 1)
        XCTAssertEqual(ApproachAlertView.litSegments(distance: 0, radius: 500, count: 8), 8)
        XCTAssertEqual(ApproachAlertView.litSegments(distance: 900, radius: 500, count: 8), 1)
        let far = ApproachAlertView.litSegments(distance: 400, radius: 500, count: 8)
        let near = ApproachAlertView.litSegments(distance: 100, radius: 500, count: 8)
        XCTAssertLessThan(far, near)
    }
}
