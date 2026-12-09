//
//  EngineCameraZone.swift
//  RadarMap
//
//  Зона камеры на асфальте (28.B): две тонкие красные кромки по краям
//  участка (09.12; до того — сплошная лента, читалась пробкой) в своём
//  источнике и одном слое движка: два отрезка с признаком стороны `s` = ±1,
//  смещение каждого — середина участка ± половина его ширины. Что и когда
//  рисовать решает CameraZone (чистая логика, только при тревоге — `shown`);
//  здесь — только слой и запись источника.
//
//  Слой — сразу над полотном дороги, ПОД всей краской на асфальте и под
//  лентой и линией маршрута (MapZoneOrder, план 29.11, 4.4): «зебра» и
//  разметка лежат поверх и остаются белыми, цвет маршрута в зоне тот же,
//  что вне её. До 29.11 зона лежала над разметкой — «зебра» краснела, лента
//  «Вождения 3D» становилась фиолетовой. Маршрут остаётся главным
//  предметом карты — кромки идут по обе стороны его линии. Расстояние между
//  ними — в МЕТРАХ проезжей части (растёт с масштабом, как сама дорога) и не
//  уже каймы линии маршрута (в машине — каймы её толщины) плюс зазор, чтобы
//  на z15–16 кромки не легли под линию.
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
    private var paintedDaylight: Bool?
    /// Толщина линии маршрута, под которую посчитана ширина (nil — не ставилась).
    private var widthScale: Double?

    /// Новый стиль: источника и слоя нет — поставить заново на ближайшем применении.
    func styleLoaded() {
        installed = false
        written = nil
        paintedDaylight = nil
        widthScale = nil
    }

    /// - Parameter routeScale: толщина линии маршрута на этом экране
    ///   (CarMapStyle.Scale.route): зона не уже её каймы.
    func update(_ band: CameraZone.Band?, daylight: Bool, routeScale: Double = 1, in view: MLNMapView) {
        guard let style = view.style else { return }
        if !installed { install(in: style) }
        guard let layer = style.layer(withIdentifier: Self.layerID) as? MLNLineStyleLayer,
              let source = style.source(withIdentifier: Self.sourceID) as? MLNShapeSource else { return }
        if widthScale != routeScale {
            widthScale = routeScale
            layer.lineWidth = NSExpression(mglJSONObject: Self.edgeWidthExpression(routeScale: routeScale))
            layer.lineOffset = NSExpression(mglJSONObject: Self.offsetExpression(routeScale: routeScale))
        }
        if paintedDaylight != daylight {
            paintedDaylight = daylight
            let colour = CameraZone.Colors.pick(daylight: daylight)
            layer.lineColor = NSExpression(forConstantValue: Theme.rgb(colour.hex))
            layer.lineOpacity = NSExpression(forConstantValue: colour.alpha)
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
        layer.lineWidth = NSExpression(mglJSONObject: Self.edgeWidthExpression(routeScale: 1))
        layer.lineOffset = NSExpression(mglJSONObject: Self.offsetExpression(routeScale: 1))
        // Под краской на асфальте, лентой и линией маршрута (MapZoneOrder).
        if let id = MapZoneOrder.anchor(in: style.layers.map(\.identifier), ribbon: EngineDriveRibbon.layerIDs),
           let anchor = style.layer(withIdentifier: id) {
            style.insertLayer(layer, below: anchor)
        } else {
            style.addLayer(layer)
        }
    }

    /// Масштабы ступеней ширины: между ними — экспонента по основанию 2
    /// (метры на экране удваиваются с каждым уровнем).
    private static let zooms: [Double] = [15, 16, 17, 18, 19, 20, 22]

    /// Не уже каймы линии маршрута плюс по 3 точки с каждой стороны
    /// (EngineMapStyle.routeWidth(extra: 3): 10 на z15, 14 на z17, 19 на z19).
    private static func floor(zoom: Double, routeScale: Double) -> Double {
        let stops: [(Double, Double)] = [(15, 10), (17, 14), (19, 19), (20, 22)]
        guard zoom > stops[0].0 else { return stops[0].1 * routeScale + 6 }
        for (a, b) in zip(stops, stops.dropFirst()) where zoom <= b.0 {
            return (a.1 + (b.1 - a.1) * (zoom - a.0) / (b.0 - a.0)) * routeScale + 6
        }
        return stops[stops.count - 1].1 * routeScale + 6
    }

    /// Толщина кромки, точки.
    private static func edgeWidthExpression(routeScale: Double) -> [Any] {
        let points = AppConfig.cameraZoneEdgePoints
        return ["interpolate", ["linear"], ["zoom"],
                15, points.z15 * routeScale, 17, points.z17 * routeScale, 20, points.z20 * routeScale]
    }

    /// Смещение кромки от линии участка: середина (`o`) ± половина ширины
    /// между кромками (`w`, не уже каймы линии маршрута с зазором).
    private static func offsetExpression(routeScale: Double) -> [Any] {
        var out: [Any] = ["interpolate", ["exponential", 2], ["zoom"]]
        for zoom in zooms {
            let span: [Any] = ["max", ["*", ["get", "w"], pow(2, zoom)], floor(zoom: zoom, routeScale: routeScale)]
            out += [zoom, ["+", ["*", ["get", "o"], pow(2, zoom)], ["*", ["get", "s"], 0.5, span]]]
        }
        return out
    }
}
#endif
