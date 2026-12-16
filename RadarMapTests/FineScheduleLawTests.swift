//
//  FineScheduleLawTests.swift
//  RadarMapTests
//
//  Ступени ст. 128-3 КоАО и таблица баллов ПКМ № 296. Сторожится не только
//  сумма: граница «превышение / на грани» и лестница рейтинга обязаны остаться
//  там, где были, — закон поменял суммы, а не то, как мы судим езду.
//

import XCTest
@testable import RadarMap

final class FineScheduleLawTests: XCTestCase {

    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    private func pass(speed: Double, limit: Int? = 60, at date: Date? = nil) -> PassedCamera {
        PassedCamera(id: UUID(), cameraID: 1, typeRaw: "Стационар радар", location: "Юнусабад",
                     speedKmh: speed, date: date ?? now.addingTimeInterval(-86400),
                     lat: 41.31, lon: 69.28, limitKmh: limit)
    }

    func testEveryBoundaryOfTheLaw() {
        let table: [(over: Double, brv: Double, points: Double)] = [
            (-10, 0, 0), (0, 0, 0), (5, 0, 0),
            (5.1, 1, 0.5), (25, 1, 0.5),
            (25.1, 5, 1), (45, 5, 1),
            (45.1, 9, 1.5), (65, 9, 1.5),
            (65.1, 15, 2), (200, 15, 2),
        ]
        for row in table {
            XCTAssertEqual(FineSchedule.fine(overKmh: row.over), row.brv * FineSchedule.brv, "+\(row.over)")
            XCTAssertEqual(FineSchedule.lawPoints(overKmh: row.over), row.points, "+\(row.over)")
        }
    }

    /// Сырое превышение на экране → сумма: те числа, что в таблице справки.
    func testRawExcessToSum() {
        let table: [(over: Double, sum: Double)] = [
            (6, 440_000), (20, 440_000), (21, 440_000), (25, 440_000),
            (26, 2_200_000), (40, 2_200_000), (41, 2_200_000), (45, 2_200_000),
            (46, 3_960_000), (60, 3_960_000), (65, 3_960_000),
            (66, 6_600_000), (100, 6_600_000),
        ]
        for row in table { XCTAssertEqual(FineSchedule.fine(overKmh: row.over), row.sum, "+\(row.over)") }
    }

    /// Новая шкала расходится со старой ровно в трёх полосах; за их пределами
    /// правка истории ничего не меняет.
    func testScalesDifferOnlyInThreeBands() {
        for tenth in -100...1500 {
            let over = Double(tenth) / 10
            let changed = FineSchedule.fine(overKmh: over) != FineLawRescale.previousFine(overKmh: over)
            let band = (over > 20 && over <= 25) || (over > 40 && over <= 45) || over > 65
            XCTAssertEqual(changed, band, "+\(over)")
        }
    }

    /// Граница не сдвинулась: «превышение» — строго больше +5, на каждой
    /// десятой км/ч, и это ровно то же, что «есть штраф» и что старая шкала.
    func testVerdictBoundaryDidNotMove() {
        for tenth in -100...1000 {
            let over = Double(tenth) / 10
            let verdict = PassVerdict.of(speedKmh: 60 + over, limitKmh: 60)
            let fine = FineSchedule.fine(overKmh: 60 + over - 60)
            XCTAssertEqual(verdict == .over, fine > 0, "+\(over)")
            XCTAssertEqual(fine > 0, FineLawRescale.previousFine(overKmh: 60 + over - 60) > 0, "+\(over)")
            XCTAssertEqual(verdict == .over, 60 + over - 60 > 5, "+\(over)")
        }
        XCTAssertEqual(PassVerdict.of(speedKmh: 65, limitKmh: 60), .edge)
        XCTAssertEqual(PassVerdict.of(speedKmh: 65.1, limitKmh: 60), .over)
    }

