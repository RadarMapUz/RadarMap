//
//  DuskBlendTests.swift
//  RadarMapTests
//
//  Смесь дневного и ночного стиля. Главная проверка — на настоящих шаблонах
//  из бандла: при любом зуме и любом объекте выражение смеси даёт ровно
//  смесь дневного и ночного цвета (маленький вычислитель выражений ниже
//  считает так же, как движок), а в движок уходят только знакомые операторы
//  и зум — только сверху.
//

import XCTest
@testable import RadarMap

final class DuskBlendTests: XCTestCase {

    private typealias RGBA = DuskBlend.RGBA

    // MARK: - Цвет

    func testParsesStyleColours() throws {
        XCTAssertEqual(DuskBlend.colour("#fff"), RGBA(r: 255, g: 255, b: 255, a: 1))
        XCTAssertEqual(DuskBlend.colour("#16181c"), RGBA(r: 0x16, g: 0x18, b: 0x1c, a: 1))
        XCTAssertEqual(DuskBlend.colour("rgba(55, 85, 45, 0.24)"), RGBA(r: 55, g: 85, b: 45, a: 0.24))
        XCTAssertEqual(DuskBlend.colour("rgb(1,2,3)"), RGBA(r: 1, g: 2, b: 3, a: 1))
        let grey = try XCTUnwrap(DuskBlend.colour("hsl(0, 0%, 50%)"))
        XCTAssertEqual(grey.r, 127.5, accuracy: 0.01)
        let green = try XCTUnwrap(DuskBlend.colour("hsla(120, 100%, 25%, 0.5)"))
        XCTAssertEqual(green.g, 127.5, accuracy: 0.01)
        XCTAssertEqual(green.r, 0, accuracy: 0.01)
        XCTAssertEqual(green.a, 0.5)
        XCTAssertNil(DuskBlend.colour("trees"))
        XCTAssertNil(DuskBlend.colour("#ggg"))
        XCTAssertNil(DuskBlend.colour("rgba(300,0,0,1)"))
        XCTAssertNil(DuskBlend.colour(12))
    }

    func testMixMatchesTheEngine() {
        let mid = DuskBlend.mix(RGBA(r: 0, g: 0, b: 0, a: 1), RGBA(r: 255, g: 255, b: 255, a: 1), 0.5)
        XCTAssertEqual(DuskBlend.css(mid), "#808080")
        // Прозрачность — с умножением, как в движке: полупрозрачный чёрный не сереет.
        let shade = DuskBlend.mix(RGBA(r: 255, g: 0, b: 0, a: 1), RGBA(r: 0, g: 0, b: 0, a: 0), 0.5)
        XCTAssertEqual(shade.r, 255, accuracy: 1e-9)
        XCTAssertEqual(shade.a, 0.5, accuracy: 1e-9)
        XCTAssertEqual(DuskBlend.css(RGBA(r: 10, g: 20, b: 30, a: 0.5)), "rgba(10,20,30,0.500)")
    }

    // MARK: - Выражения

    func testLiteralsNumbersAndSteps() {
        XCTAssertEqual(DuskBlend.blend("#000000", "#ffffff", t: 0.5, nightSide: false).value as? String, "#808080")
        XCTAssertEqual(DuskBlend.blend(0.55, 0.7, t: 0.5, nightSide: false).value as? Double ?? 0, 0.625, accuracy: 1e-9)
        let pattern = DuskBlend.blend("trees", "trees-dark", t: 0.4, nightSide: false)
        XCTAssertFalse(pattern.exact)
        XCTAssertEqual(pattern.value as? String, "trees")
        XCTAssertEqual(DuskBlend.blend("trees", "trees-dark", t: 0.6, nightSide: true).value as? String, "trees-dark")
    }

