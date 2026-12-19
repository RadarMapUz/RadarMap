//
//  TripMapSnapshot.swift
//  RadarMap
//
//  Снимок карты с треком поездки для карточек «Поделиться»: наша карта того же
//  стиля, что в приложении; карта Apple — только запасной путь. Камеры в лимите
//  мелкие, чтобы взгляд шёл к треку и к превышениям.
//

import MapKit
import SwiftUI
import UIKit
import os

/// Рамка снимка: трек целиком и по центру полосы `trackAspect` — одна
/// картинка идёт в рамки разной высоты (лента и сторис), и обрезка
/// по высоте не должна задевать трек.
nonisolated enum TripMapFrame {
    private static let verticalPadding = 0.14
    private static let sidePadding = 0.14
    /// Короткий трек не превращается в один перекрёсток во весь кадр.
    private static let minimumSideMeters = 600.0

    static func rect(points: [MKMapPoint], aspect: Double, trackAspect: Double? = nil) -> MKMapRect {
        let xs = points.map(\.x), ys = points.map(\.y)
        let minX = xs.min() ?? 0, maxX = xs.max() ?? 0, minY = ys.min() ?? 0, maxY = ys.max() ?? 0
        let reference = MKMapPoint(x: minX, y: minY).coordinate.latitude
        let minimum = minimumSideMeters * MKMapPointsPerMeterAtLatitude(reference)
        let trackWidth = max(maxX - minX, minimum), trackHeight = max(maxY - minY, minimum)
        var width = trackWidth * (1 + sidePadding * 2)
        var height = trackHeight * (1 + verticalPadding * 2)
        let band = trackAspect ?? aspect
        if width / height > band { height = width / band } else { width = height * band }
        if width / height > aspect { height = width / aspect } else { width = height * aspect }
        return MKMapRect(x: (minX + maxX) / 2 - width / 2, y: (minY + maxY) / 2 - height / 2,
                         width: width, height: height)
    }
}

enum TripMapSnapshot {
    /// Как рисовать трек поверх карты. Поездка: старт, финиш, все проезды.
    /// Период: только линии и превышения — десятки зелёных точек и «старт»
    /// первой из поездок там шум. Скорость: линия цветом полосы скоростей,
    /// без камер (красная точка спорила бы с красной полосой).
    enum Style { case trip, period, speed }

    /// Карта без трека: снимается раз на лист, вид карточки меняет только
    /// то, что поверх.
    struct Base {
        let image: UIImage
        let size: CGSize
        let daylight: Bool
        let project: (CLLocationCoordinate2D) -> CGPoint
    }

    /// Карта под треки (`ShareMapFrame.snapshotPixels`); логический размер
    /// вдвое меньше, иначе подписи улиц на карточке получаются вдвое мельче.
    /// nil — трека нет или карта не загрузилась: карточка обойдётся без карты.
    static func base(tracks: [[TrackPoint]], daylight: Bool = false) async -> Base? {
        let tracks = tracks.filter { $0.count >= 2 }
        guard !tracks.isEmpty else { return nil }
        let size = ShareMapFrame.snapshotPixels
        let logical = CGSize(width: size.width / 2, height: size.height / 2)
        let points = tracks.joined().map { MKMapPoint(CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon)) }
        let rect = TripMapFrame.rect(points: points, aspect: logical.width / logical.height,
                                     trackAspect: ShareMapFrame.trackAspect)

        #if canImport(MapLibre)
        if let own = await EngineMapSnapshot.render(rect: rect, size: logical, daylight: daylight, scale: 2) {
            return Base(image: own.image, size: logical, daylight: daylight, project: own.project)
        }
        #endif

