//
//  EngineSignalAhead.swift
//  RadarMap
//
//  Плашка «🚦 250 м» у ближайшего светофора впереди по маршруту (SignalAhead).
//  Светофоры — те, что карта нарисовала в кадре; спрашиваем раз в секунду,
//  пишем источник только на смене округлённого расстояния или светофора.
//
//  В поездке с маршрутом светофоры тайлов гаснут (прозрачность 0 — движок их
//  по-прежнему расставляет, и запрос их находит), а свой значок стоит только
//  у этого одного: на перекрёстке их по одному на подход, четыре на узел, а
//  водителю нужен свой (владелец, 14.12).
//

#if canImport(MapLibre)
import CoreLocation
import MapLibre
import UIKit

@MainActor
final class EngineSignalAhead {
    static let sourceID = "signal-ahead"
    static let layerID = "signal-ahead"
    /// Зазор между светофором и плашкой, pt.
    static let pillOffset: CGFloat = 12
    static let lightLayerID = "signal-ahead-light"

    private var cumulative: [Double] = []
    private var routeID: ObjectIdentifier?
    private var queriedAt: TimeInterval = 0
    private var written: Written?
    private var dimmed = false

    private struct Written: Equatable {
        var meters: Int?
        var latitude: Double
        var longitude: Double
        var daylight: Bool
        var onLeft = false
    }

    func styleLoaded() {
        written = nil
        dimmed = false
    }

    /// `active` — поездка с маршрутом; иначе подпись снимается.
    /// `maneuverAlong` — точка ближнего манёвра на линии, м: у неё своя
    /// выноска с метрами, и вторая подпись с другим числом рядом путает.
    func update(route: [CLLocationCoordinate2D], routeObject: AnyObject?, progress: Double, active: Bool,
                maneuverAlong: Double? = nil, daylight: Bool, in view: MLNMapView) {
        guard let style = view.style else { return }
        install(in: style)
        dim(active && route.count >= 2, in: style)
        guard active, route.count >= 2 else {
            clear(style)
            return
        }
        let now = ProcessInfo.processInfo.systemUptime
        guard now - queriedAt >= AppConfig.signalAheadQuerySeconds else { return }
        queriedAt = now
        let id = routeObject.map(ObjectIdentifier.init)
        if id != routeID || cumulative.count != route.count {
            routeID = id
            cumulative = Self.cumulative(route)
        }
        let layers = Set(EngineModernStyle.signalLayers.filter { style.layer(withIdentifier: $0) != nil })
        guard !layers.isEmpty else {
            clear(style)
            return
        }
        let signals = view.visibleFeatures(in: view.bounds, styleLayerIdentifiers: layers)
            .compactMap { ($0 as? MLNPointFeature)?.coordinate }
        guard let hit = SignalAhead.next(signals: signals, route: route, cumulative: cumulative, progress: progress)
        else {
            clear(style)
            return
        }
        guard !SignalAhead.isAtManeuver(signalAlong: hit.along, maneuverAlong: maneuverAlong) else {
            clear(style)
            return
        }
        let meters = SignalAhead.rounded(hit.along - progress)
        let point = view.convert(hit.coordinate, toPointTo: view)
        let image = "radar-signal-ahead-\(meters)-\(daylight ? "d" : "n")"
        let picture = style.image(forName: image) ?? {
            let made = Self.pill(Formatting.distance(Double(meters)), daylight: daylight)
            style.setImage(made, forName: image)
            return made
        }()
        guard let onLeft = SignalAhead.pillSide(at: point, pill: picture.size, offset: Self.pillOffset,
                                                viewWidth: Double(view.bounds.width),
                                                clear: view.bounds.inset(by: view.safeAreaInsets)) else {
            clear(style)
            return
        }
        let wanted = Written(meters: meters, latitude: hit.coordinate.latitude,
                             longitude: hit.coordinate.longitude, daylight: daylight, onLeft: onLeft)
        guard wanted != written,
              let source = style.source(withIdentifier: Self.sourceID) as? MLNShapeSource else { return }
        written = wanted
        let mark = MLNPointFeature()
        mark.coordinate = hit.coordinate
        mark.attributes = ["icon": image, "side": onLeft ? "left" : "right",
                           "light": daylight ? EngineModernStyle.trafficLightImage
                                             : EngineModernStyle.trafficLightNightImage]
        source.shape = mark
    }

    private func clear(_ style: MLNStyle) {
        guard written?.meters != nil || written == nil else { return }
        written = Written(meters: nil, latitude: 0, longitude: 0, daylight: false)
        (style.source(withIdentifier: Self.sourceID) as? MLNShapeSource)?.shape = nil
    }

