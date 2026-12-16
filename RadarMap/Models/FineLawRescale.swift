//
//  FineLawRescale.swift
//  RadarMap
//
//  Разовая правка истории после перехода на действующие ступени ст. 128-3.
//  Живые записи считаются по FineSchedule сами; готовые числа лежат в дневных
//  сводках и счётчиках, и без этой правки `unfolded` снимал бы по новой шкале
//  то, что положено по старой: суммы дня и экрана разъезжались бы навсегда.
//
//  Правило 17: сводки не пересобираются. Строка дня правится прибавкой
//  «новая ступень минус старая» и только если ВСЕ её поездки ещё в истории.
//  Строка с вычищенными поездками остаётся как есть: распределения скоростей
//  у неё нет, и `lawPoints == nil` честно это помнит. Эта же метка делает
//  правку идемпотентной: строка с баллами уже переведена.
//
//  Отметки водителя не меняются: «не пришёл» в деньгах не участвует, «пришёл»
//  показывал оценку старой ступени, и она застывает в `fineAmount` — та же
//  сумма в записи и в дне. Внесённая сумма постановления не трогается вовсе.
//
//  Граница «штрафа нет» (+5) у шкал общая, поэтому счётчики проездов и серии
//  не меняются. Тесты — FineLawRescaleTests.
//
//  Строка с `lawPoints == nil` вся по прежней шкале, даже если поездку в неё
//  сложила уже новая сборка (TripDayBook.folded) — разница положена каждой её
//  поездке. Счётчик «за всё время» — другое дело: поездку новой сборки он
//  принял по новой шкале, и разница ему не нужна (`currentScaleIDs`).
//

import Foundation

nonisolated enum FineLawRescale {
    struct Result {
        var history: [TripRecord]
        var days: [TripDay]
        /// Прибавка к `LifetimeStats.riskFinesSum` (TripStats.LifetimeOp.fineRisk).
        var riskFinesDelta: Double
        var changed: Bool
    }

    /// Шкала до 06.11.2026 — только для этой правки, в расчётах её нет.
    static func previousFine(overKmh: Double) -> Double {
        if overKmh <= FineSchedule.toleranceKmh { return 0 }
        if overKmh <= 20 { return FineSchedule.brv }
        if overKmh <= 40 { return 5 * FineSchedule.brv }
        return 9 * FineSchedule.brv
    }

    /// `currentScaleIDs` — поездки, чей вклад в «за всё время» уже по новой
    /// шкале: закончились в этом процессе до чтения истории (окно запуска).
    static func applied(history: [TripRecord], days: [TripDay], currentScaleIDs: Set<Double> = [],
                        calendar: Calendar = .current) -> Result {
        var result = Result(history: history, days: days, riskFinesDelta: 0, changed: false)
        guard days.contains(where: { $0.lawPoints == nil }) else { return result }

        var positions: [Date: [Int]] = [:]
        for (position, record) in history.enumerated() {
            guard let key = TripDayBook.rowKey(for: record, in: days, calendar: calendar) else { continue }
            positions[key, default: []].append(position)
        }
        for rowIndex in days.indices where days[rowIndex].lawPoints == nil {
            guard let owned = positions[days[rowIndex].day], owned.count == days[rowIndex].trips else { continue }
            var row = days[rowIndex]
            var points = 0.0
            for position in owned {
                let countedOld = !currentScaleIDs.contains(history[position].id)
                for passIndex in history[position].passed.indices {
                    let pass = history[position].passed[passIndex]
                    points += pass.lawPoints
                    guard let limit = pass.limitKmh else { continue }
                    let over = pass.speedKmh - Double(limit)
                    let previous = previousFine(overKmh: over)
                    let delta = FineSchedule.fine(overKmh: over) - previous
                    guard delta != 0 else { continue }
                    if countedOld { result.riskFinesDelta += delta }
                    guard pass.limitIsCertain else { continue }
                    if pass.countsTowardFines { row.fineRisk = max(0, row.fineRisk + delta) }
                    if pass.finePaid == true, pass.fineAmount == nil {
                        result.history[position].passed[passIndex].fineAmount = previous
                    }
                }
            }
            row.lawPoints = points
            result.days[rowIndex] = row
            result.changed = true
        }
        return result
    }
}
