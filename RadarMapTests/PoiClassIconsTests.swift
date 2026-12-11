//
//  PoiClassIconsTests.swift
//  RadarMapTests
//
//  Места основы — значки набора стилем Б (этап 5 плана 09.12): лестница по
//  зуму на целых ступенях, словарь классов без фотоаппарата и кинокамеры,
//  подпись цветом группы, ночью плашка и точка ≥ 3:1 к земле и дороге.
//

import UIKit
import XCTest
@testable import RadarMap

final class PoiClassIconsTests: XCTestCase {

    /// Цвета карты стиля 28.A (server/omt/make_style.py, tools/icons/masters/palette.json → map).
    private let nightGround: [String: UInt32] = ["земля": 0x16181C, "дом": 0x24272E, "дорога": 0x40454F,
                                                 "асфальт": 0x30343C]
    private let dayGround: [String: UInt32] = ["земля": 0xF2F3F5, "дом": 0xE4E6EA, "дорога": 0xFFFFFF]
    private let cameraGlyphs: Set<String> = ["camera", "post", "accident", "other", "tripod", "mobileRadar", "question"]

    private func poiLayer(_ id: String) -> [String: Any] {
        ["id": id, "type": "symbol", "source": "openmaptiles", "source-layer": "poi",
         "layout": ["icon-image": PoiClassIcons.spriteToken, "text-field": ["get", "name"]],
         "paint": ["text-color": ["match", ["get", "class"], ["cafe"], "#f0a24f", "#e6e9ee"]]]
    }

    /// Все строки выражения (метки и значения) — плоско.
    private func strings(_ value: Any) -> [String] {
        if let s = value as? String { return [s] }
        if let a = value as? [Any] { return a.flatMap(strings) }
        return []
    }

    /// Значение ветки match для класса.
    private func output(of match: [Any], for kind: String) -> Any? {
        var i = 2
        while i + 1 < match.count {
            if (match[i] as? String) == kind || (match[i] as? [String])?.contains(kind) == true { return match[i + 1] }
            i += 2
        }
        return match.last
    }

    func testEveryPlaceRowGetsTheLadder() throws {
        for id in MapDetailLayers.placeRows + MapDetailLayers.orientation {
            let base = try XCTUnwrap(PoiClassIcons.ladderBase(id), id)
            let out = PoiClassIcons.withOwnIcons(poiLayer(id), daylight: false)
            XCTAssertEqual(out["id"] as? String, id, "id слоя прежний: на нём «Места» и ряды машины")
            let layout = try XCTUnwrap(out["layout"] as? [String: Any])
            // icon-image: до b+1 пусто (точек нет), значок с b+1 — ступень на целом зуме.
            let image = try XCTUnwrap(layout["icon-image"] as? [Any], id)
            XCTAssertEqual(image.first as? String, "step")
            XCTAssertEqual(image[3] as? Double, Double(base + 1))
            XCTAssertEqual((image[3] as? Double).map { $0.rounded() == $0 }, true, "ступень icon-image — целый зум")
            let icons = try XCTUnwrap(image[4] as? [Any])
            XCTAssertEqual(image[2] as? String, "", "\(id): ниже значка места нет — ни точки, ни значка")
            if PoiClassIcons.labelsFromMinZoom.contains(id) {
                XCTAssertNil(out["minzoom"], "\(id): подпись вокзалов с зума слоя")
            } else {
                XCTAssertEqual(out["minzoom"] as? Double, Double(base + 1), "\(id): слой ниже значка пуст")
            }
            XCTAssertEqual(output(of: icons, for: "restaurant") as? String, PoiClassIcons.iconName("food"))
            // Плашка 18 pt на первой ступени, 22 pt со второй (у ориентиров — в своём масштабе).
            let scale = PoiClassIcons.ladderScale(id)
            let size = try XCTUnwrap(layout["icon-size"] as? [Any])
            XCTAssertEqual(size.first as? String, "interpolate")
            XCTAssertEqual(size[3] as? Double, Double(base + 1))
            XCTAssertEqual(try XCTUnwrap(size[4] as? Double) * 22, 18 * scale, accuracy: 0.01)
            XCTAssertEqual(size[5] as? Double, Double(base + 2))
            XCTAssertEqual(try XCTUnwrap(size[6] as? Double), scale, accuracy: 1e-9)
            // Подпись — только со второй ступени, и не вытесняет значок; у
            // вокзалов и метро — с прежнего зума слоя.
            let text = try XCTUnwrap(layout["text-field"] as? [Any])
            if PoiClassIcons.labelsFromMinZoom.contains(id) {
                XCTAssertEqual(text.first as? String, "get", "\(id): подпись с прежнего зума")
            } else {
                XCTAssertEqual(text.first as? String, "step")
                XCTAssertEqual(text[2] as? String, "")
                XCTAssertEqual(text[3] as? Double, Double(base + 2))
            }
            XCTAssertEqual(layout["text-optional"] as? Bool, true)
            XCTAssertEqual(layout["icon-padding"] as? Int, 0)
        }
    }

