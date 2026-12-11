//
//  SearchCoordinate.swift
//  RadarMap
//
//  Локальный разбор вставленных координат и ссылок с координатами (без сети
//  и без обращений к чужим серверам) + поиск по своим сохранённым местам
//  (Дом, Работа, Избранное). Чистая логика — SearchCoordinateTests.
//

import CoreLocation
import Foundation

nonisolated enum SearchCoordinate {

    struct Match: Equatable, Sendable {
        let coordinate: CLLocationCoordinate2D

        var formatted: String {
            String(format: "%.5f, %.5f", coordinate.latitude, coordinate.longitude)
        }

        static func == (lhs: Self, rhs: Self) -> Bool {
            abs(lhs.coordinate.latitude - rhs.coordinate.latitude) < 1e-6
                && abs(lhs.coordinate.longitude - rhs.coordinate.longitude) < 1e-6
        }
    }

    /// Вытащить координату из строки поиска: пара десятичных чисел, DMS
    /// (`41°18'40"N 69°16'47"E`), `geo:lat,lon` или URL с координатами в
    /// параметрах (`@lat,lon`, `!3d..!4d..`, `pt=lon,lat`, `ll=lon,lat`,
    /// `whatshere[point]=lon,lat`, `q=lat,lon`). Сеть не трогаем.
    static func parse(_ raw: String) -> Match? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 5 else { return nil }
        let decoded = trimmed.removingPercentEncoding ?? trimmed

        if let point = parseGeoURI(decoded) { return Match(coordinate: point) }
        if decoded.contains("://") || decoded.contains("/") || decoded.contains("=") || decoded.contains("@") {
            if let point = parseURLString(decoded) { return Match(coordinate: point) }
        }
        if decoded.contains("°") {
            if let point = parseDMS(decoded) { return Match(coordinate: point) }
        }
        if let point = parsePlainDecimal(decoded) { return Match(coordinate: point) }
        return nil
    }

    // MARK: - geo:

    private static func parseGeoURI(_ text: String) -> CLLocationCoordinate2D? {
        guard text.lowercased().hasPrefix("geo:") else { return nil }
        let body = text.dropFirst(4)
        let prefix = body.split(whereSeparator: { $0 == "?" || $0 == ";" }).first.map(String.init) ?? ""
        return pair(prefix, lonFirst: false, allowIntegers: true)
    }

    // MARK: - URL с координатами в самой строке

    private static func parseURLString(_ text: String) -> CLLocationCoordinate2D? {
        // !3d<lat>!4d<lon> (точнее центра экрана @lat,lon в длинных ссылках).
        if let point = firstMatch(in: text, regex: bang3d4dRegex, lonFirst: false) {
            return point
        }
        // Параметры в порядке lon,lat (`whatshere[point]=`, `pt=`, `/geo/`, `/m=`).
        // Точка объекта (`pt`, `whatshere[point]`) важнее центра экрана (`ll`).
        if let point = firstMatch(in: text, regex: lonLatPointRegex, lonFirst: true) {
            return point
        }
        if let point = firstMatch(in: text, regex: latLonQueryRegex, lonFirst: false) {
            return point
        }
        if let point = firstMatch(in: text, regex: atLatLonRegex, lonFirst: false) {
            return point
        }
        if let point = firstMatch(in: text, regex: lonLatCenterRegex, lonFirst: true) {
            return point
        }
        return nil
    }

    private static func firstMatch(in text: String, regex: NSRegularExpression?,
                                   lonFirst: Bool) -> CLLocationCoordinate2D? {
        guard let regex,
              let match = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              match.numberOfRanges >= 3,
              let r1 = Range(match.range(at: 1), in: text),
              let r2 = Range(match.range(at: 2), in: text),
              let a = Double(text[r1]), let b = Double(text[r2]) else { return nil }
        return validated(a, b, lonFirst: lonFirst)
    }

    // Константные регулярные выражения компилируются один раз на процесс.
    private static let bang3d4dRegex = try? NSRegularExpression(
        pattern: #"!3d(-?\d{1,2}\.\d+)!4d(-?\d{1,3}\.\d+)"#)
    private static let lonLatPointRegex = try? NSRegularExpression(
        pattern: #"(?:(?:whatshere\[point\]|pt)=|/geo/|/m=)(-?\d{1,3}\.\d+)[,\s]+(-?\d{1,2}\.\d+)"#,
        options: [.caseInsensitive])
    private static let latLonQueryRegex = try? NSRegularExpression(
        pattern: #"(?:[?&](?:q|query|destination|daddr|center|sll|rtext)=)(?:[^&]*~)?(-?\d{1,2}\.\d+)[,\s]+(-?\d{1,3}\.\d+)"#,
        options: [.caseInsensitive])
    private static let atLatLonRegex = try? NSRegularExpression(
        pattern: #"@(-?\d{1,2}\.\d+),(-?\d{1,3}\.\d+)"#)
    private static let lonLatCenterRegex = try? NSRegularExpression(
        pattern: #"(?:[?&]ll=)(-?\d{1,3}\.\d+),(-?\d{1,2}\.\d+)"#,
        options: [.caseInsensitive])

    // MARK: - Градусы/минуты/секунды (DMS)

    private static let dmsRegex = try? NSRegularExpression(
        pattern: #"(\d{1,3})\s*°\s*(\d{1,2})\s*[′'’]\s*(\d{1,2}(?:[.,]\d+)?)?\s*[″"”]?\s*(с\.?\s*ш\.?|ю\.?\s*ш\.?|в\.?\s*д\.?|з\.?\s*д\.?|[NSEW])?"#,
        options: [.caseInsensitive])

    private static func parseDMS(_ text: String) -> CLLocationCoordinate2D? {
        guard let regex = dmsRegex else { return nil }
        let matches = regex.matches(in: text, range: NSRange(text.startIndex..., in: text))
        guard matches.count == 2 else { return nil }
        func value(_ match: NSTextCheckingResult) -> (Double, String)? {
            guard let rDeg = Range(match.range(at: 1), in: text),
                  let rMin = Range(match.range(at: 2), in: text),
                  let deg = Double(text[rDeg]), let min = Double(text[rMin]),
                  min < 60 else { return nil }
            var sec = 0.0
            if match.range(at: 3).location != NSNotFound, let rSec = Range(match.range(at: 3), in: text) {
                guard let s = Double(text[rSec].replacingOccurrences(of: ",", with: ".")), s < 60 else { return nil }
                sec = s
            }
            let dir: String
            if match.range(at: 4).location != NSNotFound, let rDir = Range(match.range(at: 4), in: text) {
                dir = text[rDir].lowercased().replacingOccurrences(of: " ", with: "").replacingOccurrences(of: ".", with: "")
            } else {
                dir = ""
            }
            var v = deg + min / 60.0 + sec / 3600.0
            if dir == "s" || dir == "w" || dir == "юш" || dir == "зд" { v = -v }
            return (v, dir)
        }
        guard let first = value(matches[0]), let second = value(matches[1]) else { return nil }
        let lonFirst = first.1 == "e" || first.1 == "w" || first.1 == "вд" || first.1 == "зд"
        return validated(first.0, second.0, lonFirst: lonFirst)
    }

    // MARK: - Десятичная пара

    private static let plainDecimalRegex = try? NSRegularExpression(
        pattern: #"^\(?\s*(-?\d{1,3}[.,]\d+)\s*(?:[,;\s]+)\s*(-?\d{1,3}[.,]\d+)\s*\)?$"#)

    private static func parsePlainDecimal(_ text: String) -> CLLocationCoordinate2D? {
        // Сначала строгий разбор «41.3111, 69.2797» / «41.3111 69.2797» / «41,3111; 69,2797».
        if let point = pair(text, lonFirst: false, allowIntegers: false) { return point }
        guard let regex = plainDecimalRegex,
              let match = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              let r1 = Range(match.range(at: 1), in: text),
              let r2 = Range(match.range(at: 2), in: text),
              let a = Double(text[r1].replacingOccurrences(of: ",", with: ".")),
              let b = Double(text[r2].replacingOccurrences(of: ",", with: ".")) else { return nil }
        return validated(a, b, lonFirst: false)
    }

    private static func pair(_ text: String, lonFirst: Bool, allowIntegers: Bool) -> CLLocationCoordinate2D? {
        let stripped = text.trimmingCharacters(in: CharacterSet(charactersIn: " ()[]"))
        let parts = stripped.split(whereSeparator: { $0 == "," || $0 == ";" || $0.isWhitespace })
        guard parts.count == 2 else { return nil }
        let s1 = String(parts[0]), s2 = String(parts[1])
        if !allowIntegers, !(s1.contains(".") && s2.contains(".")) { return nil }
        guard let a = Double(s1), let b = Double(s2) else { return nil }
        return validated(a, b, lonFirst: lonFirst)
    }

    private static func validated(_ first: Double, _ second: Double, lonFirst: Bool) -> CLLocationCoordinate2D? {
        var lat = lonFirst ? second : first
        var lon = lonFirst ? first : second
        if abs(lat) > 90, abs(lon) <= 90, abs(lat) <= 180 {
            swap(&lat, &lon)
        }
        guard abs(lat) <= 90, abs(lon) <= 180, !(lat == 0 && lon == 0) else { return nil }
        let point = CLLocationCoordinate2D(latitude: lat, longitude: lon)
        return CLLocationCoordinate2DIsValid(point) ? point : nil
    }
}

/// Поиск по своим сохранённым местам (Дом, Работа, Избранное): ввод «дача»
/// или «домой» сразу находит точку без сети. Чистая логика — SearchCoordinateTests.
nonisolated enum SearchPersonal {

    struct Item: Equatable, Sendable, Identifiable {
        enum Kind: String, Sendable, Equatable { case home, work, favorite }

        let id: String
        let kind: Kind
        let title: String
        let subtitle: String
        let coordinate: CLLocationCoordinate2D
        let aliases: [String]

        static func == (lhs: Self, rhs: Self) -> Bool {
            lhs.id == rhs.id && lhs.title == rhs.title
        }
    }

    /// Найти сохранённые места, где каждое слово запроса начинает слово
    /// названия или одного из псевдонимов («дом»/«домой»/«uy»).
    static func match(_ query: String, in items: [Item]) -> [Item] {
        let want = SearchIndex.words(query)
        guard !want.isEmpty, SearchIndex.fold(query).count >= 2 else { return [] }
        return items.filter { item in
            let names = [item.title] + item.aliases
            return names.contains { name in
                let words = SearchIndex.words(name)
                return !words.isEmpty && want.allSatisfy { q in words.contains { $0.hasPrefix(q) } }
            }
        }
    }
}
