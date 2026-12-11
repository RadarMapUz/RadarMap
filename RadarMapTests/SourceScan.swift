//
//  SourceScan.swift
//  RadarMapTests
//
//  Чтение исходников для статических сторожей (SettingsWiringTests,
//  LocalizationCoverageTests, SettingsSearchConsistencyTests): дерево проекта,
//  код без комментариев, отладочных веток и превью, литералы, каталог строк.
//  Корень и обход — как в DesignLintTests.
//

import Foundation

enum SourceScan {
    static let root = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent()
        .deletingLastPathComponent()

    /// Строковый литерал в одну строку; группа 1 — текст между кавычками, как в исходнике.
    static let literal = #""((?:[^"\\\n]|\\.)*)""#

    struct File {
        /// Путь от корня проекта.
        let path: String
        /// Код для релиза (`releaseCode`): номера строк те же, что в файле.
        let code: String
    }

    /// Совпадение: группы (0 — целиком, неучаствующая — пустая) и их места в UTF-16.
    struct Hit {
        let groups: [String]
        let ranges: [NSRange]

        var range: NSRange { ranges[0] }
    }

    /// Все `.swift` под папками (пути от корня).
    static func files(under folders: [String]) throws -> [File] {
        var result: [File] = []
        // /tmp и /private/tmp — одно место: путь от корня считается по реальным путям.
        let base = root.resolvingSymlinksInPath().path
        for folder in folders {
            let url = root.appendingPathComponent(folder).resolvingSymlinksInPath()
            let urls = FileManager.default.enumerator(at: url, includingPropertiesForKeys: nil)?
                .compactMap { $0 as? URL }
                .filter { $0.pathExtension == "swift" } ?? []
            for file in urls {
                let text = try String(contentsOf: file, encoding: .utf8)
                let path = file.resolvingSymlinksInPath().path
                result.append(File(path: String(path.dropFirst(base.count + 1)), code: releaseCode(text)))
            }
        }
        return result.sorted { $0.path < $1.path }
    }

    private static var compiled: [String: NSRegularExpression] = [:]

    static func regex(_ pattern: String) -> NSRegularExpression {
        if let cached = compiled[pattern] { return cached }
        // swiftlint:disable:next force_try
        let made = try! NSRegularExpression(pattern: pattern)
        compiled[pattern] = made
        return made
    }

    static func hits(_ pattern: String, in text: String) -> [Hit] {
        let string = text as NSString
        return regex(pattern).matches(in: text, range: NSRange(location: 0, length: string.length)).map { match in
            let ranges = (0..<match.numberOfRanges).map { match.range(at: $0) }
            return Hit(groups: ranges.map { $0.location == NSNotFound ? "" : string.substring(with: $0) },
                       ranges: ranges)
        }
    }

    /// Строка кода без комментария `//` (вне строковых литералов).
    static func codePart(_ line: Substring) -> String {
        var out = ""
        var inString = false
        var escaped = false
        var previous: Character?
        for char in line {
            if inString {
                out.append(char)
                if escaped {
                    escaped = false
                } else if char == "\\" {
                    escaped = true
                } else if char == "\"" {
                    inString = false
                }
                previous = nil
                continue
            }
            if char == "/", previous == "/" {
                out.removeLast()
                return out
            }
            if char == "\"" { inString = true }
            out.append(char)
            previous = char
        }
        return out
    }

    /// Открытые минус закрытые фигурные скобки вне строк.
    static func braceDelta(_ code: String) -> Int {
        let units = Array(code.utf16)
        var delta = 0
        var index = 0
        while index < units.count {
            if units[index] == quote {
                index = skipString(units, from: index)
                continue
            }
            if units[index] == openBrace { delta += 1 } else if units[index] == closeBrace { delta -= 1 }
            index += 1
        }
        return delta
    }

    private enum Branch { case debug, release, other }

