//
//  SpeedBands.swift
//  RadarMap
//
//  «Скорость в пути» для карточки «Поделиться»: какая доля пути пройдена
//  в каждой полосе скоростей и какими кусками трек красить. Доли — по
//  расстоянию, а не по точкам: стоянка у светофора набирает точки, но не
//  метры.
//

import Foundation

nonisolated enum SpeedBands {
    enum Band: Int, CaseIterable, Comparable {
        case slow, city, fast, highway

        static func < (a: Band, b: Band) -> Bool { a.rawValue < b.rawValue }
    }

    /// Полоса отрезка — по средней скорости его концов.
    static func band(_ kmh: Double, bounds: [Double] = AppConfig.shareSpeedBandsKmh) -> Band {
        let index = bounds.firstIndex { kmh < $0 } ?? bounds.count
        return Band(rawValue: min(index, Band.allCases.count - 1)) ?? .highway
    }

    /// Подпись полосы: «до 40», «40–60», «от 90» (без единиц — их ставит вид).
    static func range(_ band: Band, bounds: [Double] = AppConfig.shareSpeedBandsKmh) -> (low: Int?, high: Int?) {
        let i = band.rawValue
        return (i == 0 ? nil : Int(bounds[i - 1]), i < bounds.count ? Int(bounds[i]) : nil)
    }

    struct Split: Equatable {
        var meters: [Band: Double] = [:]
        var total: Double { meters.values.reduce(0, +) }
        var isEmpty: Bool { total <= 0 }

        func share(_ band: Band) -> Double { isEmpty ? 0 : (meters[band] ?? 0) / total }

        /// Целые проценты, в сумме ровно 100 (наибольшие остатки): «11 + 13 + 26
        /// + 50» должно складываться, иначе картинку поправят в комментариях.
        var percents: [Band: Int] {
            guard !isEmpty else { return [:] }
            let raw = Band.allCases.map { (band: $0, value: share($0) * 100) }
            var result = Dictionary(uniqueKeysWithValues: raw.map { ($0.band, Int($0.value.rounded(.down))) })
            let missing = 100 - result.values.reduce(0, +)
            let order = raw.sorted { ($0.value - $0.value.rounded(.down)) > ($1.value - $1.value.rounded(.down)) }
            for item in order.prefix(max(0, missing)) { result[item.band, default: 0] += 1 }
            return result
        }
    }

    static func split(_ tracks: [[TrackPoint]]) -> Split {
        var split = Split()
        for track in tracks {
            for (a, b) in zip(track, track.dropFirst()) {
                let meters = GeoMath.fastDistance(a.lat, a.lon, b.lat, b.lon)
                split.meters[band((a.speedKmh + b.speedKmh) / 2), default: 0] += meters
            }
        }
        return split
    }

    /// Куски трека одного цвета: полоса и диапазон индексов точек (конец
    /// включён — соседние куски делят точку, линия не рвётся).
    static func runs(_ track: [TrackPoint]) -> [(band: Band, range: ClosedRange<Int>)] {
        guard track.count >= 2 else { return [] }
        var result: [(band: Band, range: ClosedRange<Int>)] = []
        var start = 0
        var current = band((track[0].speedKmh + track[1].speedKmh) / 2)
        for i in 1..<(track.count - 1) {
            let next = band((track[i].speedKmh + track[i + 1].speedKmh) / 2)
            if next != current {
                result.append((current, start...i))
                start = i
                current = next
            }
        }
        result.append((current, start...(track.count - 1)))
        return result
    }
}
