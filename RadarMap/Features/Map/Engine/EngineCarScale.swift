//
//  EngineCarScale.swift
//  RadarMap
//
//  Экран машины крупнее (29.F): подписи улиц и линия маршрута — множителем
//  к размерам стиля, раз на загрузку стиля (MapScale). С 40J — и щиты трасс,
//  подписи мест и заправок (CarMapStyle.Scale: машина и плитка). С этапа 4
//  плана 29.11 — значки камер (мельче, Р7), подпись расстояния и линия
//  маршрута плитки. С этапа 6 (Р5) — плотнее подписи улиц, ориентиры по
//  скорости и плоские кроны ближе z16,8. Телефон не трогается.
//

#if canImport(MapLibre)
import Foundation
import MapLibre
import UIKit

@MainActor
enum EngineCarScale {

    /// Подписи улиц основы — их кегль 12 на z16 рассчитан на телефон в руке.
    static let labelLayers = ["highway-name-major", "highway-name-minor"]
    /// Мелкие подписи основы: номера трасс, места, имя заправки (10–11,5 pt).
    static let smallLabelLayers = ["highway-shield", "place-other", "place-village", "place-town",
                                   "place-city", "place-city-capital", "radar-poi-fuel"]
    /// Номер трассы стоит внутри щита: щит растёт вместе с цифрами.
    static let shieldLayers = ["highway-shield"]
    /// Слои линии маршрута — все вместе, пары окна и остатка одной ширины
    /// (иначе на стыке ступенька).
    static let routeLayers = ["route-traveled", "route-glow", "route-near-glow", "route-case", "route-near-case",
                              "route", "route-near", "route-traffic", "route-maneuver", "route-near-maneuver",
                              "route-core", "route-near-core"]

    static func apply(_ scale: CarMapStyle.Scale, in style: MLNStyle) {
        for (ids, factor) in [(labelLayers, scale.streets), (smallLabelLayers, scale.small)] where factor != 1 {
            for id in ids {
                guard let layer = style.layer(withIdentifier: id) as? MLNSymbolStyleLayer else { continue }
                layer.textFontSize = scaled(layer.textFontSize, by: factor)
            }
        }
        if scale.small != 1 {
            for id in shieldLayers {
                guard let layer = style.layer(withIdentifier: id) as? MLNSymbolStyleLayer else { continue }
                layer.iconScale = scaled(layer.iconScale, by: scale.small)
            }
        }
        applyMarkers(scale, in: style)
        flatTrees(in: style)
        guard scale.route != 1 else { return }
        for id in routeLayers {
            guard let layer = style.layer(withIdentifier: id) as? MLNLineStyleLayer else { continue }
            layer.lineWidth = scaled(layer.lineWidth, by: scale.route)
        }
    }

    /// Значки камер по экрану (Р7, план 29.11): мельче телефонных, с нижним
    /// пределом глифа и точки (CameraMarkerLook.iconScale) — порядок ярусов и
    /// раскладка (allow-overlap, sort-key) прежние, камера не исчезает.
    /// Подпись «400 м» — своим кеглем или скрыта (плитка: число в приборе).
    private static func applyMarkers(_ scale: CarMapStyle.Scale, in style: MLNStyle) {
        if scale.markers != 1 {
            // Множитель облика — свойство точки `iconScale` (EngineMapView.cameraAttributes):
            // пометка берёт множитель своего значка, её icon-offset движок
            // домножает на icon-size, и она остаётся на голове.
            let size = NSExpression(forKeyPath: "iconScale")
            for id in ["camera-icons", "camera-badges"] {
                (style.layer(withIdentifier: id) as? MLNSymbolStyleLayer)?.iconScale = size
            }
            if let dot = style.layer(withIdentifier: "camera-dot") as? MLNCircleStyleLayer {
                dot.circleRadius = scaled(dot.circleRadius, by: scale.markers, floor: AppConfig.carMarkerDotRadiusMinPoints)
            }
            let round = CameraMarkerLook.halo(.diamond, markers: scale.markers)
            (style.layer(withIdentifier: "camera-halo") as? MLNCircleStyleLayer)?.circleRadius =
                NSExpression(forConstantValue: round.radius)
            if let pin = style.layer(withIdentifier: "camera-halo-pin") as? MLNCircleStyleLayer {
                let halo = CameraMarkerLook.halo(.pin, markers: scale.markers)
                pin.circleRadius = NSExpression(forConstantValue: halo.radius)
                // Константой: карта машины в поездке не отдаляется ниже z15, где
                // вместо булавки была бы обзорная точка без подъёма.
                pin.circleTranslation = NSExpression(forConstantValue: NSValue(cgVector: CGVector(dx: 0, dy: -halo.lift)))
            }
        }
        guard let label = style.layer(withIdentifier: "camera-label") as? MLNSymbolStyleLayer else { return }
        if let look = scale.cameraLabel {
            label.textFontSize = NSExpression(forConstantValue: look.size)
            label.textHaloWidth = NSExpression(forConstantValue: look.halo)
        } else {
            label.isVisible = false
        }
    }

