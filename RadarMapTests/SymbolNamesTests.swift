//
//  SymbolNamesTests.swift
//  RadarMapTests
//
//  Имя SF Symbol, которого нет в системе, рисует пустое место без ошибки:
//  так строка CarPlay в настройках неделю стояла с пустой плиткой («carplay»).
//

import XCTest
import UIKit

final class SymbolNamesTests: XCTestCase {
    private let folders = ["RadarMap", "RadarMapWidgets", "RadarWatch", "Shared"]

    private let root = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent()
        .deletingLastPathComponent()

    func testEverySymbolLiteralExists() throws {
        let pattern = try NSRegularExpression(pattern: #"(?<!UnitLength\()\b(systemName|systemImage|symbol): *"([A-Za-z0-9.]+)""#)
        var missing: [String] = []
        var checked = 0
        for folder in folders {
            let files = FileManager.default.enumerator(at: root.appendingPathComponent(folder),
                                                       includingPropertiesForKeys: nil)?
                .compactMap { $0 as? URL }
                .filter { $0.pathExtension == "swift" } ?? []
            for file in files {
                let text = try String(contentsOf: file, encoding: .utf8)
                let range = NSRange(text.startIndex..., in: text)
                for match in pattern.matches(in: text, range: range) {
                    guard let nameRange = Range(match.range(at: 2), in: text) else { continue }
                    let name = String(text[nameRange])
                    checked += 1
                    if UIImage(systemName: name) == nil {
                        missing.append("\(file.lastPathComponent): \(name)")
                    }
                }
            }
        }
        try XCTSkipIf(checked == 0, "исходники не найдены — тест запущен вне дерева проекта")
        XCTAssertEqual(missing, [], "нет таких SF Symbols")
    }
}
