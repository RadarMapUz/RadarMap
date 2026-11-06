//
//  FineLawRescaleTests.swift
//  RadarMapTests
//
//  Разовый перевод сумм дней на действующие ступени. Сторожится правило 17:
//  дни без записей не трогаются, строка правится прибавкой, а повторный прогон
//  не меняет ничего. Отметки водителя и суммы постановлений остаются как были.
//

import XCTest
@testable import RadarMap

final class FineLawRescaleTests: XCTestCase {

    private let now = Date(timeIntervalSince1970: 1_800_000_000)   // январь 2027
    private let brv = FineSchedule.brv
    private var utc: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        return calendar
    }

    private func pass(_ speed: Double, limit: Int? = 60, daysAgo: Double = 1) -> PassedCamera {
        PassedCamera(id: UUID(), cameraID: 1, typeRaw: "Стационар радар", location: "Юнусабад",
                     speedKmh: speed, date: now.addingTimeInterval(-daysAgo * 86400),
                     lat: 41.31, lon: 69.28, limitKmh: limit)
    }

    private func record(_ passes: [PassedCamera], daysAgo: Double = 1, shift: Double = 0) -> TripRecord {
        let start = now.addingTimeInterval(-daysAgo * 86400 + shift)
        return TripRecord(id: start.timeIntervalSince1970, startedAt: start,
                          endedAt: start.addingTimeInterval(600), distanceMeters: 5000,
                          maxSpeedKmh: 120, passed: passes, score: 60)
    }

    /// Строка дня такой, какой её оставила старая сборка: суммы по прежней
    /// шкале, баллов нет.
    private func oldRows(_ records: [TripRecord]) -> [TripDay] {
        var rows = TripDayBook.rebuilt(from: records, calendar: utc)
        for index in rows.indices {
            let own = records.filter { utc.startOfDay(for: $0.startedAt) == rows[index].day }
            rows[index].lawPoints = nil
            rows[index].fineRisk = own.reduce(0) { total, record in
                record.passed.reduce(total) { sum, pass in
                    guard pass.limitIsCertain, pass.countsTowardFines, let limit = pass.limitKmh else { return sum }
                    return sum + FineLawRescale.previousFine(overKmh: pass.speedKmh - Double(limit))
                }
            }
            let paid = own.reduce(0.0) { total, record in
                record.passed.reduce(total) { sum, pass in
                    guard pass.finePaid == true else { return sum }
                    if let amount = pass.fineAmount { return sum + amount }
                    guard pass.limitIsCertain, let limit = pass.limitKmh else { return sum }
                    return sum + FineLawRescale.previousFine(overKmh: pass.speedKmh - Double(limit))
                }
            }
            rows[index].finePaid = paid > 0 ? paid : nil
        }
        return rows
    }

    private func run(_ records: [TripRecord], _ rows: [TripDay],
                     lifetime: LifetimeStats = LifetimeStats()) -> FineLawRescale.Result {
        FineLawRescale.applied(history: records, days: rows, lifetime: lifetime, calendar: utc)
    }

    /// Строка становится ровно такой, какой её дала бы свёртка по новой шкале.
    func testRowLandsExactlyOnTheNewScale() {
        let records = [record([pass(82), pass(105), pass(130), pass(70), pass(50)]),   // 5→1, 9→5, 9→15, 1, 0
                       record([pass(85.1)], shift: 3600)]                              // 5→5
        let old = oldRows(records)
        XCTAssertEqual(old[0].fineRisk, (5 + 9 + 9 + 1 + 5) * brv)

        let result = run(records, old)
        XCTAssertTrue(result.changed)
        let target = TripDayBook.rebuilt(from: records, calendar: utc)[0]
        XCTAssertEqual(result.days[0].fineRisk, (1 + 5 + 15 + 1 + 5) * brv)
        XCTAssertEqual(result.days[0], target)
        XCTAssertEqual(result.days[0].lawPoints, 0.5 + 1 + 2 + 0.5 + 1)
    }

    /// Снять поездку после правки — копейка в копейку, остатка нет. Без правки
    /// старая сумма минус новая ступень оставляла бы призрак в сводке.
    func testUnfoldAfterRescaleLeavesNothing() {
        let records = [record([pass(82)]), record([pass(130)], shift: 3600)]
        let result = run(records, oldRows(records))
        var rows = TripDayBook.unfolded(records[0], from: result.days, calendar: utc)
        XCTAssertEqual(rows[0].fineRisk, 15 * brv)
        rows = TripDayBook.unfolded(records[1], from: rows, calendar: utc)
        XCTAssertTrue(rows.isEmpty)
    }

    func testSecondRunChangesNothing() {
        let records = [record([pass(82), pass(130)])]
        var lifetime = LifetimeStats()
        lifetime.riskFinesSum = (5 + 9) * brv
        let first = run(records, oldRows(records), lifetime: lifetime)
        XCTAssertEqual(first.lifetime.riskFinesSum, (1 + 15) * brv)

        let second = FineLawRescale.applied(history: first.history, days: first.days,
                                            lifetime: first.lifetime, calendar: utc)
        XCTAssertFalse(second.changed)
        XCTAssertEqual(second.days, first.days)
        XCTAssertEqual(second.history, first.history)
        XCTAssertEqual(second.lifetime, first.lifetime)
    }

    /// День без записей и день с частью записей остаются как были: месяцы, чьи
    /// поездки вычищены, правке не подлежат, и подпись об этом говорит.
    func testDaysWithoutTheirRecordsAreLeftAlone() {
        var ancient = TripDay(day: utc.startOfDay(for: now.addingTimeInterval(-400 * 86400)))
        ancient.trips = 9
        ancient.distanceMeters = 900_000
        ancient.overPasses = 3
        ancient.fineRisk = 3 * 9 * brv

        let kept = record([pass(82)], daysAgo: 2)
        var partial = oldRows([kept])[0]
        partial.trips = 3                       // ещё две поездки вычищены
        partial.fineRisk += 7 * brv

        let fresh = record([pass(82)])
        let rows = [oldRows([fresh])[0], partial, ancient]
        let result = run([fresh, kept], rows)

        XCTAssertEqual(result.days[0].fineRisk, 1 * brv, "день цел — переведён")
        XCTAssertEqual(result.days[1], partial)
        XCTAssertEqual(result.days[2], ancient)
        XCTAssertNil(result.days[2].lawPoints)

        let whole = DateInterval(start: .distantPast, end: .distantFuture)
        XCTAssertTrue(TripDayBook.hasPreviousFineScale(result.days, in: whole))
        XCTAssertFalse(TripDayBook.hasPreviousFineScale([result.days[0]], in: whole))
        // Месячная строка без денег — без оговорки: смешивать нечего.
        var quiet = ancient
        quiet.fineRisk = 0
        XCTAssertFalse(TripDayBook.hasPreviousFineScale([quiet], in: whole))
    }

    /// «Пришёл» кнопкой: отметка та же и сумма та же — что водитель видел.
    func testMarkedArrivedKeepsItsAmount() throws {
        var arrived = pass(82)
        arrived.finePaid = true
        let records = [record([arrived, pass(82)])]
        let old = oldRows(records)
        XCTAssertEqual(old[0].finePaid, 5 * brv)
        XCTAssertEqual(old[0].fineRisk, 5 * brv)

        let result = run(records, old)
        let after = result.history[0].passed[0]
        XCTAssertEqual(after.finePaid, true)
        XCTAssertEqual(after.paidAmount, 5 * brv)
        XCTAssertEqual(result.days[0].finePaid, 5 * brv, "пришедшее не меняется")
        XCTAssertEqual(result.days[0].fineRisk, 1 * brv, "ждущее — по новой ступени")

        // Снять запись: и риск, и пришедшее уходят без остатка.
        XCTAssertTrue(TripDayBook.unfolded(result.history[0], from: result.days, calendar: utc).isEmpty)

        // Отметку сняли — сумма снова считается по ступени, день сходится.
        let reverted = try XCTUnwrap(TripHistory.settingFineOutcome(result.history[0], passID: after.id,
                                                                    outcome: .pending))
        XCTAssertNil(reverted.passed[0].fineAmount)
        let rows = TripDayBook.replaced([result.history[0]], with: [reverted], in: result.days, calendar: utc)
        XCTAssertEqual(rows[0].finePaid ?? 0, 0)
        XCTAssertEqual(rows[0].fineRisk, 2 * brv)
    }

    /// Внесённое постановление — факт: ни суммы, ни связи правка не касается.
    func testReceiptAmountIsNeverTouched() {
        var linked = pass(130)
        let receipt = UUID()
        linked.finePaid = true
        linked.fineReceiptID = receipt
        linked.fineAmount = 1_234_000
        let records = [record([linked])]
        let result = run(records, oldRows(records))
        XCTAssertEqual(result.history, records, "запись не менялась")
        XCTAssertEqual(result.days[0].finePaid, 1_234_000)
        XCTAssertEqual(result.days[0].fineRisk, 0)
    }

    /// «Не пришёл» и предположенный лимит в деньгах дня не были — и не появятся.
    func testDismissedAndGuessedStayOutOfTheDayMoney() {
        var dismissed = pass(130)
        dismissed.fineDismissed = true
        var guessed = pass(130)
        guessed.limitAssumed = true
        let records = [record([dismissed, guessed])]
        var lifetime = LifetimeStats()
        lifetime.riskFinesSum = 18 * brv

        let result = run(records, oldRows(records), lifetime: lifetime)
        XCTAssertEqual(result.history, records)
        XCTAssertEqual(result.days[0].fineRisk, 0)
        XCTAssertEqual(result.days[0].overPasses, 2, "поведение осталось")
        XCTAssertEqual(result.days[0].lawPoints, 0)
        // Счётчик за всё время копил любое превышение — и правится за всё.
        XCTAssertEqual(result.lifetime.riskFinesSum, 30 * brv)
    }

    /// Вне денег не меняется ничего: километры, поездки, счётчики чистых камер.
    func testOnlyMoneyMoves() {
        let records = [record([pass(82), pass(50)])]
        var lifetime = LifetimeStats.rebuilt(from: records)
        lifetime.riskFinesSum = 5 * brv
        let old = oldRows(records)
        let result = run(records, old, lifetime: lifetime)
        XCTAssertEqual(result.lifetime.trips, lifetime.trips)
        XCTAssertEqual(result.lifetime.camerasInLimit, lifetime.camerasInLimit)
        XCTAssertEqual(result.lifetime.savedFinesSum, lifetime.savedFinesSum)
        XCTAssertEqual(result.lifetime.distanceMeters, lifetime.distanceMeters)
        XCTAssertEqual(result.days[0].overPasses, old[0].overPasses)
        XCTAssertEqual(result.days[0].cleanPasses, old[0].cleanPasses)
        XCTAssertEqual(result.days[0].scoreSum, old[0].scoreSum)
        XCTAssertEqual(result.days[0].overByHour, old[0].overByHour)
    }

    /// Файл дней старой сборки читается: поля нет — значит nil, а не падение.
    func testOldDayFileDecodes() throws {
        let row = try JSONDecoder().decode(TripDay.self, from: Data("""
        {"day":0,"trips":1,"distanceMeters":1,"movingDuration":1,"cameraPasses":0,"cleanPasses":0,
         "overPasses":0,"fineRisk":0,"maxSpeedKmh":0,"scoreSum":0,"scoreWeight":0,
         "overByHour":[0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0]}
        """.utf8))
        XCTAssertNil(row.lawPoints)
        XCTAssertEqual(row.trips, 1)
    }

    /// Строка старой копии с вычищенными поездками при слиянии остаётся своей
    /// шкалы и не получает баллов; день с целыми поездками сворачивается заново.
    func testBackupMergeKeepsTheMarkHonest() {
        let records = [record([pass(130)])]
        var ancient = TripDay(day: utc.startOfDay(for: now.addingTimeInterval(-400 * 86400)))
        ancient.trips = 2
        ancient.fineRisk = 18 * brv
        var backup = TripBackup()
        backup.history = records
        backup.days = oldRows(records) + [ancient]
        let merged = TripBackupMerge.merge(backup, history: [], days: [], lifetime: LifetimeStats(),
                                           customCameras: [], hiddenCameraIDs: [], calendar: utc)
        let fresh = merged.days.first { $0.day == utc.startOfDay(for: records[0].startedAt) }
        XCTAssertEqual(fresh?.fineRisk, 15 * brv)
        XCTAssertEqual(fresh?.lawPoints, 2)
        XCTAssertNil(merged.days.first { $0.day == ancient.day }?.lawPoints)
    }
}