        let options = MKMapSnapshotter.Options()
        options.mapRect = rect
        options.size = logical
        let config = MKStandardMapConfiguration(elevationStyle: .flat)
        config.pointOfInterestFilter = .excludingAll
        options.preferredConfiguration = config
        options.traitCollection = UITraitCollection(traitsFrom: [UITraitCollection(userInterfaceStyle: daylight ? .light : .dark),
                                                                 UITraitCollection(displayScale: 2)])
        let snapshot: MKMapSnapshotter.Snapshot
        do {
            snapshot = try await MKMapSnapshotter(options: options).start()
        } catch {
            // Без картинки карточка рисуется без карты — это не поломка, но
            // в журнале причина должна быть (правило 3).
            Log.app.notice("снимок карты поездки не снят: \(error.localizedDescription, privacy: .public)")
            return nil
        }
        return Base(image: snapshot.image, size: logical, daylight: daylight) { snapshot.point(for: $0) }
    }

    /// Снимок с треком одним вызовом. Каждая поездка — своя линия: склеенные,
    /// они соединялись прямыми через кварталы.
    static func render(tracks: [[TrackPoint]], passes: [PassedCamera] = [], style: Style) async -> UIImage? {
        guard let base = await base(tracks: tracks) else { return nil }
        return compose(base, tracks: tracks, passes: passes, style: style)
    }

    static func compose(_ base: Base, tracks: [[TrackPoint]], passes: [PassedCamera], style: Style) -> UIImage {
        let tracks = tracks.filter { $0.count >= 2 }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 2
        let casing = base.daylight ? UIColor.white : Theme.rgb(WidgetPalette.alertSurface)
        let body = Theme.rgb(base.daylight ? RouteColors.body.day : RouteColors.body.night)
        func screen(_ point: TrackPoint) -> CGPoint {
            base.project(CLLocationCoordinate2D(latitude: point.lat, longitude: point.lon))
        }
        func path(_ track: ArraySlice<TrackPoint>) -> UIBezierPath {
            let path = UIBezierPath()
            path.lineJoinStyle = .round
            path.lineCapStyle = .round
            for (index, point) in track.enumerated() {
                index == 0 ? path.move(to: screen(point)) : path.addLine(to: screen(point))
            }
            return path
        }
        return UIGraphicsImageRenderer(size: base.size, format: format).image { _ in
            base.image.draw(in: CGRect(origin: .zero, size: base.size))

            // Окантовка цвета фона под всей линией — без ореола (шеринг без неона).
            let whole = UIBezierPath()
            for track in tracks { whole.append(path(track[...])) }
            whole.lineJoinStyle = .round
            whole.lineCapStyle = .round
            casing.setStroke()
            whole.lineWidth = style == .speed ? 9 : 8
            whole.stroke()
            if style == .speed {
                for track in tracks {
                    for run in SpeedBands.runs(track) {
                        let piece = path(track[run.range])
                        speedColor(run.band, daylight: base.daylight).setStroke()
                        piece.lineWidth = 5.5
                        piece.stroke()
                    }
                }
            } else {
                body.setStroke()
                whole.lineWidth = 4.5
                whole.stroke()
            }

            func dot(_ at: CGPoint, radius: CGFloat, fill: UIColor, rim: UIColor, width: CGFloat) {
                let oval = UIBezierPath(ovalIn: CGRect(x: at.x - radius, y: at.y - radius,
                                                       width: radius * 2, height: radius * 2))
                fill.setFill()
                oval.fill()
                rim.setStroke()
                oval.lineWidth = width
                oval.stroke()
            }
            if style != .speed {
                // Сначала спокойные камеры: превышение ляжет поверх соседних.
                let ordered = passes.sorted { ($0.overLimitKmh ?? 0) < ($1.overLimitKmh ?? 0) }
                for pass in ordered {
                    guard let coordinate = pass.coordinate else { continue }
                    let over = (pass.overLimitKmh ?? 0) > 0
                    if over {
                        dot(base.project(coordinate), radius: 7, fill: UIColor(Theme.danger), rim: .white, width: 2)
                    } else if style == .trip {
                        dot(base.project(coordinate), radius: 3.5,
                            fill: Theme.rgb(base.daylight ? WidgetPalette.success.light : WidgetPalette.success.dark),
                            rim: casing, width: 1.5)
                    }
                }
            }
            if style != .period, tracks.count == 1, let start = tracks.first?.first, let end = tracks.last?.last {
                dot(screen(start), radius: 5.5, fill: casing, rim: base.daylight ? body : .white, width: 2.5)
                dot(screen(end), radius: 7.5, fill: body, rim: .white, width: 2.5)
                if style == .speed {
                    tag(String(localized: "Старт"), at: screen(start), in: base.size)
                    tag(String(localized: "Финиш"), at: screen(end), in: base.size)
                }
            }
        }
    }

    /// Подпись у точки — тёмная плашка справа от неё, у правого края слева.
    private static func tag(_ text: String, at point: CGPoint, in size: CGSize) {
        let attributes: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 13, weight: .bold),
            .foregroundColor: UIColor.white,
        ]
        let label = text as NSString
        let textSize = label.size(withAttributes: attributes)
        let pad = CGSize(width: 8, height: 4)
        let box = CGSize(width: textSize.width + pad.width * 2, height: textSize.height + pad.height * 2)
        let gap: CGFloat = 12
        var x = point.x + gap
        if x + box.width > size.width - 4 { x = point.x - gap - box.width }
        let y = min(max(point.y - box.height / 2, 4), size.height - box.height - 4)
        let rect = CGRect(origin: CGPoint(x: x, y: y), size: box)
        let pill = UIBezierPath(roundedRect: rect, cornerRadius: box.height / 2)
        Theme.rgb(WidgetPalette.alertSurface, 0.92).setFill()
        pill.fill()
        UIColor.white.withAlphaComponent(0.25).setStroke()
        pill.lineWidth = 1
        pill.stroke()
        label.draw(at: CGPoint(x: x + pad.width, y: y + pad.height), withAttributes: attributes)
    }

    /// Цвет полосы скоростей — один источник для линии и легенды.
    static func speedColor(_ band: SpeedBands.Band, daylight: Bool = false) -> UIColor {
        let pair: WidgetPalette.Pair = switch band {
        case .slow:    WidgetPalette.accent
        case .city:    WidgetPalette.success
        case .fast:    WidgetPalette.warningMark
        case .highway: WidgetPalette.danger
        }
        return Theme.rgb(daylight ? pair.light : pair.dark)
    }
}