    /// Лестница рейтинга — своя и не изменилась: баллы поездки те же.
    func testRatingLadderIsUntouched() {
        let ladder: [(over: Double, points: Double)] = [
            (1.9, 0), (2, 2), (4.9, 2), (5, 8), (11.9, 8), (12, 14), (19.9, 14),
            (20, 25), (39.9, 25), (40, 40), (70, 40),
        ]
        for row in ladder { XCTAssertEqual(DrivingScore.penaltyPoints(overKmh: row.over), row.points, "+\(row.over)") }
        let score = DrivingScore.tripScore(passes: [DrivingScore.Pass(speedKmh: 82, limitKmh: 60)], trackSpeeds: [])
        XCTAssertEqual(score, 75, "+22: 5 БРВ стало 1 БРВ, а балл −25 тот же")
    }

    /// Одно число на всех экранах: запись, день, период и «Штрафы».
    func testPeriodSummaryAndLedgerAgree() {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(identifier: "UTC")!
        let passes = [pass(speed: 85), pass(speed: 85.1), pass(speed: 105), pass(speed: 125.1)]
        let start = now.addingTimeInterval(-86400 - 900)
        let record = TripRecord(id: start.timeIntervalSince1970, startedAt: start,
                                endedAt: start.addingTimeInterval(1800), distanceMeters: 12_000,
                                maxSpeedKmh: 130, passed: passes, score: 50)
        let expected = (1 + 5 + 5 + 15) * FineSchedule.brv
        XCTAssertEqual(TripHistory.fineRisk(of: passes), expected)

        let days = TripDayBook.rebuilt(from: [record], calendar: utc)
        XCTAssertEqual(days[0].fineRisk, expected)
        let summary = TripHistory.summary(days: days, history: [record], period: .month,
                                          anchor: now, calendar: utc)
        XCTAssertEqual(summary.fineRisk, expected)
        XCTAssertEqual(summary.overPasses, 4)
        let ledger = FineLedger.build(fines: [], history: [record], now: now, calendar: utc)
        XCTAssertEqual(ledger.expectedSum, expected)
        XCTAssertEqual(ledger.expected.map(\.estimate).sorted(),
                       [1, 5, 5, 15].map { $0 * FineSchedule.brv })
    }

    func testPassLawPointsFollowTheSameGatesAsMoney() {
        XCTAssertEqual(pass(speed: 82).lawPoints, 0.5, "+22 — младшая ступень")
        XCTAssertEqual(pass(speed: 65).lawPoints, 0)
        XCTAssertEqual(pass(speed: 82, limit: nil).lawPoints, 0)

        var dismissed = pass(speed: 82)
        dismissed.fineDismissed = true
        XCTAssertEqual(dismissed.lawPoints, 0, "«не пришёл» — постановления нет")

        var paid = pass(speed: 130)
        paid.finePaid = true
        XCTAssertEqual(paid.lawPoints, 2, "пришёл — баллы остаются")

        var guessed = pass(speed: 82)
        guessed.limitAssumed = true
        XCTAssertEqual(guessed.lawPoints, 0, "лимит — догадка")

        // Постановление — факт: нарушение было, даже если мы считали иначе.
        var receipt = pass(speed: 62)
        receipt.finePaid = true
        receipt.fineReceiptID = UUID()
        XCTAssertEqual(receipt.lawPoints, 0.5)
        var receiptNoLimit = pass(speed: 62, limit: nil)
        receiptNoLimit.finePaid = true
        receiptNoLimit.fineReceiptID = UUID()
        XCTAssertEqual(receiptNoLimit.lawPoints, 0.5)
    }

    /// С камер — только с 1 апреля 2026 по Ташкенту.
    func testCameraPointsStartOnTheLawDate() throws {
        var tashkent = Calendar(identifier: .gregorian)
        tashkent.timeZone = try XCTUnwrap(TimeZone(identifier: "Asia/Tashkent"))
        let since = try XCTUnwrap(tashkent.date(from: DateComponents(year: 2026, month: 4, day: 1)))
        XCTAssertEqual(FineSchedule.lawPointsFromCamerasSince, since)
        XCTAssertEqual(pass(speed: 82, at: since).lawPoints, 0.5)
        XCTAssertEqual(pass(speed: 82, at: since.addingTimeInterval(-1)).lawPoints, 0)
    }
}
