//
//  EngineRouteStyleTests.swift
//  RadarMapTests
//
//  Линия маршрута «богаче» (25.D, 21.10): кайма, сплошное тело без белой
//  середины (09.12), живые пробки на линии, стрелки направления, пройденное
//  бледнее — в обоих
//  стилях, в обеих темах; зоны замера камер красной жилой на линии (10.12);
//  не тоньше 6 точек ни на каком масштабе (в машине
//  на отъезде линия терялась); камеры остаются поверх. И спокойные камеры на
//  виде района — тише, но не исчезают.
//

import Foundation
import Testing

@testable import RadarMap

@Suite("Линия маршрута и спокойные камеры")
struct EngineRouteStyleTests {

    private let order = ["traffic-case", "traffic", "traffic-arrows", "route-traveled", "route-glow", "route-near-glow", "route-case", "route-near-case", "route", "route-near",
                         "route-traffic", "route-maneuver", "route-near-maneuver",
                         "route-zone", "route-near-zone", "route-zone-target", "route-near-zone-target", "route-arrows"]

    private func layers(daylight: Bool) -> [[String: Any]] {
        let text = EngineMapStyle.json(daylight: daylight, base: URL(string: "https://radarmap.uz/radarmap")!)
        let object = (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any]
        return object?["layers"] as? [[String: Any]] ?? []
    }

    private func layer(_ id: String, _ all: [[String: Any]]) -> [String: Any]? {
        all.first { $0["id"] as? String == id }
    }

    /// Значения ступеней interpolate по zoom: [z, v, z, v, …] после третьего элемента.
    private func stops(_ expression: Any?) -> [(Double, Double)] {
        guard let list = expression as? [Any], list.count > 3 else { return [] }
        let rest = Array(list.dropFirst(3))
        return stride(from: 0, to: rest.count - 1, by: 2).compactMap { i in
            guard let z = rest[i] as? Double ?? (rest[i] as? Int).map(Double.init),
                  let v = rest[i + 1] as? Double ?? (rest[i + 1] as? Int).map(Double.init) else { return nil }
            return (z, v)
        }
    }

