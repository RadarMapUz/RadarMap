//
//  MetroLinesTests.swift
//  RadarMapTests
//
//  Проверка цветов и списка 50 станций Ташкентского метро (MetroLines) и их
//  подключения в слой poi-railway: без дублей меток match и без конфликта с
//  красным цветом камер.
//

import XCTest
@testable import RadarMap

final class MetroLinesTests: XCTestCase {

    func testAllFourLinesRecognizeRuUzAndApostropheVariants() {
        XCTAssertEqual(MetroLines.line(forStation: "Чиланзар"), .chilonzor)
        XCTAssertEqual(MetroLines.line(forStation: "O'zgarish"), .chilonzor)
        XCTAssertEqual(MetroLines.line(forStation: "Oʻzgarish"), .chilonzor)
        XCTAssertEqual(MetroLines.line(forStation: "Буюк Ипак Йўли"), .chilonzor)

        XCTAssertEqual(MetroLines.line(forStation: "Чорсу"), .ozbekiston)
        XCTAssertEqual(MetroLines.line(forStation: "Gʻofur Gʻulom"), .ozbekiston)
        XCTAssertEqual(MetroLines.line(forStation: "Дустлик"), .ozbekiston)

        XCTAssertEqual(MetroLines.line(forStation: "Юнусабад"), .yunusobod)
        XCTAssertEqual(MetroLines.line(forStation: "Минг Ўрик"), .yunusobod)
        XCTAssertEqual(MetroLines.line(forStation: "Туркистон"), .yunusobod)

        XCTAssertEqual(MetroLines.line(forStation: "Куйлюк"), .halqa)
        XCTAssertEqual(MetroLines.line(forStation: "Qoʻyliq"), .halqa)
        XCTAssertEqual(MetroLines.line(forStation: "Кипчак"), .halqa)

        XCTAssertEqual(MetroLines.line(forStation: "метро Пахтакор"), .chilonzor)
        XCTAssertNil(MetroLines.line(forStation: "Неизвестная станция"))
    }

    func testIconMatchHasUniqueLabelsAndFallback() throws {
        let expr = MetroLines.iconMatch
        XCTAssertEqual(expr.first as? String, "match")
        XCTAssertEqual(expr.last as? String, PoiClassIcons.iconName("metro"))
        var labels: [String] = []
        var i = 2
        while i + 1 < expr.count {
            let group = try XCTUnwrap(expr[i] as? [String])
            labels += group
            let icon = try XCTUnwrap(expr[i + 1] as? String)
            XCTAssertTrue(icon.hasPrefix("radar-poi-metro-"))
            i += 2
        }
        XCTAssertEqual(labels.count, Set(labels).count, "метки веток match обязаны быть уникальными")
        XCTAssertGreaterThanOrEqual(labels.count, 100, "все 50 станций в RU/UZ вариантах")
    }

    func testChilonzorBarColorIsDistinctFromCameraRed() {
        let cameraRed: UInt32 = 0xD93025
        for daylight in [true, false] {
            let bar = MetroLines.Line.chilonzor.barRGB(daylight: daylight)
            let de = deltaE76(bar, cameraRed)
            XCTAssertGreaterThanOrEqual(de, 35.0,
                                        "полоса Чиланзарской линии не должна путаться с камерой (daylight=\(daylight), ΔE=\(de))")
        }
    }

    func testPoiRailwayUsesMetroLineMatchOnlyOnRailwayLayer() throws {
        let railway: [String: Any] = [
            "id": "poi-railway", "type": "symbol", "source": "openmaptiles", "source-layer": "poi",
            "layout": ["icon-image": PoiClassIcons.spriteToken, "text-field": ["get", "name"]],
            "paint": ["text-color": "#3a3e45"],
        ]
        let out = PoiClassIcons.withOwnIcons(railway, daylight: true)
        let layout = try XCTUnwrap(out["layout"] as? [String: Any])
        let step = try XCTUnwrap(layout["icon-image"] as? [Any])
        let json = try String(data: JSONSerialization.data(withJSONObject: step), encoding: .utf8) ?? ""
        for line in MetroLines.Line.allCases {
            XCTAssertTrue(json.contains(line.iconName), "poi-railway должен знать \(line.iconName)")
        }
        let regular: [String: Any] = [
            "id": "poi-level-1", "type": "symbol", "source": "openmaptiles", "source-layer": "poi",
            "layout": ["icon-image": PoiClassIcons.spriteToken, "text-field": ["get", "name"]],
            "paint": ["text-color": "#3a3e45"],
        ]
        let outReg = PoiClassIcons.withOwnIcons(regular, daylight: true)
        let regJson = try String(data: JSONSerialization.data(withJSONObject: outReg["layout"] ?? [:]), encoding: .utf8) ?? ""
        XCTAssertFalse(regJson.contains("radar-poi-metro-chilonzor"), "обычный poi-level-1 не раздувается списком метро")
    }

    func testFuelLayerUsesDistinctFuelCngLpgChargingIcons() throws {
        let fuel: [String: Any] = ["id": "radar-poi-fuel", "layout": ["icon-image": "fuel_11", "text-field": "x"]]
        let out = EngineModernStyle.ownPlaceIcons(fuel)
        let layout = try XCTUnwrap(out["layout"] as? [String: Any])
        let expr = try XCTUnwrap(layout["icon-image"] as? [Any])
        XCTAssertEqual(expr.first as? String, "case")
        XCTAssertEqual(expr.last as? String, PoiClassIcons.iconName("fuel"))
        let json = try String(data: JSONSerialization.data(withJSONObject: expr), encoding: .utf8) ?? ""
        for kind in ["cng", "lpg", "charging", "fuel"] {
            let name = PoiClassIcons.iconName(kind)
            XCTAssertTrue(json.contains(name), "выражение АЗС должно содержать \(name)")
            XCTAssertTrue(PoiClassIcons.imageNames.contains(name), "\(name) должен рисоваться в наборе")
        }
    }

    private func deltaE76(_ a: UInt32, _ b: UInt32) -> Double {
        let la = lab(a), lb = lab(b)
        let dl = la.0 - lb.0, da = la.1 - lb.1, db = la.2 - lb.2
        return (dl * dl + da * da + db * db).squareRoot()
    }

    private func lab(_ hex: UInt32) -> (Double, Double, Double) {
        func lin(_ c: Double) -> Double { c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4) }
        let r = lin(Double((hex >> 16) & 0xFF) / 255.0)
        let g = lin(Double((hex >> 8) & 0xFF) / 255.0)
        let b = lin(Double(hex & 0xFF) / 255.0)
        let x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047
        let y = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 1.00000
        let z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883
        func f(_ t: Double) -> Double { t > 0.008856 ? cbrt(t) : 7.787 * t + 16.0 / 116.0 }
        return (116.0 * f(y) - 16.0, 500.0 * (f(x) - f(y)), 200.0 * (f(y) - f(z)))
    }
}
