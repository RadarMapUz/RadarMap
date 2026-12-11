//
//  DuskBlend.swift
//  RadarMap
//
//  Смесь дневного и ночного стиля новой карты для сумерек (Dusk). Шаблоны
//  map_style_light/dark — одни и те же слои, разница почти целиком в цветах:
//  литералы, match/case по свойствам и interpolate по зуму. Смесь строится
//  как выражение того же вида, которое при любом зуме и любом объекте даёт
//  ровно смесь дневного и ночного цвета; что так не смешать — ступенью на
//  середине сумерек. Чистая логика, покрыто DuskBlendTests.
//

import Foundation

nonisolated enum DuskBlend {

    /// Цвет: каналы 0…255, прозрачность 0…1.
    struct RGBA: Equatable, Sendable {
        var r: Double, g: Double, b: Double, a: Double
    }

    // MARK: - Цвет

    /// Цвет CSS из стиля: #rgb, #rrggbb, #rrggbbaa, rgb(), rgba(), hsl(), hsla().
    static func colour(_ value: Any) -> RGBA? {
        guard let raw = value as? String else { return nil }
        let text = raw.lowercased().replacingOccurrences(of: " ", with: "")
        if text.hasPrefix("#") {
            let hex = Array(text.dropFirst())
            let pairs: [String]
            switch hex.count {
            case 3, 4: pairs = hex.map { String([$0, $0]) }
            case 6, 8: pairs = stride(from: 0, to: hex.count, by: 2).map { String(hex[$0...$0 + 1]) }
            default: return nil
            }
            let digits = pairs.compactMap { UInt8($0, radix: 16) }.map(Double.init)
            guard digits.count == pairs.count else { return nil }
            return RGBA(r: digits[0], g: digits[1], b: digits[2], a: digits.count == 4 ? digits[3] / 255 : 1)
        }
        guard let open = text.firstIndex(of: "("), text.hasSuffix(")") else { return nil }
        let name = String(text[..<open])
        let parts = text[text.index(after: open)..<text.index(before: text.endIndex)]
            .split(separator: ",").map { String($0) }
        func number(_ s: String) -> Double? { Double(s.hasSuffix("%") ? String(s.dropLast()) : s) }
        let numbers = parts.compactMap(number)
        guard numbers.count == parts.count else { return nil }
        switch (name, numbers.count) {
        case ("rgb", 3), ("rgba", 4):
            guard !text.contains("%"), numbers.prefix(3).allSatisfy({ (0...255).contains($0) }) else { return nil }
            let alpha = numbers.count == 4 ? numbers[3] : 1
            guard (0...1).contains(alpha) else { return nil }
            return RGBA(r: numbers[0], g: numbers[1], b: numbers[2], a: alpha)
        case ("hsl", 3), ("hsla", 4):
            let alpha = numbers.count == 4 ? numbers[3] : 1
            guard (0...1).contains(alpha), (0...100).contains(numbers[1]), (0...100).contains(numbers[2])
            else { return nil }
            let rgb = hsl(hue: numbers[0], saturation: numbers[1] / 100, lightness: numbers[2] / 100)
            return RGBA(r: rgb.0, g: rgb.1, b: rgb.2, a: alpha)
        default:
            return nil
        }
    }

    /// Строка цвета для стиля: «#rrggbb» без прозрачности, иначе «rgba(…)».
    static func css(_ c: RGBA) -> String {
        let r = Int(c.r.rounded()), g = Int(c.g.rounded()), b = Int(c.b.rounded())
        if c.a >= 0.9995 { return String(format: "#%02x%02x%02x", r, g, b) }
        return "rgba(\(r),\(g),\(b),\(String(format: "%.3f", c.a)))"
    }

    /// Смесь — как interpolate движка: RGB с умножением на прозрачность.
    static func mix(_ a: RGBA, _ b: RGBA, _ t: Double) -> RGBA {
        let alpha = a.a + (b.a - a.a) * t
        guard alpha > 1e-9 else { return RGBA(r: 0, g: 0, b: 0, a: 0) }
        func channel(_ x: Double, _ y: Double) -> Double {
            (x * a.a + (y * b.a - x * a.a) * t) / alpha
        }
        return RGBA(r: channel(a.r, b.r), g: channel(a.g, b.g), b: channel(a.b, b.b), a: alpha)
    }

    /// Операторы, которые выражение смеси может нести в движок: те же, что
    /// разницы поездки и машины уже возят через NSExpression(mglJSONObject:).
    static let engineOperators: Set<String> = [
        "interpolate", "linear", "exponential", "zoom", "step", "match", "case", "get", "has", "coalesce",
        "literal", "!", "all", "any", "==", "!=", "<", "<=", ">", ">=", "+", "-", "*", "/", "min", "max",
    ]

    private static func hsl(hue: Double, saturation s: Double, lightness l: Double) -> (Double, Double, Double) {
        let h = (hue.truncatingRemainder(dividingBy: 360) + 360).truncatingRemainder(dividingBy: 360) / 360
        guard s > 0 else { return (l * 255, l * 255, l * 255) }
        let q = l < 0.5 ? l * (1 + s) : l + s - l * s
        let p = 2 * l - q
        func channel(_ x: Double) -> Double {
            var t = x
            if t < 0 { t += 1 }
            if t > 1 { t -= 1 }
            if t < 1.0 / 6 { return p + (q - p) * 6 * t }
            if t < 0.5 { return q }
            if t < 2.0 / 3 { return p + (q - p) * (2.0 / 3 - t) * 6 }
            return p
        }
        return (channel(h + 1.0 / 3) * 255, channel(h) * 255, channel(h - 1.0 / 3) * 255)
    }

    // MARK: - Выражения

    /// Смесь значений свойства. `exact` false — точной смеси нет, взята
    /// сторона `nightSide` (ступень на середине сумерек).
    static func blend(_ day: Any, _ night: Any, t: Double, nightSide: Bool) -> (value: Any, exact: Bool) {
        if let mixed = mixValue(day, night, t, top: true) { return (mixed, true) }
        return (nightSide ? night : day, false)
    }

    static func same(_ a: Any, _ b: Any) -> Bool {
        NSDictionary(dictionary: ["v": a]).isEqual(to: ["v": b])
    }

    private static func number(_ value: Any) -> Double? {
        guard let n = value as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() else { return nil }
        return n.doubleValue
    }

    private static func op(_ value: Any) -> String? {
        (value as? [Any])?.first as? String
    }

    private static func isZoom(_ value: Any) -> Bool {
        guard let array = value as? [Any] else { return false }
        return array.count == 1 && array[0] as? String == "zoom"
    }

    static func containsZoom(_ value: Any) -> Bool {
        guard let array = value as? [Any] else { return false }
        return isZoom(array) || array.contains(where: containsZoom)
    }

    /// Все операторы выражения — для проверки перед движком.
    static func operators(in value: Any) -> Set<String> {
        guard let array = value as? [Any] else { return [] }
        guard let name = array.first as? String else {
            return array.reduce(into: Set<String>()) { $0.formUnion(operators(in: $1)) }
        }
        if name == "literal" { return [name] }
        var items = Array(array.dropFirst())
        // Метки match — данные, не операторы («motorway», [1, 2]).
        if name == "match", array.count >= 5 {
            items = [array[1]] + stride(from: 3, to: array.count - 1, by: 2).map { array[$0] } + [array[array.count - 1]]
        }
        return items.reduce(into: Set([name])) { $0.formUnion(operators(in: $1)) }
    }

    private static func mixValue(_ a: Any, _ b: Any, _ t: Double, top: Bool) -> Any? {
        if same(a, b) { return a }
        if let ca = colour(a), let cb = colour(b) { return css(mix(ca, cb, t)) }
        if let na = number(a), let nb = number(b) { return na + (nb - na) * t }
        if top, zoomStops(a) != nil || zoomStops(b) != nil { return mixZoom(a, b, t) }
        if containsZoom(a) || containsZoom(b) { return nil }
        if let A = a as? [Any], let B = b as? [Any], let opA = op(a), opA == op(b) {
            switch opA {
            case "match":
                if let ta = matchTable(A), let tb = matchTable(B), same(ta.input, tb.input) {
                    return mixMatch(ta, tb, t)
                }
            case "case":
                if A.count == B.count, A.count % 2 == 0,
                   stride(from: 1, to: A.count - 1, by: 2).allSatisfy({ same(A[$0], B[$0]) }) {
                    return mixOutputs(A, B, at: outputIndices(A), t)
                }
            case "interpolate":
                if A.count == B.count, same(A[1], B[1]), same(A[2], B[2]),
                   stride(from: 3, to: A.count, by: 2).allSatisfy({ same(A[$0], B[$0]) }) {
                    return mixOutputs(A, B, at: outputIndices(A), t)
                }
            default:
                break
            }
        }
        // Ветвление по свойствам объекта: смесь уходит внутрь каждой ветви.
        if isBranching(a) { return distribute(a, over: b, t, dayBranches: true) }
        if isBranching(b) { return distribute(b, over: a, t, dayBranches: false) }
        return nil
    }

    private static func isBranching(_ value: Any) -> Bool {
        guard let array = value as? [Any], let name = op(value) else { return false }
        switch name {
        case "match": return matchTable(array) != nil
        case "case": return array.count >= 4 && array.count % 2 == 0
        case "interpolate": return array.count >= 5 && array.count % 2 == 1 && !isZoom(array[2])
        default: return false
        }
    }

    private static func outputIndices(_ array: [Any]) -> [Int] {
        switch op(array) {
        case "case": return Array(stride(from: 2, to: array.count - 1, by: 2)) + [array.count - 1]
        case "interpolate", "step": return Array(stride(from: 4, to: array.count, by: 2))
        default: return []
        }
    }

    private static func mixOutputs(_ a: [Any], _ b: [Any], at indices: [Int], _ t: Double) -> Any? {
        var out = a
        for i in indices {
            guard let mixed = mixValue(a[i], b[i], t, top: false) else { return nil }
            out[i] = mixed
        }
        return out
    }

    private static func distribute(_ branching: Any, over other: Any, _ t: Double, dayBranches: Bool) -> Any? {
        guard let array = branching as? [Any] else { return nil }
        func pair(_ branch: Any) -> Any? {
            dayBranches ? mixValue(branch, other, t, top: false) : mixValue(other, branch, t, top: false)
        }
        if op(array) == "match", let table = matchTable(array) {
            var out: [Any] = ["match", table.input]
            for (label, value) in table.pairs {
                guard let mixed = pair(value) else { return nil }
                out += [label, mixed]
            }
            guard let fallback = pair(table.fallback) else { return nil }
            return out + [fallback]
        }
        var out = array
        for i in outputIndices(array) {
            guard let mixed = pair(array[i]) else { return nil }
            out[i] = mixed
        }
        return out
    }

    // MARK: match

    private struct MatchTable {
        let input: Any
        let pairs: [(label: Any, value: Any)]
        let fallback: Any
    }

    /// match с раскрытыми метками-массивами: [1, 2] → две метки с тем же значением.
    private static func matchTable(_ array: [Any]) -> MatchTable? {
        guard array.count >= 5, array.count % 2 == 1, op(array) == "match" else { return nil }
        var pairs: [(label: Any, value: Any)] = []
        for i in stride(from: 2, to: array.count - 1, by: 2) {
            let labels = array[i] as? [Any] ?? [array[i]]
            for label in labels {
                guard label is String || number(label) != nil else { return nil }
                if !pairs.contains(where: { same($0.label, label) }) { pairs.append((label, array[i + 1])) }
            }
        }
        return MatchTable(input: array[1], pairs: pairs, fallback: array[array.count - 1])
    }

    private static func mixMatch(_ a: MatchTable, _ b: MatchTable, _ t: Double) -> Any? {
        var labels = a.pairs.map(\.label)
        for (label, _) in b.pairs where !labels.contains(where: { same($0, label) }) { labels.append(label) }
        var out: [Any] = ["match", a.input]
        for label in labels {
            let va = a.pairs.first { same($0.label, label) }?.value ?? a.fallback
            let vb = b.pairs.first { same($0.label, label) }?.value ?? b.fallback
            guard let mixed = mixValue(va, vb, t, top: false) else { return nil }
            out += [label, mixed]
        }
        guard let fallback = mixValue(a.fallback, b.fallback, t, top: false) else { return nil }
        return out + [fallback]
    }

    // MARK: interpolate по зуму

    private struct ZoomStops {
        let curve: [Any]
        let stops: [(zoom: Double, value: Any)]
    }

    private static func zoomStops(_ value: Any) -> ZoomStops? {
        guard let array = value as? [Any], op(value) == "interpolate", array.count >= 5, array.count % 2 == 1,
              isZoom(array[2]), let curve = array[1] as? [Any] else { return nil }
        var stops: [(zoom: Double, value: Any)] = []
        for i in stride(from: 3, to: array.count, by: 2) {
            guard let zoom = number(array[i]) else { return nil }
            stops.append((zoom, array[i + 1]))
        }
        return ZoomStops(curve: curve, stops: stops)
    }

    /// Основание кривой: 1 — линейная, nil — другая (cubic-bezier).
    private static func base(_ curve: [Any]) -> Double? {
        switch curve.first as? String {
        case "linear": return 1
        case "exponential": return curve.count == 2 ? number(curve[1]) : nil
        default: return nil
        }
    }

    /// Значение кривой на зуме — смесью соседних остановок, как считает движок.
    private static func value(of s: ZoomStops, at zoom: Double) -> Any? {
        guard let first = s.stops.first, let last = s.stops.last else { return nil }
        if zoom <= first.zoom { return first.value }
        if zoom >= last.zoom { return last.value }
        guard let i = s.stops.indices.last(where: { s.stops[$0].zoom <= zoom }), i + 1 < s.stops.count,
              let b = base(s.curve) else { return nil }
        let (z0, v0) = s.stops[i], (z1, v1) = s.stops[i + 1]
        if zoom == z0 { return v0 }
        let f = abs(b - 1) < 1e-9 ? (zoom - z0) / (z1 - z0) : (pow(b, zoom - z0) - 1) / (pow(b, z1 - z0) - 1)
        return mixValue(v0, v1, f, top: false)
    }

    private static func mixZoom(_ a: Any, _ b: Any, _ t: Double) -> Any? {
        let sa = zoomStops(a), sb = zoomStops(b)
        let curve: [Any]
        var zooms: [Double]
        if let sa, let sb {
            guard same(sa.curve, sb.curve), base(sa.curve) != nil else { return nil }
            curve = sa.curve
            zooms = sa.stops.map(\.zoom) + sb.stops.map(\.zoom)
        } else if let s = sa ?? sb {
            curve = s.curve
            zooms = s.stops.map(\.zoom)
        } else {
            return nil
        }
        zooms = Array(Set(zooms)).sorted()
        var out: [Any] = ["interpolate", curve, ["zoom"]]
        for zoom in zooms {
            let va: Any? = if let sa { value(of: sa, at: zoom) } else { a }
            let vb: Any? = if let sb { value(of: sb, at: zoom) } else { b }
            guard let va, let vb, !containsZoom(va), !containsZoom(vb),
                  let mixed = mixValue(va, vb, t, top: false) else { return nil }
            out += [zoom, mixed]
        }
        return out
    }
}

