//
//  EngineDusk.swift
//  RadarMap
//
//  Сумерки на живом стиле: свойства слоёв, где дневной и ночной стиль
//  расходятся, перекрашиваются смесью DuskBlend раз в шаг Dusk — без
//  перезагрузки стиля. Настоящий стиль новой темы приходит потом, в тихий
//  момент (Dusk.handoverNow), когда карта уже выглядит так же.
//
//  Свойства, которые держит асфальт поездки или машины (EngineDriveAsphalt),
//  не трогаются: они меняются вместе с его разницей на середине сумерек.
//

#if canImport(MapLibre)
import MapLibre
import UIKit
import os

@MainActor
final class EngineDusk {

    /// Снос без прыжка на актор — обход падения isolated deinit на iOS 26 (см. MapState).
    nonisolated deinit {}

    /// Входы, по которым собран загруженный стиль новой карты.
    struct Inputs: Equatable, Sendable {
        let release: TileRelease
        let houses: Bool
        let places: Bool
        let landmarks: Bool
        let offline: OfflineFiles?
        let labelLanguage: String
    }

    private var palette: DuskPalette?
    private var paletteInputs: Inputs?
    private var building: Inputs?
    private var failedInputs: Inputs?

    /// Нарисованная доля ночи; nil — стиль как загружен.
    private var painted: Double?
    private var paintedNight: Bool?
    private var paintedSkip: Set<String> = []
    private var paintedLight: Bool?
    /// Тема значков мест в стиле (nil — как при загрузке).
    private var iconsNight: Bool?

    var isEngaged: Bool { painted != nil }

    /// Остановка при разборе карты: фоновая сборка смеси не вызовет `ready`.
    func cancel() {
        building = nil
    }

    func styleLoaded() {
        painted = nil
        paintedNight = nil
        paintedSkip = []
        paintedLight = nil
        iconsNight = nil
    }

    /// Нарисовано ровно то, что в загруженном стиле, — перекраска свободна.
    func settle() {
        painted = nil
        paintedNight = nil
    }

    /// Перекрасить к доле ночи `share`; nil — сумерек нет, и начатая
    /// перекраска дорисовывает край темы `night`.
    /// - Parameters:
    ///   - baseNight: тема, с которой загружен стиль.
    ///   - skip: «слой␟ключ», которые держит асфальт.
    /// - Returns: карта перекрашена поверх загруженного стиля.
    func update(share: Double?, night: Bool, baseNight: Bool, inputs: Inputs, skip: Set<String>,
                lightOwned: Bool, in style: MLNStyle, ready: @escaping @MainActor () -> Void) -> Bool {
        guard let target = share ?? (painted != nil ? (night ? 1 : 0) : nil) else { return false }
        guard let palette, paletteInputs == inputs else {
            build(inputs, ready: ready)
            return painted != nil
        }
        if painted == target, paintedNight == night, paintedSkip == skip, paintedLight == lightOwned { return true }
        let instant = painted == nil || share == nil
        if night != (iconsNight ?? baseNight) {
            EnginePlaceIcons.install(in: style, daylight: !night)
            Self.paintMarkerLabels(daylight: !night, skip: skip, in: style)
            iconsNight = night
        }
        let transition = NSValue(mlnTransition: MLNTransition(
            duration: instant ? 0 : AppConfig.duskStepTransitionSeconds, delay: 0))
        var inexact = 0
        var rejected = 0
        for item in palette.values(t: target, night: night) {
            let entry = item.entry
            if !item.exact { inexact += 1 }
            guard !skip.contains(Self.skipKey(layer: entry.layer, key: entry.key)),
                  let layer = style.layer(withIdentifier: entry.layer),
                  layer.responds(to: NSSelectorFromString(entry.key)) else { continue }
            guard let expression = Self.expression(item.value, property: entry.property) else {
                rejected += 1
                continue
            }
            let transitionKey = entry.key + "Transition"
            if !entry.layout, layer.responds(to: NSSelectorFromString(transitionKey)) {
                layer.setValue(transition, forKey: transitionKey)
            }
            layer.setValue(expression, forKey: entry.key)
        }
        if !lightOwned { paintLight(palette, t: target, instant: instant, in: style) }
        if painted == nil {
            Log.app.notice("сумерки карты: перекраска с доли \(target, format: .fixed(precision: 2), privacy: .public), свойств \(palette.entries.count, privacy: .public), ступенью \(inexact, privacy: .public), не принято \(rejected, privacy: .public), ждут стиля \(palette.unsupported.count, privacy: .public)")
        } else {
            Log.app.debug("сумерки карты: доля ночи \(target, format: .fixed(precision: 2), privacy: .public)")
        }
        painted = target
        paintedNight = night
        paintedSkip = skip
        paintedLight = lightOwned
        return true
    }

    static func skipKey(layer: String, key: String) -> String {
        layer + "\u{1F}" + key
    }