    @Test("Слои линии — в своём порядке и под камерами", arguments: [true, false])
    func layerOrder(daylight: Bool) throws {
        let all = layers(daylight: daylight)
        let ids = all.compactMap { $0["id"] as? String }
        let positions = try order.map { try #require(ids.firstIndex(of: $0), "нет слоя \($0)") }
        #expect(positions == positions.sorted(), "порядок слоёв маршрута: \(positions)")
        let camera = try #require(ids.firstIndex(of: "camera-dot"))
        #expect(positions.allSatisfy { $0 < camera }, "линия легла поверх камер")
    }

    @Test("Линия не тоньше 6 точек ни на каком масштабе", arguments: [true, false])
    func widthFloor(daylight: Bool) {
        let all = layers(daylight: daylight)
        for id in ["route", "route-traffic", "route-traveled"] {
            let width = stops((layer(id, all)?["paint"] as? [String: Any])?["line-width"])
            #expect(!width.isEmpty, "\(id): ширина не ступенями")
            #expect(width.allSatisfy { $0.1 >= 6 }, "\(id): тоньше 6 точек — \(width)")
            #expect(width.first?.0 ?? 99 <= 11, "\(id): ступени должны начинаться с вида района")
        }
        let body = stops((layer("route", all)?["paint"] as? [String: Any])?["line-width"])
        let rim = stops((layer("route-case", all)?["paint"] as? [String: Any])?["line-width"])
        for ((_, b), (_, r)) in zip(body, rim) {
            #expect(r > b, "кайма шире тела")
        }
    }

    @Test("Цвета линии — из RouteColors, по теме", arguments: [true, false])
    func coloursFromRouteColors(daylight: Bool) {
        let all = layers(daylight: daylight)
        func colour(_ id: String) -> String? { (layer(id, all)?["paint"] as? [String: Any])?["line-color"] as? String }
        #expect(colour("route") == RouteColors.pick(RouteColors.body, daylight: daylight))
        #expect(colour("route-case") == RouteColors.pick(RouteColors.casing, daylight: daylight))
        #expect(colour("route-traveled") == RouteColors.pick(RouteColors.traveled, daylight: daylight))
        // На линии — только «медленно» и «стоим»: свободно оставляет её синей.
        let traffic = (layer("route-traffic", all)?["paint"] as? [String: Any])?["line-color"] as? [Any]
        let text = String(describing: traffic ?? [])
        #expect(text.contains(RouteColors.pick(RouteColors.jam, daylight: daylight)))
        #expect(text.contains(RouteColors.pick(RouteColors.slow, daylight: daylight)))
        #expect(!text.contains(RouteColors.pick(RouteColors.free, daylight: daylight)))
        // «Обычно в этот час» на линию не идёт (09.12): ни признака, ни бледных цветов.
        #expect(!text.contains("usual"))
        #expect(!text.contains(RouteColors.pick(TrafficPalette.usual(RouteColors.jam), daylight: daylight)))
        #expect(!text.contains(RouteColors.pick(TrafficPalette.usual(RouteColors.slow), daylight: daylight)))
    }

    @Test("Белой середины у линии нет — ни у остатка, ни у окна", arguments: [true, false])
    func noWhiteCore(daylight: Bool) {
        let ids = layers(daylight: daylight).compactMap { $0["id"] as? String }
        #expect(!ids.contains { $0.hasPrefix("route") && $0.hasSuffix("core") }, "\(ids.filter { $0.hasSuffix("core") })")
    }

    @Test("Стрелки — точками на линии, вне раскладки; позади среза скрыты фильтром")
    func arrowsAlongTheLine() throws {
        let arrows = try #require(layer("route-arrows", layers(daylight: true)))
        let layout = try #require(arrows["layout"] as? [String: Any])
        #expect(arrows["source"] as? String == EngineMapStyle.routeArrowsSource)
        #expect(layout["symbol-placement"] == nil, "точки с местом на линии, не раскладка по линии")
        #expect(String(describing: arrows["filter"] ?? "").contains("a"), "фильтр по месту на линии")
        #expect(layout["icon-image"] as? String == EngineMapStyle.routeArrowImage(daylight: true))
        #expect(layout["icon-ignore-placement"] as? Bool == true)
        #expect(layout["icon-allow-overlap"] as? Bool == true)
        #expect(layout["icon-rotation-alignment"] as? String == "map")
        #expect(String(describing: layout["icon-rotate"] ?? "").contains("b"))
    }

    @Test("Окно у машины: краска по line-progress на источнике с lineMetrics, ширина — как у пары", arguments: [true, false])
    func nearWindowLayers(daylight: Bool) throws {
        let text = EngineMapStyle.json(daylight: daylight, base: URL(string: "https://radarmap.uz/radarmap")!)
        let object = try #require(JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any])
        let sources = try #require(object["sources"] as? [String: Any])
        let near = try #require(sources[EngineMapStyle.routeNearSource] as? [String: Any])
        #expect(near["lineMetrics"] as? Bool == true, "без lineMetrics движок не рисует line-gradient")
        #expect(EngineModernStyle.liveSources.contains(EngineMapStyle.routeNearSource))
        #expect(EngineModernStyle.liveSources.contains(EngineMapStyle.routeArrowsSource))
        let all = layers(daylight: daylight)
        let ids = EngineMapStyle.routeNearLayers
        for (id, pair) in [(ids.glow, "route-glow"), (ids.casing, "route-case"), (ids.body, "route"),
                           (ids.maneuver, "route-maneuver")] {
            let paint = try #require(layer(id, all)?["paint"] as? [String: Any])
            #expect(layer(id, all)?["source"] as? String == EngineMapStyle.routeNearSource)
            #expect(String(describing: paint["line-gradient"] ?? "").contains("line-progress"))
            let twin = layer(pair, all)?["paint"] as? [String: Any]
            #expect(String(describing: paint["line-width"] ?? "") == String(describing: twin?["line-width"] ?? "-"),
                    "\(id): ширина не как у \(pair) — стык окна и остатка был бы ступенькой")
        }
    }

