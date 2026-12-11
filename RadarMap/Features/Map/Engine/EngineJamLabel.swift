//
//  EngineJamLabel.swift
//  RadarMap
//
//  Подпись у пробки на линии маршрута: «ещё 650 м» у конца, «пробка 800 м» у
//  начала. Что и где — JamEndLabel (чистая логика); здесь — одна точка в
//  своём источнике и картинка плашки.
//
//  Источник пишется только на смене подписи (число шагом 50 м / 0,1 км,
//  место, цвет, тема линии), а не на фиксе: запись будит раскладку символов.
//  На горячем телефоне слой гаснет видимостью (EngineMapView.hotHiddenLayers).
//

#if canImport(MapLibre)
import CoreLocation
import MapLibre
import UIKit

@MainActor
final class EngineJamLabel {

    private var tracker = JamEndLabel.Tracker()
    /// Что лежит в источнике; nil — неизвестно (новый стиль).
    private var written: Written?

    private struct Written: Equatable {
        var label: JamEndLabel.Label?
        var daylight: Bool
        var text: String
    }

    /// Новый стиль: источник пуст, картинок плашек нет.
    func styleLoaded() { written = nil }

    /// - Parameters:
    ///   - input: пробки линии и место машины (EngineRouteLine.jamInput); nil —
    ///     маршрута нет или подпись на этой карте не нужна.
    ///   - routeDaylight: тема линии маршрута — плашка того же цвета, что
    ///     кусок пробки под ней.
    func update(_ input: (pieces: [RouteTraffic.Piece], along: Double)?, routeDaylight: Bool,
                point: (Double) -> CLLocationCoordinate2D?, in view: MLNMapView) {
        let label = tracker.update(pieces: input?.pieces ?? [], along: input?.along)
        let text = label.map(Self.text) ?? ""
        let wanted = Written(label: label, daylight: routeDaylight, text: text)
        if let written {
            guard wanted != written, written.label != nil || label != nil else { return }
        } else if label == nil {
            // Источник после загрузки стиля и так пуст.
            written = wanted
            return
        }
        guard let style = view.style,
              let source = style.source(withIdentifier: EngineMapStyle.jamLabelSource) as? MLNShapeSource else { return }
        written = wanted
        guard let label, let coordinate = point(label.along) else {
            source.shape = nil
            return
        }
        let image = EngineMapStyle.jamLabelImage(level: label.level, daylight: routeDaylight)
        if style.image(forName: image) == nil {
            style.setImage(Self.pillImage(level: label.level, daylight: routeDaylight), forName: image)
        }
        let fill = JamEndLabel.Look.fill(level: label.level, daylight: routeDaylight)
        let mark = MLNPointFeature()
        mark.coordinate = coordinate
        mark.attributes = ["text": text, "icon": image,
                           "ink": RouteColors.hex(JamEndLabel.Look.ink(on: fill))]
        source.shape = mark
    }

    static func text(_ label: JamEndLabel.Label) -> String {
        let distance = Formatting.distance(Double(label.meters))
        switch label.kind {
        case .inside: return String(format: String(localized: "ещё %@"), distance)
        case .ahead: return String(format: String(localized: "пробка %@"), distance)
        }
    }

    // MARK: - Плашка

    /// Радиус капсулы, pt: высота плашки — строка 13 pt и поля по 3 pt.
    private static let radius: CGFloat = 10
    private static let rimWidth: CGFloat = 1.5

    /// Капсула цвета пробки с белой каймой; середина растягивается под текст
    /// (icon-text-fit), края рисуются в своём масштабе.
    static func pillImage(level: Int, daylight: Bool) -> UIImage {
        let fill = Theme.rgb(JamEndLabel.Look.fill(level: level, daylight: daylight))
        let rim = Theme.rgb(JamEndLabel.Look.rim)
        let size = CGSize(width: radius * 2 + 4, height: radius * 2 + 2)
        let image = UIGraphicsImageRenderer(size: size).image { _ in
            let pill = UIBezierPath(roundedRect: CGRect(origin: .zero, size: size).insetBy(dx: rimWidth / 2, dy: rimWidth / 2),
                                    cornerRadius: radius - rimWidth / 2)
            fill.setFill()
            pill.fill()
            rim.setStroke()
            pill.lineWidth = rimWidth
            pill.stroke()
        }
        return image.resizableImage(withCapInsets: UIEdgeInsets(top: radius, left: radius + 1,
                                                                bottom: radius, right: radius + 1),
                                    resizingMode: .stretch)
    }
}
#endif
