//
//  ItogiWarnings.swift
//  RadarMap
//
//  «Предупреждения 37 из 38» в «Итогах»: сколько проездов окна приложение
//  назвало, а о скольких промолчало (`PassedCamera.silent`). Флаг пишется
//  с 19.10.2026, и у записей раньше «нет флага» значит «неизвестно», а не
//  «предупредили» — такие поездки не считаются, а строка говорит, что
//  окно посчитано не целиком.
//
//  Чистая логика — ItogiRedoTests.
//

import Foundation

nonisolated enum ItogiWarnings {

    struct Tally: Equatable, Sendable {
        let passes: Int
        let silent: Int
        /// Последний проезд без предупреждения — место и время.
        let lastSilentPlace: String?
        let lastSilentDate: Date?
        /// В окне есть поездки до `since`: о них сказать нельзя.
        let partial: Bool

        var warned: Int { passes - silent }
    }

    /// nil — в окне нет ни одного проезда, о котором известно.
    static func tally(_ records: [TripRecord], since: Date) -> Tally? {
        var passes = 0
        var silent = 0
        var partial = false
        var last: PassedCamera?
        for record in records {
            guard record.startedAt >= since else {
                partial = partial || !record.passed.isEmpty
                continue
            }
            for pass in record.passed {
                passes += 1
                guard pass.silent == true else { continue }
                silent += 1
                if last.map({ pass.date > $0.date }) ?? true { last = pass }
            }
        }
        guard passes > 0 else { return nil }
        return Tally(passes: passes, silent: silent,
                     lastSilentPlace: last.map { $0.location.isEmpty ? $0.kind.displayName : $0.location },
                     lastSilentDate: last?.date, partial: partial)
    }
}
