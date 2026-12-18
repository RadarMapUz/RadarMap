//
//  EngineCameraSelection.swift
//  RadarMap
//
//  Кольцо вокруг камеры, открытой в листе деталей: видно, какую точку
//  выбрали, — особенно когда рядом стоят две камеры одного типа. До 18.12
//  выбор записывался в MapState, но карта движка его не читала.
//
//  Кольцо — слои на том же источнике `cameras` с фильтром по номеру камеры:
//  смена выбора — это смена фильтра, источник и значки не пересобираются.
//  Слоя три, потому что сдвиг круга к голове булавки (circle-translate) не
//  зависит от свойств точки: фигура по центру, булавка, булавка тревоги.
//  Кольцо — только обводка, без заливки, под значками и точками: цвета
//  камер, ореол тревоги и пометки остаются как были. Цвет — синий интерфейса
//  (выбрано, можно нажимать), не красный: красное на карте — сама камера.
//

#if canImport(MapLibre)
import MapLibre
import SwiftUI
import UIKit

final class EngineCameraSelection {

    static let centreLayerID = "radar-camera-selected"
    static let pinLayerID = "radar-camera-selected-pin"
    static let pinAlertLayerID = "radar-camera-selected-pin-alert"
    static let layerIDs = [centreLayerID, pinLayerID, pinAlertLayerID]

    /// Зазор между краем значка и кольцом и толщина кольца, pt.
    static let ringGap: Double = 5
    static let ringWidth: Double = 3

    private var installed = false
    private var shownID: Int?
    private var paintedDaylight: Bool?

    func styleLoaded() {
        installed = false
        shownID = nil
        paintedDaylight = nil
    }

    /// Показать кольцо у камеры `id` (nil — убрать). Дёшево на каждом
    /// обновлении: пишет в стиль только на смене камеры или темы.
    func update(selectedID id: Int?, daylight: Bool, in view: MLNMapView) {
        guard let style = view.style else { return }
        if !installed {
            guard id != nil else { return }
            install(in: style)
        }
        if paintedDaylight != daylight {
            paintedDaylight = daylight
            paint(style, daylight: daylight)
        }
        guard shownID != id || !installed else { return }
        shownID = id
        let target = NSNumber(value: id ?? -1)
        let filters: [(String, NSPredicate)] = [
            (Self.centreLayerID, NSPredicate(format: "id == %@ AND anchor != 'bottom'", target)),
            (Self.pinLayerID, NSPredicate(format: "id == %@ AND anchor == 'bottom' AND alert != YES", target)),
            (Self.pinAlertLayerID, NSPredicate(format: "id == %@ AND anchor == 'bottom' AND alert == YES", target)),
        ]
        for (layerID, filter) in filters {
            (style.layer(withIdentifier: layerID) as? MLNCircleStyleLayer)?.predicate = filter
        }
    }

    private func install(in style: MLNStyle) {
        installed = true
        guard style.layer(withIdentifier: Self.centreLayerID) == nil,
              let source = style.source(withIdentifier: "cameras") else { return }
        let below = style.layer(withIdentifier: "camera-dot")
        func ring(_ id: String, radius: Any, lift: Double?) -> MLNCircleStyleLayer {
            let layer = MLNCircleStyleLayer(identifier: id, source: source)
            layer.predicate = NSPredicate(format: "id == -1")
            layer.circleRadius = NSExpression(mglJSONObject: radius)
            layer.circleOpacity = NSExpression(forConstantValue: 0)
            layer.circleStrokeWidth = NSExpression(forConstantValue: Self.ringWidth)
            layer.circlePitchAlignment = NSExpression(forConstantValue: "viewport")
            if let lift {
                layer.circleTranslation = NSExpression(mglJSONObject: CameraMarkerZoom.haloTranslate(lift: lift))
                layer.circleTranslationAnchor = NSExpression(forConstantValue: "viewport")
            }
            if let below {
                style.insertLayer(layer, below: below)
            } else {
                style.addLayer(layer)
            }
            return layer
        }
        _ = ring(Self.centreLayerID, radius: Self.centreRadius, lift: nil)
        _ = ring(Self.pinLayerID, radius: Self.pinRadius(side: CameraMarkerLook.pinSide),
                 lift: CameraMarkerLook.pinHeadLift(side: CameraMarkerLook.pinSide))
        _ = ring(Self.pinAlertLayerID, radius: Self.pinRadius(side: CameraMarkerLook.pinAlertSide),
                 lift: CameraMarkerLook.pinHeadLift(side: CameraMarkerLook.pinAlertSide))
    }

    private func paint(_ style: MLNStyle, daylight: Bool) {
        let trait = UITraitCollection(userInterfaceStyle: daylight ? .light : .dark)
        let ring = UIColor(Theme.accent).resolvedColor(with: trait)
        for id in Self.layerIDs {
            (style.layer(withIdentifier: id) as? MLNCircleStyleLayer)?.circleStrokeColor =
                NSExpression(forConstantValue: ring)
        }
    }

    // MARK: - Радиусы

    /// Кольцо вокруг точки обзора (ниже шва) и фигуры по центру: диск вне
    /// пути, ромб и треугольник отметок. Растёт вблизи вместе со значками.
    static var centreRadius: [Any] {
        let figure: [Any] = ["match", ["get", "tier"],
                             CameraMarkerLook.Tier.calm.rawValue, CameraMarkerLook.discSide / 2 + ringGap,
                             CameraMarkerLook.Tier.alert.rawValue, CameraMarkerLook.diamondAlertSide / 2 + ringGap,
                             CameraMarkerLook.diamondSide / 2 + ringGap]
        return seamRamp(figure)
    }

    static func pinRadius(side: Double) -> [Any] { seamRamp(side / 2 + ringGap) }

    /// Ниже шва любая камера — точка: кольцо вокруг неё; с шва — вокруг
    /// значка, вблизи растёт тем же множителем, что значки (CameraMarkerZoom).
    private static func seamRamp(_ value: Any) -> [Any] {
        let dot = AppConfig.cameraOverviewDotHalfPoints + ringGap
        let grown: Any = (value as? Double).map { $0 * CameraMarkerZoom.growScale }
            ?? ["*", value, CameraMarkerZoom.growScale]
        return ["interpolate", ["linear"], ["zoom"],
                CameraMarkerZoom.seamZoom - 0.01, dot,
                CameraMarkerZoom.seamZoom, value,
                CameraMarkerZoom.growFrom, value,
                CameraMarkerZoom.growTo, grown]
    }
}
#endif
