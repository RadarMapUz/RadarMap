//
//  DesignLintTests.swift
//  RadarMapTests
//
//  Сторож единого дизайна (план 08.12, п. 1.13): читает исходники из
//  `cleanPaths` и ловит то, что уводит экран мимо шкалы и токенов. Каждый
//  этап добавляет в `cleanPaths` свои папки. Строка с `// lint:allow <причина>`
//  и файл с `// lint:allow-file <причина>` не проверяются; комментарии тоже.
//

import XCTest
@testable import RadarMap

final class DesignLintTests: XCTestCase {

    /// Пути от корня проекта: папка или файл.
    private let cleanPaths = [
        "RadarMap/DesignSystem/",
        "RadarMap/Features/Search/",
        "RadarMap/Features/Fines/",
        "RadarMap/Features/Map/CameraDetailSheet.swift",
        "RadarMap/Features/Map/NearbyCamerasSheet.swift",
        "RadarMap/Features/Map/AlongRouteSheet.swift",
        "RadarMap/Features/Map/LongTripSheet.swift",
        "RadarMap/Features/Map/LongTripMapSection.swift",
        "RadarMap/Features/Map/TripodPlaceSheet.swift",
        "RadarMap/Features/Map/WhatsNewSheet.swift",
        "RadarMap/Features/Map/TrafficLegendViews.swift",
        "RadarMap/Features/Trip/SpeedProfileChart.swift",
        "RadarMap/Features/Settings/",
        "RadarMap/Features/Onboarding/",
        "RadarMap/Features/Trip/CommuteChartCard.swift",
        "RadarMap/Features/Trip/TripEndCard.swift",
        "RadarMap/Features/Trip/TripDetailSheet.swift",
        "RadarMap/Features/Trip/PassMapSheet.swift",
        "RadarMap/Features/Trip/TripStopsSection.swift",
        "RadarMap/Features/Trip/CommuteDetailSheet.swift",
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
            Rule(name: "R1 кегль вне шкалы",
                 regex: re(#"\.(rounded|dense|numeral|denseNumeral)\((\d+)"#),
                 isViolation: { match, line in
                     guard let range = Range(match.range(at: 2), in: line), let size = Int(line[range]) else { return false }
                     return !self.scale.contains(size)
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
                    result.append((String(file.path.dropFirst(root.path.count + 1)), file))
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