    /// Плоская крона в машине — и ближе TREE_3D_FROM: объёмных деревьев там
    /// нет (MapDetailLayers.carTrees3D), а без этого с z17,1 — экран машины
    /// в городе — деревья пропадали совсем. Видимость решает MapDetailPolicy.
    private static func flatTrees(in style: MLNStyle) {
        for id in ["radar-tree", "radar-tree-light"] {
            guard let layer = style.layer(withIdentifier: id) as? MLNCircleStyleLayer else { continue }
            layer.maximumZoomLevel = 24
            layer.circleOpacity = NSExpression(mglJSONObject:
                MapDetailLayers.withoutFadeOut(layer.circleOpacity.mgl_jsonExpressionObject))
        }
    }

    /// Подписи улиц и ориентиры машины по решению (Р5): свойства слоёв, не
    /// перезагрузка стиля, и только на смене — каждая смена шага подписей
    /// заново раскладывает их по загруженным тайлам.
    struct Detail {
        /// Исходные шаг и отступ подписей из стиля — для возврата.
        private var base: [String: (spacing: NSExpression, padding: NSExpression)] = [:]
        private var dense: Bool?
        private var far: Bool?
        /// Улица манёвра, чья подпись сейчас первая; `.some(nil)` — никакая.
        private var street: String??

        mutating func update(_ d: MapDetailPolicy.Decision, in style: MLNStyle) {
            if d.denseLabels != dense {
                dense = d.denseLabels
                for id in EngineCarScale.labelLayers {
                    guard let layer = style.layer(withIdentifier: id) as? MLNSymbolStyleLayer else { continue }
                    let original = base[id] ?? (spacing: layer.symbolSpacing, padding: layer.textPadding)
                    base[id] = original
                    layer.symbolSpacing = d.denseLabels
                        ? NSExpression(forConstantValue: AppConfig.carStreetLabelSpacing) : original.spacing
                    layer.textPadding = d.denseLabels
                        ? NSExpression(forConstantValue: AppConfig.carStreetLabelPadding) : original.padding
                }
            }
            let landmarksFar = d.landmarks == .far
            if landmarksFar != far {
                far = landmarksFar
                style.layer(withIdentifier: MapDetailLayers.landmarkRow)?.minimumZoomLevel =
                    Float(landmarksFar ? AppConfig.carLandmarksMovingMinZoom : AppConfig.carLandmarksSlowMinZoom)
            }
        }

        /// Подпись улицы манёвра раскладывается первой (symbol-sort-key):
        /// при нехватке места уступают соседние. Только на смене манёвра.
        mutating func prioritize(street name: String?, in style: MLNStyle) {
            guard street != .some(name) else { return }
            let untouched = street == nil
            street = .some(name)
            if untouched, name == nil { return }
            // nil — ключ снят, порядок как в стиле.
            let key = name.map { NSExpression(mglJSONObject: MapDetailLayers.streetSortKey($0)) }
            for id in EngineCarScale.labelLayers {
                (style.layer(withIdentifier: id) as? MLNSymbolStyleLayer)?.symbolSortKey = key
            }
        }
    }

    private static func scaled(_ expression: NSExpression, by factor: Double, floor: Double? = nil) -> NSExpression {
        NSExpression(mglJSONObject: MapScale.scaled(expression.mgl_jsonExpressionObject, by: factor, floor: floor))
    }
}
#endif
