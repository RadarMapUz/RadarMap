//
//  DesignLintTests.swift
//  RadarMapTests
//
//  Сторож единого дизайна (план 08.12, п. 1.13): читает исходники из
//  `cleanPaths` и ловит то, что уводит экран мимо шкалы и токенов. Файлы вне
//  проверки — в `exclusions` с причиной. Строка с `// lint:allow <причина>`
//  и файл с `// lint:allow-file <причина>` не проверяются; комментарии тоже.
//
//  С 08.12 — и виджеты с часами (аудит, сквозная №5): там своя мини-шкала
//  `Font.widget`/`widgetNumeral` (Shared/WidgetType: 12/15/19/24/30/38), без
//  `.system(size:)`, системных текстовых стилей, сырых цветов и радиусов
//  числом. `.buttonStyle(.plain)` там разрешён: у виджета и часов нет
//  PressableStyle, а `.plain` снимает системную подложку кнопки намерения.
//

import XCTest
@testable import RadarMap

final class DesignLintTests: XCTestCase {

    /// Пути от корня проекта: папка или файл.
    private let cleanPaths = [
        "RadarMap/Features/",
        "RadarMap/CarPlay/",
        "RadarMap/DesignSystem/",
        "RadarMapWidgets/",
        "RadarWatch/",
    ]

    /// Что внутри `cleanPaths` не проверяется: часть пути и причина.
    private let exclusions: [(match: String, reason: String)] = [
        ("/Engine/", "стиль и слои движка карты: рисунок, не интерфейс"),
        ("Debug", "отладочные экраны и ключи запуска, в релиз не попадают"),
        ("Demo", "демо-данные для снимков, в релиз не попадают"),
        ("ShareCard", "картинки для шеринга рисуются своим кеглем и палитрой"),
        ("TripMapSnapshot.swift", "снимок карты — рисунок"),
    ]

    private let scale: Set<Int> = [12, 15, 19, 24, 30, 38, 46]
    /// Мини-шкала виджетов и часов (Font.widgetScale).
    private let widgetScale: Set<Int> = [12, 15, 19, 24, 30, 38]

    private static func isExtension(_ path: String) -> Bool {
        path.hasPrefix("RadarMapWidgets/") || path.hasPrefix("RadarWatch/")
    }

    private struct Rule {
        let name: String
        let regex: NSRegularExpression
        /// Дополнительное условие по совпадению; nil — совпадение и есть нарушение.
        var isViolation: ((NSTextCheckingResult, String) -> Bool)? = nil
        var appliesTo: (String) -> Bool = { _ in true }
    }

    private func re(_ pattern: String) -> NSRegularExpression {
        // swiftlint:disable:next force_try
        try! NSRegularExpression(pattern: pattern)
    }

