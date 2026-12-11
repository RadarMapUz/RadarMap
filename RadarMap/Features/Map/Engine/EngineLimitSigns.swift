//
//  EngineLimitSigns.swift
//  RadarMap
//
//  Знаки лимита «60» у дороги на карте движка. Где и какие — LimitSigns
//  (чистая логика); здесь — слой, картинки знаков и когда пересчитывать.
//
//  Пересчёт — вне main и не на фиксе: в обзоре, когда видимая область
//  вышла из посчитанной с запасом; в поездке — через каждые
//  limitSignRecomputeMeters пути. Источник пишется только на смене набора.
//  Слой — над заслонками линии маршрута и под светофорами, заведениями и
//  значками приложения: камеры, светофоры и места его вытесняют, подписи
//  улиц уступают ему (под заслонками знак у линии маршрута пропадал бы
//  весь). Горячий телефон гасит слой видимостью и не считает.
//

#if canImport(MapLibre)
import CoreLocation
import MapKit
import MapLibre
import UIKit

@MainActor
final class EngineLimitSigns {

    static let sourceID = "radar-limit-signs"
    static let layerID = "radar-limit-signs"

    /// Что знает карта на этом применении модели.
    struct Input {
        /// Индекс лимитов; nil — знаков на этой карте нет (лимиты выключены, плитка машины).
        var index: LimitIndex?
        var revision: Int
        var region: MKCoordinateRegion
        var zoom: Double
        /// Карта следит за машиной (не осмотр пальцем).
        var following: Bool
        var driving: Bool
        var route: [CLLocationCoordinate2D]
        var routeProgress: Double
        var coordinate: CLLocationCoordinate2D
        var course: Double
        var daylight: Bool
        var hot: Bool
    }

    enum Mode: Equatable {
        case none, view, route, road
    }

    /// С чего посчитан набор.
    private struct Basis {
        var mode: Mode
        var revision: Int
        var box: LimitSigns.Box?
        var anchor: CLLocationCoordinate2D
        var progress: Double
        var routeKey: [Double]
        var course: Double
    }

    private enum Job: Sendable {
        case view(LimitIndex, LimitSigns.Box, focus: CLLocationCoordinate2D)
        case route(LimitIndex, [CLLocationCoordinate2D])
        case road(LimitIndex, from: CLLocationCoordinate2D, course: Double)
    }

    private struct Written: Equatable {
        var signs: [LimitSigns.Sign]
        var daylight: Bool
    }

    private var installed = false
    private var images: Set<String> = []
    private var written: Written?
    private var signs: [LimitSigns.Sign] = []
    private var basis: Basis?
    private var running = false
    private var queued: Input?
    private var generation = 0
    private var daylight = true
    private var shownHot: Bool?
    private weak var view: MLNMapView?
    private static var imageCache: [String: UIImage] = [:]

    /// Новый стиль: источника, слоя и картинок нет; набор остаётся и пишется заново.
    func styleLoaded() {
        installed = false
        images = []
        written = nil
        shownHot = nil
    }

    func update(_ input: Input, in view: MLNMapView) {
        guard let style = view.style else { return }
        self.view = view
        daylight = input.daylight
        install(in: style)
        if shownHot != input.hot {
            shownHot = input.hot
            style.layer(withIdentifier: Self.layerID)?.isVisible = !input.hot
        }
        guard !input.hot else { return }
        let mode = Self.mode(input)
        if mode == .none {
            basis = nil
            signs = []
            queued = nil
            generation += 1
        } else if needsRecompute(input, mode: mode) {
            if running {
                queued = input
            } else if let index = input.index {
                start(input, mode: mode, index: index)
            }
        }
        write(in: view)
    }

    /// Обзор — все знаки области; поездка при слежении — путь впереди:
    /// маршрут, без него — текущая дорога по курсу; без курса — ничего.
    static func mode(_ input: Input) -> Mode {
        guard input.index != nil, input.zoom >= AppConfig.limitSignMinZoom - 0.5 else { return .none }
        if input.driving, input.following {
            if input.route.count >= 2 { return .route }
            return input.course >= 0 ? .road : .none
        }
        return LimitSigns.Box(region: input.region).sizeMeters <= AppConfig.limitSignMaxViewMeters ? .view : .none
    }

