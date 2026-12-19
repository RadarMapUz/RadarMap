//
//  EngineDestinationBuilding.swift
//  RadarMap
//
//  Последний километр поездки: дом цели выделен тоном, над ним — номер
//  крупной плашкой (владелец, 14.12; у Google с 2025 — подсветка здания
//  цели). Водитель ищет глазами не точку, а дом: «вон тот, 26а».
//
//  Дом цели исключается из слоя домов основы фильтром по id и рисуется
//  двойником этого слоя — та же геометрия, высота и основание, свой тон.
//  Объём поверх дома мерцал гранями (два объёма в одном месте) и
//  расходился кромкой с крышей (владелец: «мерцает по мере приближения»),
//  а цвет слоя основы переписывают стиль поездки и сумерки. Дом —
//  нарисованный у точки цели (AlongRouteDetail.building), номер — из слоя
//  housenumber внутри контура, иначе из адреса цели.
//

#if canImport(MapLibre)
import CoreLocation
import MapLibre
import UIKit
import os

@MainActor
final class EngineDestinationBuilding {
    static let numberSourceID = "destination-number"
    static let numberID = "destination-number"
    /// Слои домов основы, которым меняется цвет: объём и плоский (горячий телефон).
    static let buildingLayers = ["building-3d", "building-flat"]

    private var target: CLLocationCoordinate2D?
    private var building: MLNPolygonFeature?
    private var number: String?
    private var searched = false
    private var triedAt: TimeInterval = 0
    private var tries = 0
    private var written: Written?
    /// Исходный фильтр слоёв домов — чтобы вернуть дом цели ровно как было.
    private var baseFilter: [String: NSPredicate?] = [:]
    private var tinted: Written?

    private struct Written: Equatable {
        var building: String?
        var number: String?
        var daylight: Bool
    }

    /// Над домом цели стоит его номер — флажок финиша тогда не нужен: две
    /// метки-капли у одной цели (19.12) читались двумя разными местами.
    var showsNumber: Bool { written?.number != nil }

    func styleLoaded(_ style: MLNStyle) {
        written = nil
        tinted = nil
        baseFilter = [:]
        for id in Self.buildingLayers {
            if let layer = style.layer(withIdentifier: id) as? MLNVectorStyleLayer {
                baseFilter[id] = .some(layer.predicate)
            }
        }
    }

    /// `active` — поездка и цель ближе `destinationHighlightMeters`.
    func update(destination: CLLocationCoordinate2D?, active: Bool, address: String?, daylight: Bool,
                in view: MLNMapView) {
        guard let style = view.style else { return }
        install(in: style)
        guard active, let destination else {
            clear(style)
            return
        }
        if target.map({ GeoMath.fastDistance($0.latitude, $0.longitude, destination.latitude,
                                             destination.longitude) > 1 }) ?? true {
            clear(style)
            target = destination
        }
        let now = ProcessInfo.processInfo.systemUptime
        if building == nil, tries < AppConfig.destinationBuildingMaxTries,
           now - triedAt >= AppConfig.destinationBuildingRetrySeconds {
            triedAt = now
            search(around: destination, address: address, in: view, style: style)
        }
        guard searched else { return }
        let wanted = Written(building: Self.key(building), number: number, daylight: daylight)
        guard wanted != written else {
            syncTwins(in: style)
            return
        }
        written = wanted
        tint(wanted, in: style)
        if let number {
            let mark = MLNPointFeature()
            mark.coordinate = building.map(Self.centre) ?? destination
            let image = "radar-destination-number-\(number)-\(daylight ? "d" : "n")"
            if style.image(forName: image) == nil {
                style.setImage(Self.pill(number, daylight: daylight), forName: image)
            }
            mark.attributes = ["icon": image]
            (style.source(withIdentifier: Self.numberSourceID) as? MLNShapeSource)?.shape = mark
        } else {
            (style.source(withIdentifier: Self.numberSourceID) as? MLNShapeSource)?.shape = nil
        }
    }

    // MARK: - Поиск

