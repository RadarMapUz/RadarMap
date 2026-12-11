//
//  EngineLimitSigns.swift
//  RadarMap
//
//  Знаки лимита «60» у дороги на карте движка. Где и какие — LimitSigns,
//  когда считать — LimitSignPlan (чистая логика); здесь — слой, картинки
//  знаков и расчёт вне main.
//
//  Порядок слоёв (символы раскладываются сверху вниз): знак лежит над
//  заслонками линии маршрута — под ними знак у линии маршрута пропадал бы
//  весь, — значит, подписи улиц уступают знаку. Заправки и парковки
//  основы лежат в шаблоне ниже подписей улиц и проиграли бы знаку, поэтому
//  их слои переносятся над знаком: заправка у маршрута важнее повтора
//  «60». Светофоры, места, камеры и значки приложения — выше и так.
//  Горячий телефон гасит слой видимостью и не считает.
//

#if canImport(MapLibre)
import CoreLocation
import MapKit
import MapLibre
import UIKit

@MainActor
final class EngineLimitSigns {

    /// Снос без прыжка на актор — обход падения isolated deinit на iOS 26 (см. MapState).
    nonisolated deinit {}

    static let sourceID = "radar-limit-signs"
    static let layerID = "radar-limit-signs"
    /// Слои основы, которые важнее знака и переносятся над ним.
    static let yieldTo = MapDetailLayers.fuel + MapDetailLayers.parkingIcons

    /// Что знает карта на этом применении модели.
    struct Input {
        /// Индекс лимитов; nil — знаков на этой карте нет (лимиты выключены, плитка машины).
        var index: LimitIndex?
        var revision: Int
        var region: MKCoordinateRegion
        var zoom: Double
        var following: Bool
        var driving: Bool
        var route: [CLLocationCoordinate2D]
        var routeProgress: Double
        var coordinate: CLLocationCoordinate2D
        var course: Double
        var daylight: Bool
        var hot: Bool

        var situation: LimitSignPlan.Situation {
            LimitSignPlan.Situation(hasIndex: index != nil, revision: revision,
                                    view: LimitSigns.Box(region: region), zoom: zoom,
                                    following: following, driving: driving,
                                    routeKey: LimitSignPlan.routeKey(route), routeProgress: routeProgress,
                                    coordinate: coordinate, course: course)
        }
    }

    private enum Job: Sendable {
        case view(LimitIndex, LimitSigns.Box)
        case route(LimitIndex, [CLLocationCoordinate2D], from: Double)
        case road(LimitIndex, from: CLLocationCoordinate2D, course: Double)
    }

    private struct Written: Equatable {
        var signs: [LimitSigns.Sign]
        var daylight: Bool
    }

    private var installed = false
    private var images: Set<String> = []
    private var written: Written?
    /// Посчитанный набор: в обзоре — вся область с запасом, без потолка экрана.
    private var signs: [LimitSigns.Sign] = []
    /// Режим, для которого собран `signs`: смена `basis` в `start` не должна
    /// снимать потолок экрана со старого набора обзора, пока новый не готов.
    private var signsMode: LimitSignPlan.Mode = .none
    private var basis: LimitSignPlan.Basis?
    private var running = false
    private var generation = 0
    /// Последний вход: тема, нагрев и область всегда отсюда, а не из входа,
    /// с которым начинался расчёт.
    private var latest: Input?
    private var shownHot: Bool?
    private weak var view: MLNMapView?
    private static var imageCache: [String: UIImage] = [:]

    /// Остановка при разборе карты: фоновый расчёт ничего не запишет.
    func cancel() {
        generation += 1
        running = false
        latest = nil
        view = nil
        basis = nil
        signs = []
        signsMode = .none
        written = nil
    }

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
        latest = input
        install(in: style)
        if shownHot != input.hot {
            shownHot = input.hot
            style.layer(withIdentifier: Self.layerID)?.isVisible = !input.hot
        }
        guard !input.hot else { return }
        let situation = input.situation
        let mode = LimitSignPlan.mode(situation)
        if mode == .none {
            basis = nil
            signs = []
            signsMode = .none
            generation += 1
        } else if !running, LimitSignPlan.needsRecompute(basis, situation, mode: mode), let index = input.index {
            start(situation, mode: mode, index: index, route: input.route)
        }
        write(in: view)
    }

    private func start(_ situation: LimitSignPlan.Situation, mode: LimitSignPlan.Mode, index: LimitIndex,
                       route: [CLLocationCoordinate2D]) {
        let next = LimitSignPlan.basis(for: situation, mode: mode)
        let job: Job
        switch mode {
        case .view:
            job = .view(index, next.frame ?? situation.view)
        case .route:
            job = .route(index, route, from: situation.routeProgress)
        case .road:
            job = .road(index, from: situation.coordinate, course: situation.course)
        case .none:
            return
        }
        basis = next
        running = true
        generation += 1
        let token = generation
        Task { [weak self] in
            let result = await Self.compute(job)
            self?.finish(result, mode: mode, token: token)
        }
    }

    private func finish(_ result: [LimitSigns.Sign], mode: LimitSignPlan.Mode, token: Int) {
        running = false
        if token == generation {
            signs = result
            signsMode = mode
        }
        // Пока считали, могли сдвинуться, остыть или сменить тему: решает последний вход.
        if let latest, let view { update(latest, in: view) }
    }

    @concurrent
    private nonisolated static func compute(_ job: Job) async -> [LimitSigns.Sign] {
        switch job {
        case .view(let index, let frame):
            // Дороги — чуть шире выдачи: у узла на краю области должны быть все соседи.
            return LimitSigns.inView(index.roads(in: frame.padded(by: AppConfig.limitSignRoadsPadShare)),
                                     box: frame, focus: frame.center)
        case .route(let index, let route, let from):
            let path = LimitSigns.slice(route, from: from)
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

    /// В обзоре — потолок по видимой области (с полями), а не по посчитанной:
    /// сдвиг в пределах запаса не оставляет пол-экрана без знаков.
    private func write(in view: MLNMapView) {
        guard let latest else { return }
        let shown = signsMode == .view
            ? LimitSigns.visible(signs, in: LimitSigns.Box(region: latest.region)
                .padded(by: AppConfig.limitSignVisiblePadShare))
            : signs
        let wanted = Written(signs: shown, daylight: latest.daylight)
        guard wanted != written, let style = view.style,
              let source = style.source(withIdentifier: Self.sourceID) as? MLNShapeSource else { return }
        written = wanted
        guard !shown.isEmpty else {
            source.shape = nil
            return
        }
        let daylight = latest.daylight
        let features = shown.map { sign -> MLNPointFeature in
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
        // Знак уступает всему, что разложено раньше (выше по стилю).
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
        // Заправки и парковки — над знаком (в обратном порядке, чтобы их взаимный порядок сохранился).
        for id in Self.yieldTo.reversed() {
            guard let poi = style.layer(withIdentifier: id) else { continue }
            style.removeLayer(poi)
            style.insertLayer(poi, above: layer)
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
