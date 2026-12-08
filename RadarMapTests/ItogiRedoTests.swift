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
        a.movingDuration = 3_600
        var b = TripDay(day: first.addingTimeInterval(86_400 * 3))
        b.trips = 1
        b.movingDuration = 1_800
        let empty = TripDay(day: first.addingTimeInterval(-86_400))
        let facts = ItogiLifetimeFacts.make(days: [b, empty, a])
        XCTAssertEqual(facts.movingDuration, 5_400, accuracy: 0.001)
        XCTAssertEqual(facts.firstDay, first)
        XCTAssertNil(ItogiLifetimeFacts.make(days: []).firstDay)
    }

    func testStreakWeeksDeclines() {
        XCTAssertTrue(ItogiWords.streakWeeks(1).contains("1\u{00A0}"))
        XCTAssertNotEqual(ItogiWords.streakWeeks(3), ItogiWords.streakWeeks(5).replacingOccurrences(of: "5", with: "3"))
    }
}