    /// Ни один класс не рисуется глифом камеры: фотоаппарат «attraction_11» и
    /// кинокамера «cinema_11» на карте про камеры читались камерой.
    func testNoPlaceLooksLikeACamera() throws {
        for (kind, icon) in PoiClassIcons.classIcons {
            let set = try XCTUnwrap(IconPaths.icons[icon], "\(kind): значка «\(icon)» нет в наборе")
            XCTAssertFalse(cameraGlyphs.contains(set.glyph), "\(kind) рисуется глифом камеры «\(set.glyph)»")
            XCTAssertNotEqual(set.role, "cam_alert", kind)
            XCTAssertNotNil(PoiClassIcons.Group(rawValue: set.role), "\(kind): роль «\(set.role)» не группа места")
        }
        XCTAssertEqual(IconPaths.icons[PoiClassIcons.classIcons["attraction"] ?? ""]?.glyph, "star")
        XCTAssertEqual(IconPaths.icons[PoiClassIcons.classIcons["cinema"] ?? ""]?.glyph, "popcorn")
        XCTAssertEqual(IconPaths.icons[PoiClassIcons.classIcons["museum"] ?? ""]?.glyph, "star")
        XCTAssertEqual(IconPaths.icons[PoiClassIcons.classIcons["airport"] ?? ""]?.glyph, "plane")
        // Щит полиции на графите читался камерой-постом: у знаков-эмблем не графит.
        let graphite: Set<String> = ["auto", "other"]
        for (kind, icon) in PoiClassIcons.classIcons where IconPaths.icons[icon]?.glyph == "shield" {
            let role = try XCTUnwrap(IconPaths.icons[icon]?.role)
            XCTAssertFalse(graphite.contains(role), "\(kind): щит на графите")
            for daylight in [true, false] {
                let colours = try XCTUnwrap(IconPaths.roles[role])
                let fill = daylight ? colours.day.fill : colours.night.fill
                XCTAssertNotEqual(fill, CameraGlyph.post.fillRGB, "\(kind): цвет поста ДПС")
                for camera in ["cam_dot", "cam_calm", "cam_calm_kind", "cam_path"] {
                    let cam = try XCTUnwrap(IconPaths.roles[camera])
                    XCTAssertNotEqual(fill, daylight ? cam.day.fill : cam.night.fill, "\(kind): цвет камеры \(camera)")
                }
            }
        }
    }

    /// Классы со значком «{class}_11» в спрайте выпуска (server/omt/sprite/base.json
    /// без фигур и вершин; сверку с самим спрайтом держит tools/icons/test_sprite_cover.py).
    private let spriteClasses = [
        "airfield", "airport", "alcohol_shop", "amusement_park", "aquarium", "art_gallery", "attraction", "bakery",
        "bank", "bar", "beer", "bicycle", "bicycle_rental", "bus", "cafe", "campsite", "car", "castle", "cemetery",
        "cinema", "clothing_store", "college", "dentist", "doctor", "dog_park", "drinking_water", "embassy",
        "entrance", "fast_food", "ferry_terminal", "fire_station", "fuel", "garden", "golf", "grocery", "harbor",
        "heliport", "hospital", "ice_cream", "information", "laundry", "library", "lodging", "monument", "museum",
        "music", "park", "pharmacy", "picnic_site", "pitch", "place_of_worship", "playground", "police", "post",
        "prison", "rail_light", "rail_metro", "railway", "religious_christian", "religious_jewish",
        "religious_muslim", "restaurant", "school", "shop", "stadium", "suitcase", "swimming", "theatre", "toilet",
        "town_hall", "veterinary", "zoo",
    ]

