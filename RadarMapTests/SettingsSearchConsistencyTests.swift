//
//  SettingsSearchConsistencyTests.swift
//  RadarMapTests
//
//  Поиск в настройках и сами страницы говорят об одном: каждая строка
//  `SettingsSearchIndex.entries(…)` (при всех сочетаниях параметров) есть
//  заголовком элемента на странице своего маршрута (`SettingsRoute.page`), и
//  наоборот — тумблер или сегмент на странице находится поиском. Ручной аудит
//  11.12 нашёл строки, которые поиск показывал, а страница прятала: если
//  элемент на странице только под `if`, строка поиска тоже должна исчезать
//  хотя бы при одном сочетании.
//
//  Страница — тело её структуры из `Features/Settings/` и вложенных секций
//  (структур оттуда же, без своих страниц и листов); варианты `X.allCases` и
//  `SettingsRow(.x)` дают заголовки из перечислений. Заголовок строки поиска
//  сверяется с ключом каталога: тест не зависит от языка запуска.
//

import XCTest
@testable import RadarMap

final class SettingsSearchConsistencyTests: XCTestCase {

    /// Элемент на странице без строки поиска: страница → заголовок → причина.
    private let unsearchable: [String: [String: String]] = [
        "MaintenancePage": [
            "Напоминать": "страница «Обслуживание» — из «Машина»; поиск ведёт туда строкой «Обслуживание»",
        ],
    ]

    /// Строка поиска есть всегда, а элемент на странице — под условием: маршрут → заголовок → причина.
    private let alwaysSearchable: [String: [String: String]] = [
        "family": [
            "Добавить близкого": "кнопки нет только при пяти близких — страница сама говорит «Уже пятеро»",
        ],
        "history": [
            "В iCloud": "выбор скрыт лишь в сборке без iCloud-контейнера; в выпуске он есть всегда",
        ],
    ]

    private let settingsFolder = "RadarMap/Features/Settings/"

    // MARK: - Разбор исходников

    private struct Element {
        let key: String
        let conditional: Bool
    }

    private struct Source {
        /// Структуры из `Features/Settings/`: имя → тело.
        var structs: [String: String] = [:]
        /// Перечисления всего приложения: имя → тело.
        var enums: [String: String] = [:]
        /// Маршрут → структура страницы.
        var routes: [String: String] = [:]
        /// Страница по умолчанию (`default:` в `SettingsRoute.page`).
        var fallback = ""
        /// `SettingsItem` → ключ заголовка.
        var itemTitles: [String: String] = [:]
    }

    /// Места (UTF-16) веток `if … { }` и их `else { }`.
    static func conditionalRanges(_ code: String) -> [ClosedRange<Int>] {
        let units = Array(code.utf16)
        var ranges: [ClosedRange<Int>] = []
        func skipSpace(_ index: Int) -> Int {
            var index = index
            while index < units.count, [32, 9, 10].contains(units[index]) { index += 1 }
            return index
        }
        for hit in SourceScan.hits(#"(?<![#\w.])if\b"#, in: code) {
            // Тело — первая `{` вне скобок: замыкание в условии — не тело.
            var index = hit.range.location + hit.range.length
            var depth = 0
            while index < units.count {
                let unit = units[index]
                if unit == SourceScan.quote {
                    index = SourceScan.skipString(units, from: index)
                    continue
                }
                if unit == 40 || unit == 91 {
                    depth += 1
                } else if unit == 41 || unit == 93 {
                    depth -= 1
                } else if unit == SourceScan.openBrace, depth == 0 {
                    break
                }
                index += 1
            }
            guard index < units.count else { continue }
            let close = SourceScan.matchingClose(units, from: index)
            ranges.append(index...close)
            var next = skipSpace(close + 1)
            guard next + 4 <= units.count, String(utf16CodeUnits: Array(units[next..<next + 4]), count: 4) == "else"
            else { continue }
            next = skipSpace(next + 4)
            if next < units.count, units[next] == SourceScan.openBrace {
                ranges.append(next...SourceScan.matchingClose(units, from: next))
            }
        }
        return ranges
    }

