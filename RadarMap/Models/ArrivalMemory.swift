//
//  ArrivalMemory.swift
//  RadarMap
//
//  Где водитель на самом деле встаёт у цели (план 11.12, кейс 9): точка
//  цели — подъезд или вход, а машина каждый раз встаёт с торца, у шлагбаума,
//  на соседней парковке. Место, где встали у этой цели 2+ раза, становится
//  концом последних метров: «Обычно вы встаёте здесь».
//
//  Только на телефоне (места стоянки у своих целей — личное), не больше
//  `arrivalMemoryMaxTargets` целей, старые визиты затухают
//  (`arrivalMemoryHalfLifeDays`): переехал офис — память уходит сама.
//  Чистая логика, время — параметром; ArrivalMemoryTests.
//

import Foundation

nonisolated struct ArrivalMemory: Codable, Equatable, Sendable {

    struct Point: Codable, Equatable, Sendable {
        var lat: Double
        var lon: Double
    }

    struct Spot: Codable, Equatable, Sendable {
        var point: Point
        /// Вес на момент `lastAt`; дальше — затухание.
        var weight: Double
        var visits: Int
        var lastAt: Date
    }

    struct Target: Codable, Equatable, Sendable {
        var point: Point
        var spots: [Spot]
        var lastAt: Date
    }

    private(set) var targets: [Target] = []

    /// Встали у цели: запомнить, где. Дальше `arrivalMemoryMaxDistanceMeters`
    /// от точки цели — не стоянка у неё, а что-то другое.
    mutating func note(destination: Point, parked: Point, at now: Date) {
        guard Self.distance(destination, parked) <= AppConfig.arrivalMemoryMaxDistanceMeters else { return }
        var target: Target
        if let index = nearestTarget(to: destination) {
            target = targets.remove(at: index)
        } else {
            target = Target(point: destination, spots: [], lastAt: now)
        }
        target.spots = target.spots.map { Self.decayed($0, now: now) }
        let nearest = target.spots.indices
            .map { ($0, Self.distance(target.spots[$0].point, parked)) }
            .filter { $0.1 <= AppConfig.arrivalMemorySpotMeters }
            .min { $0.1 < $1.1 }?.0
        if let index = nearest {
            var spot = target.spots[index]
            // Скользящее среднее по весу: место уточняется, а не прыгает.
            let share = 1 / (spot.weight + 1)
            spot.point = Point(lat: spot.point.lat + (parked.lat - spot.point.lat) * share,
                               lon: spot.point.lon + (parked.lon - spot.point.lon) * share)
            spot.weight += 1
            spot.visits += 1
            spot.lastAt = now
            target.spots[index] = spot
        } else {
            target.spots.append(Spot(point: parked, weight: 1, visits: 1, lastAt: now))
        }
        target.spots = Array(target.spots
            .filter { $0.weight >= AppConfig.arrivalMemoryForgetWeight }
            .sorted { $0.weight > $1.weight }
            .prefix(AppConfig.arrivalMemoryMaxSpots))
        target.lastAt = now
        targets.insert(target, at: 0)
        if targets.count > AppConfig.arrivalMemoryMaxTargets {
            targets = Array(targets.sorted { $0.lastAt > $1.lastAt }.prefix(AppConfig.arrivalMemoryMaxTargets))
        }
    }

    /// Куда вести последние метры: место, где вставали 2+ раза и вес не
    /// затух, и только если оно заметно в стороне от точки цели. nil — вести
    /// к самой цели.
    func usualSpot(for destination: Point, now: Date) -> Point? {
        guard let index = nearestTarget(to: destination) else { return nil }
        let best = targets[index].spots
            .map { Self.decayed($0, now: now) }
            .filter { $0.visits >= AppConfig.arrivalMemoryMinVisits && $0.weight >= AppConfig.arrivalMemoryMinWeight }
            .max { $0.weight < $1.weight }
        guard let best, Self.distance(best.point, destination) >= AppConfig.arrivalMemoryMinGapMeters else { return nil }
        return best.point
    }

    /// Стереть всё (удаление истории поездок).
    mutating func removeAll() { targets = [] }

    private func nearestTarget(to destination: Point) -> Int? {
        targets.indices
            .map { ($0, Self.distance(targets[$0].point, destination)) }
            .filter { $0.1 <= AppConfig.arrivalMemoryTargetMeters }
            .min { $0.1 < $1.1 }?.0
    }

    static func decayed(_ spot: Spot, now: Date) -> Spot {
        let days = max(0, now.timeIntervalSince(spot.lastAt)) / 86_400
        var result = spot
        result.weight = spot.weight * pow(0.5, days / AppConfig.arrivalMemoryHalfLifeDays)
        result.lastAt = max(spot.lastAt, now)
        return result
    }

    private static func distance(_ a: Point, _ b: Point) -> Double {
        GeoMath.fastDistance(a.lat, a.lon, b.lat, b.lon)
    }
}