    func testZoomCurveAgainstFlatColour() throws {
        let day: [Any] = ["interpolate", ["linear"], ["zoom"], 15, "#ffffff", 16, "#d2d6dd"]
        let night = "#40454f"
        let mixed = DuskBlend.blend(day, night, t: 0.25, nightSide: false)
        XCTAssertTrue(mixed.exact)
        try assertMixes(day, night, mixed.value, t: 0.25, features: [[:]])
    }

    func testCurvesWithDifferentStopsAndBranches() throws {
        let day: [Any] = ["interpolate", ["linear"], ["zoom"], 14.5, "#ffffff",
                          15, ["match", ["get", "class"], ["motorway", "trunk"], "#ffe2a8", "#ffffff"]]
        let night: [Any] = ["interpolate", ["linear"], ["zoom"], 14.5, "#16181c",
                            15.5, ["match", ["get", "class"], ["motorway", "trunk"], "#626874", "primary", "#40454f",
                                   "#30343c"]]
        let mixed = DuskBlend.blend(day, night, t: 0.6, nightSide: true)
        XCTAssertTrue(mixed.exact)
        try assertMixes(day, night, mixed.value, t: 0.6,
                        features: [[:], ["class": "motorway"], ["class": "trunk"], ["class": "primary"], ["class": "x"]])
    }

    func testCaseAgainstMatchAndDataCurve() throws {
        let day: [Any] = ["match", ["get", "use"], "health", "#f3dbe1", "#e4e6ea"]
        let night: [Any] = ["match", ["get", "use"], "health", "#34272e",
                            ["interpolate", ["linear"], ["coalesce", ["get", "render_height"], 10], 35, "#24272e", 110, "#2c3038"]]
        let mixed = DuskBlend.blend(day, night, t: 0.5, nightSide: true)
        XCTAssertTrue(mixed.exact)
        try assertMixes(day, night, mixed.value, t: 0.5,
                        features: [[:], ["use": "health"], ["render_height": 50], ["use": "retail", "render_height": 200]])
        let caseDay: [Any] = ["case", ["<=", ["get", "cls"], 2], "#eeb65e", "#d9dce1"]
        let mixedCase = DuskBlend.blend(caseDay, night, t: 0.3, nightSide: false)
        XCTAssertTrue(mixedCase.exact)
        try assertMixes(caseDay, night, mixedCase.value, t: 0.3,
                        features: [[:], ["cls": 1], ["cls": 5], ["use": "health", "cls": 2]])
    }

    // MARK: - Настоящие стили

    /// Ресурсы приложения из репозитория — как плоский бандл (шаблоны, основа из бандла).
    private var resources: Bundle {
        get throws {
            let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
                .appendingPathComponent("RadarMap/Resources")
            return try XCTUnwrap(Bundle(path: url.path))
        }
    }

    private func release(withDem: Bool = false) throws -> TileRelease {
        let dem = withDem
            ? #","dem":{"bucketZoom":7,"buckets":{"88_47":"ee","low":"ff"},"ext":"png","path":"dem","tiles":2}"#
            : ""
        return try JSONDecoder().decode(TileRelease.self, from: Data("""
        {"bucketZoom":10,"sets":{"mvt":{"buckets":{"708_382":"aa","low":"bb"},"ext":"mvt","path":"mvt","tiles":2},\
        "omt":{"buckets":{"708_382":"cc","low":"dd"},"ext":"pbf","path":"omt","tiles":2}\(dem)},"version":2610071018}
        """.utf8))
    }

    /// Стиль так же, как его собирает приложение для смеси (EngineDusk.makePalette).
    private func style(daylight: Bool, places: Bool = true, withDem: Bool = false) throws -> [String: Any] {
        let json = try XCTUnwrap(EngineModernStyle.json(daylight: daylight, base: URL(string: "https://radarmap.uz/radarmap")!,
                                                        release: try release(withDem: withDem), houses: true, places: places,
                                                        driving: false, bundle: try resources))
        return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
    }