    /// Место со значком в старом спрайте не теряет значок: у каждого — значок
    /// набора (фотоаппарат и кинокамера заменены звездой и попкорном).
    func testEverySpriteClassKeepsAnIcon() throws {
        for kind in spriteClasses {
            let icon = try XCTUnwrap(PoiClassIcons.classIcons[kind], "\(kind): был значок в спрайте, нет в наборе")
            XCTAssertNotNil(IconPaths.icons[icon], "\(kind) → \(icon): значка нет в IconPaths")
        }
    }

    /// Станция метро в OMT — class railway, subclass subway: «М», а не поезд.
    func testMetroBySubclass() throws {
        let match = PoiClassIcons.iconMatch
        let inner = try XCTUnwrap(output(of: match, for: "railway") as? [Any])
        XCTAssertEqual((inner[1] as? [Any])?.last as? String, "subclass")
        XCTAssertEqual(output(of: inner, for: "subway") as? String, PoiClassIcons.iconName("metro"))
        XCTAssertEqual(inner.last as? String, PoiClassIcons.iconName("railway"))
        XCTAssertTrue(PoiClassIcons.icons.contains("metro"))
        // Вход в метро — та же «М», прочие входы — своим значком.
        let entrance = try XCTUnwrap(output(of: match, for: "entrance") as? [Any])
        XCTAssertEqual(output(of: entrance, for: "subway_entrance") as? String, PoiClassIcons.iconName("metro"))
        XCTAssertEqual(entrance.last as? String, PoiClassIcons.iconName("entrance"))
    }

    /// Базар (OMT: class grocery, subclass marketplace) — значком базара и
    /// подписью его цвета; прочая бакалея — тележкой и цветом магазинов.
    func testBazaarBySubclassInIconAndLabel() throws {
        let icon = try XCTUnwrap(output(of: PoiClassIcons.iconMatch, for: "grocery") as? [Any])
        XCTAssertEqual(output(of: icon, for: "marketplace") as? String, PoiClassIcons.iconName("bazaar"))
        XCTAssertEqual(icon.last as? String, PoiClassIcons.iconName("supermarket"))
        for daylight in [true, false] {
            let label = try XCTUnwrap(output(of: PoiClassIcons.labelMatch(daylight: daylight, fallback: "#000000"),
                                             for: "grocery") as? [Any])
            XCTAssertEqual(output(of: label, for: "marketplace") as? String,
                           PoiClassIcons.hex(PoiClassIcons.group(ofIcon: "bazaar"), daylight: daylight))
            XCTAssertEqual(label.last as? String, PoiClassIcons.hex(.shop, daylight: daylight))
        }
    }

    /// Ориентир просит подпись обязательной (make_style, «text-optional»: false) —
    /// лестница это не затирает; у остальных рядов подпись по-прежнему необязательна.
    func testLandmarkKeepsItsRequiredLabel() throws {
        var layer = poiLayer("poi-landmark")
        var layout = try XCTUnwrap(layer["layout"] as? [String: Any])
        layout["text-optional"] = false
        layer["layout"] = layout
        let out = try XCTUnwrap(PoiClassIcons.withOwnIcons(layer)["layout"] as? [String: Any])
        XCTAssertEqual(out["text-optional"] as? Bool, false)
        let row = try XCTUnwrap(PoiClassIcons.withOwnIcons(poiLayer("poi-level-1"))["layout"] as? [String: Any])
        XCTAssertEqual(row["text-optional"] as? Bool, true)
        XCTAssertGreaterThan(PoiClassIcons.ladderScale("poi-landmark"), 1, "ориентир крупнее заведения")
        XCTAssertLessThan(PoiClassIcons.ladderScale("poi-metro-entrance"), 1, "вход мельче станции")
    }

