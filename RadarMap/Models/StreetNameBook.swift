//
//  StreetNameBook.swift
//  RadarMap
//
//  Имя улицы в манёвре — то же, что на карте (М2 плана 03.12).
//
//  OSRM отдаёт OSM `name` — в Ташкенте узбекская латиница, — и клиент
//  переписывал его сам (StreetName): «Abdulla Qodiriy ko'chasi» → «улица
//  Абдулла Кодири». Карта подписывает ту же улицу её `name:ru` — «ул. Абдулла
//  Кадыри»: на одном экране две разные улицы (снимок владельца 03.12).
//
//  Русское имя на телефоне уже есть: файлы поиска клетки (адреса `_a` и улицы
//  `_u`, server/search_names.py, search_streets.py) несут у улицы все нынешние
//  имена (`a`) по числу дорог, где имя стоит, — среди них `name:ru` тех же
//  дорог, что рисует карта. Словарь собирается из них: имя OSM → русское
//  (первое по рангу кириллическое без узбекских букв и узбекского типа) и
//  узбекское (латиница с узбекским типом). Одноимённые улицы разных районов
//  разводит место манёвра: берётся запись, ближайшая к нему.
//
//  Нет файла, нет записи или нет нужного имени — транслитерация StreetName,
//  как раньше: имя в манёвре не пропадает никогда.
//
//  Чистая логика — StreetNameBookTests.
//

import CoreLocation
import Foundation

