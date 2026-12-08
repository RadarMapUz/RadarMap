//
//  DesignLintTests.swift
//  RadarMapTests
//
//  Сторож единого дизайна (план 08.12, п. 1.13): читает исходники из
//  `cleanPaths` и ловит то, что уводит экран мимо шкалы и токенов. Файлы вне
//  проверки — в `exclusions` с причиной. Строка с `// lint:allow <причина>`
//  и файл с `// lint:allow-file <причина>` не проверяются; комментарии тоже.
//

import XCTest
@testable import RadarMap

final class DesignLintTests: XCTestCase {

    /// Пути от корня проекта: папка или файл.
    private let cleanPaths = [
        "RadarMap/Features/",
        "RadarMap/CarPlay/",
        "RadarMap/DesignSystem/",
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
                 regex: re(#"\.(rounded|dense|numeral|denseNumeral)\(([^,()]*)"#),
                 isViolation: { match, line in
                     guard let range = Range(match.range(at: 2), in: line) else { return false }
                     return !self.sizesInScale(String(line[range]))
                 }),
            Rule(name: "R2 .system(size:)",
                 regex: re(#"\.system\(size:"#),
                 appliesTo: { !$0.hasPrefix("RadarMap/DesignSystem/") }),
            Rule(name: "R3 текстовый стиль системы",
                 regex: re(#"\.font\(\.(footnote|subheadline|caption2?|headline|body|callout|title[23]?|largeTitle)\b"#)),
            Rule(name: "R4 системный buttonStyle",
                 regex: re(#"\.buttonStyle\(\.(plain|bordered|borderless|borderedProminent)\)"#)),
            Rule(name: "R5 сырой радиус",
                 regex: re(#"cornerRadius: *\d"#)),
            // И голые `.white`/`.black` без `Color.` — в fill, stroke, shadow,
            // тернарнике; `UIColor.white` и `Theme.Icon.ring` — не они.
            Rule(name: "R6 сырой белый или чёрный",
                 regex: re(#"(?<![A-Za-z])Color\.(white|black)\b|\.foregroundStyle\(\.(white|black|secondary|primary)\b|(?<![\w)\].])\.(white|black)\b"#)),
        ]
    }

    private let numberLiteral = try! NSRegularExpression(pattern: #"(?<![\w.$])\d+(?:\.\d+)?(?![\w.])"#)  // swiftlint:disable:this force_try

    /// Все числа в аргументе кегля — из шкалы; дробное — всегда мимо неё.
    private func sizesInScale(_ argument: String) -> Bool {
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
        ]
        for (code, rule) in samples {
            XCTAssertTrue(hits(code).contains { $0.hasPrefix(rule) }, "не пойман: \(code)")
        }
        let clean = [".font(.dense(compact ? 15 : 19, .bold))", ".font(.rounded(size))",
                     "UIColor.white", "Theme.Icon.ring", "FuelCost.rounded($0)", ".whiteArrow"]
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
            if text.contains("lint:allow-file") { continue }
            for (index, line) in text.split(separator: "\n", omittingEmptySubsequences: false).enumerated() {
                let code = String(line)
                if code.trimmingCharacters(in: .whitespaces).hasPrefix("//") || code.contains("lint:allow") { continue }
                let whole = NSRange(code.startIndex..., in: code)
                for rule in rules where rule.appliesTo(relative) {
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