    /// Мечеть — только у мусульманских мест: церковь, синагога и места другой
    /// или неизвестной веры получают свои значки (OMT кладёт религию в subclass).
    func testOnlyMuslimPlacesGetAMosque() throws {
        let mosque = PoiClassIcons.iconName("worship")
        XCTAssertEqual(IconPaths.icons["worship"]?.glyph, "worship")
        for kind in ["religious_christian", "religious_jewish", "church", "synagogue", "place_of_worship"] {
            XCTAssertNotEqual(PoiClassIcons.classIcons[kind], "worship", kind)
        }
        XCTAssertEqual(PoiClassIcons.classIcons["religious_muslim"], "worship")
        let inner = try XCTUnwrap(output(of: PoiClassIcons.iconMatch, for: "place_of_worship") as? [Any])
        XCTAssertEqual((inner[1] as? [Any])?.last as? String, "subclass")
        XCTAssertEqual(output(of: inner, for: "muslim") as? String, mosque)
        XCTAssertEqual(output(of: inner, for: "christian") as? String, PoiClassIcons.iconName("church"))
        XCTAssertEqual(output(of: inner, for: "jewish") as? String, PoiClassIcons.iconName("synagogue"))
        for other in ["buddhist", "zoroastrian", "hindu", ""] {
            XCTAssertEqual(output(of: inner, for: other) as? String, PoiClassIcons.iconName("faith"), other)
        }
        for icon in ["church", "synagogue", "faith"] {
            XCTAssertEqual(IconPaths.icons[icon]?.role, "culture", icon)
            XCTAssertTrue(PoiClassIcons.icons.contains(icon), icon)
        }
    }

    /// Разницы стиля машины и «Вождения 3D» несут старый цвет подписей мест —
    /// поверх цвета группы он развёл бы плашку и подпись.
    func testStyleDifferencesKeepTheGroupColour() throws {
        let difference: [String: Any] = ["layers": [
            "poi-level-1": ["text-color": "#7aa5f2", "text-halo-color": "#000000"],
            "poi-railway": ["text-color": "#3a3e45"],
            "highway-name-major": ["text-color": "#ffffff"],
        ]]
        let overrides = try DriveAsphalt.overrides(from: JSONSerialization.data(withJSONObject: difference))
        let kept = Set(overrides.map { "\($0.layer).\($0.property)" })
        XCTAssertEqual(kept, ["poi-level-1.text-halo-color", "highway-name-major.text-color"])
    }

    /// Класс не из словаря — без картинки, одной подписью (как со спрайтом):
    /// безымянные ворота и урны не становятся россыпью точек.
    func testUnknownClassHasNoImage() {
        XCTAssertEqual(PoiClassIcons.iconMatch.last as? String, "")
        XCTAssertNil(PoiClassIcons.classIcons["gate"])
    }

    /// Метки ветвей match уникальны — иначе движок отвергнет весь слой.
    func testMatchLabelsAreUnique() {
        for match in [PoiClassIcons.iconMatch,
                      PoiClassIcons.labelMatch(daylight: true, fallback: "#000000")] {
            var labels: [String] = []
            var i = 2
            while i + 1 < match.count {
                labels += (match[i] as? [String]) ?? [match[i] as? String ?? ""]
                i += 2
            }
            XCTAssertEqual(labels.count, Set(labels).count)
            XCTAssertEqual(labels.count, PoiClassIcons.classIcons.count)
        }
    }

