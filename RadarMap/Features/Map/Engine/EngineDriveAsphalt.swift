//
//  EngineDriveAsphalt.swift
//  RadarMap
//
//  Асфальт поездки на живом стиле (29.B): разница `map_drive_<тема>.json`
//  кладётся свойствами слоёв на старте поездки и снимается на остановке —
//  стиль не перезагружается. Прежние значения запоминаются при первой
//  правке и возвращаются как были. Тут же — тема линии маршрута: в поездке
//  её постоянные слои (остаток линии, кайма, пройденное, середина, стрелки)
//  берут ночной набор и днём (DriveAsphalt.routeDaylight); с 33H3 — и слой
//  пробок на улицах. Экран машины и плитка (40J) кладут вместо разницы
//  поездки разницу машины (CarMapStyle) — тем же путём.
//
//  Пишется только на смене режима или стиля — на тике ничего.
//

#if canImport(MapLibre)
import MapLibre
import UIKit
import os

@MainActor
final class EngineDriveAsphalt {

    /// Разобранная разница: правки слоёв и свет на объём.
    private struct Difference {
        var overrides: [DriveAsphalt.Override] = []
        var light: Double?
        var lightPosition: [Double]?
    }

    /// Разобранные разницы по имени ресурса: файл читается один раз на процесс.
    private static var cache: [String: Difference] = [:]

    /// Какие разницы лежат на стиле, по порядку наложения (пусто — никакие).
    private var appliedResources: [String] = []
    /// Прежние выражения: слой, ключ KVC, значение.
    private var originals: [(layer: String, key: String, value: NSExpression?)] = []
    /// Прежняя сила света на объём (nil — свет не трогали).
    private var originalLight: NSExpression?
    /// Прежнее место источника света (nil — не трогали).
    private var originalLightPosition: NSExpression?
    /// Как покрашены постоянные слои линии маршрута: тема и сила свечения
    /// (nil — как в стиле).
    private var routePainted: (daylight: Bool, glow: Double, quiet: Bool)?
    /// Кайма линии покрашена светлой машинной (false — как в стиле).
    private var casingPainted = false
    /// Первое обновление после загрузки стиля ещё не прошло: разница, если
    /// нужна, ложится без перехода (DriveAsphalt.transitionSeconds).
    private var fresh = true

    /// Новый стиль: в нём всё обычное, запомненное — от прежнего.
    func styleLoaded() {
        fresh = true
        appliedResources = []
        originals = []
        originalLight = nil
        originalLightPosition = nil
        routePainted = nil
        casingPainted = false
    }

    /// `car` — стиль машины (экран машины, плитка): своя разница вместо
    /// разницы поездки, свои линия маршрута и подпись камеры. nil — телефон.
    /// `drive3D` — «Вождение 3D» (43): разница 3D вместо обеих, линия и
    /// пробки — темой карты (асфальт днём светлый), без свечения.
    func update(active: Bool, daylight: Bool, car: CarMapStyle? = nil, drive3D: Bool = false, in style: MLNStyle) {
        let threeD = active && drive3D
        // В 3D машина кладёт поверх разницы 3D свой пунктир полос (Drive3D.resources).
        let wanted: [String] = active ? (threeD ? Drive3D.resources(daylight: daylight, car: car != nil)
            : [car?.resource(daylight: daylight) ?? DriveAsphalt.resource(daylight: daylight)]) : []
        let seconds = DriveAsphalt.transitionSeconds(firstAfterStyleLoad: fresh)
        fresh = false
        if wanted != appliedResources {
            restore(in: style)
            appliedResources = wanted
            for (index, resource) in wanted.enumerated() {
                // Подпись камеры в машине — цветами 40J и в 3D: светлый текст на
                // ореоле асфальта читается и на сером. Один раз, с первой разницей.
                apply(resource: resource,
                      cameraLabel: index == 0 ? car?.cameraLabel(daylight: daylight, active: active) : nil,
                      seconds: seconds, in: style)
            }
        }
        let routeDaylight = threeD ? Drive3D.routeDaylight(daylight: daylight)
            : car?.routeDaylight(daylight: daylight, active: active)
            ?? DriveAsphalt.routeDaylight(daylight: daylight, active: active)
        let glow = threeD ? Drive3D.glowOpacity : car?.glowOpacity(daylight: daylight)
            ?? (routeDaylight ? RouteColors.glowOpacity.day : RouteColors.glowOpacity.night)
        // Стиль собран с линией темы дня; перекрашивать — только если нужна другая.
        let painted = routePainted ?? (daylight, daylight ? RouteColors.glowOpacity.day : RouteColors.glowOpacity.night, false)
        // Экран машины и плитка — светлая кайма (Р4, план 29.11).
        let lightCasing = car != nil
        if painted.daylight != routeDaylight || painted.glow != glow || painted.quiet != threeD
            || casingPainted != lightCasing {
            routePainted = (routeDaylight, glow, threeD)
            casingPainted = lightCasing
            paintRoute(daylight: routeDaylight, glow: glow, quietTraffic: threeD, lightCasing: lightCasing, in: style)
        }
    }

