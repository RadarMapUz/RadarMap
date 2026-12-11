//
//  CameraFamiliarityHabitTests.swift
//  RadarMapTests
//
//  «Своя» камера — доказанная привычка, а не частота: разные дни, запас до
//  лимита, та же точка и тот же лимит. Почти все тесты — о том, когда тишину
//  давать НЕЛЬЗЯ: молчание у настоящей камеры хуже лишней фразы.
//

import XCTest
import CoreLocation
@testable import RadarMap

final class CameraFamiliarityHabitTests: XCTestCase {

    private let camera = CLLocationCoordinate2D(latitude: 41.3100, longitude: 69.2500)

    private var calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 5 * 3600)!
        return calendar
    }()

    /// 1 декабря 2026, полдень по Ташкенту.
    private var now: Date {
        calendar.date(from: DateComponents(year: 2026, month: 12, day: 1, hour: 12))!
    }

    /// Проезд камеры 1: `day` дней назад, `minute` минут от полудня.
    private func pass(day: Int, minute: Int = 0, speed: Double, limit: Int? = 60,
                      at point: CLLocationCoordinate2D? = nil) -> TripRecord {
        let date = now.addingTimeInterval(-Double(day) * 86_400 + Double(minute) * 60)
        let place = point ?? camera
        return TripRecord(
            id: date.timeIntervalSince1970, startedAt: date, endedAt: date,
            distanceMeters: 5000, maxSpeedKmh: 80,
            passed: [PassedCamera(id: UUID(), cameraID: 1, typeRaw: "Стационар радар",
                                  location: "Тест", speedKmh: speed, date: date,
                                  lat: place.latitude, lon: place.longitude, limitKmh: limit)])
    }

    /// Шесть спокойных проездов: по два в каждый из трёх дней.
    private var commute: [TripRecord] {
        (1...3).flatMap { day in [pass(day: day, speed: 52), pass(day: day, minute: 540, speed: 54)] }
    }

    private func statuses(_ history: [TripRecord],
                          here: CLLocationCoordinate2D? = nil) -> [Int: CameraFamiliarity.Status] {
        CameraFamiliarity.statuses(history: history, now: now, cameraCoordinate: { _ in here },
                                   calendar: calendar)
    }

    // MARK: - Разные дни

    func testCommuteOverThreeDaysBecomesFamiliar() {
        XCTAssertEqual(statuses(commute)[1], .familiar)
    }

    func testManyPassesInOneDayAreNotAHabit() {
        let oneEvening = (0..<8).map { pass(day: 1, minute: $0 * 10, speed: 50) }
        XCTAssertEqual(statuses(oneEvening)[1], .learning(calmPasses: 8, calmDays: 1),
                       "восемь кругов за вечер — не привычка, тишины нет")
    }

    // MARK: - Впритык

    func testVerdictBoundaries() {
        XCTAssertEqual(CameraFamiliarity.verdict(speedKmh: 62, limitKmh: 60, latestLimitKmh: 60), .calm)
        XCTAssertEqual(CameraFamiliarity.verdict(speedKmh: 63, limitKmh: 60, latestLimitKmh: 60), .tight)
        XCTAssertEqual(CameraFamiliarity.verdict(speedKmh: 65, limitKmh: 60, latestLimitKmh: 60), .tight)
        XCTAssertEqual(CameraFamiliarity.verdict(speedKmh: 66, limitKmh: 60, latestLimitKmh: 60), .speeding)
        XCTAssertEqual(CameraFamiliarity.verdict(speedKmh: 90, limitKmh: nil, latestLimitKmh: nil), .calm,
                       "без лимита нарушения не выдумываем")
    }

    func testOftenAtTheLimitIsNotCalm() {
        let tightDays = (4...6).map { pass(day: $0, speed: 64) }
        XCTAssertEqual(statuses(commute + tightDays)[1], .tight,
                       "треть проездов на +4: штраф — вопрос одного неудачного дня")
    }

    func testRareTightPassIsForgiven() {
        XCTAssertEqual(statuses(commute + [pass(day: 4, speed: 64)])[1], .familiar)
    }

    func testOnlyTightPassesNeverBecomeFamiliar() {
        let tight = (1...8).map { pass(day: $0, speed: 64) }
        XCTAssertEqual(statuses(tight)[1], .tight)
    }

    // MARK: - Смена лимита

    func testLoweredLimitTurnsOldHabitIntoSpeeding() {
        // Знак сменили с 60 на 40: прежние 52–54 теперь штраф.
        let history = commute + [pass(day: 0, speed: 38, limit: 40)]
        XCTAssertEqual(statuses(history)[1], .speeding)
    }

    func testRaisedLimitForgivesNothing() {
        let history = (1...3).flatMap { day in
            [pass(day: day, speed: 64), pass(day: day, minute: 540, speed: 64)]
        } + [pass(day: 0, speed: 64, limit: 80)]
        XCTAssertNotEqual(statuses(history)[1], .familiar,
                          "прежние проезды судятся по меньшему лимиту")
    }

    // MARK: - Перенос камеры

    func testMovedCameraForgetsOldPasses() {
        let moved = CLLocationCoordinate2D(latitude: camera.latitude + 100 / 111_320.0,
                                           longitude: camera.longitude)
        XCTAssertNil(statuses(commute, here: moved)[1], "проезды были у другой точки")
        XCTAssertFalse(CameraFamiliarity.familiarIDs(history: commute, now: now,
                                                     cameraCoordinate: { _ in moved },
                                                     calendar: calendar).contains(1))
    }

    /// Превышение у старой точки не забывается с переносом: тишину не покупает.
    func testSpeedingBeforeMoveStillBlocksSilence() {
        let moved = CLLocationCoordinate2D(latitude: camera.latitude + 100 / 111_320.0,
                                           longitude: camera.longitude)
        let fresh = (4...6).flatMap { day in
            [pass(day: day, speed: 50, at: moved), pass(day: day, minute: 540, speed: 50, at: moved)]
        }
        let old = [pass(day: 2, speed: 90)]
        XCTAssertEqual(statuses(commute + old + fresh, here: moved)[1], .speeding)
        XCTAssertEqual(statuses(old, here: moved)[1], .speeding, "только старое превышение — тоже не тишина")
    }

    func testSmallShiftIsNotAMove() {
        let jitter = CLLocationCoordinate2D(latitude: camera.latitude + 10 / 111_320.0,
                                            longitude: camera.longitude)
        XCTAssertEqual(statuses(commute, here: jitter)[1], .familiar)
    }

    func testPassesAtNewPointCountAgain() {
        let moved = CLLocationCoordinate2D(latitude: camera.latitude + 100 / 111_320.0,
                                           longitude: camera.longitude)
        let fresh = (4...6).flatMap { day in
            [pass(day: day, speed: 50, at: moved), pass(day: day, minute: 540, speed: 50, at: moved)]
        }
        XCTAssertEqual(statuses(commute + fresh, here: moved)[1], .familiar)
    }

    // MARK: - Сегодня

    func testSilenceHoldsOnlyWhileCalmNow() {
        XCTAssertTrue(CameraFamiliarity.holdsSilence(overKmh: nil))
        XCTAssertTrue(CameraFamiliarity.holdsSilence(overKmh: AppConfig.familiarHeadroomKmh))
        XCTAssertFalse(CameraFamiliarity.holdsSilence(overKmh: 4),
                       "у своей камеры сегодня едем быстрее — говорим")
        XCTAssertFalse(CameraFamiliarity.holdsSilence(overKmh: 20))
    }

    // MARK: - Сводка

    func testSummaryCountsEachState() {
        func passes(_ id: Int, _ speeds: [Double]) -> [TripRecord] {
            speeds.enumerated().map { index, speed in
                let date = now.addingTimeInterval(-Double(index + 1) * 86_400)
                return TripRecord(id: date.timeIntervalSince1970 + Double(id), startedAt: date, endedAt: date,
                                  distanceMeters: 1000, maxSpeedKmh: 60,
                                  passed: [PassedCamera(id: UUID(), cameraID: id, typeRaw: "Стационар радар",
                                                        location: "", speedKmh: speed, date: date,
                                                        lat: nil, lon: nil, limitKmh: 60)])
            }
        }
        let history = passes(1, Array(repeating: 50, count: 6))
            + passes(2, [50, 50])
            + passes(3, [50, 50, 50, 50, 50, 90])
            + passes(4, Array(repeating: 64, count: 6))
        let summary = CameraFamiliarity.summary(statuses(history))
        XCTAssertEqual(summary, CameraFamiliarity.Summary(familiar: 1, learning: 1, speeding: 1, tight: 1))
    }
}