    private func needsRecompute(_ input: Input, mode: Mode) -> Bool {
        guard let basis, basis.mode == mode, basis.revision == input.revision else { return true }
        switch mode {
        case .none:
            return false
        case .view:
            return !(basis.box?.contains(LimitSigns.Box(region: input.region)) ?? false)
        case .route:
            return basis.routeKey != Self.routeKey(input.route)
                || abs(input.routeProgress - basis.progress) >= AppConfig.limitSignRecomputeMeters
        case .road:
            return GeoMath.fastDistance(basis.anchor.latitude, basis.anchor.longitude,
                                        input.coordinate.latitude, input.coordinate.longitude)
                >= AppConfig.limitSignRecomputeMeters
                || GeoMath.angleDifference(basis.course, input.course) > AppConfig.limitSignContinueDegrees
        }
    }

    private static func routeKey(_ route: [CLLocationCoordinate2D]) -> [Double] {
        guard let first = route.first, let last = route.last else { return [] }
        return [Double(route.count), first.latitude, first.longitude, last.latitude, last.longitude]
    }

    private func start(_ input: Input, mode: Mode, index: LimitIndex) {
        let view = LimitSigns.Box(region: input.region)
        let box = mode == .view ? view.padded(by: AppConfig.limitSignViewPadShare) : nil
        let job: Job
        switch mode {
        case .view:
            job = .view(index, box ?? view, focus: view.center)
        case .route:
            job = .route(index, LimitSigns.slice(input.route, from: input.routeProgress))
        case .road:
            job = .road(index, from: input.coordinate, course: input.course)
        case .none:
            return
        }
        basis = Basis(mode: mode, revision: input.revision, box: box, anchor: input.coordinate,
                      progress: input.routeProgress, routeKey: Self.routeKey(input.route), course: input.course)
        running = true
        generation += 1
        let token = generation
        Task { [weak self] in
            let result = await Self.compute(job)
            self?.finish(result, token: token)
        }
    }

    private func finish(_ result: [LimitSigns.Sign], token: Int) {
        running = false
        if token == generation {
            signs = result
            if let view { write(in: view) }
        }
        if let next = queued, let view {
            queued = nil
            update(next, in: view)
        }
    }

    @concurrent
    private nonisolated static func compute(_ job: Job) async -> [LimitSigns.Sign] {
        switch job {
        case .view(let index, let box, let focus):
            // Дороги — чуть шире выдачи: у узла на краю области должны быть все соседи.
            return LimitSigns.inView(index.roads(in: box.padded(by: 0.1)), box: box, focus: focus)
        case .route(let index, let path):
            let samples = LimitSigns.samples(along: path) { point, bearing in
                index.matchHit(point, courseDegrees: bearing).map { (limit: $0.limit, cls: $0.cls) }
            }
            return LimitSigns.ahead(samples)
        case .road(let index, let from, let course):
            let meters = AppConfig.limitSignAheadMeters
            let dLat = meters / LimitSigns.Plane.metersPerDegree
            let dLon = meters / (LimitSigns.Plane.metersPerDegree * cos(from.latitude * .pi / 180))
            let box = LimitSigns.Box(minLatitude: from.latitude - dLat, maxLatitude: from.latitude + dLat,
                                     minLongitude: from.longitude - dLon, maxLongitude: from.longitude + dLon)
            return LimitSigns.ahead(LimitSigns.roadAhead(index.roads(in: box), from: from, course: course))
        }
    }

    // MARK: - Источник и слой

    private func write(in view: MLNMapView) {
        let wanted = Written(signs: signs, daylight: daylight)
        guard wanted != written, let style = view.style,
              let source = style.source(withIdentifier: Self.sourceID) as? MLNShapeSource else { return }
        written = wanted
        guard !signs.isEmpty else {
            source.shape = nil
            return
        }
        let features = signs.map { sign -> MLNPointFeature in
            let name = Self.imageName(limit: sign.limit, daylight: daylight)
            if !images.contains(name) {
                style.setImage(Self.image(limit: sign.limit, daylight: daylight), forName: name)
                images.insert(name)
            }
            let point = MLNPointFeature()
            point.coordinate = CLLocationCoordinate2D(latitude: sign.latitude, longitude: sign.longitude)
            point.attributes = ["icon": name, "sort": sign.kind.rawValue]
            return point
        }
        source.shape = MLNShapeCollectionFeature(shapes: features)
    }

