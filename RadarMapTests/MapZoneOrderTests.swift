//
//  MapZoneOrderTests.swift
//  RadarMapTests
//
//  Зона треноги — сразу над полотном дороги, под всей краской на асфальте и
//  под лентой и линией маршрута (план 29.11, 4.4): «зебра» белая, цвет
//  маршрута в зоне тот же, что вне её. Осевая зоны камеры без маршрута
//  (10.12) — над краской и пробками улиц, под стопкой линии.
//

import XCTest
@testable import RadarMap

final class MapZoneOrderTests: XCTestCase {

    private var repo: URL {
        URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
    }

    private func bundledLayerIDs(_ name: String) throws -> [String] {
        let url = repo.appendingPathComponent("RadarMap/Resources/MapStyle/\(name).json")
        let style = try XCTUnwrap(try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        let layers = try XCTUnwrap(style["layers"] as? [[String: Any]])
        return layers.compactMap { $0["id"] as? String }
    }

    /// В стиле бандла зона встаёт над полотном (дороги, перекрёстки,
    /// разделительные) и под каждым слоем краски — «зебра», разметка, стоп-линии.
    func testZoneSitsBetweenAsphaltAndPaintInTheBundledStyle() throws {
        for name in ["map_style_light", "map_style_dark"] {
            let ids = try bundledLayerIDs(name)
            let anchor = try XCTUnwrap(MapZoneOrder.anchor(in: ids), name)
            let at = try XCTUnwrap(ids.firstIndex(of: anchor))
            for surface in ["radar-roads", "radar-roads-case", "radar-junction", "radar-median-strip"] {
                let index = try XCTUnwrap(ids.firstIndex(of: surface), "\(name): \(surface)")
                XCTAssertLessThan(index, at, "\(name): зона под полотном \(surface)")
            }
            for paint in ["radar-crossing", "radar-zebra-base", "radar-zebra", "radar-markings-solid",
                          "radar-markings", "radar-stop-line", "radar-arrows"] {
                let index = try XCTUnwrap(ids.firstIndex(of: paint), "\(name): \(paint)")
                XCTAssertGreaterThanOrEqual(index, at, "\(name): зона над краской \(paint)")
            }
        }
    }

    /// Лента «Вождения 3D», вставленная раньше зоны, всё равно над ней.
    func testZoneGoesUnderAnEarlierRibbon() {
        let ids = ["radar-roads", "drive-ribbon-spine", "drive-ribbon-body", "radar-crossing", "radar-zebra",
                   "traffic", "route-case", "route"]
        XCTAssertEqual(MapZoneOrder.anchor(in: ids, ribbon: ["drive-ribbon-spine", "drive-ribbon-body"]),
                       "drive-ribbon-spine")
        XCTAssertEqual(MapZoneOrder.anchor(in: ids), "radar-crossing")
    }

    /// Краска выше линии маршрута (стрелки полос подняты над ней) якорем не
    /// становится: зона легла бы поверх маршрута.
    func testPaintAboveTheRouteIsNoAnchor() {
        XCTAssertEqual(MapZoneOrder.anchor(in: ["radar-roads", "traffic", "route-case", "route", "radar-arrows"]),
                       "traffic")
        XCTAssertEqual(MapZoneOrder.anchor(in: ["radar-roads", "radar-zebra", "traffic", "route", "radar-arrows"]),
                       "radar-zebra")
    }

    /// Осевая зоны камеры без маршрута (10.12) — над полотном, разметкой и
    /// пробками улиц, под всей стопкой линии маршрута.
    func testCameraAxisSitsOverPaintAndStreetTrafficUnderTheRoute() {
        let ids = ["radar-roads", "radar-zebra", "traffic-case", "traffic", "traffic-arrows", "route-traveled",
                   "route-glow", "route-case", "route"]
        XCTAssertEqual(MapZoneOrder.cameraAxisAnchor(in: ids), "route-traveled")
        XCTAssertEqual(MapZoneOrder.cameraAxisAnchor(in: ["water", "road", "radar-zebra"]), "radar-zebra")
        XCTAssertEqual(MapZoneOrder.cameraAxisAnchor(in: ["water", "road", "traffic"]), "traffic")
    }

    /// В собранных стилях (новый и шаблонный) осевая встаёт под пройденное:
    /// над разметкой и пробками улиц, под линией маршрута и зонами на ней.
    func testCameraAxisInTheBuiltStylesIsUnderTheRouteStack() throws {
        for daylight in [true, false] {
            let text = EngineMapStyle.json(daylight: daylight, base: AppConfig.syncBaseURL)
            let style = try XCTUnwrap(try JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any])
            let ids = try XCTUnwrap(style["layers"] as? [[String: Any]]).compactMap { $0["id"] as? String }
            let anchor = try XCTUnwrap(MapZoneOrder.cameraAxisAnchor(in: ids))
            XCTAssertEqual(anchor, "route-traveled")
            let at = try XCTUnwrap(ids.firstIndex(of: anchor))
            for id in ["traffic", "traffic-arrows"] {
                XCTAssertLessThan(try XCTUnwrap(ids.firstIndex(of: id)), at, id)
            }
            for id in ["route", EngineMapStyle.routeZoneLayers.target] {
                XCTAssertGreaterThan(try XCTUnwrap(ids.firstIndex(of: id)), at, id)
            }
        }
    }

    /// Стиль без нашей разметки (шаблон выпуска) — прежнее место под линией.
    func testWithoutOurPaintTheOldAnchorStays() {
        XCTAssertEqual(MapZoneOrder.anchor(in: ["water", "road", "traffic", "route-case"]), "traffic")
        XCTAssertEqual(MapZoneOrder.anchor(in: ["water", "route-traveled", "route-case"]), "route-traveled")
        XCTAssertNil(MapZoneOrder.anchor(in: ["water", "road"]))
    }
}
