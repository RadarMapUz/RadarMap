//
//  ItogiWeekStripTests.swift
//  RadarMapTests
//
//  Лента «Ваши недели»: порядок, обрезка пустого начала, обычная неделя и
//  сравнение с ней.
//

import XCTest
@testable import RadarMap

final class ItogiWeekStripTests: XCTestCase {
    private var calendar: Calendar {
        var value = Calendar(identifier: .gregorian)
        value.timeZone = TimeZone(identifier: "Asia/Tashkent")!
        value.firstWeekday = 2
        return value
    }

    private func date(_ day: Int, month: Int = 12, hour: Int = 12) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: month, day: day, hour: hour))!
    }

    /// Понедельник, 7 декабря 2026.
    private var now: Date { date(7, hour: 21) }

    private func tripDay(_ date: Date, km: Double, over: Int = 0) -> TripDay {
        var day = TripDay(day: calendar.startOfDay(for: date))
        day.trips = 1
        day.distanceMeters = km * 1000
        day.overPasses = over
        return day
    }

    func testWeeksRunOldToNewEndingWithTheCurrentOne() {
        let days = [tripDay(date(23, month: 11), km: 10), tripDay(date(1), km: 20), tripDay(date(7), km: 5)]
        let strip = ItogiWeekStrip.build(days: days, count: 4, calendar: calendar, now: now)
        XCTAssertEqual(strip.weeks.map(\.start), [date(23, month: 11, hour: 0), date(30, month: 11, hour: 0), date(7, hour: 0)])
        XCTAssertEqual(strip.weeks.map(\.distanceMeters), [10_000, 20_000, 5_000])
        XCTAssertEqual(strip.weeks.map(\.isCurrent), [false, false, true])
    }

    func testEmptyWeeksBeforeTheFirstTripAreCutButGapsStay() {
        let days = [tripDay(date(16, month: 11), km: 30), tripDay(date(1), km: 20)]
        let strip = ItogiWeekStrip.build(days: days, count: 12, calendar: calendar, now: now)
        XCTAssertEqual(strip.weeks.count, 4, "16.11, пустая 23.11, 30.11 и идущая")
        XCTAssertEqual(strip.weeks[1].distanceMeters, 0)
    }

    func testNewDriverSeesOnlyTheCurrentWeek() {
        let strip = ItogiWeekStrip.build(days: [], count: 12, calendar: calendar, now: now)
        XCTAssertEqual(strip.weeks.count, 1)
        XCTAssertTrue(strip.weeks[0].isCurrent)
        XCTAssertNil(strip.usualMeters)
    }

    func testDayOnTheNextMondayBelongsToOneWeekOnly() {
        let days = [tripDay(date(30, month: 11, hour: 0), km: 12)]
        let strip = ItogiWeekStrip.build(days: days, count: 3, calendar: calendar, now: now)
        XCTAssertEqual(strip.weeks.filter { $0.distanceMeters > 0 }.count, 1)
    }

    /// Неделя, открытая через «Месяц» или автосдвигом, всегда есть в ленте —
    /// даже старше двенадцати недель и даже пустая.
    func testSelectedWeekIsAlwaysInTheStrip() {
        let old = date(7, month: 9)
        let strip = ItogiWeekStrip.build(days: [tripDay(date(1), km: 20)], count: 4, including: old,
                                         calendar: calendar, now: now)
        XCTAssertEqual(strip.weeks.first?.start, date(7, month: 9, hour: 0))
        XCTAssertEqual(strip.weeks.last?.isCurrent, true)
        XCTAssertEqual(strip.weeks.count, 14)
    }

    func testFineFlagFollowsOverspeedPasses() {
        let days = [tripDay(date(24, month: 11), km: 10, over: 1), tripDay(date(2), km: 10)]
        let strip = ItogiWeekStrip.build(days: days, count: 3, calendar: calendar, now: now)
        XCTAssertEqual(strip.weeks.map(\.hasFine), [true, false, false])
    }

    /// Медиана, а не среднее; идущая неделя и пустые не участвуют.
    func testUsualIsTheMedianOfPastDrivenWeeks() throws {
        let days = [tripDay(date(9, month: 11), km: 40), tripDay(date(16, month: 11), km: 50),
                    tripDay(date(23, month: 11), km: 300), tripDay(date(1), km: 60), tripDay(date(7), km: 1)]
        let strip = ItogiWeekStrip.build(days: days, count: 6, calendar: calendar, now: now)
        XCTAssertEqual(try XCTUnwrap(strip.usualMeters), 55_000, accuracy: 0.5)
    }

    func testNoUsualWithFewerThanThreePastWeeks() {
        let days = [tripDay(date(23, month: 11), km: 40), tripDay(date(1), km: 50)]
        XCTAssertNil(ItogiWeekStrip.build(days: days, count: 6, calendar: calendar, now: now).usualMeters)
    }

    func testComparison() {
        func week(_ km: Double, current: Bool = false) -> ItogiWeekStrip.Week {
            .init(start: now, distanceMeters: km * 1000, hasFine: false, isCurrent: current)
        }
        XCTAssertEqual(ItogiWeekStrip.comparison(week(10, current: true), usualMeters: 50_000), .ongoing)
        XCTAssertEqual(ItogiWeekStrip.comparison(week(51.5), usualMeters: 50_000), .usual)
        XCTAssertEqual(ItogiWeekStrip.comparison(week(58), usualMeters: 50_000), .more(8_000))
        XCTAssertEqual(ItogiWeekStrip.comparison(week(40), usualMeters: 50_000), .less(10_000))
        XCTAssertEqual(ItogiWeekStrip.comparison(week(40), usualMeters: nil), .unknown)
        // Порог растёт с обычной: у 200 км недели 8 км — ещё «как обычно».
        XCTAssertEqual(ItogiWeekStrip.comparison(week(208), usualMeters: 200_000), .usual)
    }
}