    private func palette(places: Bool = true, withDem: Bool = false) throws -> DuskPalette {
        DuskPalette(day: try style(daylight: true, places: places, withDem: withDem),
                    night: try style(daylight: false, places: places, withDem: withDem),
                    skipSources: Set(EngineModernStyle.liveSources))
    }

    /// Слой, которого нет в одной из тем, смесь не проявит — он появился бы скачком.
    func testBothThemesCarryTheSameLayers() throws {
        for places in [true, false] {
            let ids = try [true, false].map { daylight in
                (try style(daylight: daylight, places: places)["layers"] as? [[String: Any]] ?? [])
                    .compactMap { $0["id"] as? String }
            }
            XCTAssertEqual(ids[0], ids[1], "места=\(places)")
            XCTAssertTrue(ids[0].contains("radar-trunk-glow"))
            XCTAssertTrue(ids[0].contains { $0.hasPrefix("seed-") }, "основа из бандла — в стиле и в смеси")
        }
    }

    func testPaletteCoversTheThemeDifference() throws {
        for withDem in [false, true] {
            let palette = try palette(withDem: withDem)
            XCTAssertGreaterThan(palette.entries.count, 150)
            XCTAssertTrue(palette.entries.contains { $0.layer == "background" && $0.key == "backgroundColor" })
            XCTAssertTrue(palette.entries.contains { $0.key == "fillPattern" })
            XCTAssertTrue(palette.unsupported.isEmpty, "разошлось без ключа (dem=\(withDem)): \(palette.unsupported)")
            XCTAssertNotNil(palette.lightColour)
            XCTAssertNotNil(palette.lightIntensity)
            if withDem {
                let hillshadeKeys = Set(palette.entries.filter { $0.layer == EngineModernStyle.reliefLayer }.map(\.key))
                XCTAssertEqual(hillshadeKeys, ["hillshadeAccentColor", "hillshadeExaggeration",
                                               "hillshadeHighlightColor", "hillshadeShadowColor"])
            }
        }
    }

    /// Каждое цветное свойство смешивается точно; ступенью — только картинки.
    func testEveryColourBlendsExactly() throws {
        for palette in [try palette(), try palette(places: false), try palette(withDem: true)] {
        for t in [0.0, 0.2, 0.5, 0.75, 1.0] {
            for item in palette.values(t: t, night: t >= 0.5) where !item.exact {
                XCTAssertEqual(item.entry.key, "fillPattern", "\(item.entry.layer).\(item.entry.property) ступенью")
            }
        }
        }
    }

    func testEngineGetsOnlyKnownOperatorsAndTopLevelZoom() throws {
        for item in try palette().values(t: 0.4, night: false) + palette(places: false).values(t: 0.6, night: true) {
            let name = "\(item.entry.layer).\(item.entry.property)"
            XCTAssertTrue(DuskBlend.operators(in: item.value).isSubset(of: DuskBlend.engineOperators),
                          "\(name): \(DuskBlend.operators(in: item.value).subtracting(DuskBlend.engineOperators))")
            guard DuskBlend.containsZoom(item.value), let array = item.value as? [Any] else { continue }
            XCTAssertEqual(array.first as? String, "interpolate", name)
            XCTAssertTrue((array[2] as? [Any])?.first as? String == "zoom", "\(name): зум не сверху")
            for output in stride(from: 4, to: array.count, by: 2) {
                XCTAssertFalse(DuskBlend.containsZoom(array[output]), "\(name): зум внутри")
            }
        }
    }

    /// На любом зуме и объекте смесь шаблонов = смесь их цветов.
    func testBundledStylesMixAtEveryZoomAndFeature() throws {
        let palette = try palette()
        for t in [0.35, 1.0] {
            for item in palette.values(t: t, night: t >= 0.5) where item.exact && !item.entry.layout {
                try assertMixes(item.entry.day, item.entry.night, item.value, t: t,
                                features: features(for: [item.entry.day, item.entry.night]),
                                name: "\(item.entry.layer).\(item.entry.property)")
            }
        }
    }

