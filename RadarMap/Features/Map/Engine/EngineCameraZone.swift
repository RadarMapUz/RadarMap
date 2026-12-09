//
//  EngineCameraZone.swift
//  RadarMap
//
//  Зона камеры на асфальте (28.B): две тонкие красные кромки по краям
//  участка (09.12; до того — сплошная лента, читалась пробкой) в своём
//  источнике и одном слое движка: два отрезка с признаком стороны `s` = ±1;
//  толщина и смещение — CameraZoneEdges (край участка, но не ближе к оси
//  линии маршрута, чем край её свечения). Что и когда рисовать решает
//  CameraZone (чистая логика: с первой тревоги, пока камера — цель, `Latch`);
//  здесь — только слой и запись источника.
//
//  Слой — над лентой «Вождения 3D» и свечением линии, сразу под каймой
//  маршрута (MapZoneOrder.cameraEdgeAnchor): под лентой кромок не было видно,
//  под свечением красный уходил в фиолетовый. Кромки лежат вне свечения,
//  поэтому линию маршрута не трогают.
//
//  Источник пишется только при смене камеры/стороны/заметном сдвиге
//  (CameraZone.needsRewrite), цвет — на смене темы: на тике ничего.
//
//  Только картинка — ни оповещения, ни гейты, ни проезды отсюда не читают.
//

#if canImport(MapLibre)
import MapLibre
import UIKit

final class EngineCameraZone {

    static let sourceID = "radar-camera-zone"
    static let layerID = "radar-camera-zone"

    private var installed = false
    private var written: CameraZone.Band?
    private var paintedSurface: DriveAsphalt.SurfaceTheme?
    /// Толщина линии маршрута, под которую посчитана ширина (nil — не ставилась).
    private var widthScale: Double?

    /// Новый стиль: источника и слоя нет — поставить заново на ближайшем применении.
    func styleLoaded() {
        installed = false
        written = nil
        paintedSurface = nil
        widthScale = nil
    }

    /// - Parameter routeScale: толщина линии маршрута на этом экране
    ///   (CarMapStyle.Scale.route): зона не уже её каймы.
    func update(_ band: CameraZone.Band?, surface: DriveAsphalt.SurfaceTheme, routeScale: Double = 1,
                in view: MLNMapView) {
        guard let style = view.style else { return }
        if !installed { install(in: style) }
        guard let layer = style.layer(withIdentifier: Self.layerID) as? MLNLineStyleLayer,
              let source = style.source(withIdentifier: Self.sourceID) as? MLNShapeSource else { return }
        if widthScale != routeScale {
            widthScale = routeScale
            layer.lineWidth = NSExpression(mglJSONObject: CameraZoneEdges.widthExpression(routeScale: routeScale))
            layer.lineOffset = NSExpression(mglJSONObject: CameraZoneEdges.offsetExpression(routeScale: routeScale))
        }
        if paintedSurface != surface {
            paintedSurface = surface
            switch surface {
            case .fixed(let daylight):
                let colour = CameraZone.Colors.pick(daylight: daylight)
                layer.lineColor = NSExpression(forConstantValue: Theme.rgb(colour.hex))
                layer.lineOpacity = NSExpression(forConstantValue: colour.alpha)
            case .darkFrom:
                layer.lineColor = NSExpression(mglJSONObject: CameraZone.Colors.colorJSON(surface))
                layer.lineOpacity = NSExpression(mglJSONObject: CameraZone.Colors.opacityJSON(surface))
            }
        }
        guard CameraZone.needsRewrite(written, band) else { return }
        written = band
        source.shape = band.map(Self.edges)
    }

    /// Две кромки — один и тот же отрезок с разной стороной.
    private static func edges(_ band: CameraZone.Band) -> MLNShapeCollectionFeature {
        // Метры → точки экрана на масштабе 0 у этой широты; слой домножает на 2^z.
        let perPoint = CameraZone.metersPerPointAtZoomZero(latitude: band.latitude)
        let lines = [-1, 1].map { side -> MLNPolylineFeature in
            var coordinates = band.points.map(\.coordinate)
            let feature = MLNPolylineFeature(coordinates: &coordinates, count: UInt(coordinates.count))
            feature.attributes = ["w": band.widthMeters / perPoint, "o": band.offsetMeters / perPoint, "s": side]
            return feature
        }
        return MLNShapeCollectionFeature(shapes: lines)
    }

    private func install(in style: MLNStyle) {
        installed = true
        let source = style.source(withIdentifier: Self.sourceID) as? MLNShapeSource
            ?? MLNShapeSource(identifier: Self.sourceID, shape: nil)
        if style.source(withIdentifier: Self.sourceID) == nil { style.addSource(source) }
        guard style.layer(withIdentifier: Self.layerID) == nil else { return }
        let layer = MLNLineStyleLayer(identifier: Self.layerID, source: source)
        layer.minimumZoomLevel = Float(AppConfig.cameraZoneMinZoom)
        // Плоский торец: кромка кончается под значком.
        layer.lineCap = NSExpression(forConstantValue: "butt")
        layer.lineJoin = NSExpression(forConstantValue: "round")
        layer.lineWidth = NSExpression(mglJSONObject: CameraZoneEdges.widthExpression(routeScale: 1))
        layer.lineOffset = NSExpression(mglJSONObject: CameraZoneEdges.offsetExpression(routeScale: 1))
        // Над лентой и свечением, под каймой маршрута (MapZoneOrder).
        if let id = MapZoneOrder.cameraEdgeAnchor(in: style.layers.map(\.identifier), ribbon: EngineDriveRibbon.layerIDs),
           let anchor = style.layer(withIdentifier: id) {
            style.insertLayer(layer, below: anchor)
        } else {
            style.addLayer(layer)
        }
    }
}
#endif
