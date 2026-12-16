//
//  LawPointsTests.swift
//  RadarMapTests
//
//  Оценка штрафных баллов закона: годовой период с первого нарушения, поблажка
//  за полгода, предел 12. Календарь — параметром, время — параметром.
//

import XCTest
@testable import RadarMap

final class LawPointsTests: XCTestCase {

    private var utc: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        return calendar
    }

    private func date(_ year: Int, _ month: Int, _ day: Int) -> Date {
        utc.date(from: DateComponents(year: year, month: month, day: day))!
    }

    private func estimate(_ events: [(Date, Double)], now: Date, unknown: Int = 0) -> LawPoints.Estimate {
        LawPoints.estimate(events: events.map { LawPoints.Event(day: $0.0, points: $0.1) },
                           unknown: unknown, now: now, calendar: utc)
    }

    func testSumsWithinTheYearFromTheFirstViolation() {
        let result = estimate([(date(2026, 5, 1), 0.5), (date(2026, 6, 1), 2)], now: date(2026, 7, 1))
        XCTAssertEqual(result.points, 2.5)
        XCTAssertEqual(result.periodStart, date(2026, 5, 1))
        XCTAssertEqual(result.periodEnd, date(2027, 5, 1))
        XCTAssertEqual(result.relief, 0)
        XCTAssertFalse(result.isEmpty)
    }

    /// Период истёк — ничего не переносится, новый считается заново.
    func testNothingCarriesOverToTheNextPeriod() {
        let events: [(Date, Double)] = [(date(2026, 5, 1), 2), (date(2026, 10, 1), 2), (date(2027, 3, 1), 2)]
        XCTAssertEqual(estimate(events, now: date(2027, 4, 30)).points, 6)
        XCTAssertEqual(estimate(events, now: date(2027, 5, 1)).points, 0, "год кончился")
        let next = estimate(events + [(date(2027, 5, 1), 1)], now: date(2027, 5, 2))
        XCTAssertEqual(next.points, 1)
        XCTAssertEqual(next.periodStart, date(2027, 5, 1))
    }

    /// Полгода без нарушений снимают 2 балла — и на «сейчас», и перед новым нарушением.
    func testSixCleanMonthsTakeTwoPoints() {
        let events: [(Date, Double)] = [(date(2026, 5, 1), 2), (date(2026, 5, 2), 1.5)]
        XCTAssertEqual(estimate(events, now: date(2026, 11, 1)).points, 3.5, "полгода ещё не прошло")
        let relieved = estimate(events, now: date(2026, 11, 2))
        XCTAssertEqual(relieved.points, 1.5)
        XCTAssertEqual(relieved.relief, 2)
        XCTAssertEqual(relieved.periodStart, date(2026, 5, 1), "период тот же")

        let then = estimate(events + [(date(2026, 12, 1), 1)], now: date(2026, 12, 2))
        XCTAssertEqual(then.points, 2.5)
        XCTAssertEqual(then.relief, 2)
    }

    /// Меньше двух — обнуляется, и период начинается заново. Ровно два — ноль,
    /// но период идёт: п. 9 говорит «меньше двух».
    func testLessThanTwoClearsAndRestartsThePeriod() {
        let few = estimate([(date(2026, 5, 1), 1.5)], now: date(2026, 11, 1))
        XCTAssertEqual(few.points, 0)
        XCTAssertNil(few.periodStart)
        XCTAssertTrue(few.isEmpty)
        let restarted = estimate([(date(2026, 5, 1), 1.5), (date(2026, 12, 1), 0.5)], now: date(2026, 12, 2))
        XCTAssertEqual(restarted.points, 0.5)
        XCTAssertEqual(restarted.periodStart, date(2026, 12, 1))

        let exact = estimate([(date(2026, 5, 1), 2)], now: date(2026, 11, 1))
        XCTAssertEqual(exact.points, 0)
        XCTAssertEqual(exact.periodStart, date(2026, 5, 1))
    }

    func testLimitAndWarning() {
        var events = (1...7).map { (date(2026, 5, $0), 1.0) }
        XCTAssertFalse(estimate(events, now: date(2026, 6, 1)).nearLimit)
        events.append((date(2026, 5, 8), 1))
        XCTAssertTrue(estimate(events, now: date(2026, 6, 1)).nearLimit, "8 — предупреждение")
        events += (9...12).map { (date(2026, 5, $0), 1.0) }
        XCTAssertFalse(estimate(events, now: date(2026, 6, 1)).overLimit, "ровно 12 — ещё не больше")
        events.append((date(2026, 5, 13), 0.5))
        XCTAssertTrue(estimate(events, now: date(2026, 6, 1)).overLimit)
    }

    func testFutureAndEmptyEventsAreIgnored() {
        XCTAssertEqual(estimate([(date(2026, 8, 1), 2)], now: date(2026, 7, 1)).points, 0)
        XCTAssertTrue(estimate([(date(2026, 5, 1), 0)], now: date(2026, 6, 1)).isEmpty)
    }

    // MARK: - По сводкам и постановлениям

    private func row(_ day: Date, points: Double?, over: Int = 0) -> TripDay {
        var row = TripDay(day: day)
        row.trips = 1
        row.overPasses = over
        row.lawPoints = points
        return row
    }

    private func fine(at: Date, speed: Int? = nil, limit: Int? = nil, link: FineLink? = nil) -> ReceivedFine {
        var fine = ReceivedFine()
        fine.violationAt = at
        fine.speedKmh = speed
        fine.limitKmh = limit
        fine.link = link
        return fine
    }

    func testDaysWithoutPointsAreNamedNotCounted() {
        let days = [row(date(2026, 9, 1), points: 1.5, over: 2),
                    row(date(2026, 7, 1), points: nil, over: 3),      // поездок нет
                    row(date(2026, 3, 1), points: nil, over: 9)]      // до 1 апреля — неважно
        let result = LawPoints.estimate(days: days, fines: [], now: date(2026, 10, 1), calendar: utc)
        XCTAssertEqual(result.points, 1.5)
        XCTAssertEqual(result.unknown, 3)
        XCTAssertEqual(result.periodStart, date(2026, 9, 1))
    }

    func testReceivedFinesCountOnlyWhenNotAlreadyInAPass() {
        let at = date(2026, 9, 1)
        let fines = [
            fine(at: at, speed: 90, limit: 60),                                       // +30 → 1
            fine(at: at, speed: 90, limit: 60,
                 link: .pass(tripID: 1, passID: UUID())),                             // уже в проезде
            fine(at: at, speed: 62, limit: 60, link: .day(at, riskMoved: 0, paidAdded: 0)), // по прибору камеры
            fine(at: at),                                                             // без скорости
            fine(at: date(2026, 3, 1), speed: 90, limit: 60),                         // до 1 апреля
        ]
        let result = LawPoints.estimate(days: [], fines: fines, now: date(2026, 10, 1), calendar: utc)
        XCTAssertEqual(result.points, 1.5)
        XCTAssertEqual(result.unknown, 1)
    }

    /// Постановление сверено с днём, чья строка уже несёт баллы того же
    /// проезда (запись вычищена): одно нарушение — один раз. Камера мерила
    /// больше нас — счёт по постановлению, а не ниже него.
    func testFineLinkedToADayIsNotCountedOnTopOfItsPoints() {
        let day = date(2026, 9, 1)
        let link = FineLink.day(day, riskMoved: 0, paidAdded: 0)
        let now = date(2026, 10, 1)
        let same = LawPoints.estimate(days: [row(day, points: 1, over: 1)],
                                      fines: [fine(at: day.addingTimeInterval(3600), speed: 90, limit: 60, link: link)],
                                      now: now, calendar: utc)
        XCTAssertEqual(same.points, 1)
        let higher = LawPoints.estimate(days: [row(day, points: 1, over: 1)],
                                        fines: [fine(at: day, speed: 112, limit: 60, link: link)],
                                        now: now, calendar: utc)
        XCTAssertEqual(higher.points, 1.5)
        // Строка по прежней шкале баллов не несёт: постановление — единственный счёт дня.
        let previous = LawPoints.estimate(days: [row(day, points: nil, over: 1)],
                                          fines: [fine(at: day, speed: 90, limit: 60, link: link)],
                                          now: now, calendar: utc)
        XCTAssertEqual(previous.points, 1)
    }

    /// Баллы дня идут за отметками водителя: «не пришёл» снимает, возврат кладёт.
    func testDayRowMirrorsTheOutcomeMarks() throws {
        let now = date(2026, 9, 2)
        let pass = PassedCamera(id: UUID(), cameraID: 1, typeRaw: "Стационар радар", location: "",
                                speedKmh: 130, date: date(2026, 9, 1), lat: 41.3, lon: 69.2, limitKmh: 60)
        let start = date(2026, 9, 1)
        let record = TripRecord(id: start.timeIntervalSince1970, startedAt: start,
                                endedAt: start.addingTimeInterval(600), distanceMeters: 5000,
                                maxSpeedKmh: 130, passed: [pass], score: 50)
        let days = TripDayBook.rebuilt(from: [record], calendar: utc)
        XCTAssertEqual(days[0].lawPoints, 2)
        let dismissed = try XCTUnwrap(TripHistory.settingFineOutcome(record, passID: pass.id, outcome: .dismissed))
        let after = TripDayBook.replaced([record], with: [dismissed], in: days, calendar: utc)
        XCTAssertEqual(after[0].lawPoints, 0)
        XCTAssertEqual(LawPoints.estimate(days: after, fines: [], now: now, calendar: utc).points, 0)
    }
}