nonisolated struct StreetNameBook: Sendable {

    /// Имена одной улицы из файла поиска.
    struct Entry: Sendable {
        /// Русское имя как в данных («Абдулла Кадыри улица»); nil — нет.
        let russian: String?
        /// Узбекское латиницей («Abdulla Qodiriy ko'chasi»); nil — нет.
        let uzbek: String?
        /// Дома улицы (или её середина) — развести одноимённые улицы.
        let points: [CLLocationCoordinate2D]
    }

    /// Ключ — любое имя улицы в сравнимом виде (`key`).
    private(set) var entries: [String: [Entry]] = [:]

    var isEmpty: Bool { entries.isEmpty }

    /// Словарь из книг клеток (перекрёстки — не улицы, пропускаются).
    init(_ books: [AddressBook]) {
        for book in books {
            for street in book.streets where street.kind != .crossing {
                let names = [street.name] + street.aliases
                let russian = Self.russian(names), uzbek = Self.uzbek(names)
                guard russian != nil || uzbek != nil else { continue }
                let houses = street.houses.clamped(to: book.addresses.indices)
                let entry = Entry(russian: russian, uzbek: uzbek,
                                  points: Self.sample(book.addresses[houses].map(\.point)))
                var seen = Set<String>()
                for name in names {
                    let key = Self.key(name)
                    guard !key.isEmpty, seen.insert(key).inserted else { continue }
                    entries[key, default: []].append(entry)
                }
            }
        }
    }

    /// Имя улицы на языке приложения из записи, ближайшей к точке манёвра,
    /// среди записей, где такое имя есть; без точки — из первой. nil — такой
    /// улицы в словаре нет или нужного имени у неё нет.
    func name(for osmName: String, near point: CLLocationCoordinate2D?, language: String) -> String? {
        let named = (entries[Self.key(osmName)] ?? []).compactMap { entry -> (name: String, points: [CLLocationCoordinate2D])? in
            guard let name = language == "uz" ? entry.uzbek : entry.russian else { return nil }
            return (name, entry.points)
        }
        guard let first = named.first else { return nil }
        guard let point, named.count > 1 else { return first.name }
        return named.min { Self.distance($0.points, point) < Self.distance($1.points, point) }?.name
    }

    /// Имя для фразы, карточки и машины. `book` nil или имени в нём нет —
    /// транслитерация StreetName. `language` — `AppLanguage.mapCode`.
    static func display(_ osmName: String, book: StreetNameBook?, near point: CLLocationCoordinate2D?,
                        language: String,
                        grammaticalCase: StreetName.GrammaticalCase = .nominative) -> String {
        if language == "uz" {
            // Узбекская версия показывает имя OSM как есть; кириллицу (`name`
            // записан по-русски) меняем на узбекское, если оно есть.
            if !hasLatin(osmName), let uzbek = book?.name(for: osmName, near: point, language: language) {
                return uzbek
            }
        } else if let russian = book?.name(for: osmName, near: point, language: language) {
            return russianDisplay(russian, grammaticalCase: grammaticalCase)
        }
        return StreetName.display(osmName, language: language, grammaticalCase: grammaticalCase)
    }

    // MARK: - Какое имя чьё

    /// Русское имя улицы: первое по рангу среди других имён (так стоят
    /// `name:ru` дорог), затем основное. nil — русского нет.
    static func russian(_ names: [String]) -> String? {
        (names.dropFirst() + names.prefix(1)).first(where: isRussian)
    }

    /// Узбекское имя латиницей: основное, затем другие. nil — нет.
    static func uzbek(_ names: [String]) -> String? {
        names.first(where: isUzbekLatin)
    }

    /// Кириллица без латиницы, без узбекских букв (ў қ ғ ҳ) и без узбекского
    /// типа в кириллице («Абдулла Қодирий кўчаси», «Навои кучаси»). Перечни
    /// через запятую и уточнения в скобках — не имя улицы.
    static func isRussian(_ text: String) -> Bool {
        let name = text.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty, !hasLatin(name), name.rangeOfCharacter(from: listMarks) == nil else { return false }
        let lower = name.lowercased()
        guard lower.unicodeScalars.contains(where: { cyrillic.contains($0) }),
              !lower.contains(where: { uzbekLetters.contains($0) }) else { return false }
        let words = lower.split(separator: " ").map(String.init)
        return !words.contains(where: { uzbekCyrillicTypes.contains($0) })
    }

    /// Латиница без кириллицы с узбекским типом на конце («ko'chasi»,
    /// «prospekti»): «Abdulla Qodiriy Street» — английское, не узбекское.
    static func isUzbekLatin(_ text: String) -> Bool {
        let name = StreetName.normalizeApostrophes(text).trimmingCharacters(in: .whitespaces).lowercased()
        guard hasLatin(name), !name.unicodeScalars.contains(where: { cyrillic.contains($0) }) else { return false }
        return StreetName.kinds.contains { kind in
            kind.forms.contains { form in
                form.unicodeScalars.allSatisfy(\.isASCII) && (name.hasSuffix(" " + form) || name.hasSuffix("-" + form))
            }
        }
    }

    // MARK: - Русское имя во фразе

    /// Тип улицы по-русски: как стоит в данных и во фразе «на …».
    struct RussianKind: Sendable {
        let word: String
        let accusative: String
        let gender: StreetName.Gender
    }

    /// Длинные раньше коротких: «кольцевая дорога» не должна стать «дорогой».
    static let russianKinds: [RussianKind] = [
        RussianKind(word: "кольцевая дорога", accusative: "кольцевую дорогу", gender: .feminine),
        RussianKind(word: "улица", accusative: "улицу", gender: .feminine),
        RussianKind(word: "проспект", accusative: "проспект", gender: .masculine),
        RussianKind(word: "проезд", accusative: "проезд", gender: .masculine),
        RussianKind(word: "переулок", accusative: "переулок", gender: .masculine),
        RussianKind(word: "тупик", accusative: "тупик", gender: .masculine),
        RussianKind(word: "шоссе", accusative: "шоссе", gender: .neuter),
        RussianKind(word: "бульвар", accusative: "бульвар", gender: .masculine),
        RussianKind(word: "площадь", accusative: "площадь", gender: .feminine),
        RussianKind(word: "аллея", accusative: "аллею", gender: .feminine),
        RussianKind(word: "набережная", accusative: "набережную", gender: .feminine),
        RussianKind(word: "тракт", accusative: "тракт", gender: .masculine),
        RussianKind(word: "мост", accusative: "мост", gender: .masculine),
        RussianKind(word: "массив", accusative: "массив", gender: .masculine),
        RussianKind(word: "дорога", accusative: "дорогу", gender: .feminine),
    ]

    /// «Абдулла Кадыри улица» → «улица Абдулла Кадыри» (во фразе — «улицу»):
    /// тип впереди, как его ставит StreetName и подпись карты («ул. …»).
    /// Порядковый номер едет с типом: «Фуркат 1-й проезд» → «1-й проезд Фуркат».
    /// Имя-прилагательное остаётся впереди и склоняется вместе с типом:
    /// «Каракалпакская улица» → «на Каракалпакскую улицу». Типа нет — как есть.
    static func russianDisplay(_ raw: String,
                               grammaticalCase: StreetName.GrammaticalCase = .nominative) -> String {
        // В OSM встречается невидимый пробел перед типом («Умарова \u{200B}улица»).
        let name = String(raw.unicodeScalars.filter { !invisible.contains($0) })
        let words = name.split(whereSeparator: \.isWhitespace).map(String.init)
        let lower = words.map { $0.lowercased() }
        for kind in russianKinds {
            let typeWords = kind.word.split(separator: " ").map(String.init)
            guard words.count > typeWords.count else { continue }
            var head: [String]
            if Array(lower.suffix(typeWords.count)) == typeWords {
                head = Array(words.dropLast(typeWords.count))
                if let last = head.last?.lowercased(), adjectiveEndings.contains(where: { last.hasSuffix($0) }) {
                    guard grammaticalCase == .accusative else { return words.joined(separator: " ") }
                    return (head.map(accusativeAdjective) + [kind.accusative]).joined(separator: " ")
                }
            } else if Array(lower.prefix(typeWords.count)) == typeWords {
                head = Array(words.dropFirst(typeWords.count))
            } else {
                continue
            }
            var type = grammaticalCase == .accusative ? kind.accusative : kind.word
            if let number = ordinal(head.last ?? "") {
                head.removeLast()
                let ending = grammaticalCase == .accusative
                    ? kind.gender.accusativeEnding : kind.gender.nominativeEnding
                type = "\(number)-\(ending) \(type)"
            } else if let number = ordinal(head.first ?? "") {
                head.removeFirst()
                let ending = grammaticalCase == .accusative
                    ? kind.gender.accusativeEnding : kind.gender.nominativeEnding
                type = "\(number)-\(ending) \(type)"
            }
            guard !head.isEmpty else { return words.joined(separator: " ") }
            return type + " " + head.joined(separator: " ")
        }
        return words.joined(separator: " ")
    }

    /// Окончания прилагательного в именительном: «Московский», «Малая».
    /// Со своей согласной: голое «-ая» есть и у родительного имени — «Абая
    /// улица» не прилагательное.
    private static let adjectiveEndings = [
        "ская", "цкая", "ная", "вая", "лая", "шая", "жая", "чая", "щая", "няя",
        "ский", "цкий", "ный", "вый", "лый", "жий", "чий", "щий", "шой", "кой", "ной", "вой",
        "ское", "цкое", "ное", "вое", "лое", "нее",
    ]

    /// «Малая» → «Малую», «Синяя» → «Синюю»; мужской и средний род в
    /// винительном неодушевлённом не меняются.
    private static func accusativeAdjective(_ word: String) -> String {
        for (from, to) in [("ая", "ую"), ("яя", "юю")] where word.hasSuffix(from) {
            return String(word.dropLast(2)) + to
        }
        return word
    }

    /// «1-й», «2-я», «3-е» → номер; иначе nil.
    private static func ordinal(_ word: String) -> String? {
        guard let dash = word.firstIndex(of: "-") else { return nil }
        let number = word[..<dash], ending = word[word.index(after: dash)...]
        guard !number.isEmpty, number.allSatisfy(\.isNumber), !ending.isEmpty, ending.count <= 2,
              ending.allSatisfy({ "йяеаыи".contains($0) }) else { return nil }
        return String(number)
    }

    // MARK: - Служебное

    /// Сравнимый вид имени: один апостроф, нижний регистр, одиночные пробелы.
    static func key(_ name: String) -> String {
        String(StreetName.normalizeApostrophes(name).lowercased().unicodeScalars.filter { !invisible.contains($0) })
            .split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    private static let cyrillic = CharacterSet(charactersIn: "\u{0400}"..."\u{04FF}")
    private static let uzbekLetters: Set<Character> = ["ў", "қ", "ғ", "ҳ"]
    private static let listMarks = CharacterSet(charactersIn: ",;()")
    private static let invisible = CharacterSet(charactersIn: "\u{200B}\u{200C}\u{200D}\u{2060}\u{FEFF}")
    /// Узбекские типы улиц, записанные кириллицей без особых букв («кучаси»).
    private static let uzbekCyrillicTypes: Set<String> = [
        "кучаси", "куча", "проспекти", "йули", "майдони", "куприги", "шоссеси", "хиёбони", "массиви",
    ]

    private static func hasLatin(_ text: String) -> Bool {
        text.unicodeScalars.contains { ("a"..."z").contains($0) || ("A"..."Z").contains($0) }
    }

    /// Не больше `streetNameBookPointsPerStreet` точек, равномерно по списку.
    private static func sample(_ points: [CLLocationCoordinate2D]) -> [CLLocationCoordinate2D] {
        let limit = AppConfig.streetNameBookPointsPerStreet
        guard points.count > limit else { return points }
        let step = Double(points.count) / Double(limit)
        return (0..<limit).map { points[Int(Double($0) * step)] }
    }

    /// Квадрат расстояния до ближайшей точки улицы в плоской проекции —
    /// только для сравнения записей между собой.
    private static func distance(_ points: [CLLocationCoordinate2D], _ point: CLLocationCoordinate2D) -> Double {
        let scale = cos(point.latitude * .pi / 180)
        return points.map { candidate -> Double in
            let dLat = candidate.latitude - point.latitude
            let dLon = (candidate.longitude - point.longitude) * scale
            return dLat * dLat + dLon * dLon
        }.min() ?? .infinity
    }
}
