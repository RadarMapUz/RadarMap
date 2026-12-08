//
//  TripProgressText.swift
//  RadarMap
//
//  Слова свободной поездки (без маршрута) — одни на панели поездки телефона,
//  в доке экрана машины и на плитке CarPlay: «12,4 км», «в пути 24 мин»,
//  «в пути меньше минуты», «камер: 3». TripProgressTextTests.
//

import Foundation

enum TripProgressText {
    /// Сколько проехали: «850 м», «12,4 км».
    static func distance(_ meters: Double) -> String {
        Formatting.distance(max(0, meters))
    }

    /// Пробег для тесного места (плитка, 46 pt): от 100 км — целые км без
    /// разделителя тысяч, «1234 км», а не «1 234 км».
    static func shortDistance(_ meters: Double) -> String {
        let km = max(0, meters) / 1000
        guard km >= 100 else { return distance(meters) }
        return Formatting.unbreakable(String(format: String(localized: "%@ км"), String(Int(km.rounded()))))
    }

    /// Время в пути. Первую минуту — словами: «в пути 0 сек» читается сбоем.
    static func elapsed(_ seconds: TimeInterval) -> String {
        seconds < 60 ? String(localized: "в пути меньше минуты")
                     : String(format: String(localized: "в пути %@"), Formatting.duration(seconds))
    }

    /// Время в пути от старта до `now`.
    static func elapsed(since started: Date, now: Date) -> String {
        elapsed(max(0, now.timeIntervalSince(started)))
    }

    /// Пройденные за поездку камеры; nil — ни одной (ноль не показываем).
    static func cameras(_ count: Int) -> String? {
        count > 0 ? String(format: String(localized: "камер: %lld"), count) : nil
    }

    /// Строка под пробегом: «в пути 24 мин · камер: 3».
    static func caption(elapsed seconds: TimeInterval, cameras count: Int?) -> String {
        [elapsed(seconds), count.flatMap(cameras)].compactMap { $0 }.joined(separator: " · ")
    }
}