    private func install(in style: MLNStyle) {
        guard !installed else { return }
        installed = true
        let source: MLNShapeSource
        if let existing = style.source(withIdentifier: Self.sourceID) as? MLNShapeSource {
            source = existing
        } else {
            source = MLNShapeSource(identifier: Self.sourceID, shape: nil)
            style.addSource(source)
        }
        guard style.layer(withIdentifier: Self.layerID) == nil else { return }
        let layer = MLNSymbolStyleLayer(identifier: Self.layerID, source: source)
        layer.minimumZoomLevel = Float(AppConfig.limitSignMinZoom)
        layer.iconImageName = NSExpression(forKeyPath: "icon")
        let zoom = AppConfig.limitSignMinZoom
        layer.iconScale = NSExpression(mglJSONObject: ["interpolate", ["linear"], ["zoom"], zoom, 0.8, zoom + 2.5, 1.0])
        // Появляется мягко, без щелчка на пороге масштаба.
        layer.iconOpacity = NSExpression(mglJSONObject: ["interpolate", ["linear"], ["zoom"], zoom, 0, zoom + 0.4, 1])
        // Знак уступает: камера, светофор, место — важнее.
        layer.iconAllowsOverlap = NSExpression(forConstantValue: false)
        layer.iconIgnoresPlacement = NSExpression(forConstantValue: false)
        layer.iconPadding = NSExpression(forConstantValue: 2)
        layer.iconPitchAlignment = NSExpression(forConstantValue: "viewport")
        layer.iconRotationAlignment = NSExpression(forConstantValue: "viewport")
        layer.symbolSortKey = NSExpression(forKeyPath: "sort")
        if let routeGuard = EngineModernStyle.routeGuardLayers.last.flatMap({ style.layer(withIdentifier: $0.id) }) {
            style.insertLayer(layer, above: routeGuard)
        } else if let markers = ["hotspot-zone", EngineMapStyle.tripodPlaceLayerID, "cng-status", "road-events",
                                 "camera-halo"].lazy.compactMap({ style.layer(withIdentifier: $0) }).first {
            style.insertLayer(layer, below: markers)
        } else {
            style.addLayer(layer)
        }
    }

    // MARK: - Знак

    /// Белый круг, кант и цифра — как SpeedLimitSign. Кант — приглушённый
    /// красный дорожного знака (MapIconColors.stopSign): красное на карте —
    /// камера. Ночью круг светлый, но не белый: белое пятно слепит на графите.
    private enum Look {
        static let paperDay: UInt32 = 0xFFFFFF
        static let paperNight: UInt32 = MapIconColors.signalNightRim
        static let ring: UInt32 = MapIconColors.stopSign
        static let ink: UInt32 = MapIconColors.ink
        static let edge: UInt32 = 0x000000
    }

    static func imageName(limit: Int, daylight: Bool) -> String {
        "radar-limit-\(limit)-\(daylight ? "d" : "n")"
    }

    static func image(limit: Int, daylight: Bool) -> UIImage {
        let name = imageName(limit: limit, daylight: daylight)
        if let cached = imageCache[name] { return cached }
        let diameter = AppConfig.limitSignDiameter
        let edge: CGFloat = 1
        let side = diameter + edge * 2
        let image = UIGraphicsImageRenderer(size: CGSize(width: side, height: side)).image { _ in
            // Тонкая тень-кромка днём отделяет белый круг от светлой карты.
            if daylight {
                Theme.rgb(Look.edge, 0.22).setFill()
                UIBezierPath(ovalIn: CGRect(x: 0, y: 0, width: side, height: side)).fill()
            }
            let disc = CGRect(x: edge, y: edge, width: diameter, height: diameter)
            Theme.rgb(daylight ? Look.paperDay : Look.paperNight).setFill()
            UIBezierPath(ovalIn: disc).fill()
            let ringWidth = diameter * 0.12
            let ring = UIBezierPath(ovalIn: disc.insetBy(dx: ringWidth / 2, dy: ringWidth / 2))
            ring.lineWidth = ringWidth
            Theme.rgb(Look.ring).setStroke()
            ring.stroke()
            let size = diameter * (limit >= 100 ? 0.36 : 0.44)
            let base = UIFont.systemFont(ofSize: size, weight: .bold)
            let font = base.fontDescriptor.withDesign(.rounded).map { UIFont(descriptor: $0, size: size) } ?? base
            let attributes: [NSAttributedString.Key: Any] = [
                .font: font, .foregroundColor: Theme.rgb(Look.ink), .kern: limit >= 100 ? -0.4 : 0]
            let text = "\(limit)" as NSString
            let box = text.size(withAttributes: attributes)
            text.draw(at: CGPoint(x: (side - box.width) / 2, y: (side - box.height) / 2), withAttributes: attributes)
        }
        imageCache[name] = image
        return image
    }
}
#endif
