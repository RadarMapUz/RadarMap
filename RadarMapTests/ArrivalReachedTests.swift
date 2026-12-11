//
//  ArrivalReachedTests.swift
//  RadarMapTests
//
//  Прибытие к цели маршрута (76, план 03.12 этап 2): близко по прямой — ещё
//  не приехали, если по линии до цели далеко, если едем по встречной стороне
//  или мимо линии на ходу; конец поездки — прибытие у финиша линии или в
//  зоне цели. «Линия кончилась» с 11.12 — последние метры, не прибытие.
//

import XCTest
import MapKit
@testable import RadarMap

final class ArrivalReachedTests: XCTestCase {

    private typealias Fix = ArrivalReached.Fix

    private func verdict(_ fix: Fix) -> ArrivalReached.Branch? {
        var watch = ArrivalReached.Watch()
        return watch.observe(fix)
    }

    func testOppositeSideBeforeTheUTurnIsNotArrival() {
        // Цель через разделительную в 35 м, разворот через 600 м: по линии 1,2 км.
        XCTAssertNil(verdict(Fix(destinationDistance: 35, remainingAlong: 1235, deviation: 4)))
        // Петля развязки проходит в 50 м от финиша, по линии ещё 900 м.
        XCTAssertNil(verdict(Fix(destinationDistance: 50, remainingAlong: 900, deviation: 8)))
        // Ближний разворот: 200 м туда и 200 обратно — всё ещё не приехали.
        XCTAssertNil(verdict(Fix(destinationDistance: 30, remainingAlong: 430, deviation: 3)))
    }

    func testOppositeSideBeforeANearUTurnIsNotArrival() {
        // Разворот через 140 м: по линии 300, но линия у цели идёт навстречу.
        let fix = Fix(destinationDistance: 30, remainingAlong: 300, deviation: 3, speedKmh: 35,
                      course: 2, lineCourse: 0, approachCourse: 180)
        XCTAssertNil(verdict(fix))
        // Тот же подъезд по своей стороне — прибытие.
        XCTAssertEqual(verdict(Fix(destinationDistance: 30, remainingAlong: 40, deviation: 3, speedKmh: 20,
                                   course: 178, lineCourse: 180, approachCourse: 180)), .near)
        // Против линии там, где машина, — тоже нет.
        XCTAssertNil(verdict(Fix(destinationDistance: 30, remainingAlong: 300, deviation: 3,
                                 course: 90, lineCourse: 170, approachCourse: 95)))
    }

    func testUnknownCourseDoesNotMuteArrival() {
        // Во дворе и стоя курса нет — прибытие не глушим.
        XCTAssertEqual(verdict(Fix(destinationDistance: 50, remainingAlong: 300, deviation: 5,
                                   course: -1, lineCourse: 0, approachCourse: 180)), .near)
    }

    func testOrdinaryApproachIsArrival() {
        XCTAssertEqual(verdict(Fix(destinationDistance: 55, remainingAlong: 58, deviation: 3)), .near)
        // Цель во дворе: по прямой 60 м, по линии вокруг дома — 250.
        XCTAssertEqual(verdict(Fix(destinationDistance: 60, remainingAlong: 250, deviation: 5)), .near)
        XCTAssertNil(verdict(Fix(destinationDistance: 61, remainingAlong: 100, deviation: 5)))
    }

    func testLineEndBeforeAYardIsNotArrival() {
        // Бывшая ветка (Б): финиш по линии пройден, цель во дворе в 200 м —
        // «Вы прибыли» на проспекте (план 11.12). Теперь это последние метры.
        let kerb = Fix(destinationDistance: 200, remainingAlong: 40, deviation: 60, speedKmh: 30)
        XCTAssertNil(verdict(kerb))
        XCTAssertTrue(ArrivalReached.lineEnded(kerb))
        XCTAssertFalse(ArrivalReached.lineEnded(Fix(destinationDistance: 260, remainingAlong: 40, deviation: 60)))
        XCTAssertFalse(ArrivalReached.lineEnded(Fix(destinationDistance: 200, remainingAlong: 90, deviation: 60)))
        // Фикс лёг в 30 м от линии у самой цели — прибытие.
        XCTAssertEqual(verdict(Fix(destinationDistance: 45, remainingAlong: 20, deviation: 30)), .near)
    }

    func testNeighbourStreetAtSpeedIsNotArrival() {
        // Соседняя улица в 40 м от цели, мимо линии, 40 км/ч — сколько фиксов ни подряд.
        var watch = ArrivalReached.Watch()
        let fix = Fix(destinationDistance: 40, remainingAlong: 800,
                      deviation: AppConfig.rerouteDriftMeters + 1, speedKmh: 40)
        XCTAssertNil(watch.observe(fix))
        XCTAssertNil(watch.observe(fix))
        XCTAssertNil(watch.observe(fix))
    }

