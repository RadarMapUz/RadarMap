//
//  DepartureTime.swift
//  RadarMap
//
//  «Выехать в…» в выборе вариантов (план 03.12, М5): время варианта при
//  выезде позже — тем же проходом по рёбрам (EdgeSpeedModel) с другим t₀.
//  Только справка: вариант по умолчанию выбирает «сейчас».
//
//  Чистая логика, время — параметром; покрыто DepartureTimeTests.
//

import Foundation

nonisolated enum DepartureTime {

    /// Показанное время варианта — как `RouteService.Variant.shownTime` без
    /// своей дороги: граф + пробки, личный темп на опорную долю.
    static func shown(travelTime: TimeInterval, delay: TimeInterval?, paceShare: Double,
                      paceFactor: Double) -> TimeInterval {
        travelTime + (delay ?? 0) + travelTime * paceShare * (paceFactor - 1)
    }

    /// Моменты выезда меню: сейчас + `departureOffsetsMinutes`.
    static func departures(now: Date, offsets: [Int] = AppConfig.departureOffsetsMinutes) -> [Date] {
        offsets.map { now.addingTimeInterval(TimeInterval($0) * 60) }
    }

    /// «Если выехать в 18:00 — 42 мин».
    static func text(departure: Date, seconds: TimeInterval) -> String {
        let clock = Formatting.clock(departure)
        let duration = Formatting.unbreakable(Formatting.duration(seconds))
        return String(localized: "Если выехать в \(clock) — \(duration)")
    }

    /// Пункт меню: «Через 15 мин».
    static func offsetTitle(_ minutes: Int) -> String {
        String(localized: "Через \(minutes) мин")
    }
}
