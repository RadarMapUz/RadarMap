//
//  EngineCameraZone.swift
//  RadarMap
//
//  Зона камеры без маршрута (10.12): одна пунктирная красная осевая на
//  нашей половине дороги у камеры-цели HUD, в своём источнике и слое. Что и
//  когда рисовать решает CameraZone (с первой тревоги, пока камера — цель,
//  `Latch`); толщина, штрих и смещение — CameraZoneAxis. С маршрутом зоны —
//  частью линии (EngineRouteLine), этот слой пуст.
//
//  Слой — на асфальте, под всей стопкой маршрута и пробок на ней
//  (MapZoneOrder.cameraAxisAnchor): осевая не привязана к линии и её свечению.
//
//  Источник пишется только при смене камеры/стороны/заметном сдвиге
//  (CameraZone.needsRewrite), цвет — на смене темы асфальта: на тике ничего.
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
    /// Толщина линии маршрута экрана, под которую поставлена толщина осевой (nil — не ставилась).
    private var widthScale: Double?

    /// Новый стиль: источника и слоя нет — поставить заново на ближайшем применении.
    func styleLoaded() {
        installed = false
        written = nil
        paintedSurface = nil
        widthScale = nil
    }

    /// - Parameter routeScale: толщина линии маршрута на этом экране
    ///   (CarMapStyle.Scale.route): в машине осевая толще в той же мере.
    func update(_ band: CameraZone.Band?, surface: DriveAsphalt.SurfaceTheme, routeScale: Double = 1,
                in view: MLNMapView) {
        guard let style = view.style else { return }
        if !installed { install(in: style) }
        guard let layer = style.layer(withIdentifier: Self.layerID) as? MLNLineStyleLayer,
              let source = style.source(withIdentifier: Self.sourceID) as? MLNShapeSource else { return }
        if widthScale != routeScale {
            widthScale = routeScale
            layer.lineWidth = NSExpression(mglJSONObject: CameraZoneAxis.widthExpression(routeScale: routeScale))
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
        source.shape = band.map(Self.axis)
    }

    private static func axis(_ band: CameraZone.Band) -> MLNPolylineFeature {
        // Метры → точки экрана на масштабе 0 у этой широты; слой домножает на 2^z.
        let perPoint = CameraZone.metersPerPointAtZoomZero(latitude: band.latitude)
        var coordinates = band.points.map(\.coordinate)
        let feature = MLNPolylineFeature(coordinates: &coordinates, count: UInt(coordinates.count))
        feature.attributes = ["o": band.offsetMeters / perPoint]
        return feature
    }

    private func install(in style: MLNStyle) {
        installed = true
        let source = style.source(withIdentifier: Self.sourceID) as? MLNShapeSource
            ?? MLNShapeSource(identifier: Self.sourceID, shape: nil)
        if style.source(withIdentifier: Self.sourceID) == nil { style.addSource(source) }
        guard style.layer(withIdentifier: Self.layerID) == nil else { return }
        let layer = MLNLineStyleLayer(identifier: Self.layerID, source: source)
        layer.minimumZoomLevel = Float(AppConfig.cameraZoneMinZoom)
        // Плоский торец: осевая кончается под значком.
        layer.lineCap = NSExpression(forConstantValue: "butt")
        layer.lineJoin = NSExpression(forConstantValue: "round")
        layer.lineWidth = NSExpression(mglJSONObject: CameraZoneAxis.widthExpression(routeScale: 1))
        layer.lineOffset = NSExpression(mglJSONObject: CameraZoneAxis.offsetExpression())
        layer.lineDashPattern = NSExpression(forConstantValue: CameraZoneAxis.dash)
        if let id = MapZoneOrder.cameraAxisAnchor(in: style.layers.map(\.identifier)),
           let anchor = style.layer(withIdentifier: id) {
            style.insertLayer(layer, below: anchor)
        } else {
            style.addLayer(layer)
        }
    }
}
#endif
