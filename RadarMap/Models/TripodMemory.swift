//
//  TripodMemory.swift
//  RadarMap
//
//  «Здесь ставят треногу» без сервера (план 03.12, 4.4): место, где этот
//  водитель сам отметил или подтвердил треногу в двух разных днях, становится
//  местом с серым ромбом. Порог сервера — разные устройства и адреса — для
//  своей памяти не нужен: водитель видел треногу сам, дважды.
//  Хранится только на телефоне; выключатель «Подсказки о треногах по памяти»
//  её стирает. Голосом место звучит только при превышении
//  (HotspotAlert.ownPlaceToAnnounce).
//
//  Тут же — одно место на карте из двух источников (сервер и своя память) и
//  правило «живая тренога рядом — серого нет».
//
//  Чистая логика; TripodMemoryTests.
//

import Foundation
import CoreLocation

/// Место, где часто ставят треногу: серый ромб на карте.
nonisolated struct TripodPlace: Identifiable, Hashable, Sendable {
    let lat: Double
    let lon: Double
    /// Отметок за окно наблюдения.
    let marks: Int
    /// Разных дней.
    let days: Int
    /// Четверть суток с перевесом: 0 ночь, 1 утро, 2 день, 3 вечер; −1 — нет.
    let peak: Int
    /// Место только из своей памяти, без сервера.
    let own: Bool
    /// Место отметил модератор (TripodHotspots.Spot.mod).
    let moderator: Bool

    var id: Int64 { key }
    var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: lat, longitude: lon) }
    var key: Int64 { Int64((lat * 100_000).rounded()) << 24 ^ Int64((lon * 100_000).rounded()) }

    init(lat: Double, lon: Double, marks: Int, days: Int, peak: Int, own: Bool, moderator: Bool = false) {
        self.lat = lat; self.lon = lon; self.marks = marks; self.days = days; self.peak = peak; self.own = own
        self.moderator = moderator
    }

    init(spot: TripodHotspots.Spot) {
        self.init(lat: spot.lat, lon: spot.lon, marks: spot.n, days: spot.days, peak: spot.peak, own: false,
                  moderator: spot.isModerator)
    }

    /// Строка под заголовком всплывашки: «7 отметок за 90 дней · чаще вечером».
    var detail: String {
        let count = own
            ? String(format: String(localized: "Ваших отметок: %lld"), marks)
            : moderator ? String(localized: "Отметил модератор")
            : String(format: String(localized: "Отметок за 90 дней: %lld"), marks)
        guard let peak = TripodHabit.mapLabel(peak: peak) else { return count }
        return count + " · " + peak
    }
}

nonisolated enum TripodMemory {

    /// Своя отметка или подтверждение треноги.
    struct Mark: Codable, Equatable, Sendable {
        let lat: Double
        let lon: Double
        let at: Date
    }

    /// Список после новой отметки: старше окна — вон, сверх потолка — старые вон.
    static func noted(_ mark: Mark, into marks: [Mark], now: Date,
                      window: Int = AppConfig.tripodMemoryWindowDays,
                      cap: Int = AppConfig.tripodMemoryMaxMarks) -> [Mark] {
        let out = pruned(marks + [mark], now: now, window: window)
        return out.count > cap ? Array(out.suffix(cap)) : out
    }

    static func pruned(_ marks: [Mark], now: Date, window: Int = AppConfig.tripodMemoryWindowDays) -> [Mark] {
        let oldest = now.addingTimeInterval(-Double(window) * 86_400)
        return marks.filter { $0.at >= oldest && $0.at <= now.addingTimeInterval(86_400) }
    }

    /// Места своей памяти: отметки ближе радиуса сводятся в одно, место — где
    /// отметки пришлись на `minDays` и больше разных дней.
    static func places(from marks: [Mark], calendar: Calendar = .current,
                       radius: CLLocationDistance = AppConfig.tripodPlaceRadiusMeters,
                       minDays: Int = AppConfig.tripodMemoryMinDays) -> [TripodPlace] {
        var clusters: [[Mark]] = []
        var centres: [(lat: Double, lon: Double)] = []
        for mark in marks.sorted(by: { $0.at < $1.at }) {
            let index = centres.firstIndex {
                GeoMath.fastDistance($0.lat, $0.lon, mark.lat, mark.lon) <= radius
            }
            if let index {
                clusters[index].append(mark)
                let n = Double(clusters[index].count)
                centres[index] = (clusters[index].reduce(0) { $0 + $1.lat } / n,
                                  clusters[index].reduce(0) { $0 + $1.lon } / n)
            } else {
                clusters.append([mark])
                centres.append((mark.lat, mark.lon))
            }
        }
        return zip(clusters, centres).compactMap { cluster, centre in
            let days = Set(cluster.map { calendar.startOfDay(for: $0.at) }).count
            guard days >= minDays else { return nil }
            return TripodPlace(lat: centre.lat, lon: centre.lon, marks: cluster.count, days: days,
                               peak: peak(cluster.map(\.at), calendar: calendar), own: true)
        }
    }

    /// Четверть суток, в которую отметок больше, чем в любую другую; −1 — ничья.
    static func peak(_ dates: [Date], calendar: Calendar = .current) -> Int {
        var counts = [0, 0, 0, 0]
        for date in dates { counts[min(3, calendar.component(.hour, from: date) / 6)] += 1 }
        guard let best = counts.max(), best > 0, counts.filter({ $0 == best }).count == 1 else { return -1 }
        return counts.firstIndex(of: best) ?? -1
    }

    /// Серверные места и свои — одним списком: своё ближе радиуса к серверному
    /// не рисуется вторым ромбом.
    static func merged(server: [TripodHotspots.Spot], own: [TripodPlace],
                       radius: CLLocationDistance = AppConfig.tripodPlaceRadiusMeters) -> [TripodPlace] {
        let fromServer = server.map(TripodPlace.init(spot:))
        let extra = own.filter { mine in
            !fromServer.contains { GeoMath.fastDistance($0.lat, $0.lon, mine.lat, mine.lon) <= radius }
        }
        return fromServer + extra
    }

    /// Что рисовать серым: место, у которого стоит живая тренога, уже показано
    /// её янтарным ромбом — двух значков на одном месте не бывает.
    static func shown(_ places: [TripodPlace], live: [CLLocationCoordinate2D],
                      radius: CLLocationDistance = AppConfig.tripodPlaceRadiusMeters) -> [TripodPlace] {
        guard !live.isEmpty else { return places }
        return places.filter { place in
            !live.contains { GeoMath.fastDistance($0.latitude, $0.longitude, place.lat, place.lon) <= radius }
        }
    }
}
