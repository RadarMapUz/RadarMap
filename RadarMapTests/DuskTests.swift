//
//  DuskTests.swift
//  RadarMapTests
//
//  Сумерки карты: доля ночи по солнцу, середина — на закате и восходе (там,
//  где меняются панели), расписание пересчёта и тихий момент для стиля.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class DuskTests: XCTestCase {

    private let tashkent = CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28)
    private let window = AppConfig.duskWindowSeconds
    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Tashkent")!
        return calendar
    }

    private func date(_ m: Int, _ d: Int, _ h: Int, _ min: Int) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: m, day: d, hour: h, minute: min))!
    }

    private func sun(_ m: Int, _ d: Int) throws -> (sunrise: Date, sunset: Date) {
        try XCTUnwrap(Sun.daylight(at: tashkent, on: date(m, d, 12, 0), calendar: calendar))
    }

    private func share(_ at: Date) -> Double {
        Dusk.nightShare(at: tashkent, now: at, calendar: calendar)
    }

    func testMidpointIsSunsetAndSunrise() throws {
        let day = try sun(12, 11)
        XCTAssertEqual(share(day.sunset), 0.5, accuracy: 0.01)
        XCTAssertEqual(share(day.sunrise), 0.5, accuracy: 0.01)
    }

    func testEveningRampsUpAndMorningDown() throws {
        let day = try sun(12, 11)
        var previous = -1.0
        for minute in stride(from: -15.0, through: 15, by: 1) {
            let value = share(day.sunset.addingTimeInterval(minute * 60))
            XCTAssertGreaterThanOrEqual(value, previous, "вечером только темнее")
            previous = value
        }
        XCTAssertEqual(previous, 1)
        previous = 2
        for minute in stride(from: -15.0, through: 15, by: 1) {
            let value = share(day.sunrise.addingTimeInterval(minute * 60))
            XCTAssertLessThanOrEqual(value, previous, "утром только светлее")
            previous = value
        }
        XCTAssertEqual(previous, 0)
    }

    /// Панели, CarPlay и всё, что читает Sun.isDaytime, меняются там же, где
    /// карта проходит середину: доля < 0.5 — ровно день.
    func testHalfMatchesDaytimeEverywhere() throws {
        for (m, d) in [(3, 20), (6, 21), (12, 21)] {
            let day = try sun(m, d)
            for event in [day.sunrise, day.sunset] {
                for seconds in stride(from: -1500.0, through: 1500, by: 30) where abs(seconds) > 30 {
                    let now = event.addingTimeInterval(seconds)
                    XCTAssertEqual(share(now) < 0.5, Sun.isDaytime(at: tashkent, now: now, calendar: calendar),
                                   "\(m).\(d) \(seconds) с от события")
                }
            }
        }
    }

    func testRampLastsTheWindow() throws {
        let day = try sun(6, 21)
        var inside: [Double] = []
        for seconds in stride(from: -3600.0, through: 3600, by: 10) {
            if Dusk.ramp(at: tashkent, now: day.sunset.addingTimeInterval(seconds), calendar: calendar) != nil {
                inside.append(seconds)
            }
        }
        let span = try XCTUnwrap(inside.last) - XCTUnwrap(inside.first)
        XCTAssertEqual(span, window, accuracy: 20)
        XCTAssertGreaterThanOrEqual(window, 20 * 60, "сумерки не короче двадцати минут")
        XCTAssertLessThanOrEqual(window, 30 * 60)
    }

    func testNoRampAtNoonNightOrWithoutPosition() throws {
        XCTAssertNil(Dusk.ramp(at: tashkent, now: date(12, 11, 13, 0), calendar: calendar))
        XCTAssertNil(Dusk.ramp(at: tashkent, now: date(12, 11, 23, 0), calendar: calendar))
        XCTAssertEqual(share(date(12, 11, 13, 0)), 0)
        XCTAssertEqual(share(date(12, 11, 23, 0)), 1)
        let sunset = try sun(12, 11).sunset
        XCTAssertNil(Dusk.ramp(at: nil, now: sunset, calendar: calendar), "без точки — прежнее правило, без сумерек")
    }

    func testRefreshEveryStepInsideAndRegularOutside() throws {
        let sunset = try sun(12, 11).sunset
        let regular = AppConfig.interfaceThemeRefreshSeconds
        func wait(_ at: Date, auto: Bool = true, at coordinate: CLLocationCoordinate2D? = nil) -> TimeInterval {
            Dusk.secondsToNextRefresh(at: coordinate ?? tashkent, now: at, auto: auto, calendar: calendar)
        }
        XCTAssertEqual(wait(sunset), AppConfig.duskStepSeconds)
        XCTAssertEqual(wait(date(12, 11, 13, 0)), regular)
        XCTAssertEqual(wait(sunset, auto: false), regular, "ручная тема — прежний такт")
        XCTAssertEqual(Dusk.secondsToNextRefresh(at: nil, now: sunset, auto: true, calendar: calendar), regular)
        // За три минуты до начала сумерек — проснуться к их началу, а не через пять.
        let before = sunset.addingTimeInterval(-window / 2 - 180)
        XCTAssertEqual(wait(before), 181, accuracy: 2)
        let morning = try sun(12, 12).sunrise.addingTimeInterval(-window / 2 - 100)
        XCTAssertEqual(wait(morning), 101, accuracy: 3)
    }

    func testHandoverWaitsForAQuietMoment() {
        XCTAssertFalse(Dusk.handoverNow(ramping: true, covered: true, routeActive: false, speedKmh: 0),
                       "посреди сумерек стиль не меняем")
        XCTAssertTrue(Dusk.handoverNow(ramping: false, covered: true, routeActive: true, speedKmh: 60))
        XCTAssertTrue(Dusk.handoverNow(ramping: false, covered: false, routeActive: false, speedKmh: 0))
        XCTAssertFalse(Dusk.handoverNow(ramping: false, covered: false, routeActive: false, speedKmh: 40))
        XCTAssertFalse(Dusk.handoverNow(ramping: false, covered: false, routeActive: true, speedKmh: 0),
                       "с маршрутом перезагрузка стёрла бы линию")
    }

    func testQuantizedToHundredths() {
        XCTAssertEqual(Dusk.quantized(0.123456), 0.12)
        XCTAssertEqual(Dusk.quantized(-0.2), 0)
        XCTAssertEqual(Dusk.quantized(1.4), 1)
    }
}