    private static func difference(_ name: String) -> Difference {
        if let hit = cache[name] { return hit }
        var parsed = Difference()
        if let url = Bundle.main.url(forResource: name, withExtension: "json")
            ?? Bundle.main.url(forResource: name, withExtension: "json", subdirectory: "MapStyle") {
            do {
                let data = try Data(contentsOf: url)
                parsed = Difference(overrides: try DriveAsphalt.overrides(from: data),
                                    light: try DriveAsphalt.lightIntensity(from: data),
                                    lightPosition: try DriveAsphalt.lightPosition(from: data))
            } catch {
                Log.app.error("разница стиля \(name, privacy: .public) не разобрана: \(String(describing: error), privacy: .public)")
            }
        } else {
            Log.app.error("разницы стиля \(name, privacy: .public) нет в бандле")
        }
        cache[name] = parsed
        return parsed
    }

    /// Кладёт разницу поверх уже лежащих: прежние значения копятся в `originals`.
    private func apply(resource: String, cameraLabel: (text: UInt32, halo: UInt32)?, seconds: TimeInterval,
                       in style: MLNStyle) {
        let transition = NSValue(mlnTransition: MLNTransition(duration: seconds, delay: 0))
        let difference = Self.difference(resource)
        var items: [(String, String, NSExpression)] = []
        for item in difference.overrides {
            if DriveAsphalt.isUnsafeColourString(property: item.property, value: item.value) {
                Log.app.error("цвет \(item.layer, privacy: .public).\(item.property, privacy: .public) в \(resource, privacy: .public) не разобран — пропуск")
                continue
            }
            items.append((item.layer, item.key, Self.expression(item.value)))
        }
        if let cameraLabel {
            items.append(("camera-label", "textColor", NSExpression(forConstantValue: Theme.rgb(cameraLabel.text))))
            items.append(("camera-label", "textHaloColor", NSExpression(forConstantValue: Theme.rgb(cameraLabel.halo))))
        }
        for (id, key, value) in items {
            // Слоя нет в стиле (выключены дома, места) — пропуск.
            guard let layer = style.layer(withIdentifier: id),
                  layer.responds(to: NSSelectorFromString(key)) else { continue }
            originals.append((id, key, layer.value(forKey: key) as? NSExpression))
            let transitionKey = key + "Transition"
            if layer.responds(to: NSSelectorFromString(transitionKey)) {
                layer.setValue(transition, forKey: transitionKey)
            }
            layer.setValue(value, forKey: key)
        }
        if difference.light != nil || difference.lightPosition != nil {
            let light = style.light
            // Свет — тем же переходом, что слои: иначе объём менял освещение
            // скачком посреди плавной перекраски.
            if let intensity = difference.light {
                if originalLight == nil { originalLight = light.intensity }
                light.intensityTransition = MLNTransition(duration: seconds, delay: 0)
                light.intensity = NSExpression(forConstantValue: intensity)
            }
            if let position = difference.lightPosition {
                if originalLightPosition == nil { originalLightPosition = light.position }
                light.positionTransition = MLNTransition(duration: seconds, delay: 0)
                light.position = NSExpression(forConstantValue: NSValue(mlnSphericalPosition:
                    MLNSphericalPositionMake(position[0], position[1], position[2])))
            }
            style.light = light
        }
    }

    /// Выражение правки: голый цвет («#rrggbb», «rgba(…)») — цветом (DriveAsphalt.colour).
    private static func expression(_ value: Any) -> NSExpression {
        if let colour = DriveAsphalt.colour(value) {
            return NSExpression(forConstantValue: Theme.rgb(colour.hex, CGFloat(colour.alpha)))
        }
        return NSExpression(mglJSONObject: value)
    }

    private func restore(in style: MLNStyle) {
        // С конца: свойство, которое правили две разницы, возвращается к значению стиля.
        for item in originals.reversed() {
            guard let layer = style.layer(withIdentifier: item.layer) else { continue }
            layer.setValue(item.value, forKey: item.key)
        }
        originals = []
        if originalLight != nil || originalLightPosition != nil {
            let light = style.light
            if let originalLight { light.intensity = originalLight }
            if let originalLightPosition { light.position = originalLightPosition }
            style.light = light
            self.originalLight = nil
            self.originalLightPosition = nil
        }
    }