    @Test("Зоны камер — жила на линии: уже тела, цель шире и плотнее, с z15, торец плоский", arguments: [true, false])
    func cameraZonesOnTheLine(daylight: Bool) throws {
        let all = layers(daylight: daylight)
        let ids = EngineMapStyle.routeZoneLayers
        #expect(EngineModernStyle.liveSources.contains(EngineMapStyle.routeZoneSource))
        let body = stops((layer("route", all)?["paint"] as? [String: Any])?["line-width"])
        let red = String(format: "#%06x", CameraZone.Colors.pick(daylight: daylight).hex)
        for (far, near, target) in [(ids.other, ids.nearOther, false), (ids.target, ids.nearTarget, true)] {
            let farLayer = try #require(layer(far, all))
            let nearLayer = try #require(layer(near, all))
            #expect(farLayer["source"] as? String == EngineMapStyle.routeZoneSource)
            #expect(nearLayer["source"] as? String == EngineMapStyle.routeNearSource)
            #expect(String(describing: farLayer["filter"] ?? "").contains("t"), "\(far): по признаку цели")
            for item in [farLayer, nearLayer] {
                #expect(item["minzoom"] as? Double == AppConfig.cameraZoneMinZoom)
                #expect((item["layout"] as? [String: Any])?["line-cap"] as? String == "butt", "жила кончается под значком")
            }
            let paint = try #require(farLayer["paint"] as? [String: Any])
            #expect(paint["line-color"] as? String == red)
            #expect(paint["line-opacity"] as? Double == CameraZone.RouteLook.opacity(target: target))
            let nearPaint = try #require(nearLayer["paint"] as? [String: Any])
            #expect(String(describing: nearPaint["line-gradient"] ?? "").contains("line-progress"))
            let width = stops(paint["line-width"])
            #expect(String(describing: nearPaint["line-width"] ?? "") == String(describing: paint["line-width"] ?? "-"),
                    "\(near): ширина как у остатка — стык без ступеньки")
            #expect(width.count == body.count)
            for ((z, w), (_, b)) in zip(width, body) {
                #expect(abs(w - b * CameraZone.RouteLook.widthShare(target: target)) < 1e-9, "\(far) z\(z)")
                #expect(w < b, "\(far): уже тела на z\(z)")
            }
        }
    }

    @Test("Источник пробок на линии есть в обоих стилях")
    func routeTrafficSource() {
        #expect(EngineModernStyle.liveSources.contains("route-traffic"))
        let text = EngineMapStyle.json(daylight: true, base: URL(string: "https://radarmap.uz/radarmap")!)
        #expect(text.contains("\"route-traffic\""))
    }

    @Test("Камера из базы на виде района — яркая: непрозрачная, с кантом, на пути крупнее")
    func overviewDotIsBright() throws {
        let dot = try #require(layer("camera-dot", layers(daylight: false)))
        let paint = try #require(dot["paint"] as? [String: Any])
        func json(_ value: Any) -> String {
            let data = try? JSONSerialization.data(withJSONObject: ["v": value], options: [.sortedKeys])
            return data.flatMap { String(data: $0, encoding: .utf8) } ?? ""
        }
        #expect(json(paint["circle-opacity"] as Any) == json(CameraMarkerZoom.dotOpacity()))
        #expect(json(paint["circle-stroke-width"] as Any) == json(CameraMarkerZoom.dotStroke()))
        #expect(paint["circle-stroke-color"] as? String == "#FFFFFF")
        for atSeam in [false, true] {
            let calm = CameraMarkerZoom.dot(calm: true, alert: false, atSeam: atSeam)
            let path = CameraMarkerZoom.dot(calm: false, alert: false, atSeam: atSeam)
            let alert = CameraMarkerZoom.dot(calm: false, alert: true, atSeam: atSeam)
            #expect(calm.opacity == 1 && path.opacity == 1 && alert.opacity == 1, "не полупрозрачная")
            #expect(calm.stroke > 0, "кант держит цветную точку на тёмном асфальте")
            #expect(path.radius + path.stroke > calm.radius + calm.stroke, "на пути крупнее")
            #expect(alert.stroke == 3, "тревога — прежнее кольцо")
        }
    }

    @Test("Под значками — только галочка своей камеры вне пути; «?» и прочие пометки — поверх")
    func calmBadgesLieUnderTheIcons() throws {
        let all = layers(daylight: true)
        let ids = all.compactMap { $0["id"] as? String }
        let calm = try #require(ids.firstIndex(of: CameraMarkerLook.badgeLayer(tier: .calm)))
        let icons = try #require(ids.firstIndex(of: "camera-icons"))
        let top = try #require(ids.firstIndex(of: CameraMarkerLook.badgeLayer(tier: .path)))
        #expect(calm < icons && icons < top)
        #expect(Set(CameraMarkerLook.badgeLayers) == [ids[calm], ids[top]])
        let lower = "\(all[calm]["filter"] ?? "")", upper = "\(all[top]["filter"] ?? "")"
        #expect(lower.contains("calm") && lower.contains(CameraMarkerLook.ownBadge), "нижний — галочка вне пути: \(lower)")
        #expect(!lower.contains(CameraMarkerLook.ghostBadge), "«?» не уходит под ромб: \(lower)")
        #expect(upper.contains(CameraMarkerLook.ownBadge) && upper.contains("!"), "верхний — всё, кроме нижнего: \(upper)")
    }

    @Test("Ореол тревоги и плотность призрака — из CameraMarkerLook")
    func haloAndGhostOpacityComeFromTheLook() throws {
        let all = layers(daylight: true)
        let halo = try #require(layer("camera-halo-pin", all)?["paint"] as? [String: Any])
        #expect(halo["circle-opacity"] as? Double == CameraMarkerLook.haloOpacity)
        let icons = try #require(layer("camera-icons", all)?["paint"] as? [String: Any])
        let opacity = try #require(icons["icon-opacity"] as? [Any])
        #expect(opacity[2] as? Double == CameraMarkerLook.ghostOpacity)
    }

    // MARK: - Спокойные пробки в 3D (70: зелёные и оранжевые ленты со стрелками поверх разметки)

    @Test("В 3D вблизи гаснут «обычно» и «свободно», заторы остаются", arguments: [true, false])
    func quietTrafficHidesCalmLines(daylight: Bool) throws {
        let quiet = EngineMapStyle.trafficLayers(daylight: daylight, quiet: true)
        let line = try #require(layer("traffic", quiet)?["paint"] as? [String: Any])
        let opacity = try #require(line["line-opacity"] as? [Any])
        #expect(opacity[3] as? Double == EngineMapStyle.trafficQuietZooms.from)
        #expect(opacity[5] as? Double == EngineMapStyle.trafficQuietZooms.to)
        let close = try #require(opacity[6] as? [Any])
        let calm = "\(close[1])"
        #expect(calm.contains("src") && calm.contains("level"), "условие спокойной линии: \(calm)")
        #expect((close[2] as? Int ?? (close[2] as? Double).map(Int.init)) == 0, "спокойная вблизи — прозрачна")
        #expect((close[3] as? Int ?? (close[3] as? Double).map(Int.init)) == 1, "затор вблизи — виден")
        let chevrons = "\(try #require(layer("traffic-arrows", quiet)?["paint"] as? [String: Any]))"
        #expect(chevrons.contains("level"), "стрелки спокойных линий погашены")
    }

    @Test("Вне 3D пробки как были", arguments: [true, false])
    func normalTrafficUnchanged(daylight: Bool) throws {
        let line = try #require(layer("traffic", EngineMapStyle.trafficLayers(daylight: daylight))?["paint"] as? [String: Any])
        #expect(line["line-opacity"] == nil)
    }

    @Test("Пунктир к началу линии — под линией и в списке источников")
    func connectorLayer() throws {
        let ids = layers(daylight: true).compactMap { $0["id"] as? String }
        let connector = try #require(ids.firstIndex(of: "route-connector"))
        let body = try #require(ids.firstIndex(of: "route"))
        #expect(connector < body)
        #expect(EngineModernStyle.liveSources.contains("route-connector"))
    }
}
