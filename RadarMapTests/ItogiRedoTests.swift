//
//  ItogiRedoTests.swift
//  RadarMapTests
//
//  Правила «Итогов» по каркасу 08.12: арифметика балла поездки, «всё время»
//  по дневным итогам, склонение серии недель.
//

import XCTest
@testable import RadarMap

@MainActor
final class ItogiRedoTests: XCTestCase {

    private func penalty(_ points: Int, pass: UUID? = nil) -> DrivingScore.Penalty {
        DrivingScore.Penalty(id: UUID().uuidString, icon: "gauge", title: "—", detail: nil,
                             points: points, passID: pass)
    }

    func testFormulaAddsUpToTheScore() {
        let items = [penalty(25, pass: UUID()), penalty(6)]
        XCTAssertEqual(TripDetailContent.formula(items, score: 69), "100 − 25 − 6 = 69")
    }

    func testFormulaShowsReturnedPointsAsPlus() {
        let items = [penalty(45), penalty(-5)]
        XCTAssertEqual(TripDetailContent.formula(items, score: 60), "100 − 45 + 5 = 60")
    }

    func testFormulaHiddenWhenItDoesNotAddUp() {
        XCTAssertNil(TripDetailContent.formula([penalty(10)], score: 85))
        XCTAssertNil(TripDetailContent.formula([], score: 100))
    }

    func testLifetimeFactsSumDrivenDaysOnly() {
        let calendar = Calendar(identifier: .gregorian)
        let first = calendar.date(from: DateComponents(year: 2025, month: 12, day: 9))!
        var a = TripDay(day: first)
        a.trips = 2
        a.distanceMeters = 30_000
        a.movingDuration = 3_600
        var b = TripDay(day: first.addingTimeInterval(86_400 * 3))
        b.trips = 1
        b.distanceMeters = 12_000
        b.movingDuration = 1_800
        let empty = TripDay(day: first.addingTimeInterval(-86_400))
        let facts = ItogiLifetimeFacts.make(days: [b, empty, a])
        XCTAssertEqual(facts.movingDuration, 5_400, accuracy: 0.001)
        XCTAssertEqual(facts.distanceMeters, 42_000, accuracy: 0.001)
        XCTAssertEqual(facts.trips, 3)
        XCTAssertEqual(facts.firstDay, first)
        XCTAssertNil(ItogiLifetimeFacts.make(days: []).firstDay)
    }

    private func trip(_ start: Date, passes: [PassedCamera]) -> TripRecord {
        TripRecord(id: start.timeIntervalSince1970, startedAt: start, endedAt: start.addingTimeInterval(900),
                   distanceMeters: 5_000, maxSpeedKmh: 60, passed: passes)
    }

    private func pass(_ place: String, at date: Date, silent: Bool) -> PassedCamera {
        var value = PassedCamera(id: UUID(), cameraID: 1, typeRaw: "Стационар радар", location: place,
                                 speedKmh: 50, date: date, lat: 41.3, lon: 69.2, limitKmh: 60)
        value.silent = silent ? true : nil
        return value
    }

    func testWarningsCountOnlyTripsWithTheSilentFlag() throws {
        let since = AppConfig.passSilentSince
        let old = trip(since.addingTimeInterval(-86_400), passes: [pass("Старая", at: since.addingTimeInterval(-86_000), silent: false)])
        let day = since.addingTimeInterval(86_400)
        let fresh = trip(day, passes: [pass("Юнусабад", at: day.addingTimeInterval(60), silent: false),
                                       pass("Чорсу, рынок", at: day.addingTimeInterval(120), silent: true),
                                       pass("Новза", at: day.addingTimeInterval(180), silent: false)])
        let tally = try XCTUnwrap(ItogiWarnings.tally([fresh, old], since: since))
        XCTAssertEqual(tally.passes, 3)
        XCTAssertEqual(tally.silent, 1)
        XCTAssertEqual(tally.warned, 2)
        XCTAssertEqual(tally.lastSilentPlace, "Чорсу, рынок")
        XCTAssertTrue(tally.partial)
        XCTAssertNil(ItogiWarnings.tally([old], since: since))
        XCTAssertFalse(try XCTUnwrap(ItogiWarnings.tally([fresh], since: since)).partial)
    }

    func testStreakWeeksDeclines() {
        XCTAssertTrue(ItogiWords.streakWeeks(1).contains("1\u{00A0}"))
        XCTAssertNotEqual(ItogiWords.streakWeeks(3), ItogiWords.streakWeeks(5).replacingOccurrences(of: "5", with: "3"))
    }
}