    /// Светофоры тайлов: прозрачны в поездке с маршрутом, обычны иначе.
    private func dim(_ on: Bool, in style: MLNStyle) {
        guard on != dimmed else { return }
        dimmed = on
        for id in EngineModernStyle.signalLayers {
            (style.layer(withIdentifier: id) as? MLNSymbolStyleLayer)?.iconOpacity =
                NSExpression(forConstantValue: on ? 0 : 1)
        }
    }

    private func install(in style: MLNStyle) {
        guard style.source(withIdentifier: Self.sourceID) == nil else { return }
        let source = MLNShapeSource(identifier: Self.sourceID, shape: nil)
        style.addSource(source)
        // Свой светофор — тем же значком и размером, что у тайлов, на их месте
        // в порядке слоёв: камеры и подписи остаются поверх.
        let light = MLNSymbolStyleLayer(identifier: Self.lightLayerID, source: source)
        light.iconImageName = NSExpression(mglJSONObject: ["get", "light"])
        light.iconScale = NSExpression(mglJSONObject: ["interpolate", ["linear"], ["zoom"],
                                                       AppConfig.signalGrowFromZoom, 1.0,
                                                       AppConfig.signalGrowToZoom, AppConfig.signalGrowScale])
        light.iconAllowsOverlap = NSExpression(forConstantValue: true)
        light.iconIgnoresPlacement = NSExpression(forConstantValue: true)
        light.minimumZoomLevel = 14
        if let base = EngineModernStyle.signalLayers.compactMap({ style.layer(withIdentifier: $0) }).last {
            style.insertLayer(light, above: base)
        } else {
            style.addLayer(light)
        }
        let layer = MLNSymbolStyleLayer(identifier: Self.layerID, source: source)
        layer.iconImageName = NSExpression(mglJSONObject: ["get", "icon"])
        let left: [Any] = ["==", ["get", "side"], "left"]
        layer.iconAnchor = NSExpression(mglJSONObject: ["case", left, "right", "left"])
        let gap = Double(Self.pillOffset)
        layer.iconOffset = NSExpression(mglJSONObject: ["case", left, ["literal", [-gap, 0]], ["literal", [gap, 0]]])
        layer.iconAllowsOverlap = NSExpression(forConstantValue: true)
        layer.iconIgnoresPlacement = NSExpression(forConstantValue: true)
        layer.iconPitchAlignment = NSExpression(forConstantValue: "viewport")
        layer.iconRotationAlignment = NSExpression(forConstantValue: "viewport")
        layer.minimumZoomLevel = 14
        // Под камерами: на подъезде плашка «350 m» лежала на значке камеры.
        if let camera = style.layer(withIdentifier: "camera-halo") {
            style.insertLayer(layer, below: camera)
        } else {
            style.addLayer(layer)
        }
    }

    private static func cumulative(_ route: [CLLocationCoordinate2D]) -> [Double] {
        var out = [0.0]
        out.reserveCapacity(route.count)
        for index in 1..<route.count {
            let a = route[index - 1], b = route[index]
            out.append(out[index - 1] + GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude))
        }
        return out
    }

    /// Плашка: графитовая капсула, слева светофор тремя огнями, справа расстояние.
    static func pill(_ text: String, daylight: Bool) -> UIImage {
        let font = UIFont.systemFont(ofSize: 15, weight: .bold)
        let label = NSAttributedString(string: text, attributes: [.font: font, .foregroundColor: UIColor.white])
        let textSize = label.size()
        let light = CGSize(width: 9, height: 22)
        let height: CGFloat = 30
        let size = CGSize(width: 10 + light.width + 6 + textSize.width + 12, height: height)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 3
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            let cg = context.cgContext
            let look = MapIconColors.signal(daylight: daylight)
            cg.setFillColor(Theme.rgb(WidgetPalette.quiet.dark).cgColor)
            cg.addPath(UIBezierPath(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: height / 2).cgPath)
            cg.fillPath()
            let box = CGRect(x: 10, y: (height - light.height) / 2, width: light.width, height: light.height)
            cg.setFillColor(Theme.rgb(look.body).cgColor)
            cg.addPath(UIBezierPath(roundedRect: box, cornerRadius: light.width / 2).cgPath)
            cg.fillPath()
            let colors = [look.stop, look.caution, look.go].map { Theme.rgb($0) }
            for (index, color) in colors.enumerated() {
                let dot: CGFloat = 5
                let y = box.minY + 2 + CGFloat(index) * (light.height - 4) / 3 + ((light.height - 4) / 3 - dot) / 2
                cg.setFillColor(color.cgColor)
                cg.fillEllipse(in: CGRect(x: box.midX - dot / 2, y: y, width: dot, height: dot))
            }
            label.draw(at: CGPoint(x: box.maxX + 6, y: (height - textSize.height) / 2))
        }
    }
}

#endif