    /// Код, который попадает в релиз: без комментариев `//`, веток `#if DEBUG`
    /// и превью (`#Preview` и структур, которые только превью и показывают).
    /// Выброшенные строки — пустые, номера строк сохраняются.
    static func releaseCode(_ text: String) -> String {
        let previews = Set(hits(#"#Preview[^{\n]*\{\s*(\w+)\("#, in: text).map { $0.groups[1] })
        var stack: [Branch] = []
        var skipDepth: Int?
        var lines: [String] = []
        for raw in text.split(separator: "\n", omittingEmptySubsequences: false) {
            let code = codePart(raw)
            let trimmed = raw.trimmingCharacters(in: .whitespaces)
            var keep = true
            if skipDepth == nil, code.contains("{"), trimmed.hasPrefix("#Preview") || code.contains("struct "),
               let head = hits(#"^\s*(?:#Preview\b|(?:private |fileprivate )?struct (\w+))"#, in: String(raw)).first,
               head.groups[1].isEmpty || previews.contains(head.groups[1]) {
                skipDepth = 0
            }
            if let depth = skipDepth {
                let next = depth + braceDelta(code)
                skipDepth = next > 0 ? next : nil
                keep = false
            } else if trimmed.hasPrefix("#if") {
                stack.append(trimmed.contains("!DEBUG") ? .release : trimmed.contains("DEBUG") ? .debug : .other)
                keep = false
            } else if trimmed.hasPrefix("#elseif") {
                if !stack.isEmpty { stack[stack.count - 1] = .other }
                keep = false
            } else if trimmed.hasPrefix("#else") {
                if let last = stack.last { stack[stack.count - 1] = last == .release ? .debug : .other }
                keep = false
            } else if trimmed.hasPrefix("#endif") {
                _ = stack.popLast()
                keep = false
            } else if stack.contains(.debug) {
                keep = false
            }
            lines.append(keep ? code : "")
        }
        return lines.joined(separator: "\n")
    }

    static let quote: UInt16 = 34
    static let backslash: UInt16 = 92
    static let openBrace: UInt16 = 123
    static let closeBrace: UInt16 = 125

    /// Индекс сразу за строковым литералом, начатым кавычкой в `start`.
    static func skipString(_ units: [UInt16], from start: Int) -> Int {
        var index = start + 1
        while index < units.count, units[index] != quote {
            index += units[index] == backslash ? 2 : 1
        }
        return index + 1
    }

    /// Индекс парной закрывающей скобки к открывающей в `start` (вне строк);
    /// нет пары — конец текста.
    static func matchingClose(_ units: [UInt16], from start: Int) -> Int {
        let open = units[start]
        let close: UInt16 = open == openBrace ? closeBrace : open == 91 ? 93 : 41
        var depth = 0
        var index = start
        while index < units.count {
            if units[index] == quote {
                index = skipString(units, from: index)
                continue
            }
            if units[index] == open {
                depth += 1
            } else if units[index] == close {
                depth -= 1
                if depth == 0 { return index }
            }
            index += 1
        }
        return units.count
    }

    /// Текст литерала, как его видит программа: `\"`, `\\`, `\n`, `\t`, `\u{…}`.
    static func unescaped(_ literal: String) -> String {
        var out = ""
        var iterator = Array(literal)[...]
        while let char = iterator.popFirst() {
            guard char == "\\", let next = iterator.popFirst() else {
                out.append(char)
                continue
            }
            switch next {
            case "n": out.append("\n")
            case "t": out.append("\t")
            case "u":
                let hex = iterator.prefix(while: { $0 != "}" }).dropFirst()
                if let code = UInt32(String(hex), radix: 16), let scalar = Unicode.Scalar(code) {
                    out.unicodeScalars.append(scalar)
                }
                iterator = iterator.drop(while: { $0 != "}" }).dropFirst()
            default: out.append(next)
            }
        }
        return out
    }

    static func hasCyrillic(_ text: String) -> Bool {
        text.range(of: "[А-Яа-яЁё]", options: .regularExpression) != nil
    }

    /// Номер строки (с единицы) по месту в UTF-16.
    static func line(of location: Int, in text: String) -> Int {
        (text as NSString).substring(to: location).filter { $0 == "\n" }.count + 1
    }

    /// Раздел `strings` каталога `Shared/Localizable.xcstrings`.
    static func catalog() throws -> [String: Any] {
        let data = try Data(contentsOf: root.appendingPathComponent("Shared/Localizable.xcstrings"))
        let object = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        return object?["strings"] as? [String: Any] ?? [:]
    }

    /// Значение ключа на языке и его состояние.
    static func unit(_ entry: Any?, language: String) -> (value: String, state: String)? {
        let localizations = (entry as? [String: Any])?["localizations"] as? [String: Any]
        guard let unit = (localizations?[language] as? [String: Any])?["stringUnit"] as? [String: Any] else { return nil }
        return (unit["value"] as? String ?? "", unit["state"] as? String ?? "")
    }
}
