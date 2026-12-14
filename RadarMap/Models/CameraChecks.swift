//
//  CameraChecks.swift
//  RadarMap
//
//  Виды камер (этап 3 плана панели, 14.12): что камера фиксирует (`checks`),
//  кого снимает (`covers`), зона у бордюра (`zone`) и часы действия (`hours`).
//
//  Все поля необязательные и приходят в `cameras.json` от панели. Нет
//  поля — поведение прежнее, по типу. Правило 20 держится: ни одно поле не
//  отключает предупреждение о камере — меняются слова и запись проезда.
//

import Foundation
import CoreLocation

/// Что фиксирует камера. Порядок — главный вид: скорость важнее красного,
/// красный важнее автобусной полосы и так далее.
nonisolated enum CameraCheck: String, Codable, CaseIterable, Hashable, Sendable {
    case speed, red, bus, stop, oncoming, belt

    /// Нарушение словами для карточки камеры.
    var violationTitle: String {
        switch self {
        case .speed:    return String(localized: "Превышение скорости")
        case .red:      return String(localized: "Проезд на красный")
        case .bus:      return String(localized: "Движение по автобусной полосе")
        case .stop:     return String(localized: "Нарушение правил остановки")
        case .oncoming: return String(localized: "Выезд на встречную полосу")
        case .belt:     return String(localized: "Ремень безопасности")
        }
    }

    /// Фраза голоса про камеру, которая скорость не меряет; у `speed` — nil:
    /// там обычная фраза с расстоянием и лимитом.
    var phrase: VoiceEvent.Phrase? {
        switch self {
        case .speed:    return nil
        case .red:      return .cameraRed
        case .bus:      return .cameraBus
        case .stop:     return .cameraStop
        case .oncoming: return .cameraOncoming
        case .belt:     return .cameraBelt
        }
    }
}

/// Кого снимает камера: `own` — только едущих навстречу объективу, `both` —
/// обе стороны дороги (в том числе в спину).
nonisolated enum CameraCovers: String, Codable, Hashable, Sendable {
    case own, both
}

/// Когда действует зона камеры (автобусная полоса, «остановка запрещена»).
/// `from`/`to` — «HH:mm» по Ташкенту, `days` — ISO-дни недели 1…7 (пн…вс),
/// нет `days` — каждый день. `from` позже `to` — окно через полночь.
nonisolated struct CameraHours: Codable, Hashable, Sendable {
    let from: String
    let to: String
    let days: [Int]?

    static let timeZone = TimeZone(identifier: "Asia/Tashkent") ?? .current

    /// Минуты от полуночи или nil, если строка не «HH:mm».
    static func minutes(_ text: String) -> Int? {
        let parts = text.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]),
              (0...23).contains(h), (0...59).contains(m) else { return nil }
        return h * 60 + m
    }

    /// Разобранные часы: nil — запись кривая, и тогда часов «нет».
    var isValid: Bool { Self.minutes(from) != nil && Self.minutes(to) != nil }

    /// Действует ли зона в этот момент. Кривая запись — действует всегда:
    /// неизвестность трактуем в пользу предупреждения.
    func isActive(at date: Date) -> Bool {
        guard let start = Self.minutes(from), let end = Self.minutes(to) else { return true }
        var calendar = Calendar(identifier: .iso8601)
        calendar.timeZone = Self.timeZone
        let parts = calendar.dateComponents([.weekday, .hour, .minute], from: date)
        // weekday в iso8601-календаре у Apple — 1 = воскресенье; в ISO 1 = понедельник.
        let weekday = ((parts.weekday ?? 1) + 5) % 7 + 1
        let now = (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
        let valid = (days ?? []).filter { (1...7).contains($0) }
        if start == end { return valid.isEmpty || valid.contains(weekday) }
        if start < end {
            return now >= start && now < end && (valid.isEmpty || valid.contains(weekday))
        }
        // Окно через полночь: вечерняя часть — день начала, утренняя — следующий.
        if now >= start { return valid.isEmpty || valid.contains(weekday) }
        if now < end {
            let previous = weekday == 1 ? 7 : weekday - 1
            return valid.isEmpty || valid.contains(previous)
        }
        return false
    }
}

nonisolated extension Camera {

    /// Камера меряет скорость. Без `checks` — по типу, как раньше (true).
    var measuresSpeed: Bool { checks?.contains(.speed) ?? true }

    /// Проезд мимо камеры пишется в историю, рейтинг и «возможные штрафы».
    var recordsPasses: Bool { kind.recordsPasses && measuresSpeed }

    /// Главный вид: первый из `checks` в порядке важности. nil — поля нет.
    var primaryCheck: CameraCheck? {
        guard let checks else { return nil }
        return CameraCheck.allCases.first { checks.contains($0) }
    }

    /// Фраза вместо обычной «камера, N метров», если скорость камера не
    /// меряет (красный, автобусная полоса, остановка, разметка, ремень).
    var checkPhrase: VoiceEvent.Phrase? {
        measuresSpeed ? nil : primaryCheck?.phrase
    }

    /// Вне часов действия слова про автобусную полосу и остановку не звучат
    /// (маркер на карте остаётся, предупреждающий тук тоже). Только для камер,
    /// у которых нет ничего, кроме bus/stop: там, где есть красный или ремень,
    /// часы зоны фразу не гасят.
    func phraseSilencedByHours(at date: Date) -> Bool {
        guard let checks, !checks.isEmpty, let hours, hours.isValid,
              checks.allSatisfy({ $0 == .bus || $0 == .stop }) else { return false }
        return !hours.isActive(at: date)
    }

    /// Зона вдоль бордюра в координатах; пусто — зоны нет.
    var zoneCoordinates: [CLLocationCoordinate2D] {
        (zone ?? []).map { CLLocationCoordinate2D(latitude: $0[0], longitude: $0[1]) }
    }

    /// Показывать ли зону на карте: «остановка запрещена» и автобусная полоса.
    var hasCurbZone: Bool {
        guard let zone, zone.count >= 2, let checks else { return false }
        return checks.contains(.stop) || checks.contains(.bus)
    }

    /// Проверка и приведение `zone` из JSON: 2…20 пар в границах мира.
    static func sanitizedZone(_ raw: [[Double]]?) -> [[Double]]? {
        guard let raw, (2...20).contains(raw.count),
              raw.allSatisfy({ $0.count == 2 && abs($0[0]) <= 90 && abs($0[1]) <= 180
                  && $0[0].isFinite && $0[1].isFinite }) else { return nil }
        return raw
    }
}
