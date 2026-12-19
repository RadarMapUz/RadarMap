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
    /// Поездка: старт и финиш, все проезды камер. Период: только линии и
    /// превышения — десятки зелёных точек и «старт» первой из поездок там шум.
    enum Style { case trip, period }

    /// Снимок для карточки «Поделиться» (`ShareMapFrame.snapshotPixels`);
    /// логический размер вдвое меньше, иначе подписи улиц на карточке
    /// получаются вдвое мельче. Каждая поездка — своя линия: склеенные, они
    /// соединялись прямыми через кварталы. nil — трека нет или карта не
    /// загрузилась: вызывающий покажет трек без карты.
    static func render(tracks: [[TrackPoint]], passes: [PassedCamera] = [], style: Style) async -> UIImage? {
        let tracks = tracks.filter { $0.count >= 2 }
        guard !tracks.isEmpty else { return nil }
        let size = ShareMapFrame.snapshotPixels
        let logical = CGSize(width: size.width / 2, height: size.height / 2)
        let points = tracks.joined().map { MKMapPoint(CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon)) }
        let rect = TripMapFrame.rect(points: points, aspect: logical.width / logical.height,
                                     trackAspect: ShareMapFrame.trackAspect)

        #if canImport(MapLibre)
        if let own = await EngineMapSnapshot.render(rect: rect, size: logical, daylight: false, scale: 2) {
            return compose(base: own.image, size: logical, tracks: tracks, passes: passes, style: style,
                           project: own.project)
        }
        #endif

        let options = MKMapSnapshotter.Options()
        options.mapRect = rect
        options.size = logical
        let config = MKStandardMapConfiguration(elevationStyle: .flat)
        config.pointOfInterestFilter = .excludingAll
        options.preferredConfiguration = config
        options.traitCollection = UITraitCollection(traitsFrom: [UITraitCollection(userInterfaceStyle: .dark),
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
        return compose(base: snapshot.image, size: logical, tracks: tracks, passes: passes,
                       style: style) { snapshot.point(for: $0) }
    }

    private static func compose(base: UIImage, size: CGSize, tracks: [[TrackPoint]], passes: [PassedCamera],
                                style: Style, project: (CLLocationCoordinate2D) -> CGPoint) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 2
        func screen(_ point: TrackPoint) -> CGPoint {
            project(CLLocationCoordinate2D(latitude: point.lat, longitude: point.lon))
        }
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in
            base.draw(in: CGRect(origin: .zero, size: size))

            let path = UIBezierPath()
            path.lineJoinStyle = .round
            path.lineCapStyle = .round
            for track in tracks {
                for (index, point) in track.enumerated() {
                    index == 0 ? path.move(to: screen(point)) : path.addLine(to: screen(point))
                }
            }
            // Окантовка цвета фона и линия маршрута — без ореола (шеринг без неона).
            Theme.rgb(WidgetPalette.alertSurface).setStroke()
            path.lineWidth = 8
            path.stroke()
            Theme.rgb(RouteColors.body.night).setStroke()
            path.lineWidth = 4.5
            path.stroke()

            func dot(_ at: CGPoint, radius: CGFloat, fill: UIColor, rim: UIColor, width: CGFloat) {
                let oval = UIBezierPath(ovalIn: CGRect(x: at.x - radius, y: at.y - radius,
                                                       width: radius * 2, height: radius * 2))
                fill.setFill()
                oval.fill()
                rim.setStroke()
                oval.lineWidth = width
                oval.stroke()
            }
            // Сначала спокойные камеры: превышение ляжет поверх соседних.
            let ordered = passes.sorted { ($0.overLimitKmh ?? 0) < ($1.overLimitKmh ?? 0) }
            for pass in ordered {
                guard let coordinate = pass.coordinate else { continue }
                let over = (pass.overLimitKmh ?? 0) > 0
                if over {
                    dot(project(coordinate), radius: 7, fill: UIColor(Theme.danger), rim: .white, width: 2)
                } else if style == .trip {
                    dot(project(coordinate), radius: 3.5, fill: Theme.rgb(WidgetPalette.success.dark),
                        rim: Theme.rgb(WidgetPalette.alertSurface), width: 1.5)
                }
            }
            if style == .trip, let start = tracks.first?.first, let end = tracks.last?.last {
                dot(screen(start), radius: 5.5, fill: Theme.rgb(WidgetPalette.alertSurface), rim: .white, width: 2.5)
                dot(screen(end), radius: 7.5, fill: Theme.rgb(RouteColors.body.night), rim: .white, width: 2.5)
            }
        }
    }
}
