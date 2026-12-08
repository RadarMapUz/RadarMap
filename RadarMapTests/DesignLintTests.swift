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
            Rule(name: "R1 кегль вне шкалы",
                 regex: re(#"\.(rounded|dense|numeral|denseNumeral|widget|widgetNumeral)\((\d+)"#),
                 isViolation: { match, line in
                     guard let name = Range(match.range(at: 1), in: line),
                           let range = Range(match.range(at: 2), in: line), let size = Int(line[range]) else { return false }
                     return !(line[name].hasPrefix("widget") ? self.widgetScale : self.scale).contains(size)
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
            Rule(name: "R6 сырой белый или чёрный",
                 regex: re(#"(?<![A-Za-z])Color\.(white|black)\b|\.foregroundStyle\(\.(white|black|secondary|primary)\b"#)),
        ]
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
