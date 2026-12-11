//
//  SearchQuery.swift
//  RadarMap
//
//  Разбор строки поиска до приведения (план 03.12, 7.5–7.6): сокращения
//  («пр-т», «мкр», «кв-л», «ko'ch.»), номера («Ц13», «C-13», «12а», «5/2»,
//  номер не обязательно последним) и вторая гипотеза — запрос, набранный не
//  в той раскладке («ghjcgtrn» — «проспект»). Приведение и поиск — SearchIndex.
//  Чистая логика — SearchQueryTests.
//

import Foundation

nonisolated enum SearchQuery {

    struct Parsed: Equatable, Sendable {
        /// Слова без номера дома, сокращения раскрыты.
        var words: [String] = []
        /// Номер дома (AddressBook.houseKey) или nil.
        var house: String?
        /// Все слова, номер дома — тоже словом: «Юнусабад 4» для мест — квартал.
        var all: [String] = []
        /// Последнее слово ещё набирается.
        var typing = false
    }

    /// Разобрать строку как её набрали.
    static func parse(_ text: String) -> Parsed {
        let lowered = text.lowercased()
        let endsTyping = !(lowered.last.map { $0.isWhitespace || $0 == "," } ?? true)
        let chunks = lowered.split(whereSeparator: { $0.isWhitespace || $0 == "," || $0 == ";" })
        // Сокращения — по исходному куску: приведение превратит «пр-т» в «pr t».
        var expanded: [Piece] = []
        for (position, chunk) in chunks.enumerated() {
            expanded += pieces(String(chunk), open: position == chunks.count - 1 && endsTyping)
        }
        let merged = dropNoise(mergeNumbers(expanded))

        var parsed = Parsed()
        let hasWords = merged.contains { if case .word = $0 { return true } else { return false } }
        let house = hasWords ? merged.lastIndex { if case .number = $0 { return true } else { return false } } : nil
        for (offset, piece) in merged.enumerated() {
            switch piece {
            case .word(let word):
                parsed.words.append(word); parsed.all.append(word)
            case .corpus:
                parsed.words.append("к"); parsed.all.append("к")
            case .ambiguousKv:
                parsed.words.append("квартал"); parsed.all.append("квартал")
            case .number(let number):
                parsed.all.append(number)
                if offset == house { parsed.house = AddressBook.houseKey(number) } else { parsed.words.append(number) }
            case .ordinal(let number):
                parsed.words.append(number); parsed.all.append(number)
            case .marker:
                break
            }
        }
        if case .word? = merged.last { parsed.typing = endsTyping }
        return parsed
    }

    /// «12 / 1», «12 а», «12 к 2» — один номер.
    private static func mergeNumbers(_ pieces: [Piece]) -> [Piece] {
        var out: [Piece] = []
        var index = 0
        while index < pieces.count {
            guard case .number(var value) = pieces[index] else {
                if pieces[index] != .word("/") { out.append(pieces[index]) }
                index += 1
                continue
            }
            index += 1
            while index < pieces.count {
                let piece = pieces[index]
                let tail: String? = index + 1 < pieces.count ? {
                    if case .number(let number) = pieces[index + 1] { return number } else { return nil }
                }() : nil
                if (piece == .word("/") || piece == .corpus), let tail {
                    value += "/" + tail
                    index += 2
                } else if case .word(let word) = piece, word.count == 1, word.first?.isLetter == true,
                          value.last?.isNumber == true {
                    value += word
                    index += 1
                } else {
                    break
                }
            }
            out.append(.number(value))
        }
        return out
    }

    /// Квартира, подъезд, этаж и район — не часть адреса улицы: «Навои 30 кв 5»
    /// и вставленный «Ташкент, Мирабадский район, улица Руставели 12» давали
    /// пусто — каждое слово запроса обязано было найтись в имени улицы.
    /// «кв N» после номера дома — квартира, без номера перед ним — квартал
    /// («Юнусабад 4 кв»).
    private static func dropNoise(_ pieces: [Piece]) -> [Piece] {
        var out: [Piece] = []
        var index = 0
        func isNumber(_ piece: Piece?) -> Bool { if case .number? = piece { return true } else { return false } }
        while index < pieces.count {
            let piece = pieces[index]
            let next = index + 1 < pieces.count ? pieces[index + 1] : nil
            if case .ambiguousKv = piece {
                let afterHouse = out.contains { isNumber($0) }
                if afterHouse, isNumber(next) {
                    index += 2
                    continue
                }
                out.append(.word("квартал"))
                index += 1
                continue
            }
            if case .word(let word) = piece {
                let apartment = apartmentWords.contains(word)
                if apartment, isNumber(next) {
                    index += 2
                    continue
                }
                if districtWords.contains(word) {
                    if case .word? = out.last { out.removeLast() }
                    index += 1
                    continue
                }
                if cityWords.contains(word) {
                    index += 1
                    continue
                }
            }
            out.append(piece)
            index += 1
        }
        return out
    }

    private static let apartmentWords: Set<String> = [
        "квартира", "кв-ра", "xonadon", "хонадон", "подъезд", "под", "podyezd", "podezd", "этаж", "эт",
        "qavat", "офис", "оф", "ofis", "office", "apt", "apartment",
    ]
    /// Слово района тянет за собой имя перед ним: «Мирабадский район», «Yunusobod tumani».
    private static let districtWords: Set<String> = [
        "район", "tumani", "туман", "тумани", "rayon", "district", "область", "viloyati", "вилояти", "viloyat",
    ]
    private static let cityWords: Set<String> = ["город", "shahri", "шахри", "shahar", "шахар"]

    private enum Piece: Equatable {
        case word(String)
        /// Номер с буквой и дробью — кандидат в номер дома.
        case number(String)
        /// «1-й», «2-chi» — число в имени, а не номер дома.
        case ordinal(String)
        /// «д.», «дом», «№», «uy» — следующее число — номер дома.
        case marker
        /// «к.», «корп» — корпус: «12 к 2» — «12/2».
        case corpus
        /// «кв» / «kv» — квартира после номера дома («Навои 30 кв 5»), но
        /// квартал без номера после или до номера («Юнусабад 4 кв»).
        /// Полное «квартал» / «кв-л» / «мавзе» — всегда квартал, не квартира.
        case ambiguousKv
    }

    /// Кусок между пробелами — в слова и числа. `open` — последний кусок, ещё
    /// набирается: «пр» без точки — начало «Пролетарской», а не «проспект».
    private static func pieces(_ chunk: String, open: Bool) -> [Piece] {
        let trimmed = chunk.trimmingCharacters(in: CharacterSet(charactersIn: "."))
        guard !trimmed.isEmpty else { return [] }
        let explicit = chunk.hasSuffix(".") || trimmed.contains("-")
        if let piece = abbreviation(trimmed, explicit: explicit || !open) { return [piece] }
        // «ул.Навои», «пр.Навои» — точка без пробела.
        if let dot = trimmed.firstIndex(of: "."), trimmed[..<dot].allSatisfy(\.isLetter) {
            let head = String(trimmed[..<dot]), tail = String(trimmed[trimmed.index(after: dot)...])
            if let piece = abbreviation(head, explicit: true) { return [piece] + pieces(tail, open: open) }
        }
        var out: [Piece] = []
        let parts = split(trimmed)
        var skip = false
        for (offset, part) in parts.enumerated() {
            if skip { skip = false; continue }
            if part.first?.isNumber == true {
                if offset + 1 < parts.count, ordinalEndings.contains(parts[offset + 1]) {
                    out.append(.ordinal(part)); skip = true
                } else {
                    out.append(.number(part))
                }
            } else if part == "№" {
                out.append(.marker)
            } else {
                out.append(.word(part))
            }
        }
        // «C-13», «C13» латиницей — это «Ц-13»: одиночной «c» в узбекской латинице нет.
        for index in out.indices.dropLast() {
            if out[index] == .word("c"), case .number = out[index + 1] { out[index] = .word("ц") }
        }
        return out
    }

    /// Граница буква/цифра режет слово: «ц13» — «ц» + «13», «c-13» — «c» + «13»;
    /// «12а» и «5/2» остаются номером, «12-1» — «12/1».
    private static func split(_ text: String) -> [String] {
        var parts: [String] = []
        var current = ""
        var previous: Character?
        let characters = Array(text)
        for (offset, character) in characters.enumerated() {
            if let last = previous {
                let next = offset + 1 < characters.count ? characters[offset + 1] : nil
                let letterToDigit = last.isLetter && character.isNumber
                // «12а» — буква корпуса, только если за ней конец или дробь.
                let digitToWord = last.isNumber && character.isLetter
                    && next.map { $0.isLetter } == true
                if letterToDigit || digitToWord {
                    parts.append(current); current = ""
                }
                if character == "-" {
                    let digitDash = last.isNumber && next?.isNumber == true
                    if digitDash { current.append("/"); previous = "/"; continue }
                    let boundary = last.isNumber != (next?.isNumber ?? last.isNumber)
                    if boundary { parts.append(current); current = ""; previous = character; continue }
                }
            }
            current.append(character)
            previous = character
        }
        parts.append(current)
        return parts.filter { !$0.isEmpty && $0 != "-" }
    }

    /// Окончания порядкового после дефиса: «1-й проезд», «2-chi tor».
    private static let ordinalEndings: Set<String> = ["й", "я", "ая", "ый", "ий", "ой", "го", "chi", "inchi", "nchi"]

    // MARK: - Сокращения

    /// Сокращение → полное слово (дальше — обычный разбор: тип улицы, вид места).
    static let abbreviations: [String: String] = [
        "пр-т": "проспект", "пр-кт": "проспект", "просп": "проспект", "пр": "проспект",
        "prosp": "проспект", "pr-t": "проспект", "pr": "проспект",
        "ул": "улица", "ul": "улица",
        "мкр": "микрорайон", "мкр-н": "микрорайон", "м-н": "микрорайон", "мкрн": "микрорайон",
        "микр": "микрорайон", "mkr": "микрорайон", "mkr-n": "микрорайон",
        "м-в": "массив", "кв-л": "квартал", "мавзе": "квартал", "mavze": "квартал",
        "туп": "тупик", "пр-д": "проезд", "пр-зд": "проезд", "пер": "переулок",
        "ш": "шоссе", "б-р": "бульвар", "бул": "бульвар", "р-н": "район", "р-он": "район",
        "г": "город", "гор": "город",
        "ko'ch": "ko'chasi", "koʻch": "ko'chasi", "ko‘ch": "ko'chasi", "koch": "ko'chasi",
        "kuch": "ko'chasi", "кўч": "ko'chasi", "куч": "ko'chasi", "mfy": "mahalla", "мфй": "mahalla",
    ]

    private static let houseMarkers: Set<String> = ["д", "дом", "uy", "№"]
    private static let corpusMarkers: Set<String> = ["к", "корп", "корпус", "korpus"]

    /// Однобуквенные и совпадающие с началом обычных слов («пр», «пер», «кв»)
    /// раскрываются, только когда слово закончено: точка, дефис или дальше
    /// есть ещё слова.
    private static func abbreviation(_ word: String, explicit: Bool) -> Piece? {
        guard explicit else { return nil }
        if houseMarkers.contains(word) { return .marker }
        if corpusMarkers.contains(word) { return .corpus }
        if word == "кв" || word == "kv" { return .ambiguousKv }
        return abbreviations[word].map(Piece.word)
    }

    // MARK: - Раскладка

    private static let latin = Array("qwertyuiop[]asdfghjkl;'zxcvbnm,.`")
    private static let cyrillic = Array("йцукенгшщзхъфывапролджэячсмитьбюё")
    private static let toCyrillic = Dictionary(uniqueKeysWithValues: zip(latin, cyrillic))
    private static let toLatin = Dictionary(uniqueKeysWithValues: zip(cyrillic, latin))

    /// Та же строка в другой раскладке, если она целиком набрана клавишами
    /// одной: «ghjcgtrn yfdjb» — «проспект навои», «Фьшк Еуьгк» — «amir temur».
    static func layoutSwapped(_ text: String) -> String? {
        let lowered = text.lowercased()
        let letters = lowered.filter { $0.isLetter }
        guard letters.count >= 3 else { return nil }
        let map: [Character: Character]
        if letters.allSatisfy({ toCyrillic[$0] != nil }) {
            map = toCyrillic
        } else if letters.allSatisfy({ toLatin[$0] != nil }) {
            map = toLatin
        } else {
            return nil
        }
        return String(lowered.map { map[$0] ?? $0 })
    }
}
