//
//  SettingsWiringTests.swift
//  RadarMapTests
//
//  Тумблер, который ничего не включает: свойство AppSettings, привязанное к
//  элементу на странице настроек, обязано читаться где-то ещё — вне
//  `Features/Settings/` и самого `App/AppSettings.swift` (его снимок для
//  iCloud читает всё подряд). Ручной аудит 11.12 нашёл «Следующая камера в
//  панели» — свойство писалось, но его не читал никто.
//

import XCTest
@testable import RadarMap

final class SettingsWiringTests: XCTestCase {

    /// Свойство, которое читают только сами настройки, — с причиной.
    private let readOnlyBySettings: [String: String] = [
        "licensePlate": "номер нужен только группе «Штрафы»: она копирует его в буфер перед порталом",
    ]

    private let settingsFolder = "RadarMap/Features/Settings/"
    private let settingsFile = "RadarMap/App/AppSettings.swift"
    /// Где искать чтение: приложение и общее с виджетами и часами.
    private let readerFolders = ["RadarMap/", "Shared/", "RadarMapWidgets/", "RadarWatch/"]

    /// Хранимые и вычисляемые свойства класса `AppSettings` (отступ — один уровень).
    static func settingsProperties(_ source: String) -> Set<String> {
        guard let start = source.range(of: "final class AppSettings {") else { return [] }
        let tail = String(source[start.lowerBound...])
        let body = tail.range(of: "\n}\n").map { String(tail[..<$0.lowerBound]) } ?? tail
        return Set(SourceScan.hits(#"\n    (?:@\w+ )*(?:private\(set\) )?var (\w+)\b"#, in: body).map { $0.groups[1] })
    }

    /// Свойства `settings`, к которым привязан элемент управления или которые пишутся.
    static func boundProperties(in code: String) -> Set<String> {
        let patterns = [
            #"\$settings\.(\w+)"#,
            #"\bsettings\.(\w+)\s*(?:=(?!=)|\+=|-=)"#,
            #"Binding\(\s*get:\s*\{\s*settings\.(\w+)"#,
            #"[bB]inding\(\s*settings\.(\w+)"#,
            #"\bsettings\.(\w+)\.toggle\(\)"#,
        ]
        return Set(patterns.flatMap { SourceScan.hits($0, in: code).map { $0.groups[1] } })
    }

    /// Читается ли свойство: `settings.X` (и `env.settings.X`, `appSettings.X`)
    /// не слева от присваивания и не привязкой `$settings.X`.
    static func reads(_ name: String, in code: String) -> Bool {
        code.contains(name)
            && !SourceScan.hits(#"(?<!\$)[sS]ettings\??\."# + name + #"\b(?!\s*(?:=(?!=)|\+=|-=))"#, in: code).isEmpty
    }

    func testRuleOnSamples() {
        XCTAssertEqual(Self.boundProperties(in: #"SettingsToggle("А", isOn: $settings.showNextCamera)"#),
                       ["showNextCamera"])
        XCTAssertEqual(Self.boundProperties(in: "settings.voiceMode = mode"), ["voiceMode"])
        XCTAssertEqual(Self.boundProperties(in: "env.settings.tripodHints = on"), ["tripodHints"])
        XCTAssertEqual(Self.boundProperties(in: "Binding(get: { settings.soundEnabled }, set: { _ in })"),
                       ["soundEnabled"])
        XCTAssertEqual(Self.boundProperties(in: "ForgetRequest.binding(settings.personalPace, into: $forget"),
                       ["personalPace"])
        XCTAssertTrue(Self.boundProperties(in: "if settings.voiceMode == .off {").isEmpty)

        XCTAssertTrue(Self.reads("showNextCamera", in: "if env.settings.showNextCamera { show() }"))
        XCTAssertTrue(Self.reads("voiceMode", in: "guard settings.voiceMode == .off else { return }"))
        XCTAssertTrue(Self.reads("filter", in: "let kind = appSettings.filter"))
        XCTAssertFalse(Self.reads("showNextCamera", in: "env.settings.showNextCamera = true"))
        XCTAssertFalse(Self.reads("showNextCamera", in: "Toggle(isOn: $settings.showNextCamera)"))
        XCTAssertFalse(Self.reads("filter", in: "let near = cameras.filter { $0.isNear }"))
        XCTAssertFalse(Self.reads("smartSilence", in: "settings.smartSilenceAsked"))
        // Закомментированное и отладочное — не чтение.
        XCTAssertFalse(Self.reads("smartSilence", in: SourceScan.releaseCode("// settings.smartSilence")))
        XCTAssertFalse(Self.reads("smartSilence",
                                  in: SourceScan.releaseCode("#if DEBUG\nlet a = settings.smartSilence\n#endif")))
    }

    func testEveryControlIsReadOutsideSettings() throws {
        let (bound, readers) = try scan()
        var unread: [String] = []
        for (name, files) in bound.sorted(by: { $0.key < $1.key }) where readOnlyBySettings[name] == nil {
            if !readers.contains(where: { Self.reads(name, in: $0.code) }) {
                unread.append("\(name) — пишут \(files.sorted().joined(separator: ", ")), не читает никто")
            }
        }
        XCTAssertTrue(unread.isEmpty, "настройка без действия:\n" + unread.joined(separator: "\n"))
    }

    /// Исключение, которое больше не нужно (свойство стали читать или убрали
    /// с экрана), уходит из списка — иначе за ним спрячется следующее.
    func testAllowListIsNotStale() throws {
        let (bound, readers) = try scan()
        for name in readOnlyBySettings.keys.sorted() {
            XCTAssertNotNil(bound[name], "\(name) больше не привязан к настройкам — убрать из readOnlyBySettings")
            XCTAssertFalse(readers.contains { Self.reads(name, in: $0.code) },
                           "\(name) уже читают вне настроек — убрать из readOnlyBySettings")
        }
    }

    /// Привязанные свойства (→ файлы настроек) и файлы, где ищем чтение.
    private func scan() throws -> (bound: [String: Set<String>], readers: [SourceScan.File]) {
        let source = try String(contentsOf: SourceScan.root.appendingPathComponent(settingsFile), encoding: .utf8)
        let properties = Self.settingsProperties(SourceScan.releaseCode(source))
        let settings = try SourceScan.files(under: [settingsFolder])
        try XCTSkipIf(properties.isEmpty || settings.isEmpty, "исходники не найдены — тест запущен вне дерева проекта")
        XCTAssertGreaterThan(properties.count, 40, "разбор AppSettings сломался")
        var bound: [String: Set<String>] = [:]
        for file in settings {
            for name in Self.boundProperties(in: file.code) where properties.contains(name) {
                bound[name, default: []].insert((file.path as NSString).lastPathComponent)
            }
        }
        XCTAssertGreaterThan(bound.count, 30, "разбор привязок сломался")
        let readers = try SourceScan.files(under: readerFolders).filter {
            !$0.path.hasPrefix(settingsFolder) && $0.path != settingsFile
        }
        return (bound, readers)
    }
}
