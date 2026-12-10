//
//  PlaceTapTests.swift
//  RadarMapTests
//
//  Касание строки места: при идущем маршруте — вопрос, а не молчаливый заезд;
//  без маршрута — маршрут, без геопозиции — точка на карте.
//

import XCTest
@testable import RadarMap

final class PlaceTapTests: XCTestCase {

    func testRunningRouteAsksInsteadOfAddingAStop() {
        XCTAssertEqual(PlaceTap.decide(canRoute: true, canAddStop: true, canShow: true), .choose)
        XCTAssertEqual(PlaceTap.decide(canRoute: true, canAddStop: true, canShow: false), .choose)
    }

    func testWithoutRouteTheTapBuildsOne() {
        XCTAssertEqual(PlaceTap.decide(canRoute: true, canAddStop: false, canShow: true), .route)
    }

    func testStopOnlyWhenNoNewGoalIsPossible() {
        XCTAssertEqual(PlaceTap.decide(canRoute: false, canAddStop: true, canShow: true), .addStop,
                       "спрашивать не о чем — второго варианта нет")
    }

    func testWithoutLocationTheTapShowsThePoint() {
        XCTAssertEqual(PlaceTap.decide(canRoute: false, canAddStop: false, canShow: true), .show)
        XCTAssertEqual(PlaceTap.decide(canRoute: false, canAddStop: false, canShow: false), .nothing)
    }
}