    func testLabelTakesTheGroupColour() throws {
        let out = PoiClassIcons.withOwnIcons(poiLayer("poi-level-1"), daylight: false)
        let colour = try XCTUnwrap((out["paint"] as? [String: Any])?["text-color"] as? [Any])
        XCTAssertEqual(output(of: colour, for: "restaurant") as? String, PoiClassIcons.hex(.food, daylight: false))
        // Ветка магазинов вложена по подклассу (базар — своим цветом); без подкласса — цвет магазинов.
        XCTAssertEqual((output(of: colour, for: "supermarket") as? [Any])?.last as? String,
                       PoiClassIcons.hex(.shop, daylight: false))
        XCTAssertEqual(output(of: colour, for: "pharmacy") as? String, PoiClassIcons.hex(.health, daylight: false))
        XCTAssertEqual(output(of: colour, for: "museum") as? String, PoiClassIcons.hex(.culture, daylight: false))
        XCTAssertEqual(colour.last as? String, "#e6e9ee", "неизвестный класс — прежний цвет подписей")
        // Подпись — текст: ≥ 4,5:1 к земле своей темы.
        for group in PoiClassIcons.Group.allCases {
            XCTAssertGreaterThanOrEqual(contrast(PoiClassIcons.labelRGB(group, daylight: false), nightGround["земля"]!), 4.5,
                                        "\(group) ночью")
            XCTAssertGreaterThanOrEqual(contrast(PoiClassIcons.labelRGB(group, daylight: true), dayGround["земля"]!), 4.5,
                                        "\(group) днём")
        }
    }

    /// Ориентиры машины — значок без лестницы, подпись и отступ как были.
    func testCarLandmarksKeepTheirLabel() throws {
        let landmark = MapDetailLayers.landmarkLayer(poiLayer("poi-level-1"))
        let out = PoiClassIcons.withOwnIcons(landmark, ladder: false)
        let layout = try XCTUnwrap(out["layout"] as? [String: Any])
        XCTAssertEqual((layout["icon-padding"] as? NSNumber)?.doubleValue,
                       Double(AppConfig.carLandmarkPadding), "отступ ориентиров машины не затёрт")
        XCTAssertEqual((layout["icon-image"] as? [Any])?.first as? String, "match")
        XCTAssertEqual((layout["text-field"] as? [Any])?.first as? String, "get")
    }

    func testOtherLayersUntouched() {
        let fuel: [String: Any] = ["id": "radar-poi-fuel", "layout": ["icon-image": "fuel_11"]]
        XCTAssertEqual((PoiClassIcons.withOwnIcons(fuel)["layout"] as? [String: Any])?["icon-image"] as? String,
                       "fuel_11")
        let bare: [String: Any] = ["id": "poi-level-1"]
        XCTAssertNil(PoiClassIcons.withOwnIcons(bare)["layout"])
    }

    /// Свои значки — под своими именами: одноимённые картинки спрайта выпуска
    /// перезаписал бы спрайт, пришедший после стиля.
    func testOwnNames() {
        for name in PoiClassIcons.imageNames {
            XCTAssertTrue(name.hasPrefix("radar-poi-"), name)
            XCTAssertFalse(name.hasSuffix("_11"), name)
            XCTAssertFalse(name.contains("camera"), "значок места не называется камерой")
        }
        for name in strings(PoiClassIcons.iconMatch) where name.hasPrefix("radar-") {
            XCTAssertTrue(PoiClassIcons.imageNames.contains(name), "\(name) в стиле, но не рисуется")
        }
    }

    // MARK: - Контраст (пункт 3 этапа 5)

    /// Ночью плашка места отделена от земли, дома и дороги ≥ 3:1 — заливкой или
    /// кантом (белый 0,42 поверх заливки). Серый глиф Maki давал 1,5:1.
    func testNightPlateStandsOutFromGroundAndRoad() {
        let alpha = IconPaths.Plate.rimAlpha.night
        for group in PoiClassIcons.Group.allCases {
            guard let fill = IconPaths.roles[group.rawValue]?.night.fill else { return XCTFail("\(group)") }
            let rim = blend(0xFFFFFF, alpha, over: fill)
            for (name, ground) in nightGround {
                let best = max(contrast(fill, ground), contrast(rim, ground))
                XCTAssertGreaterThanOrEqual(best, 3, "\(group) ночью к «\(name)»")
            }
            // Точка ночью — светлый тон группы.
            for (name, ground) in nightGround {
                XCTAssertGreaterThanOrEqual(contrast(PoiClassIcons.labelRGB(group, daylight: false), ground), 3,
                                            "точка \(group) ночью к «\(name)»")
            }
        }
    }