    // MARK: - Проверка смеси вычислением

    private func assertMixes(_ day: Any, _ night: Any, _ mixed: Any, t: Double, features: [[String: Any]],
                             name: String = "", file: StaticString = #filePath, line: UInt = #line) throws {
        for zoom in [10, 14.5, 14.75, 15.25, 15.5, 16.4, 17.2, 21] {
            for feature in features {
                let d = try Eval.value(day, zoom: zoom, feature: feature)
                let n = try Eval.value(night, zoom: zoom, feature: feature)
                let m = try Eval.value(mixed, zoom: zoom, feature: feature)
                switch (d, n, m) {
                case let (.colour(a), .colour(b), .colour(c)):
                    let want = DuskBlend.mix(a, b, t)
                    let off = max(abs(want.r - c.r), abs(want.g - c.g), abs(want.b - c.b))
                    XCTAssertLessThanOrEqual(off, 1.5, "\(name) z\(zoom) \(feature)", file: file, line: line)
                    XCTAssertEqual(want.a, c.a, accuracy: 0.003, "\(name) z\(zoom)", file: file, line: line)
                case let (.number(a), .number(b), .number(c)):
                    XCTAssertEqual(a + (b - a) * t, c, accuracy: 1e-6, "\(name) z\(zoom)", file: file, line: line)
                default:
                    XCTFail("\(name): несравнимо \(d) \(n) \(m)", file: file, line: line)
                }
            }
        }
    }

    /// Объекты для проверки: каждое значение каждой метки, без свойств и вперемешку.
    private func features(for values: [Any]) -> [[String: Any]] {
        var labels: [String: [Any]] = [:]
        func walk(_ value: Any, key: String?) {
            guard let array = value as? [Any] else { return }
            if array.first as? String == "match", array.count >= 5,
               let get = array[1] as? [Any], get.first as? String == "get", let k = get.last as? String {
                for i in stride(from: 2, to: array.count - 1, by: 2) {
                    labels[k, default: []] += (array[i] as? [Any]) ?? [array[i]]
                }
            }
            if ["<=", "<", ">=", ">", "==", "!="].contains(array.first as? String ?? ""), array.count == 3,
               let get = array[1] as? [Any], get.first as? String == "get", let k = get.last as? String {
                if let n = array[2] as? Double { labels[k, default: []] += [n - 1, n, n + 1] }
            }
            if array.first as? String == "has", let k = array.last as? String { labels[k, default: []] += [1] }
            array.forEach { walk($0, key: nil) }
        }
        values.forEach { walk($0, key: nil) }
        labels["render_height", default: []] += [5, 20, 40, 80, 200]
        var out: [[String: Any]] = [[:]]
        for (key, values) in labels {
            for value in values { out.append([key: value]) }
        }
        let mixed = labels.compactMapValues(\.first)
        if !mixed.isEmpty { out.append(mixed) }
        return out
    }
}

/// Вычислитель выражений стиля — подмножество, которое есть в шаблонах.
private enum Eval {
    enum Value {
        case colour(DuskBlend.RGBA), number(Double), string(String), bool(Bool), null
    }

    struct Unsupported: Error { let what: String }