    private var rules: [Rule] {
        [
            // Первый аргумент целиком: кегль в тернарнике (`.dense(compact ? 17 : 23)`)
            // уводил экран мимо шкалы, а прежнее правило видело только `.dense(17`.
            Rule(name: "R1 кегль вне шкалы",
                 regex: re(#"\.(rounded|dense|numeral|denseNumeral|widget|widgetNumeral)\(([^,()]*)"#),
                 isViolation: { match, line in
                     guard let name = Range(match.range(at: 1), in: line),
                           let range = Range(match.range(at: 2), in: line) else { return false }
                     return !self.sizesInScale(String(line[range]),
                                               scale: line[name].hasPrefix("widget") ? self.widgetScale : self.scale)
                 }),
            Rule(name: "R2 .system(size:)",
                 regex: re(#"\.system\(size:"#),
                 appliesTo: { !$0.hasPrefix("RadarMap/DesignSystem/") }),
            Rule(name: "R3 текстовый стиль системы",
                 regex: re(#"\.font\(\.(footnote|subheadline|caption2?|headline|body|callout|title[23]?|largeTitle)\b"#)),
            Rule(name: "R3 текстовый стиль системы через .system",
                 regex: re(#"\.system\(\.(footnote|subheadline|caption2?|headline|body|callout|title[23]?|largeTitle)\b"#)),
            Rule(name: "R4 системный buttonStyle",
                 regex: re(#"\.buttonStyle\(\.(plain|bordered|borderless|borderedProminent)\)"#),
                 appliesTo: { !Self.isExtension($0) }),
            Rule(name: "R5 сырой радиус",
                 regex: re(#"cornerRadius: *\d"#)),
            // И голые `.white`/`.black` без `Color.` — в fill, stroke, shadow,
            // тернарнике; `Color(white:)` и `Color(UIColor.white)` — тот же
            // сырой цвет; `UIColor.white` и `Theme.Icon.ring` — не они.
            Rule(name: "R6 сырой белый или чёрный",
                 regex: re(#"(?<![A-Za-z])Color\.(white|black)\b|\.foregroundStyle\(\.(white|black|secondary|primary)\b|(?<![\w)\].])\.(white|black)\b|(?<![A-Za-z])Color\((white:|UIColor\.(white|black)\b)"#)),
        ]
    }

    private let numberLiteral = try! NSRegularExpression(pattern: #"(?<![\w.$])\d+(?:\.\d+)?(?![\w.])"#)  // swiftlint:disable:this force_try

    /// Множитель размера (`size * 0.45`) — не кегль: кегль от фигуры.
    private let multiplier = try! NSRegularExpression(pattern: #"[*/]\s*\d+(?:\.\d+)?|\d+(?:\.\d+)?\s*[*/]"#)  // swiftlint:disable:this force_try

    /// Все числа в аргументе кегля — из шкалы; дробное — всегда мимо неё.
    private func sizesInScale(_ argument: String, scale: Set<Int>) -> Bool {
        let argument = multiplier.stringByReplacingMatches(
            in: argument, range: NSRange(argument.startIndex..., in: argument), withTemplate: " ")
        let whole = NSRange(argument.startIndex..., in: argument)
        return numberLiteral.matches(in: argument, range: whole).allSatisfy { match in
            guard let range = Range(match.range, in: argument), let size = Int(argument[range]) else { return false }
            return scale.contains(size)
        }
    }

    /// Сторож сам ловит то, что должен: кегль в тернарнике и голый белый.
    func testRulesCatchTernaryAndBareColors() {
        let samples: [(String, String)] = [
            (".font(.dense(compact ? 17 : 23, .bold))", "R1"),
            (".font(.rounded(13.5))", "R1"),
            (".fill(.white.opacity(0.3))", "R6"),
            ("glow: over ? Theme.danger : .black.opacity(0.3)", "R6"),
            (".shadow(color: .black, radius: 2)", "R6"),
            (".fill(Color(white: 0.2))", "R6"),
            (".background(Color(UIColor.black))", "R6"),
            (".font(.widget(13))", "R1"),
            (".font(.widgetNumeral(compact ? 30 : 46))", "R1"),
        ]
        for (code, rule) in samples {
            XCTAssertTrue(hits(code).contains { $0.hasPrefix(rule) }, "не пойман: \(code)")
        }
        let clean = [".font(.dense(compact ? 15 : 19, .bold))", ".font(.rounded(size))",
                     "UIColor.white", "Theme.Icon.ring", "FuelCost.rounded($0)", ".whiteArrow",
                     ".font(.widget(compact ? 15 : 38))", "Color(uiColor: Theme.rgb(0xFFFFFF))",
                     ".font(.widgetNumeral(size * 0.45, .bold))"]
        for code in clean {
            XCTAssertTrue(hits(code).isEmpty, "ложное срабатывание: \(code) → \(hits(code))")
        }
    }

    private func hits(_ code: String) -> [String] {
        let whole = NSRange(code.startIndex..., in: code)
        return rules.filter { rule in
            rule.regex.matches(in: code, range: whole).contains { rule.isViolation?($0, code) ?? true }
        }.map(\.name)
    }

    /// Правила, снятые с файла: nil — снят весь файл, пусто — ничего не снято.
    static func fileAllowedRules(_ text: String) -> Set<String>? {
        var rules: Set<String> = []
        for line in text.split(separator: "\n") where line.contains("lint:allow-file") {
            let tail = line.components(separatedBy: "lint:allow-file").last ?? ""
            let tokens = tail.split(separator: " ").map(String.init)
            let named = tokens.prefix { $0.range(of: #"^R\d$"#, options: .regularExpression) != nil }
            if named.isEmpty { return nil }
            rules.formUnion(named)
        }
        return rules
    }

    func testFileAllowanceIsPerRule() {
        XCTAssertNil(Self.fileAllowedRules("// lint:allow-file рисунок"))
        XCTAssertEqual(Self.fileAllowedRules("// lint:allow-file R6 UIKit"), ["R6"])
        XCTAssertEqual(Self.fileAllowedRules("let a = 1"), [])
    }

    private func sourceFiles(root: URL) -> [(relative: String, url: URL)] {
        var result: [(String, URL)] = []
        for path in cleanPaths {
            let url = root.appendingPathComponent(path)
            if url.hasDirectoryPath || path.hasSuffix("/") {
                let files = FileManager.default.enumerator(at: url, includingPropertiesForKeys: nil)?
                    .compactMap { $0 as? URL }
                    .filter { $0.pathExtension == "swift" } ?? []
                for file in files {
                    let relative = String(file.path.dropFirst(root.path.count + 1))
                    if exclusions.contains(where: { relative.contains($0.match) }) { continue }
                    result.append((relative, file))
                }
            } else {
                result.append((path, url))
            }
        }
        return result.sorted { $0.0 < $1.0 }
    }

    func testCleanPathsHaveNoViolations() throws {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let files = sourceFiles(root: root)
        try XCTSkipIf(files.isEmpty, "исходники не найдены — тест запущен вне дерева проекта")

        var offenders: [String] = []
        for (relative, url) in files {
            let text = try String(contentsOf: url, encoding: .utf8)
            // `lint:allow-file R6 <причина>` снимает только своё правило, голое
            // `lint:allow-file <причина>` — все (рисунок, отладка).
            let fileAllowed = Self.fileAllowedRules(text)
            if fileAllowed == nil { continue }
            for (index, line) in text.split(separator: "\n", omittingEmptySubsequences: false).enumerated() {
                let code = String(line)
                if code.trimmingCharacters(in: .whitespaces).hasPrefix("//") || code.contains("lint:allow") { continue }
                let whole = NSRange(code.startIndex..., in: code)
                for rule in rules where rule.appliesTo(relative)
                    && !(fileAllowed ?? []).contains(where: { rule.name.hasPrefix($0 + " ") }) {
                    let hit = rule.regex.matches(in: code, range: whole).contains {
                        rule.isViolation?($0, code) ?? true
                    }
                    if hit { offenders.append("\(relative):\(index + 1): \(rule.name)") }
                }
            }
        }
        XCTAssertTrue(offenders.isEmpty, "нарушения единого дизайна:\n" + offenders.joined(separator: "\n"))
    }
}
