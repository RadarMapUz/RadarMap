//
//  EngineHistoryLayers.swift
//  RadarMap
//
//  Слои «Карты проездов» на движке (HistoryMapContent): два слоя линий —
//  подложка цвета фона и линия цвета маршрута, ширина и яркость из данных, —
//  и точки камер картинками, нарисованными как прежний маркер на карте
//  Apple: круг цвета состояния, белое кольцо, цифра проездов. Источники
//  пишутся только на смене линий, точек, выбора или темы.
//
//  Главный экран и машина этих слоёв не ставят: без содержимого модуль
//  ничего не делает.
//

#if canImport(MapLibre)
import MapLibre
import SwiftUI
import UIKit

final class EngineHistoryLayers {

    static let linesSourceID = "radar-history-lines"
    static let dotsSourceID = "radar-history-dots"
    static let casingLayer = "radar-history-casing"
    static let lineLayer = "radar-history-line"
    static let dotLayer = "radar-history-dots"

    private var installed = false
    private var writtenLinesKey: Int?
    private var writtenDots: [HistoryMapContent.Dot]?
    private var writtenSelected: Int?
    private var paintedDaylight: Bool?
    /// Картинки точек, уже лежащие в стиле.
    private var images: Set<String> = []

    /// Новый стиль: источников, слоёв и картинок нет — поставить заново.
    func styleLoaded() {
        installed = false
        writtenLinesKey = nil
        writtenDots = nil
        writtenSelected = nil
        paintedDaylight = nil
        images = []
    }

    /// Названия городов и посёлков на карте истории и на снимках не нужны:
    /// «Ташкент» ложился поверх точек камер и старта поездки.
    static func hideSettlementNames(in style: MLNStyle) {
        for id in ["place-city", "place-city-capital", "place-town", "place-village"] {
            style.layer(withIdentifier: id)?.isVisible = false
        }
    }

    func update(_ content: HistoryMapContent?, selected: Int?, daylight: Bool, in view: MLNMapView) {
        guard let content, let style = view.style else { return }
        if !installed {
            install(in: style)
            Self.hideSettlementNames(in: style)
        }
        let themeChanged = paintedDaylight != daylight
        if themeChanged {
            paintedDaylight = daylight
            (style.layer(withIdentifier: Self.casingLayer) as? MLNLineStyleLayer)?.lineColor =
                NSExpression(forConstantValue: Self.resolved(Theme.background, daylight: daylight))
            (style.layer(withIdentifier: Self.lineLayer) as? MLNLineStyleLayer)?.lineColor =
                NSExpression(forConstantValue: Self.resolved(Theme.route, daylight: daylight))
        }
        if content.linesKey != writtenLinesKey {
            writtenLinesKey = content.linesKey
            (style.source(withIdentifier: Self.linesSourceID) as? MLNShapeSource)?.shape =
                MLNShapeCollectionFeature(shapes: content.lines.map { line in
                    var points = line.coordinates
                    let feature = MLNPolylineFeature(coordinates: &points, count: UInt(points.count))
                    feature.attributes = ["w": line.width, "o": line.opacity,
                                          "cw": line.casingWidth, "co": line.casingOpacity]
                    return feature
                })
        }
        guard themeChanged || content.dots != writtenDots || selected != writtenSelected else { return }
        writtenDots = content.dots
        writtenSelected = selected
        let points = content.dots.map { dot -> MLNPointFeature in
            let isSelected = dot.id == selected
            let name = Self.imageName(dot, selected: isSelected, daylight: daylight)
            if !images.contains(name) {
                style.setImage(Self.dotImage(dot, selected: isSelected, daylight: daylight), forName: name)
                images.insert(name)
            }
            let point = MLNPointFeature()
            point.coordinate = dot.coordinate
            point.attributes = ["id": dot.id, "icon": name, "rank": dot.rank(selected: isSelected)]
            return point
        }
        (style.source(withIdentifier: Self.dotsSourceID) as? MLNShapeSource)?.shape =
            MLNShapeCollectionFeature(shapes: points)
    }

    /// Точка под пальцем (квадрат 44 pt) — ближайшая к пальцу.
    func dot(at point: CGPoint, in view: MLNMapView) -> Int? {
        guard installed else { return nil }
        let rect = CGRect(x: point.x - 22, y: point.y - 22, width: 44, height: 44)
        let features = view.visibleFeatures(in: rect, styleLayerIdentifiers: [Self.dotLayer])
        return features.compactMap { feature -> (id: Int, distance: CGFloat)? in
            guard let id = (feature.attribute(forKey: "id") as? NSNumber)?.intValue else { return nil }
            let at = view.convert(feature.coordinate, toPointTo: view)
            return (id, hypot(at.x - point.x, at.y - point.y))
        }.min { $0.distance < $1.distance }?.id
    }