    /// Дома — те, что карта нарисовала у точки цели: фильтр `within` движка
    /// понимает только точки и линии, контуры домов он не отбирает, а
    /// запрос по кадру дёшев и точен. Цель за кадром — ждём, попытка не в счёт.
    private func search(around point: CLLocationCoordinate2D, address: String?, in view: MLNMapView,
                        style: MLNStyle) {
        var polygons: [MLNPolygonFeature] = []
        let screen = view.convert(point, toPointTo: view)
        let layers = Set(Self.buildingLayers.filter { style.layer(withIdentifier: $0)?.isVisible == true })
        if view.bounds.contains(screen), !layers.isEmpty {
            tries += 1
            let reach = CGFloat(AppConfig.destinationBuildingQueryPoints)
            let rect = CGRect(x: screen.x - reach, y: screen.y - reach, width: reach * 2, height: reach * 2)
            polygons = view.visibleFeatures(in: rect, styleLayerIdentifiers: layers).compactMap(Self.outer)
        }
        let rings = polygons.map(Self.ring)
        if let index = AlongRouteDetail.building(at: point, among: rings,
                                                 within: AppConfig.destinationBuildingSearchMeters) {
            building = polygons[index]
        }
        let source = style.sources.compactMap { $0 as? MLNVectorTileSource }
            .first { $0.identifier == "openmaptiles" }
        number = building.flatMap { building in source.flatMap { Self.tileNumber(inside: building, source: $0) } }
            ?? address.flatMap(AlongRouteDetail.houseNumber(inAddress:))
        Log.app.info("здание цели: домов рядом \(rings.count, privacy: .public), выбран \(Self.key(self.building) ?? "—", privacy: .public), номер \(self.number ?? "—", privacy: .public)")
        // Плашку ставим сразу (номер из адреса), дом выделится повтором,
        // когда цель войдёт в кадр.
        searched = true
    }

    /// Номер дома из тайлов внутри контура — точнее адреса из поиска.
    private static func tileNumber(inside building: MLNPolygonFeature, source: MLNVectorTileSource) -> String? {
        var outer = ring(building)
        guard outer.count >= 4 else { return nil }
        let inside = NSPredicate(format: "SELF IN %@", MLNPolygon(coordinates: &outer, count: UInt(outer.count)))
        for feature in source.features(sourceLayerIdentifiers: ["housenumber"], predicate: inside) {
            if let value = feature.attribute(forKey: "housenumber") as? String,
               !value.isEmpty, value.count <= AppConfig.houseNumberMaxLength {
                return value
            }
        }
        return nil
    }

    /// id дома в тайле строкой; nil — у дома id нет, выделять нечем.
    private static func key(_ building: MLNPolygonFeature?) -> String? {
        guard let id = building?.identifier else { return nil }
        return "\(id)"
    }

    private static func outer(_ feature: MLNFeature) -> MLNPolygonFeature? {
        if let polygon = feature as? MLNPolygonFeature { return polygon }
        if let multi = feature as? MLNMultiPolygonFeature, let first = multi.polygons.first {
            let polygon = MLNPolygonFeature(coordinates: first.coordinates, count: first.pointCount)
            polygon.attributes = multi.attributes
            polygon.identifier = multi.identifier
            return polygon
        }
        return nil
    }

    private static func ring(_ polygon: MLNPolygon) -> [CLLocationCoordinate2D] {
        var out = [CLLocationCoordinate2D](repeating: .init(), count: Int(polygon.pointCount))
        polygon.getCoordinates(&out, range: NSRange(location: 0, length: Int(polygon.pointCount)))
        return out
    }

    private static func centre(_ polygon: MLNPolygon) -> CLLocationCoordinate2D {
        let points = ring(polygon)
        guard !points.isEmpty else { return polygon.coordinate }
        let lat = points.map(\.latitude).reduce(0, +) / Double(points.count)
        let lon = points.map(\.longitude).reduce(0, +) / Double(points.count)
        return CLLocationCoordinate2D(latitude: lat, longitude: lon)
    }

    // MARK: - Дом цели

    /// Тон дома цели: светлый голубой днём, приглушённый синий ночью — дом
    /// заметен среди серых, но не спорит с линией маршрута и камерой.
    static func tone(daylight: Bool) -> UInt32 { daylight ? 0xC9DCF8 : 0x3A5482 }

    /// Свои слои — копии слоёв домов основы (тот же источник, высота, основание),
    /// но только для дома цели: id == X. Из слоя основы этот дом исключён
    /// фильтром, так что грани не накладываются (не мерцают), а цвет домов
    /// основы, который переписывают стиль поездки и сумерки, не трогается.
    private static func ownID(_ base: String) -> String { "destination-\(base)" }

    private func installTwins(in style: MLNStyle) {
        guard let source = style.source(withIdentifier: "openmaptiles") else { return }
        for id in Self.buildingLayers where style.layer(withIdentifier: Self.ownID(id)) == nil {
            if let base = style.layer(withIdentifier: id) as? MLNFillExtrusionStyleLayer {
                let twin = MLNFillExtrusionStyleLayer(identifier: Self.ownID(id), source: source)
                twin.sourceLayerIdentifier = "building"
                twin.minimumZoomLevel = base.minimumZoomLevel
                twin.fillExtrusionHeight = base.fillExtrusionHeight
                twin.fillExtrusionBase = base.fillExtrusionBase
                twin.fillExtrusionOpacity = base.fillExtrusionOpacity
                twin.fillExtrusionHasVerticalGradient = base.fillExtrusionHasVerticalGradient
                twin.predicate = Self.nobody
                style.insertLayer(twin, above: base)
            } else if let base = style.layer(withIdentifier: id) as? MLNFillStyleLayer {
                let twin = MLNFillStyleLayer(identifier: Self.ownID(id), source: source)
                twin.sourceLayerIdentifier = "building"
                twin.minimumZoomLevel = base.minimumZoomLevel
                twin.predicate = Self.nobody
                style.insertLayer(twin, above: base)
            }
        }
    }

