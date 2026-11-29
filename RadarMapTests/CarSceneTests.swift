//
//  CarSceneTests.swift
//  RadarMapTests
//
//  Сцены кадров экрана машины (`-carScene`): разбор ключа, таблица сцен и где
//  встать на маршруте — чтобы кадр «манёвр в 120 м» был именно таким.
//

import XCTest
@testable import RadarMap

final class CarSceneTests: XCTestCase {

    func testParsesSceneArgument() {
        XCTAssertEqual(CarScene.from(arguments: ["app", "-carScene", "city50"]), .city50)
        XCTAssertEqual(CarScene.from(arguments: ["app", "-carScene", "noRoute"]), .noRoute)
        XCTAssertNil(CarScene.from(arguments: ["app", "-carScene", "nope"]))
        XCTAssertNil(CarScene.from(arguments: ["app", "-carScene"]))
        XCTAssertNil(CarScene.from(arguments: ["app"]))
    }

    func testSceneTable() {
        XCTAssertEqual(CarScene.allCases.map(\.rawValue),
                       ["stand", "city30", "city50", "road90", "alert", "turn", "noRoute", "yield"])
        XCTAssertEqual(CarScene.stand.speedKmh, 0)
        XCTAssertEqual(CarScene.city50.speedKmh, 50)
        XCTAssertEqual(CarScene.road90.speedKmh, 90)
        XCTAssertFalse(CarScene.noRoute.hasRoute)
        XCTAssertFalse(CarScene.alert.hasRoute)
        XCTAssertTrue(CarScene.yield.hasRoute && CarScene.yield.yieldsGuidance)
        XCTAssertEqual(CarScene.alert.cameraAhead, AppConfig.carSceneCameraMeters)
        XCTAssertEqual(CarScene.turn.maneuverAhead, AppConfig.carSceneManeuverMeters)
        XCTAssertNil(CarScene.city50.maneuverAhead)
    }

    func testStandsJustPastRouteStartWithoutManeuver() {
        XCTAssertEqual(CarScene.standAlong(maneuvers: [200], length: 2000, ahead: nil),
                       AppConfig.carSceneRouteStartMeters)
    }

    /// Встаём за 120 м до манёвра, и ближе него впереди другого манёвра нет.
    func testTurnStandsAheadOfFirstFreeManeuver() {
        XCTAssertEqual(CarScene.standAlong(maneuvers: [300], length: 2000, ahead: 120), 180)
        // 160: встали бы на 40 — а манёвр 100 ещё впереди. Берём 600.
        XCTAssertEqual(CarScene.standAlong(maneuvers: [100, 160, 600], length: 2000, ahead: 120), 480)
        XCTAssertNil(CarScene.standAlong(maneuvers: [100], length: 2000, ahead: 120))
    }

    /// Подъезд шагами не длиннее шага: фильтр фиксов не сочтёт его перелётом.
    func testApproachSteps() {
        XCTAssertEqual(CarScene.approach(to: 130, step: 60), [60, 120, 130])
        XCTAssertEqual(CarScene.approach(to: 0), [0])
        let steps = CarScene.approach(to: 1000)
        XCTAssertEqual(steps.last, 1000)
        XCTAssertLessThan(AppConfig.carSceneStepMeters, AppConfig.maxPlausibleSpeedMps)
    }

    func testCameraHeading() {
        XCTAssertEqual(CarScene.cameraHeading(direction: 270, axis: 90, bearingFromPlace: 10), 270)
        XCTAssertEqual(CarScene.cameraHeading(direction: nil, axis: 80, bearingFromPlace: 250), 260)
        XCTAssertEqual(CarScene.cameraHeading(direction: nil, axis: 80, bearingFromPlace: 60), 80)
        XCTAssertEqual(CarScene.cameraHeading(direction: nil, axis: nil, bearingFromPlace: -10), 350)
    }
}
