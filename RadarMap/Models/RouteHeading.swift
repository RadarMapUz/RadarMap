//
//  RouteHeading.swift
//  RadarMap
//
//  Куда повернуть карту, когда курса нет (старт стоя, первые метры, слабый
//  фикс): по линии маршрута чуть впереди машины. Без маршрута и без курса
//  поворот не выдумывается — движок держит последний (cameraHeading).
//  Одно правило на телефон и CarPlay. Чистая логика — RouteHeadingTests.
//

import CoreLocation
import MapKit

nonisolated enum RouteHeading {

    /// Направление линии от точки `along` до точки на `ahead` метров дальше.
    /// nil — линии нет, она кончилась, отрезок короче метра; машина (`car`)
    /// дальше `maxOffset` от линии на `along` (съехали — линия не наша
    /// дорога); в окне разворот — два отрезка расходятся круче `maxTurn`
    /// (направление между «туда» и «обратно» не значит ничего).
    static func bearing(points: [MKMapPoint], cumulative: [CLLocationDistance], along: CLLocationDistance,
                        car: CLLocationCoordinate2D? = nil,
                        ahead: CLLocationDistance = AppConfig.routeHeadingAheadMeters,
                        maxOffset: CLLocationDistance = AppConfig.routeHeadingMaxOffsetMeters,
                        maxTurn: Double = AppConfig.routeHeadingMaxTurnDegrees) -> Double? {
        guard points.count >= 2, cumulative.count == points.count, along.isFinite,
              let length = cumulative.last, length > 0 else { return nil }
        let start = min(max(0, along), length)
        let end = min(start + ahead, length)
        let from = point(points, cumulative, at: start)
        let to = point(points, cumulative, at: end)
        guard from.distance(to: to) >= 1 else { return nil }
        if let car, MKMapPoint(car).distance(to: from) > maxOffset { return nil }
        // Изломы в окне: вершины строго между началом и концом.
        var path = [from]
        for i in points.indices where cumulative[i] > start && cumulative[i] < end { path.append(points[i]) }
        path.append(to)
        // Любые два отрезка окна, не только соседние: шпилька — это два
        // прямых угла подряд, а вместе — разворот.
        var pieces: [Double] = []
        for i in 1..<path.count where path[i - 1].distance(to: path[i]) >= 1 {
            let piece = GeoMath.bearing(from: path[i - 1].coordinate, to: path[i].coordinate)
            if pieces.contains(where: { GeoMath.angleDifference($0, piece) > maxTurn }) { return nil }
            pieces.append(piece)
        }
        let bearing = GeoMath.bearing(from: from.coordinate, to: to.coordinate)
        return bearing.isFinite ? bearing : nil
    }

    /// Курс для карты: живой, если он есть; иначе по маршруту; иначе −1
    /// (движок держит последний поворот).
    static func course(live: Double, route: Double?) -> Double {
        if live.isFinite, live >= 0 { return live }
        return route ?? -1
    }

    private static func point(_ points: [MKMapPoint], _ cumulative: [CLLocationDistance],
                              at along: CLLocationDistance) -> MKMapPoint {
        var low = 1, high = cumulative.count - 1
        while low < high {
            let mid = (low + high) / 2
            if cumulative[mid] < along { low = mid + 1 } else { high = mid }
        }
        let a = points[low - 1], b = points[low]
        let span = cumulative[low] - cumulative[low - 1]
        let t = span > 0 ? (along - cumulative[low - 1]) / span : 0
        return MKMapPoint(x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t)
    }
}
