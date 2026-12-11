//
//  LocalizationCoverageTests.swift
//  RadarMapTests
//
//  Каждая строка интерфейса — в каталоге и с узбекским переводом: литерал в
//  `String(localized:)`, `Text(…)`, SwiftUI-элементах с ключом (`Button`,
//  `Label`, `Toggle`, …) и своих заголовках (`SettingsToggle`, `FormHeader`,
//  `settingsPage`, …) из `RadarMap/` и `Shared/`. Ручной аудит 11.12 нашёл
//  ключ «Занято %@.», которого в каталоге не было: экран показывал русский
//  текст и в узбекском интерфейсе. Не проверяются `Text(verbatim:)`, ветки
//  `#if DEBUG`, превью и строки без кириллицы; литерал с `\(…)` сверяется с
//  ключом-шаблоном (`%@`, `%lld`, …).
//

import XCTest
@testable import RadarMap

final class LocalizationCoverageTests: XCTestCase {

    private let folders = ["RadarMap/", "Shared/"]

    /// Долги перевода на сегодня: ключ → предложенный узбекский. Новый ключ
    /// сюда не добавляют — его переводят. TODO: перевести в каталоге и убрать строку.
    private let knownDebt: [String: String] = [:]

    /// Нарочно без перевода — с причиной.
    private let untranslated: [String: String] = [
        "Язык · Til": "заголовок страницы языка написан сразу на обоих языках",
    ]

    /// Вызовы, чей первый аргумент-литерал — ключ перевода.
    private static let keyedCalls = [
        "Text", "Button", "Label", "Toggle", "Picker", "LabeledContent", "TextField", "SecureField", "Section",
        "Link", "Menu", "NavigationLink", "Stepper", "DatePicker",
        "navigationTitle", "alert", "confirmationDialog", "accessibilityLabel", "accessibilityHint",
        "FormHeader", "FormFooter", "FormNote", "SettingsToggle", "SettingsSegment", "settingsPage",
        "LocalizedStringKey", "LocalizedStringResource",
    ]

    /// Метки аргументов типа `LocalizedStringKey`/`LocalizedStringResource` у
    /// своих элементов (`caption:` тумблера, `closeLabel:` карточки, `question:`
    /// «Помощи», …). Литерал под такой меткой у `String`-параметра — тоже
    /// строка интерфейса, и ей тоже место в каталоге.
    private static let keyedLabels = [
        "caption", "label", "title", "question", "removeLabel", "closeLabel", "actionTitle", "accessibilityLabel",
    ]