    /// Маршруты `SettingsRoute.page`: `case "a", "b": Page(` → маршрут → структура.
    static func routes(in switchBody: String) -> [String: String] {
        var result: [String: String] = [:]
        for hit in SourceScan.hits(#"case ((?:"[^"\n]+"\s*,\s*)*"[^"\n]+")\s*:\s*(?:Form \{\s*)?(\w+)\("#, in: switchBody) {
            for name in SourceScan.hits(#""([^"\n]+)""#, in: hit.groups[1]) { result[name.groups[1]] = hit.groups[2] }
        }
        return result
    }

    private func loadSource() throws -> Source {
        let files = try SourceScan.files(under: ["RadarMap/"])
        try XCTSkipIf(files.isEmpty, "исходники не найдены — тест запущен вне дерева проекта")
        var source = Source()
        for file in files {
            let units = Array(file.code.utf16)
            for decl in SourceScan.hits(#"\b(struct|enum) (\w+)\b[^{\n]*\{"#, in: file.code) {
                let open = decl.range.location + decl.range.length - 1
                let close = SourceScan.matchingClose(units, from: open)
                let length = min(close, units.count - 1) - open + 1
                let body = (file.code as NSString).substring(with: NSRange(location: open, length: length))
                let name = decl.groups[2]
                if decl.groups[1] == "struct", file.path.hasPrefix(settingsFolder) {
                    source.structs[name] = body
                } else if decl.groups[1] == "enum", source.enums[name] == nil {
                    source.enums[name] = body
                }
            }
        }
        let route = try XCTUnwrap(source.enums["SettingsRoute"], "нет SettingsRoute")
        source.routes = Self.routes(in: route)
        source.fallback = try XCTUnwrap(SourceScan.hits(#"default:\s*(\w+)\("#, in: route).first?.groups[1])
        let items = try XCTUnwrap(source.enums["SettingsItem"], "нет SettingsItem")
        for hit in SourceScan.hits(#"case \.(\w+):\s*return String\(localized: "# + SourceScan.literal, in: items) {
            source.itemTitles[hit.groups[1]] = SourceScan.unescaped(hit.groups[2])
        }
        XCTAssertGreaterThan(source.routes.count, 15, "разбор маршрутов сломался")
        XCTAssertGreaterThan(source.itemTitles.count, 15, "разбор SettingsItem сломался")
        return source
    }

    /// Заголовки и элементы управления страницы вместе со вложенными секциями.
    private func scan(_ name: String, in source: Source, conditional: Bool = false,
                      seen: inout Set<String>) -> (elements: [Element], controls: [String]) {
        guard let body = source.structs[name] else { return ([], []) }
        let ranges = Self.conditionalRanges(body)
        func underIf(_ location: Int) -> Bool { conditional || ranges.contains { $0.contains(location) } }
        var elements = SourceScan.hits(SourceScan.literal, in: body).map {
            Element(key: SourceScan.unescaped($0.groups[1]), conditional: underIf($0.range.location))
        }
        var controls = SourceScan.hits(#"(?<![\w.])(?:SettingsToggle|SettingsSegment|Picker|Toggle)\(\s*"#
                                       + SourceScan.literal, in: body).map { SourceScan.unescaped($0.groups[1]) }
        for hit in SourceScan.hits(#"\b(\w+)\.allCases"#, in: body) {
            guard let cases = source.enums[hit.groups[1]] else { continue }
            elements += SourceScan.hits(SourceScan.literal, in: cases).map {
                Element(key: SourceScan.unescaped($0.groups[1]), conditional: underIf(hit.range.location))
            }
        }
        for hit in SourceScan.hits(#"SettingsRow\(\.(\w+)"#, in: body) {
            if let title = source.itemTitles[hit.groups[1]] {
                elements.append(Element(key: title, conditional: underIf(hit.range.location)))
            }
        }
        for hit in SourceScan.hits(#"(?<![\w.])([A-Z]\w+)\("#, in: body) {
            let part = hit.groups[1]
            guard !seen.contains(part), let partBody = source.structs[part], !part.hasSuffix("Sheet"),
                  !partBody.contains(".settingsPage("), !partBody.contains(".bandChrome(") else { continue }
            seen.insert(part)
            let nested = scan(part, in: source, conditional: underIf(hit.range.location), seen: &seen)
            elements += nested.elements
            controls += nested.controls
        }
        return (elements, controls)
    }

    private func page(_ name: String, in source: Source) -> (elements: [Element], controls: [String]) {
        var seen: Set<String> = [name]
        return scan(name, in: source, seen: &seen)
    }

    // MARK: - Строки поиска

    private struct Found {
        let title: String
        let page: String
        let route: String
        /// При скольких сочетаниях параметров строка есть.
        var combinations = 0
    }

    /// Все строки поиска по всем сочетаниям параметров и число сочетаний.
    private func searchEntries() -> (entries: [Found], combinations: Int) {
        var found: [String: Found] = [:]
        var combinations = 0
        for voiceMode in VoiceMode.allCases {
            for recorded in [false, true] {
                for limits in [false, true] {
                    for carLink in [false, true] {
                        for carLog in [false, true] {
                            for gender in [false, true] {
                                combinations += 1
                                for entry in SettingsSearchIndex.entries(voiceMode: voiceMode, recordedVoice: recorded,
                                                                         speedLimits: limits, carLink: carLink,
                                                                         carLog: carLog, voiceGender: gender) {
                                    found[entry.id, default: Found(title: entry.title, page: entry.page,
                                                                   route: entry.route)].combinations += 1
                                }
                            }
                        }
                    }
                }
            }
        }
        return (found.values.sorted { $0.route + $0.title < $1.route + $1.title }, combinations)
    }

    /// Ключи каталога, которые могли дать этот заголовок (на любом языке запуска).
    private func keyIndex() throws -> [String: Set<String>] {
        var index: [String: Set<String>] = [:]
        for (key, entry) in try SourceScan.catalog() {
            for language in ["ru", "uz"] {
                if let value = SourceScan.unit(entry, language: language)?.value, !value.isEmpty {
                    index[value, default: []].insert(key)
                }
            }
        }
        return index
    }

    // MARK: - Проверки

    func testRulesOnSamples() {
        let body = #"{ Form { if a { Text("Под") } else { Text("Иначе") }; Text("Всегда"); "#
            + #"if list.contains(where: { $0.on }) { Text("Замыкание") }; ForEach(x) { Text("Цикл") } } }"#
        let ranges = Self.conditionalRanges(body)
        func conditional(_ word: String) -> Bool {
            let location = (body as NSString).range(of: word).location
            return ranges.contains { $0.contains(location) }
        }
        XCTAssertTrue(conditional("Под"))
        XCTAssertTrue(conditional("Иначе"))
        XCTAssertTrue(conditional("Замыкание"))
        XCTAssertFalse(conditional("Всегда"))
        XCTAssertFalse(conditional("Цикл"))

        let routes = Self.routes(in: """
            case "alerts", "speed": CamerasSoundPage()
            case "fines": Form { FineCheckSection() }.settingsPage("Штрафы")
            case let name where name.hasPrefix("help:"): HelpSettingsPage(open: name)
            """)
        XCTAssertEqual(routes, ["alerts": "CamerasSoundPage", "speed": "CamerasSoundPage", "fines": "FineCheckSection"])
    }

    /// Строка поиска ведёт на страницу, где она есть; строка, которую страница
    /// прячет под условием, исчезает и из поиска.
    func testEverySearchRowIsOnItsPage() throws {
        let source = try loadSource()
        let keys = try keyIndex()
        let (entries, combinations) = searchEntries()
        XCTAssertGreaterThan(entries.count, 40, "строк поиска подозрительно мало")
        let root = String(localized: "Настройки")
        var failures: [String] = []
        for entry in entries {
            let pageName = source.routes[entry.route] ?? (entry.route == "help" ? source.fallback : nil)
            guard let pageName else {
                failures.append("«\(entry.title)»: маршрута «\(entry.route)» нет в SettingsRoute — откроется «Помощь»")
                continue
            }
            if entry.page == root { continue }
            let candidates = keys[entry.title, default: []].union([entry.title])
            let matched = page(pageName, in: source).elements.filter { candidates.contains($0.key) }
            guard let key = matched.first?.key else {
                failures.append("«\(entry.title)» (\(entry.route)): на странице \(pageName) такого элемента нет")
                continue
            }
            if matched.allSatisfy(\.conditional), entry.combinations == combinations,
               alwaysSearchable[entry.route]?[key] == nil {
                failures.append("«\(key)» (\(entry.route)): на странице \(pageName) только под условием, "
                                + "а поиск находит её всегда")
            }
        }
        XCTAssertTrue(failures.isEmpty, "поиск и страницы расходятся:\n" + failures.joined(separator: "\n"))
    }

    /// Тумблер или сегмент на странице находится поиском.
    func testEveryControlIsSearchable() throws {
        let source = try loadSource()
        let keys = try keyIndex()
        let (entries, _) = searchEntries()
        var failures: [String] = []
        for pageName in Set(source.routes.values).sorted() {
            let routes = Set(source.routes.filter { $0.value == pageName }.keys)
            let searchable = entries.filter { routes.contains($0.route) }
                .reduce(into: Set<String>()) { $0.formUnion(keys[$1.title, default: []].union([$1.title])) }
            for control in Set(page(pageName, in: source).controls).sorted()
            where !searchable.contains(control) && unsearchable[pageName]?[control] == nil {
                failures.append("«\(control)» на странице \(pageName): строки поиска нет")
            }
        }
        XCTAssertTrue(failures.isEmpty, "элементы, которых не найти поиском:\n" + failures.joined(separator: "\n"))
    }

    /// Исключение, которое больше не срабатывает, уходит из списка.
    func testExceptionListsAreNotStale() throws {
        let source = try loadSource()
        let keys = try keyIndex()
        let (entries, combinations) = searchEntries()
        for (pageName, controls) in unsearchable {
            let present = Set(page(pageName, in: source).controls)
            let routes = Set(source.routes.filter { $0.value == pageName }.keys)
            let searchable = entries.filter { routes.contains($0.route) }
                .reduce(into: Set<String>()) { $0.formUnion(keys[$1.title, default: []].union([$1.title])) }
            for control in controls.keys.sorted() where !present.contains(control) || searchable.contains(control) {
                XCTFail("«\(control)» (\(pageName)) уже в поиске или ушёл со страницы — убрать из unsearchable")
            }
        }
        for (route, titles) in alwaysSearchable {
            let pageName = try XCTUnwrap(source.routes[route], route)
            let elements = page(pageName, in: source).elements
            for key in titles.keys.sorted() {
                let matched = elements.filter { $0.key == key }
                let always = entries.contains {
                    $0.route == route && $0.combinations == combinations
                        && keys[$0.title, default: []].union([$0.title]).contains(key)
                }
                if matched.isEmpty || !matched.allSatisfy(\.conditional) || !always {
                    XCTFail("«\(key)» (\(route)) больше не расходится — убрать из alwaysSearchable")
                }
            }
        }
    }
}
