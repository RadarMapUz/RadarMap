//
//  HistoryMapContent.swift
//  RadarMap
//
//  Что рисует полноэкранная «Карта проездов» (PeriodMapSheet): линии — слой
//  частоты или треки поездок, точки — пройденные камеры, и кадр при
//  открытии. Карта — наша (движок), как главный экран и выбор места; до
//  12.11 здесь была карта Apple — единственный живой экран с чужой
//  подложкой и логотипом.
//
//  Собирается один раз на открытие (точки — ещё на смену фильтра), не в
//  body: на месяце это сотни линий и десятки тысяч точек. Движок пишет
//  источник линий только на смене `linesKey`.
//
//  Чистая логика — HistoryMapContentTests.
//

import CoreLocation
import MapKit

nonisolated struct HistoryMapContent: Equatable {

    /// Линия цвета маршрута с подложкой цвета фона под ней.
    struct Line {
        let coordinates: [CLLocationCoordinate2D]
        /// Ширина, pt, и непрозрачность самой линии.
        let width: Double
        let opacity: Double
        /// Подложка под линией; ширина 0 — без подложки.
        let casingWidth: Double
        let casingOpacity: Double
    }

    /// Точка камеры: цвет — состояние (PassVerdict), размер и цифра — число проездов.
    struct Dot: Equatable {
        let id: Int
        let latitude: Double
        let longitude: Double
        let verdict: PassVerdict
        let times: Int

        var coordinate: CLLocationCoordinate2D {
            CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
        }

        var diameter: Double { HistoryMapContent.diameter(times: times) }

        /// Цифра в круге — только когда проездов больше одного.
        var label: String? { times > 1 ? "\(times)" : nil }

        /// Кто сверху при наложении: выбранная, затем превышение, на грани,
        /// неизвестно, в лимите; внутри — чаще проезжаемая.
        func rank(selected: Bool) -> Int {
            if selected { return 1_000_000 }
            let severity: Int
            switch verdict {
            case .over: severity = 3
            case .edge: severity = 2
            case .unknown: severity = 1
            case .clean: severity = 0
            }
            return severity * 10_000 + min(times, 9_999)
        }
    }

    var lines: [Line] = []
    /// Отпечаток линий: источник движка переписывается только на его смене.
    var linesKey = 0
    var dots: [Dot] = []
    /// Кадр при открытии; nil — рисовать нечего.
    var frame: MKMapRect?

    static func == (a: HistoryMapContent, b: HistoryMapContent) -> Bool {
        a.linesKey == b.linesKey && a.lines.count == b.lines.count && a.dots == b.dots
            && sameFrame(a.frame, b.frame)
    }

    private static func sameFrame(_ a: MKMapRect?, _ b: MKMapRect?) -> Bool {
        switch (a, b) {
        case (nil, nil): true
        case let (a?, b?): a.origin.x == b.origin.x && a.origin.y == b.origin.y
            && a.size.width == b.size.width && a.size.height == b.size.height
        default: false
        }
    }

    // MARK: - Сборка

    /// Всё содержимое карты: линии, точки по фильтру и кадр — на всё
    /// содержимое или на камеру зоны риска (`focus`).
    static func make(_ data: PeriodMapData, focus: PassMarker? = nil,
                     onlyViolations: Bool = false) -> HistoryMapContent {
        let lines = lines(data)
        return HistoryMapContent(lines: lines, linesKey: key(lines),
                                 dots: dots(data.markers, onlyViolations: onlyViolations),
                                 frame: focus.map { frame(focus: $0.coordinate) }
                                    ?? frame(tracks: data.tracks, markers: data.markers))
    }

    /// Слой частоты: постоянный коридор ярче и толще разовой поездки, у
    /// разового участка подложки нет. Слоя частоты нет (одна выбранная
    /// поездка) — треки в полную яркость.
    static func lines(_ data: PeriodMapData) -> [Line] {
        guard !data.heat.isEmpty else {
            return data.tracks.filter { $0.count >= 2 }.map { track in
                Line(coordinates: track.map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) },
                     width: 4.5, opacity: 1, casingWidth: 9, casingOpacity: 0.8)
            }
        }
        return data.heat.filter { $0.coordinates.count >= 2 }.map { line in
            switch line.tier {
            case 2: Line(coordinates: line.coordinates, width: 5.5, opacity: 1, casingWidth: 9, casingOpacity: 0.7)
            case 1: Line(coordinates: line.coordinates, width: 4, opacity: 0.75, casingWidth: 7, casingOpacity: 0.7)
            default: Line(coordinates: line.coordinates, width: 2.5, opacity: 0.55, casingWidth: 0, casingOpacity: 0)
            }
        }
    }

    /// «Только превышения»: из полусотни зелёных точек найти три красные.
    static func dots(_ markers: [PassMarker], onlyViolations: Bool) -> [Dot] {
        markers.filter { !onlyViolations || $0.hasViolation }.map {
            Dot(id: $0.id, latitude: $0.lat, longitude: $0.lon, verdict: $0.verdict, times: $0.times)
        }
    }

    static func diameter(times: Int) -> Double {
        min(AppConfig.historyDotMaxDiameter,
            AppConfig.historyDotMinDiameter + Double(times) * AppConfig.historyDotStepPerPass)
    }

    /// Отпечаток набора линий: число, длины, концы и ширины — без обхода
    /// каждой точки, его хватает, чтобы отличить один набор от другого.
    static func key(_ lines: [Line]) -> Int {
        var hasher = Hasher()
        hasher.combine(lines.count)
        for line in lines {
            hasher.combine(line.coordinates.count)
            hasher.combine(line.width)
            hasher.combine(line.casingWidth)
            for point in [line.coordinates.first, line.coordinates.last].compactMap({ $0 }) {
                hasher.combine(point.latitude)
                hasher.combine(point.longitude)
            }
        }
        return hasher.finalize()
    }

    // MARK: - Кадр

    /// Общая рамка всех треков и камер с запасом (короткая поездка не
    /// вырождается в точку). nil — рисовать нечего.
    static func frame(tracks: [[TrackPoint]], markers: [PassMarker]) -> MKMapRect? {
        var rect = MKMapRect.null
        func add(_ coordinate: CLLocationCoordinate2D) {
            rect = rect.union(MKMapRect(origin: MKMapPoint(coordinate), size: MKMapSize()))
        }
        for track in tracks {
            for point in track { add(CLLocationCoordinate2D(latitude: point.lat, longitude: point.lon)) }
        }
        for marker in markers { add(marker.coordinate) }
        guard !rect.isNull else { return nil }
        let minPad = AppConfig.historyFrameMinPadMeters
            * MKMapPointsPerMeterAtLatitude(rect.origin.coordinate.latitude)
        let padX = max(rect.width * AppConfig.historyFramePadding, minPad)
        let padY = max(rect.height * AppConfig.historyFramePadding, minPad)
        return rect.insetBy(dx: -padX, dy: -padY)
    }

    /// Квадрат `historyFocusMeters` вокруг камеры: видно улицу у неё.
    static func frame(focus: CLLocationCoordinate2D) -> MKMapRect {
        let side = AppConfig.historyFocusMeters * MKMapPointsPerMeterAtLatitude(focus.latitude)
        let centre = MKMapPoint(focus)
        return MKMapRect(x: centre.x - side / 2, y: centre.y - side / 2, width: side, height: side)
    }
}
