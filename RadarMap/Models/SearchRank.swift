//
//  SearchRank.swift
//  RadarMap
//
//  Один счёт кандидата поиска вместо лестницы правил (план 03.12, 7.9):
//  S = w₁·совпадение + w₂·поле + w₃·близость + w₄·тип + w₅·своё − w₆·лишние слова
//  (+ подсказка вида и необязательные слова запроса). Веса — AppConfig.
//  Здесь же сходство имён для склейки своих ответов с Apple (7.10).
//  Чистая логика — SearchRankTests.
//

import CoreLocation
import Foundation

nonisolated enum SearchRank {

    /// Каким именем записи совпало.
    enum Field: Sendable {
        case primary, alias, brand, old

        var weight: Double {
            switch self {
            case .primary: return 1
            case .alias:   return 0.75
            case .brand:   return 0.5
            case .old:     return 0.3
            }
        }
    }

    /// Тип строки: метро и ориентиры выше улицы, улица выше дома, дом выше прочего.
    enum RowType: Sendable {
        case metro, landmark, street, house, other

        var weight: Double {
            switch self {
            case .metro:    return 1
            case .landmark: return 0.8
            case .street:   return 0.6
            case .house:    return 0.5
            case .other:    return 0.3
            }
        }

        static func venue(_ kind: Venue.Kind) -> RowType {
            switch kind {
            case .metro: return .metro
            case .place, .mall, .market, .hospital, .university, .government, .station, .airport, .mosque: return .landmark
            default:     return .other
            }
        }
    }

    /// Текстовая часть счёта — одна на имя, без места и типа строки.
    static func text(match: Double, field: Field, extraWords: Int, optionalWords: Int) -> Double {
        AppConfig.searchWeightMatch * match
            + AppConfig.searchWeightField * field.weight
            - AppConfig.searchWeightExtraWord * Double(min(extraWords, 4))
            + AppConfig.searchWeightOptionalWord * Double(optionalWords)
    }

    /// Остальное: близость, тип, своё, подсказка вида («метро …», «улица …»).
    static func place(distance: Double?, urban: Bool, type: RowType, own: Double, hinted: Bool) -> Double {
        AppConfig.searchWeightProximity * proximity(distance, urban: urban)
            + AppConfig.searchWeightType * type.weight
            + AppConfig.searchWeightOwn * own
            + (hinted ? AppConfig.searchWeightHint : 0)
    }

    /// exp(−d/d₀): d₀ — 5 км в городе, 30 км вне его. Нет точки отсчёта — 0.
    static func proximity(_ distance: Double?, urban: Bool) -> Double {
        guard let distance else { return 0 }
        let scale = urban ? AppConfig.searchProximityCityMeters : AppConfig.searchProximityOutsideMeters
        return exp(-max(distance, 0) / scale)
    }

    // MARK: - Чужой регион

    /// Сильнейшее текстовое совпадение среди мест рядом: метро, район,
    /// махалля, ориентир ближе `searchNearPlaceMeters`. Нет таких — nil.
    static func nearPlaceText(_ candidates: [(text: Double, distance: Double?, type: RowType)]) -> Double? {
        var best: Double?
        for item in candidates where item.type != .other {
            guard let distance = item.distance, distance <= AppConfig.searchNearPlaceMeters else { continue }
            best = max(best ?? item.text, item.text)
        }
        return best
    }

    /// Сколько снять с места дальше `searchOtherRegionMeters`, когда рядом есть
    /// место с совпадением не слабее: важность справочника не в счёт и ещё
    /// `searchWeightOtherRegion`. Город за 700 км не обгоняет одноимённое метро
    /// в городе; одноимённого места рядом нет («Самарканд») — город как был.
    static func otherRegion(distance: Double?, text: Double, nearPlaceText: Double?, importance: Double) -> Double {
        guard let distance, distance >= AppConfig.searchOtherRegionMeters,
              let nearPlaceText, text <= nearPlaceText + 1e-9 else { return 0 }
        return AppConfig.searchWeightImportance * importance + AppConfig.searchWeightOtherRegion
    }

    // MARK: - Своё

    /// «Мои места» (вес 1) и недавние цели с затуханием по давности.
    struct Personal: Sendable, Equatable {
        let coordinate: CLLocationCoordinate2D
        let weight: Double

        static func == (lhs: Self, rhs: Self) -> Bool {
            lhs.coordinate.latitude == rhs.coordinate.latitude
                && lhs.coordinate.longitude == rhs.coordinate.longitude && lhs.weight == rhs.weight
        }
    }

    /// Вес недавней цели: полураспад `searchOwnHalfLifeDays`. Дата неизвестна
    /// (запись старой сборки) — как цель месячной давности.
    static func recentWeight(visitedAt: Date?, now: Date) -> Double {
        let halfLife = AppConfig.searchOwnHalfLifeDays * 86_400
        let age = visitedAt.map { max(now.timeIntervalSince($0), 0) } ?? halfLife
        return pow(0.5, age / halfLife)
    }

    /// «Своё» для счёта — один сбор на телефон и машину: «Мои места» весом 1,
    /// недавние цели — с затуханием по давности.
    static func personal(pinned: [CLLocationCoordinate2D],
                         recents: [(coordinate: CLLocationCoordinate2D, visitedAt: Date?)],
                         now: Date) -> [Personal] {
        pinned.map { Personal(coordinate: $0, weight: 1) }
            + recents.map { Personal(coordinate: $0.coordinate, weight: recentWeight(visitedAt: $0.visitedAt, now: now)) }
    }

    /// Самый весомый свой пункт рядом с точкой, 0 — ни одного.
    static func own(_ point: CLLocationCoordinate2D, _ personal: [Personal]) -> Double {
        var best = 0.0
        for item in personal where item.weight > best {
            let distance = GeoMath.fastDistance(point.latitude, point.longitude,
                                                item.coordinate.latitude, item.coordinate.longitude)
            if distance <= AppConfig.searchOwnRadiusMeters { best = item.weight }
        }
        return best
    }

    // MARK: - Сходство

    /// Джаро–Винклер: 1 — равны. Для коротких слов вместо «0 или 1 правка».
    static func jaroWinkler(_ a: [UInt8], _ b: [UInt8]) -> Double {
        if a.isEmpty || b.isEmpty { return a.isEmpty && b.isEmpty ? 1 : 0 }
        if a == b { return 1 }
        let window = max(max(a.count, b.count) / 2 - 1, 0)
        var aMatched = [Bool](repeating: false, count: a.count)
        var bMatched = [Bool](repeating: false, count: b.count)
        var matches = 0
        for i in a.indices {
            let low = max(0, i - window), high = min(b.count - 1, i + window)
            guard low <= high else { continue }
            for j in low...high where !bMatched[j] && a[i] == b[j] {
                aMatched[i] = true; bMatched[j] = true; matches += 1
                break
            }
        }
        guard matches > 0 else { return 0 }
        var transpositions = 0
        var k = 0
        for i in a.indices where aMatched[i] {
            while !bMatched[k] { k += 1 }
            if a[i] != b[k] { transpositions += 1 }
            k += 1
        }
        let m = Double(matches)
        let jaro = (m / Double(a.count) + m / Double(b.count) + (m - Double(transpositions) / 2) / m) / 3
        var prefix = 0
        while prefix < min(4, a.count, b.count), a[prefix] == b[prefix] { prefix += 1 }
        return jaro + Double(prefix) * 0.1 * (1 - jaro)
    }

    /// Сходство двух названий мест: приведённые, без слов типа улицы
    /// («улица», «ko'chasi»), Джаро–Винклер по строке.
    static func nameSimilarity(_ a: String, _ b: String) -> Double {
        func core(_ text: String) -> [UInt8] {
            let words = SearchIndex.words(text)
            let kept = words.filter { !SearchIndex.streetWords.contains($0) }
            return Array((kept.isEmpty ? words : kept).joined(separator: " ").utf8)
        }
        return jaroWinkler(core(a), core(b))
    }

    /// Одно место из двух источников: ближе `searchDuplicateMeters` и имя
    /// похоже не меньше `searchDuplicateNameSimilarity`.
    static func isSamePlace(_ a: (name: String, point: CLLocationCoordinate2D),
                            _ b: (name: String, point: CLLocationCoordinate2D)) -> Bool {
        GeoMath.fastDistance(a.point.latitude, a.point.longitude, b.point.latitude, b.point.longitude)
            < AppConfig.searchDuplicateMeters
            && nameSimilarity(a.name, b.name) >= AppConfig.searchDuplicateNameSimilarity
    }
}