    private func install(in style: MLNStyle) {
        installed = true
        let lines = source(Self.linesSourceID, in: style)
        let dots = source(Self.dotsSourceID, in: style)
        // Над дорогами и маршрутом, под слоями камер приложения (здесь они пусты).
        let anchor = ["cng-status", "road-events", "camera-halo", "camera-dot", "camera-icons"].lazy
            .compactMap { style.layer(withIdentifier: $0) }.first

        func insert(_ layer: MLNStyleLayer) {
            guard style.layer(withIdentifier: layer.identifier) == nil else { return }
            if let anchor { style.insertLayer(layer, below: anchor) } else { style.addLayer(layer) }
        }

        for (id, width, opacity) in [(Self.casingLayer, "cw", "co"), (Self.lineLayer, "w", "o")] {
            let layer = MLNLineStyleLayer(identifier: id, source: lines)
            if id == Self.casingLayer { layer.predicate = NSPredicate(format: "cw > 0") }
            layer.lineWidth = NSExpression(forKeyPath: width)
            layer.lineOpacity = NSExpression(forKeyPath: opacity)
            layer.lineCap = NSExpression(forConstantValue: "round")
            layer.lineJoin = NSExpression(forConstantValue: "round")
            insert(layer)
        }

        // Ни одна точка не уступает место подписи или соседке: камера,
        // пропавшая с карты проездов, — пропавший ответ на вопрос экрана.
        let symbols = MLNSymbolStyleLayer(identifier: Self.dotLayer, source: dots)
        symbols.iconImageName = NSExpression(forKeyPath: "icon")
        symbols.iconAllowsOverlap = NSExpression(forConstantValue: true)
        symbols.iconIgnoresPlacement = NSExpression(forConstantValue: true)
        symbols.symbolSortKey = NSExpression(forKeyPath: "rank")
        symbols.iconPitchAlignment = NSExpression(forConstantValue: "viewport")
        insert(symbols)
    }

    private func source(_ id: String, in style: MLNStyle) -> MLNShapeSource {
        if let existing = style.source(withIdentifier: id) as? MLNShapeSource { return existing }
        let source = MLNShapeSource(identifier: id, shape: nil)
        style.addSource(source)
        return source
    }

    // MARK: - Картинка точки

    private static func imageName(_ dot: HistoryMapContent.Dot, selected: Bool, daylight: Bool) -> String {
        let verdict: String
        switch dot.verdict {
        case .clean: verdict = "c"
        case .edge: verdict = "e"
        case .over: verdict = "o"
        case .unknown: verdict = "u"
        }
        return "radar-history-\(verdict)-\(dot.times)-\(selected ? 1 : 0)-\(daylight ? "d" : "n")"
    }

    private static func resolved(_ color: Color, daylight: Bool) -> UIColor {
        UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: daylight ? .light : .dark))
    }

    /// Тот же маркер, что был на карте Apple: заливка `PassVerdict.mark`,
    /// цифра цветом фона (заливки ночью светлые — белая не читалась бы),
    /// белое кольцо; выбранная — крупнее на четверть и с кольцом толще.
    /// Без тени: кольцо и так отделяет точку от подложки.
    static func dotImage(_ dot: HistoryMapContent.Dot, selected: Bool, daylight: Bool) -> UIImage {
        let diameter = CGFloat(dot.diameter)
        let ring: CGFloat = selected ? 3 : 1.5
        let scale: CGFloat = selected ? 1.25 : 1
        let side = ceil((diameter + ring) * scale)
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side)).image { context in
            let cg = context.cgContext
            cg.translateBy(x: side / 2, y: side / 2)
            cg.scaleBy(x: scale, y: scale)
            let circle = CGRect(x: -diameter / 2, y: -diameter / 2, width: diameter, height: diameter)
            resolved(dot.verdict.mark, daylight: daylight).setFill()
            UIBezierPath(ovalIn: circle).fill()
            if let label = dot.label {
                let size = diameter * 0.42
                let base = UIFont.systemFont(ofSize: size, weight: .bold)
                let font = base.fontDescriptor.withDesign(.rounded).map { UIFont(descriptor: $0, size: size) } ?? base
                let attributes: [NSAttributedString.Key: Any] = [
                    .font: font, .foregroundColor: resolved(Theme.background, daylight: daylight)]
                let text = label as NSString
                let box = text.size(withAttributes: attributes)
                text.draw(at: CGPoint(x: -box.width / 2, y: -box.height / 2), withAttributes: attributes)
            }
            let edge = UIBezierPath(ovalIn: circle)
            edge.lineWidth = ring
            resolved(Theme.onAccentFill, daylight: daylight).withAlphaComponent(selected ? 1 : 0.85).setStroke()
            edge.stroke()
        }
    }
}
#endif