    /// Литералы-ключи в коде: текст между кавычками, как в исходнике, и место в UTF-16.
    static func keyLiterals(in code: String) -> [(literal: String, location: Int)] {
        let lit = SourceScan.literal
        var found: [(literal: String, location: Int)] = []
        func add(_ hits: [SourceScan.Hit]) {
            found += hits.map { (literal: $0.groups[1], location: $0.range.location) }
        }
        add(SourceScan.hits(#"String\(localized:\s*"# + lit, in: code))
        add(SourceScan.hits(#"(?<![\w.])\.?(?:"# + keyedCalls.joined(separator: "|") + #")\(\s*"# + lit, in: code))
        add(SourceScan.hits(#"\b(?:"# + keyedLabels.joined(separator: "|") + #"):\s*"# + lit, in: code))
        // «Помощь»: ссылка в конце ответа — кортеж (заголовок, маршрут).
        add(SourceScan.hits(#"\blink:\s*\(\s*"# + lit, in: code))
        // Объявленный тип ключа: `let skip: LocalizedStringKey = last ? "А" : "Б"`.
        for hit in SourceScan.hits(#":\s*(?:LocalizedStringKey|LocalizedStringResource)\??\s*=\s*([^\n]*)"#, in: code) {
            let offset = hit.ranges[1].location
            found += SourceScan.hits(lit, in: hit.groups[1]).map {
                (literal: $0.groups[1], location: offset + $0.range.location)
            }
        }
        // Массивы ключей: ответы «Помощи», строки `SettingsExplainer`.
        let units = Array(code.utf16)
        for hit in SourceScan.hits(#"(?:\banswer:|SettingsExplainer\()\s*\["#, in: code) {
            let open = hit.range.location + hit.range.length - 1
            let close = SourceScan.matchingClose(units, from: open)
            let inner = (code as NSString).substring(with: NSRange(location: open, length: close - open))
            found += SourceScan.hits(lit, in: inner).map { (literal: $0.groups[1], location: open + $0.range.location) }
        }
        return found
    }

    /// Шаблон ключа для литерала с `\(…)`: вставка — любой спецификатор формата.
    static func keyPattern(_ literal: String) -> NSRegularExpression {
        let spec = #"%(?:\d+\$)?(?:@|lld|ld|d|i|u|llu|lu|lf|f|\.\d+f|\.\d+lf)"#
        let units = Array(literal.utf16)
        var pattern = "^"
        var text: [UInt16] = []
        var index = 0
        func flush() {
            pattern += NSRegularExpression.escapedPattern(
                for: SourceScan.unescaped(String(utf16CodeUnits: text, count: text.count)))
            text = []
        }
        while index < units.count {
            if units[index] == SourceScan.backslash, index + 1 < units.count, units[index + 1] == 40 {
                flush()
                pattern += spec
                index = SourceScan.matchingClose(units, from: index + 1) + 1
            } else if units[index] == SourceScan.backslash, index + 1 < units.count {
                text += [units[index], units[index + 1]]
                index += 2
            } else {
                text.append(units[index])
                index += 1
            }
        }
        flush()
        return SourceScan.regex(pattern + "$")
    }

    /// Ключи каталога, которым отвечает литерал.
    static func catalogKeys(for literal: String, in catalog: [String: Any]) -> [String] {
        guard literal.contains("\\(") else {
            let key = SourceScan.unescaped(literal)
            return catalog[key] == nil ? [] : [key]
        }
        let regex = keyPattern(literal)
        return catalog.keys.filter {
            regex.firstMatch(in: $0, range: NSRange(location: 0, length: ($0 as NSString).length)) != nil
        }
    }

    func testRulesOnSamples() {
        func keys(_ code: String) -> [String] {
            Self.keyLiterals(in: SourceScan.releaseCode(code)).map { $0.literal }
        }
        XCTAssertEqual(keys(#"Text("Камера")"#), ["Камера"])
        XCTAssertEqual(keys(#"let a = String(localized: "Голос")"#), ["Голос"])
        XCTAssertEqual(keys(#"SettingsToggle("Ночью", caption: "коротко", isOn: $a)"#).sorted(), ["Ночью", "коротко"])
        XCTAssertEqual(keys(#"FormHeader("Звук")"#), ["Звук"])
        XCTAssertEqual(keys(#".settingsPage("Поездка")"#), ["Поездка"])
        XCTAssertEqual(keys(#".bandChrome(Text("Настройки"), nav: .back)"#), ["Настройки"])
        XCTAssertEqual(keys(#"Button("Убрать", role: .destructive) {}"#), ["Убрать"])
        XCTAssertEqual(keys(#"let skip: LocalizedStringKey = last ? "Готово" : "Далее""#).sorted(), ["Готово", "Далее"])
        XCTAssertEqual(keys("answer: [\n  \"Раз\",\n  \"Два\",\n]").sorted(), ["Два", "Раз"])
        XCTAssertEqual(keys(#"link: ("Открыть", "alerts")"#), ["Открыть"])
        XCTAssertEqual(keys("Text(String(localized:\n    \"Перенос\"))"), ["Перенос"])
        XCTAssertTrue(keys(#"Text(verbatim: "Отладка")"#).isEmpty)
        XCTAssertTrue(keys(#"// Text("Комментарий")"#).isEmpty)
        XCTAssertTrue(keys("#if DEBUG\nText(\"Отладка\")\n#endif").isEmpty)
        XCTAssertEqual(keys("#if DEBUG\nText(\"Отладка\")\n#else\nText(\"Релиз\")\n#endif"), ["Релиз"])
        XCTAssertTrue(keys("#Preview {\n    Text(\"Превью\")\n}").isEmpty)
        XCTAssertTrue(keys(#"Log.alerts.info("камера рядом")"#).isEmpty)

        let catalog: [String: Any] = ["Осталось %lld км": 0, "Занято %@.": 0, "Скажи \"да\"": 0]
        XCTAssertEqual(Self.catalogKeys(for: #"Осталось \(left) км"#, in: catalog), ["Осталось %lld км"])
        XCTAssertEqual(Self.catalogKeys(for: #"Занято \(Format.size(bytes, unit: (1)))."#, in: catalog), ["Занято %@."])
        XCTAssertEqual(Self.catalogKeys(for: #"Скажи \"да\""#, in: catalog), ["Скажи \"да\""])
        XCTAssertTrue(Self.catalogKeys(for: "Занято", in: catalog).isEmpty)
    }

    /// Ключ без записи в каталоге или без готового узбекского перевода.
    private func problems() throws -> [String: [String]] {
        let catalog = try SourceScan.catalog()
        let files = try SourceScan.files(under: folders)
        try XCTSkipIf(files.isEmpty || catalog.isEmpty, "исходники не найдены — тест запущен вне дерева проекта")
        var problems: [String: [String]] = [:]
        var checked = 0
        for file in files {
            for (literal, location) in Self.keyLiterals(in: file.code) where SourceScan.hasCyrillic(literal) {
                checked += 1
                let keys = Self.catalogKeys(for: literal, in: catalog)
                let translated = keys.contains {
                    guard let uz = SourceScan.unit(catalog[$0], language: "uz") else { return false }
                    return uz.state == "translated" && !uz.value.isEmpty
                }
                guard !translated else { continue }
                let reason = keys.isEmpty ? "нет в каталоге" : "нет перевода uz"
                problems[SourceScan.unescaped(literal), default: []]
                    .append("\(file.path):\(SourceScan.line(of: location, in: file.code)) — \(reason)")
            }
        }
        XCTAssertGreaterThan(checked, 2000, "разбор литералов сломался")
        return problems
    }

    func testEveryInterfaceStringIsTranslated() throws {
        let found = try problems()
        let offenders = found.keys.sorted().filter { knownDebt[$0] == nil && untranslated[$0] == nil }
            .flatMap { key in found[key, default: []].map { "«\(key)» \($0)" } }
        XCTAssertTrue(offenders.isEmpty, "строки без перевода:\n" + offenders.joined(separator: "\n"))
    }

    /// Долг закрыт или ключ ушёл из кода — строка уходит из списков.
    func testExceptionListsAreNotStale() throws {
        let found = try problems()
        for key in knownDebt.keys.sorted() where found[key] == nil {
            XCTFail("«\(key)» уже переведён или не используется — убрать из knownDebt")
        }
        for key in untranslated.keys.sorted() where found[key] == nil {
            XCTFail("«\(key)» уже в каталоге с переводом или не используется — убрать из untranslated")
        }
    }
}
