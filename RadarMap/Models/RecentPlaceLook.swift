//
//  RecentPlaceLook.swift
//  RadarMap
//
//  Значок недавней цели по типу места (09.12): дом и работа — по точке,
//  заведение — по слову вида в названии («АГНКС Сергели» — метан), точка
//  без имени — булавка карты, остальное — адрес. Вид не хранится в записи
//  недавних (SavedPlace), поэтому выводится заново, чисто и без сети.
//

import Foundation

nonisolated enum RecentPlaceLook: Equatable, Sendable {
    case home
    case work
    case venue(Venue.Kind)
    case point
    case address

    /// Дальше этого от Дома/Работы цель — уже не они (как дубликат недавних).
    static let slotRadiusMeters: Double = 150

    static func classify(title: String, lat: Double, lon: Double,
                         home: (lat: Double, lon: Double)?, work: (lat: Double, lon: Double)?) -> RecentPlaceLook {
        if let home, GeoMath.fastDistance(lat, lon, home.lat, home.lon) <= slotRadiusMeters { return .home }
        if let work, GeoMath.fastDistance(lat, lon, work.lat, work.lon) <= slotRadiusMeters { return .work }
        if PlaceName.isPlaceholder(title) { return .point }
        if let kind = venueKind(in: title) { return .venue(kind) }
        return .address
    }

    /// Показывать ли недавнюю цель в поиске (10.12): Дом, Работа и Избранное
    /// живут в доке и «Моих местах», а маршрут к месту, где мы стоим, не нужен
    /// («Дом · 3 м» среди недавних). Тот же радиус, что у Дома/Работы.
    static func isShown(lat: Double, lon: Double, home: (lat: Double, lon: Double)?,
                        work: (lat: Double, lon: Double)?, saved: [(lat: Double, lon: Double)],
                        here: (lat: Double, lon: Double)?) -> Bool {
        let near: ((lat: Double, lon: Double)) -> Bool = {
            GeoMath.fastDistance(lat, lon, $0.lat, $0.lon) <= slotRadiusMeters
        }
        return ([home, work, here].compactMap { $0 } + saved).allSatisfy { !near($0) }
    }

    /// Вид по слову названия: целое слово, а начало слова — только у видов,
    /// что ищутся по началу (`matchesPrefix`: «Вокзальная» — улица, не
    /// вокзал). Метан и пропан раньше бензина: «Заправка метан» — метан.
    /// Местность и метро не угадываются: «район» и «м» стоят в обычных адресах.
    static func venueKind(in title: String) -> Venue.Kind? {
        let tokens = title.lowercased()
            .components(separatedBy: CharacterSet.letters.inverted)
            .filter { $0.count >= 2 }
        guard !tokens.isEmpty else { return nil }
        let kinds = [Venue.Kind.cng, .lpg] + Venue.Kind.allCases.filter { ![.cng, .lpg, .place, .metro].contains($0) }
        for kind in kinds {
            for word in kind.searchWords where word.count >= 3 {
                let plain = word.lowercased()
                let byPrefix = kind.matchesPrefix && plain.count >= 4
                if tokens.contains(where: { $0 == plain || (byPrefix && $0.hasPrefix(plain)) }) {
                    return kind
                }
            }
        }
        return nil
    }

    var symbol: String {
        switch self {
        case .home: return "house.fill"
        case .work: return "briefcase.fill"
        case .venue(let kind): return kind.symbol
        case .point: return "mappin.and.ellipse"
        case .address: return "mappin"
        }
    }
}