    static func value(_ e: Any, zoom: Double, feature: [String: Any]) throws -> Value {
        if let s = e as? String { return DuskBlend.colour(s).map(Value.colour) ?? .string(s) }
        if let n = e as? NSNumber {
            return CFGetTypeID(n) == CFBooleanGetTypeID() ? .bool(n.boolValue) : .number(n.doubleValue)
        }
        guard let a = e as? [Any], let op = a.first as? String else { throw Unsupported(what: "\(e)") }
        func v(_ i: Int) throws -> Value { try value(a[i], zoom: zoom, feature: feature) }
        func num(_ x: Value) -> Double? { if case .number(let n) = x { return n } else { return nil } }
        func truthy(_ x: Value) -> Bool { if case .bool(let b) = x { return b } else { return false } }
        switch op {
        case "zoom": return .number(zoom)
        case "literal": return try value(a[1], zoom: zoom, feature: feature)
        case "get":
            guard let k = a[1] as? String, let raw = feature[k] else { return .null }
            return try value(raw, zoom: zoom, feature: feature)
        case "has": return .bool(feature[a[1] as? String ?? ""] != nil)
        case "!": return .bool(!truthy(try v(1)))
        case "all": return .bool(try (1..<a.count).allSatisfy { truthy(try v($0)) })
        case "any": return .bool(try (1..<a.count).contains { truthy(try v($0)) })
        case "coalesce":
            for i in 1..<a.count { let x = try v(i); if case .null = x { continue }; return x }
            return .null
        case "<=", "<", ">=", ">", "==", "!=":
            let l = try v(1), r = try v(2)
            guard let x = num(l), let y = num(r) else {
                if op == "==" { return .bool("\(l)" == "\(r)") }
                if op == "!=" { return .bool("\(l)" != "\(r)") }
                return .bool(false)
            }
            switch op {
            case "<=": return .bool(x <= y)
            case "<": return .bool(x < y)
            case ">=": return .bool(x >= y)
            case ">": return .bool(x > y)
            case "==": return .bool(x == y)
            default: return .bool(x != y)
            }
        case "*", "+":
            let ns = try (1..<a.count).map { num(try v($0)) ?? 0 }
            return .number(op == "*" ? ns.reduce(1, *) : ns.reduce(0, +))
        case "match":
            let input = try v(1)
            for i in stride(from: 2, to: a.count - 1, by: 2) {
                let labels = (a[i] as? [Any]) ?? [a[i]]
                for label in labels {
                    let l = try value(label, zoom: zoom, feature: feature)
                    let hit: Bool
                    switch (input, l) {
                    case let (.number(x), .number(y)): hit = x == y
                    case let (.string(x), .string(y)): hit = x == y
                    default: hit = false
                    }
                    if hit { return try v(i + 1) }
                }
            }
            return try v(a.count - 1)
        case "case":
            for i in stride(from: 1, to: a.count - 1, by: 2) {
                if truthy(try v(i)) { return try v(i + 1) }
            }
            return try v(a.count - 1)
        case "step":
            let x = num(try v(1)) ?? 0
            var out = try v(2)
            for i in stride(from: 3, to: a.count, by: 2) {
                if x >= (num(try v(i)) ?? .infinity) { out = try v(i + 1) }
            }
            return out
        case "interpolate":
            guard let curve = a[1] as? [Any], let x = num(try v(2)) else { throw Unsupported(what: "\(a[1])") }
            let base = curve.first as? String == "exponential" ? ((curve[1] as? NSNumber)?.doubleValue ?? 1) : 1
            var stops: [(Double, Any)] = []
            for i in stride(from: 3, to: a.count, by: 2) { stops.append(((a[i] as! NSNumber).doubleValue, a[i + 1])) }
            if x <= stops[0].0 { return try value(stops[0].1, zoom: zoom, feature: feature) }
            if x >= stops[stops.count - 1].0 { return try value(stops[stops.count - 1].1, zoom: zoom, feature: feature) }
            let i = stops.lastIndex { $0.0 <= x }!
            let (z0, o0) = stops[i], (z1, o1) = stops[i + 1]
            let f = abs(base - 1) < 1e-9 ? (x - z0) / (z1 - z0) : (pow(base, x - z0) - 1) / (pow(base, z1 - z0) - 1)
            switch (try value(o0, zoom: zoom, feature: feature), try value(o1, zoom: zoom, feature: feature)) {
            case let (.colour(p), .colour(q)): return .colour(DuskBlend.mix(p, q, f))
            case let (.number(p), .number(q)): return .number(p + (q - p) * f)
            default: throw Unsupported(what: "interpolate \(o0) \(o1)")
            }
        default:
            throw Unsupported(what: op)
        }
    }
}