    /// Постоянные слои линии маршрута — цветами темы. Окно у машины
    /// (route-near-*) красит EngineRouteLine своей краской по той же теме.
    private func paintRoute(daylight: Bool, glow glowOpacity: Double, quietTraffic: Bool, lightCasing: Bool,
                            in style: MLNStyle) {
        func colour(_ pair: RouteColors.Pair) -> NSExpression {
            NSExpression(forConstantValue: Theme.rgb(daylight ? pair.day : pair.night))
        }
        let casing = lightCasing ? NSExpression(forConstantValue: Theme.rgb(CarMapStyle.routeCasing(daylight: daylight)))
            : colour(RouteColors.casing)
        let lines: [(String, NSExpression)] = [
            ("route-traveled", colour(RouteColors.traveled)),
            ("route-case", casing),
            ("route", colour(RouteColors.body)),
            ("route-connector", colour(RouteColors.body)),
            ("route-maneuver", colour(RouteColors.maneuver)),
            ("route-core", NSExpression(forConstantValue: UIColor.white.withAlphaComponent(
                daylight ? RouteColors.coreAlpha.day : RouteColors.coreAlpha.night))),
            ("route-traffic", NSExpression(mglJSONObject: [
                "match", ["get", "level"], 3, RouteColors.pick(RouteColors.jam, daylight: daylight),
                RouteColors.pick(RouteColors.slow, daylight: daylight)])),
        ]
        for (id, value) in lines {
            (style.layer(withIdentifier: id) as? MLNLineStyleLayer)?.lineColor = value
        }
        // Свечение (29.F): цвет — тела, сила — по теме линии. Окно у машины
        // (route-near-glow) берёт цвет из своей краски, силу — отсюда.
        (style.layer(withIdentifier: "route-glow") as? MLNLineStyleLayer)?.lineColor = colour(RouteColors.body)
        let glow = NSExpression(forConstantValue: glowOpacity)
        for id in ["route-glow", EngineMapStyle.routeNearLayers.glow] {
            (style.layer(withIdentifier: id) as? MLNLineStyleLayer)?.lineOpacity = glow
        }
        (style.layer(withIdentifier: "route-arrows") as? MLNSymbolStyleLayer)?.iconImageName =
            NSExpression(forConstantValue: EngineMapStyle.routeArrowImage(daylight: daylight))
        paintTraffic(daylight: daylight, quiet: quietTraffic, in: style)
    }

    /// Пробки на улицах (33H3) — той же темой, что линия маршрута: на тёмном
    /// асфальте поездки дневные гранат и баклажан с тёмной каймой не держали
    /// и 1,5:1, ночной набор с ночной каймой держит ≥ 3:1 (PaletteTests).
    /// Выражения — те же, что стиль собирает в EngineMapStyle.trafficLayers:
    /// второго списка цветов нет. Растры шевронов обеих тем уже в стиле.
    /// Цвет из JSON стиля в выражение. Голая строка «#rrggbb» через
    /// mglJSONObject становится СТРОКОЙ, и движок падает на `mgl_color`
    /// (снимок 28.10); строки внутри match/case он разбирает сам.
    private static func colourExpression(_ json: Any) -> NSExpression {
        if let hex = json as? String, hex.hasPrefix("#"), let value = UInt32(hex.dropFirst(), radix: 16) {
            return NSExpression(forConstantValue: Theme.rgb(value))
        }
        return NSExpression(mglJSONObject: json)
    }

    private func paintTraffic(daylight: Bool, quiet: Bool, in style: MLNStyle) {
        let ids = EngineMapStyle.trafficLayerIDs
        for layer in EngineMapStyle.trafficLayers(daylight: daylight, quiet: quiet) {
            guard let id = layer["id"] as? String else { continue }
            let paint = layer["paint"] as? [String: Any] ?? [:]
            let layout = layer["layout"] as? [String: Any] ?? [:]
            if id == ids.casing || id == ids.line, let line = style.layer(withIdentifier: id) as? MLNLineStyleLayer {
                if let colour = paint["line-color"] { line.lineColor = Self.colourExpression(colour) }
                line.lineOpacity = paint["line-opacity"].map { NSExpression(mglJSONObject: $0) }
                    ?? NSExpression(forConstantValue: 1)
            } else if id == ids.chevrons, let symbols = style.layer(withIdentifier: id) as? MLNSymbolStyleLayer,
                      let image = layout["icon-image"] {
                symbols.iconImageName = NSExpression(mglJSONObject: image)
                if let opacity = paint["icon-opacity"] { symbols.iconOpacity = NSExpression(mglJSONObject: opacity) }
            }
        }
    }
}
#endif