    func testDayPlateAndGlyph() {
        for group in PoiClassIcons.Group.allCases {
            guard let role = IconPaths.roles[group.rawValue] else { return XCTFail("\(group)") }
            for (name, ground) in dayGround {
                XCTAssertGreaterThanOrEqual(contrast(role.day.fill, ground), 3, "\(group) днём к «\(name)»")
            }
            XCTAssertGreaterThanOrEqual(contrast(role.day.ink, role.day.fill), 4.5, "глиф \(group) днём")
            XCTAssertGreaterThanOrEqual(contrast(role.night.ink, role.night.fill), 4.5, "глиф \(group) ночью")
        }
    }

    // MARK: - Рисунок

    @MainActor
    func testIconsAreDrawnInStyleB() throws {
        for daylight in [true, false] {
            for icon in PoiClassIcons.icons {
                let image = try XCTUnwrap(PlaceIconArt.icon(icon, daylight: daylight), icon)
                XCTAssertEqual(image.size.width, ceil(22 + 2 * PlaceIconArt.pad), icon)
            }
            let food = try XCTUnwrap(PlaceIconArt.icon("food", daylight: daylight))
            let fill = try XCTUnwrap(IconPaths.roles["food"]).day.fill
            let w = food.size.width, pad = PlaceIconArt.pad
            // Заливка у левого края плашки (глифа там нет).
            let plate = try XCTUnwrap(pixel(food, at: CGPoint(x: pad + 2.5, y: w / 2)))
            XCTAssertEqual(plate.a, 255)
            if daylight {
                XCTAssertLessThanOrEqual(abs(Int(plate.r) - Int(fill >> 16 & 0xFF)), 8)
            }
            // Мягкая тень — под формой: ниже плашки темнее, чем выше.
            let below = try XCTUnwrap(pixel(food, at: CGPoint(x: w / 2, y: w - pad + 1.2)))
            let above = try XCTUnwrap(pixel(food, at: CGPoint(x: w / 2, y: pad - 1.2)))
            XCTAssertGreaterThan(below.a, above.a, "тень не под формой (день=\(daylight))")
        }
        XCTAssertNil(PlaceIconArt.icon("camera-calm", daylight: true), "камеры набор приложению не рисует")
    }

    private func pixel(_ image: UIImage, at point: CGPoint) -> (r: UInt8, g: UInt8, b: UInt8, a: UInt8)? {
        guard let cg = image.cgImage else { return nil }
        let scale = image.scale, w = cg.width, h = cg.height
        var data = [UInt8](repeating: 0, count: w * h * 4)
        guard let context = CGContext(data: &data, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                      space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        context.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        let x = min(w - 1, Int(point.x * scale)), y = min(h - 1, Int(point.y * scale))
        let i = (y * w + x) * 4
        return (data[i], data[i + 1], data[i + 2], data[i + 3])
    }

    private func blend(_ top: UInt32, _ alpha: Double, over bottom: UInt32) -> UInt32 {
        func ch(_ v: UInt32, _ s: UInt32) -> Double { Double(v >> s & 0xFF) }
        func mix(_ s: UInt32) -> UInt32 { UInt32((ch(top, s) * alpha + ch(bottom, s) * (1 - alpha)).rounded()) }
        return mix(16) << 16 | mix(8) << 8 | mix(0)
    }

    private func luminance(_ hex: UInt32) -> Double {
        func channel(_ v: UInt32) -> Double {
            let c = Double(v) / 255
            return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(hex >> 16 & 0xFF) + 0.7152 * channel(hex >> 8 & 0xFF) + 0.0722 * channel(hex & 0xFF)
    }

    private func contrast(_ a: UInt32, _ b: UInt32) -> Double {
        let la = luminance(a), lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
}
