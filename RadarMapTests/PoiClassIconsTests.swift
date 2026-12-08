//
//  PoiClassIconsTests.swift
//  RadarMapTests
//
//  Фотоаппарат и кинокамера Maki («attraction_11», «cinema_11») на карте камер
//  читались камерой: такие классы рисуются своими значками «radar-*», остальные
//  места — как были.
//

import XCTest
@testable import RadarMap

final class PoiClassIconsTests: XCTestCase {

    private func poiLayer(_ id: String) -> [String: Any] {
        ["id": id, "type": "symbol", "source": "openmaptiles", "source-layer": "poi",
         "layout": ["icon-image": PoiClassIcons.spriteToken, "text-field": ["get", "name"]]]
    }

    func testAttractionGetsOwnIconOthersKeepTheSprite() throws {
        for id in MapDetailLayers.placeRows {
            let out = PoiClassIcons.withOwnIcons(poiLayer(id))
            XCTAssertEqual(out["id"] as? String, id, "id слоя прежний: на нём «Места» и ряды машины")
            let layout = try XCTUnwrap(out["layout"] as? [String: Any])
            let image = try XCTUnwrap(layout["icon-image"] as? [Any], id)
            XCTAssertEqual(image.first as? String, "match")
            XCTAssertEqual(image.count, 3 + 2 * PoiClassIcons.own.count, "свои классы и запасной вариант")
            for (kind, name) in [("attraction", PoiClassIcons.attraction), ("cinema", PoiClassIcons.cinema)] {
                let at = try XCTUnwrap(image.firstIndex { $0 as? String == kind }, "\(id): \(kind) не подменён")
                XCTAssertEqual(image[at + 1] as? String, name)
            }
            // Запасной — прежний значок спрайта по классу.
            let fallback = try XCTUnwrap(image.last as? [Any])
            XCTAssertEqual(fallback.first as? String, "concat")
            XCTAssertEqual(fallback.last as? String, "_11")
            XCTAssertNotNil(layout["text-field"], "подпись не трогаем")
        }
    }

    /// Свои значки — под своими именами: одноимённые картинки спрайта выпуска
    /// перезаписал бы спрайт, пришедший после стиля.
    func testOwnIconsUseOwnNames() {
        for (kind, name) in PoiClassIcons.own {
            XCTAssertTrue(name.hasPrefix("radar-"), name)
            XCTAssertNotEqual(name, kind + "_11")
            XCTAssertFalse(name.contains("camera"), "значок места не называется камерой")
        }
    }

    func testOtherLayersUntouched() {
        let fuel: [String: Any] = ["id": "radar-poi-fuel", "layout": ["icon-image": "fuel_11"]]
        XCTAssertEqual((PoiClassIcons.withOwnIcons(fuel)["layout"] as? [String: Any])?["icon-image"] as? String,
                       "fuel_11")
        let bare: [String: Any] = ["id": "poi-level-1"]
        XCTAssertNil(PoiClassIcons.withOwnIcons(bare)["layout"])
    }
}