    private static func uiColor(_ c: DuskBlend.RGBA) -> UIColor {
        let r = UInt32(max(0, min(255, Int(c.r.rounded()))))
        let g = UInt32(max(0, min(255, Int(c.g.rounded()))))
        let b = UInt32(max(0, min(255, Int(c.b.rounded()))))
        return Theme.rgb((r << 16) | (g << 8) | b, CGFloat(c.a))
    }

    /// Выражение для движка. Голый цвет — UIColor: строку в свойстве цвета
    /// движок принял бы за строку и упал бы на `mgl_color` (DriveAsphalt.colourHex).
    /// У hillshade блик и тень (MapLibre 6.31, multidirectional) ждут массив `[UIColor]`.
    static func expression(_ value: Any, property: String) -> NSExpression? {
        if property.hasSuffix("-color"), value is String {
            guard let c = DuskBlend.colour(value) else { return nil }
            let color = uiColor(c)
            if property == "hillshade-highlight-color" || property == "hillshade-shadow-color" {
                return NSExpression(forConstantValue: [color])
            }
            return NSExpression(forConstantValue: color)
        }
        if let number = value as? NSNumber { return NSExpression(forConstantValue: number) }
        if let text = value as? String { return NSExpression(forConstantValue: text) }
        guard let array = value as? [Any], DuskBlend.operators(in: array).isSubset(of: DuskBlend.engineOperators) else {
            return nil
        }
        return NSExpression(mglJSONObject: array)
    }

    /// Подписи живых слоёв (камеры, зоны треног) не входят в `DuskPalette`:
    /// на середине сумерек переводятся в тон новой темы вместе со значками,
    /// не трогая слои, которые сейчас держит асфальт поездки.
    private static func paintMarkerLabels(daylight: Bool, skip: Set<String>, in style: MLNStyle) {
        let label = daylight ? EngineModernStyle.labelHex.day : EngineModernStyle.labelHex.night
        let halo = daylight ? EngineModernStyle.haloHex.day : EngineModernStyle.haloHex.night
        guard let textColor = expression(label, property: "text-color"),
              let haloColor = expression(halo, property: "text-halo-color") else { return }
        for id in ["camera-fresh", "hotspot-label", "camera-label"] {
            guard let layer = style.layer(withIdentifier: id) as? MLNSymbolStyleLayer else { continue }
            if !skip.contains(skipKey(layer: id, key: "textColor")) { layer.textColor = textColor }
            if !skip.contains(skipKey(layer: id, key: "textHaloColor")) { layer.textHaloColor = haloColor }
        }
    }

    private func paintLight(_ palette: DuskPalette, t: Double, instant: Bool, in style: MLNStyle) {
        guard palette.lightColour != nil || palette.lightIntensity != nil else { return }
        let light = style.light
        let transition = MLNTransition(duration: instant ? 0 : AppConfig.duskStepTransitionSeconds, delay: 0)
        if let colour = palette.lightColour {
            let c = DuskBlend.mix(colour.day, colour.night, t)
            light.colorTransition = transition
            light.color = NSExpression(forConstantValue: Self.uiColor(c))
        }
        if let intensity = palette.lightIntensity {
            light.intensityTransition = transition
            light.intensity = NSExpression(forConstantValue: intensity.day + (intensity.night - intensity.day) * t)
        }
        style.light = light
    }

    private func build(_ inputs: Inputs, ready: @escaping @MainActor () -> Void) {
        guard building != inputs, failedInputs != inputs else { return }
        building = inputs
        Task { [weak self] in
            let palette = await Self.makePalette(inputs)
            guard let self, self.building == inputs else { return }
            self.building = nil
            guard let palette else {
                Log.app.error("сумерки карты: смесь стилей не собралась — тема сменится как прежде")
                self.failedInputs = inputs
                return
            }
            self.palette = palette
            self.paletteInputs = inputs
            ready()
        }
    }

    /// Оба стиля — теми же входами, что загруженный: разбор двух шаблонов
    /// по 200+ КБ — не на главном потоке.
    @concurrent
    private nonisolated static func makePalette(_ inputs: Inputs) async -> DuskPalette? {
        func parsed(daylight: Bool) -> [String: Any]? {
            guard let json = EngineModernStyle.json(daylight: daylight, base: AppConfig.syncBaseURL,
                                                    release: inputs.release, houses: inputs.houses,
                                                    places: inputs.places, landmarks: inputs.landmarks,
                                                    driving: false, offline: inputs.offline,
                                                    labelLanguage: inputs.labelLanguage),
                  let data = json.data(using: .utf8) else { return nil }
            do {
                return try JSONSerialization.jsonObject(with: data) as? [String: Any]
            } catch {
                Log.app.error("сумерки карты: стиль не разобрался: \(error.localizedDescription, privacy: .public)")
                return nil
            }
        }
        guard let day = parsed(daylight: true), let night = parsed(daylight: false) else { return nil }
        return DuskPalette(day: day, night: night, skipSources: Set(EngineModernStyle.liveSources))
    }
}
#endif