    private static let nobody = NSPredicate(mglJSONObject: ["==", ["id"], -1])

    private func tint(_ wanted: Written, in style: MLNStyle) {
        installTwins(in: style)
        syncTwins(in: style)
        guard wanted.building != tinted?.building || wanted.daylight != tinted?.daylight else { return }
        tinted = wanted
        let colour = NSExpression(forConstantValue: Theme.rgb(Self.tone(daylight: wanted.daylight)))
        for id in Self.buildingLayers {
            guard let base = style.layer(withIdentifier: id) as? MLNVectorStyleLayer,
                  let twin = style.layer(withIdentifier: Self.ownID(id)) as? MLNVectorStyleLayer else { continue }
            let original = baseFilter[id] ?? nil
            if let building = wanted.building, let numeric = Double(building) {
                let this = NSPredicate(mglJSONObject: ["==", ["id"], numeric])
                let others = NSCompoundPredicate(notPredicateWithSubpredicate: this)
                base.predicate = original.map { NSCompoundPredicate(andPredicateWithSubpredicates: [$0, others]) }
                    ?? others
                twin.predicate = original.map { NSCompoundPredicate(andPredicateWithSubpredicates: [$0, this]) }
                    ?? this
            } else {
                base.predicate = original
                twin.predicate = Self.nobody
            }
            (twin as? MLNFillExtrusionStyleLayer)?.fillExtrusionColor = colour
            (twin as? MLNFillStyleLayer)?.fillColor = colour
        }
    }

    /// Двойник видим, когда видим слой основы (сверху объём гаснет — плоский дом).
    private func syncTwins(in style: MLNStyle) {
        for id in Self.buildingLayers {
            guard let base = style.layer(withIdentifier: id),
                  let twin = style.layer(withIdentifier: Self.ownID(id)),
                  twin.isVisible != base.isVisible else { continue }
            twin.isVisible = base.isVisible
        }
    }

    // MARK: - Плашка

    private func install(in style: MLNStyle) {
        guard style.source(withIdentifier: Self.numberSourceID) == nil else { return }
        let numbers = MLNShapeSource(identifier: Self.numberSourceID, shape: nil)
        style.addSource(numbers)
        let label = MLNSymbolStyleLayer(identifier: Self.numberID, source: numbers)
        label.iconImageName = NSExpression(mglJSONObject: ["get", "icon"])
        label.iconAnchor = NSExpression(forConstantValue: "bottom")
        label.iconAllowsOverlap = NSExpression(forConstantValue: true)
        label.iconIgnoresPlacement = NSExpression(forConstantValue: true)
        label.iconPitchAlignment = NSExpression(forConstantValue: "viewport")
        label.iconRotationAlignment = NSExpression(forConstantValue: "viewport")
        style.addLayer(label)
    }

    private func clear(_ style: MLNStyle) {
        guard target != nil || written != nil else { return }
        target = nil
        building = nil
        number = nil
        searched = false
        tries = 0
        triedAt = 0
        written = nil
        tint(Written(building: nil, number: nil, daylight: tinted?.daylight ?? true), in: style)
        (style.source(withIdentifier: Self.numberSourceID) as? MLNShapeSource)?.shape = nil
    }

    /// Плашка номера: цвет маршрута, белый крупный номер, хвостик вниз — к дому.
    static func pill(_ text: String, daylight: Bool) -> UIImage {
        let font = UIFont.systemFont(ofSize: 20, weight: .bold)
        let label = NSAttributedString(string: text, attributes: [.font: font, .foregroundColor: UIColor.white])
        let textSize = label.size()
        let height: CGFloat = 34, tail: CGFloat = 7
        let size = CGSize(width: max(height, textSize.width + 24), height: height + tail)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 3
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            let cg = context.cgContext
            let body = Theme.rgb(daylight ? RouteColors.body.day : RouteColors.body.night)
            cg.setFillColor(body.cgColor)
            cg.addPath(UIBezierPath(roundedRect: CGRect(x: 0, y: 0, width: size.width, height: height),
                                    cornerRadius: height / 2).cgPath)
            cg.fillPath()
            cg.move(to: CGPoint(x: size.width / 2 - tail, y: height - 1))
            cg.addLine(to: CGPoint(x: size.width / 2, y: height + tail))
            cg.addLine(to: CGPoint(x: size.width / 2 + tail, y: height - 1))
            cg.closePath()
            cg.fillPath()
            label.draw(at: CGPoint(x: (size.width - textSize.width) / 2, y: (height - textSize.height) / 2))
        }
    }
}
#endif