/// Что перекрашивать в сумерках: свойства слоёв, где дневной и ночной стиль
/// расходятся, и свет на объём.
nonisolated struct DuskPalette: @unchecked Sendable {

    struct Entry: @unchecked Sendable {
        let layer: String
        let property: String
        /// Ключ KVC слоя MapLibre.
        let key: String
        let day: Any
        let night: Any
        /// Свойство раскладки (значок): только ступень на середине.
        let layout: Bool
    }

    let entries: [Entry]
    /// Свойства, которые разошлись, но ключа для них нет — ждут настоящего стиля.
    let unsupported: [String]
    let lightColour: (day: DuskBlend.RGBA, night: DuskBlend.RGBA)?
    let lightIntensity: (day: Double, night: Double)?

    /// Ключ KVC для свойства краски; nil — не перекрашиваем.
    static func paintKey(_ property: String) -> String? {
        switch property {
        case "background-color": return "backgroundColor"
        case "background-opacity": return "backgroundOpacity"
        case "fill-color": return "fillColor"
        case "fill-outline-color": return "fillOutlineColor"
        case "fill-opacity": return "fillOpacity"
        case "fill-pattern": return "fillPattern"
        case "line-color": return "lineColor"
        case "line-opacity": return "lineOpacity"
        case "text-color": return "textColor"
        case "text-halo-color": return "textHaloColor"
        case "text-opacity": return "textOpacity"
        case "icon-color": return "iconColor"
        case "icon-halo-color": return "iconHaloColor"
        case "icon-opacity": return "iconOpacity"
        case "circle-color": return "circleColor"
        case "circle-opacity": return "circleOpacity"
        case "circle-stroke-color": return "circleStrokeColor"
        case "fill-extrusion-color": return "fillExtrusionColor"
        case "fill-extrusion-opacity": return "fillExtrusionOpacity"
        case "hillshade-accent-color": return "hillshadeAccentColor"
        case "hillshade-exaggeration": return "hillshadeExaggeration"
        case "hillshade-highlight-color": return "hillshadeHighlightColor"
        case "hillshade-shadow-color": return "hillshadeShadowColor"
        default: return nil
        }
    }

    /// `skipSources` — живые источники приложения: их слои красит тот, кто их ведёт.
    init(day: [String: Any], night: [String: Any], skipSources: Set<String>) {
        let dayLayers = day["layers"] as? [[String: Any]] ?? []
        let nightLayers = night["layers"] as? [[String: Any]] ?? []
        var nightByID: [String: [String: Any]] = [:]
        for layer in nightLayers { if let id = layer["id"] as? String { nightByID[id] = layer } }
        var entries: [Entry] = []
        var unsupported: [String] = []
        for dayLayer in dayLayers {
            guard let id = dayLayer["id"] as? String, let nightLayer = nightByID[id],
                  dayLayer["type"] as? String == nightLayer["type"] as? String,
                  !skipSources.contains(dayLayer["source"] as? String ?? "") else { continue }
            let dayPaint = dayLayer["paint"] as? [String: Any] ?? [:]
            let nightPaint = nightLayer["paint"] as? [String: Any] ?? [:]
            for property in Set(dayPaint.keys).union(nightPaint.keys).sorted() {
                guard let d = dayPaint[property], let n = nightPaint[property] else {
                    if !DuskBlend.same(dayPaint[property] as Any, nightPaint[property] as Any) {
                        unsupported.append("\(id).\(property)")
                    }
                    continue
                }
                guard !DuskBlend.same(d, n) else { continue }
                guard let key = Self.paintKey(property) else {
                    unsupported.append("\(id).\(property)")
                    continue
                }
                entries.append(Entry(layer: id, property: property, key: key, day: d, night: n, layout: false))
            }
            let dayImage = (dayLayer["layout"] as? [String: Any])?["icon-image"]
            let nightImage = (nightLayer["layout"] as? [String: Any])?["icon-image"]
            if let d = dayImage as? String, let n = nightImage as? String, d != n {
                entries.append(Entry(layer: id, property: "icon-image", key: "iconImageName",
                                     day: d, night: n, layout: true))
            } else if let d = dayImage, let n = nightImage, !DuskBlend.same(d, n) {
                unsupported.append("\(id).icon-image")
            }
        }
        self.entries = entries
        self.unsupported = unsupported
        let dayLight = day["light"] as? [String: Any], nightLight = night["light"] as? [String: Any]
        if let d = dayLight?["color"].flatMap(DuskBlend.colour), let n = nightLight?["color"].flatMap(DuskBlend.colour),
           d != n {
            lightColour = (d, n)
        } else {
            lightColour = nil
        }
        if let d = (dayLight?["intensity"] as? NSNumber)?.doubleValue,
           let n = (nightLight?["intensity"] as? NSNumber)?.doubleValue, d != n {
            lightIntensity = (d, n)
        } else {
            lightIntensity = nil
        }
    }

    /// Значения на доле ночи `t`; `night` — по какую сторону середины мы
    /// (значки и всё, что не смешать, переключаются вместе с панелями).
    func values(t: Double, night: Bool) -> [(entry: Entry, value: Any, exact: Bool)] {
        let t = min(1, max(0, t))
        return entries.map { entry in
            if entry.layout { return (entry, night ? entry.night : entry.day, true) }
            let mixed = DuskBlend.blend(entry.day, entry.night, t: t, nightSide: night)
            return (entry, mixed.value, mixed.exact)
        }
    }
}