    func testOffTheLineSlowlyTwoFixesIsArrival() {
        // Подъехали двором мимо линии на 10 км/ч: проекция застряла далеко, но мы у цели.
        var watch = ArrivalReached.Watch()
        let fix = Fix(destinationDistance: 40, remainingAlong: 800,
                      deviation: AppConfig.rerouteDriftMeters + 1, speedKmh: 10)
        XCTAssertNil(watch.observe(fix))
        XCTAssertEqual(watch.observe(fix), .near)
        // У самой линии остаток решает: 800 м — не приехали.
        XCTAssertNil(verdict(Fix(destinationDistance: 40, remainingAlong: 800,
                                 deviation: AppConfig.rerouteDriftMeters)))
    }

    func testSingleGPSJumpIsNotArrival() {
        var watch = ArrivalReached.Watch()
        // Скачок: один фикс в 30 м от цели, далеко от линии.
        XCTAssertNil(watch.observe(Fix(destinationDistance: 30, remainingAlong: 1500, deviation: 400, speedKmh: 15)))
        // Следующий — снова на линии вдали от цели: подряд не вышло.
        XCTAssertNil(watch.observe(Fix(destinationDistance: 1400, remainingAlong: 1500, deviation: 4, speedKmh: 15)))
        XCTAssertNil(watch.observe(Fix(destinationDistance: 30, remainingAlong: 1500, deviation: 400, speedKmh: 15)))
        XCTAssertEqual(watch.offLineFixes, 1)
    }

    func testAutoTripEndFarAlongTheLineKeepsTheRoute() {
        // Автостоп или обрыв связи с машиной вдали от цели — маршрут остаётся.
        XCTAssertNil(ArrivalReached.onTripEnd(.auto, remainingAlong: 350,
                                              destinationDistance: AppConfig.arrivalZoneMeters + 1))
        XCTAssertNil(ArrivalReached.onTripEnd(.auto, remainingAlong: 2000, destinationDistance: 1500))
        // В зоне цели — признак парковки (план 11.12): вышли или заглушили у цели.
        XCTAssertEqual(ArrivalReached.onTripEnd(.auto, remainingAlong: 350, destinationDistance: 200), .tripEnd)
        XCTAssertEqual(ArrivalReached.onTripEnd(.auto, remainingAlong: 120, destinationDistance: 90), .tripEnd)
        XCTAssertEqual(ArrivalReached.onTripEnd(.auto, remainingAlong: AppConfig.arrivalOnTripEndAlongMeters,
                                                destinationDistance: 500), .tripEnd)
    }

    func testManualTripEndNearTheTargetIsArrival() {
        XCTAssertEqual(ArrivalReached.onTripEnd(.manual, remainingAlong: 350, destinationDistance: 200), .manualEnd)
        XCTAssertEqual(ArrivalReached.onTripEnd(.manual, remainingAlong: 900, destinationDistance: 300), .manualEnd)
        XCTAssertNil(ArrivalReached.onTripEnd(.manual, remainingAlong: 2000, destinationDistance: 1500))
        XCTAssertNil(ArrivalReached.onTripEnd(.passenger, remainingAlong: 10, destinationDistance: 10))
    }

    func testApproachCourseIsTheLegNearestTheTarget() {
        // На север 220 м, разворот на восток 20 м, на юг 200 м; цель у южной ветки.
        let line = [(41.3000, 69.2800), (41.3020, 69.2800), (41.3020, 69.28024), (41.3002, 69.28024)]
            .map { MKMapPoint(CLLocationCoordinate2D(latitude: $0.0, longitude: $0.1)) }
        let destination = MKMapPoint(CLLocationCoordinate2D(latitude: 41.3004, longitude: 69.28040))
        let course = ArrivalReached.approachCourse(line, destination: destination)
        XCTAssertNotNil(course)
        XCTAssertEqual(course ?? 0, 180, accuracy: 1)
        XCTAssertNil(ArrivalReached.approachCourse(Array(line.prefix(1)), destination: destination))
    }

    func testThresholdSitsBetweenAYardLoopAndTheNearestUTurn() {
        XCTAssertGreaterThan(AppConfig.arrivalNearRemainingMeters, 250)
        XCTAssertLessThan(AppConfig.arrivalNearRemainingMeters, 400)
        XCTAssertLessThan(AppConfig.arrivalOnTripEndAlongMeters, AppConfig.arrivalNearRemainingMeters)
    }
}
