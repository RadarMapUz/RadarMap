//
//  LimitSignsGeometry.swift
//  RadarMap
//
//  Геометрия знаков лимита (LimitSigns): плоскость в метрах, ломаная,
//  граф концов дорог, сетка повторов и выборка дорог области из индекса.
//

import CoreLocation
import Foundation
import MapKit
import simd

extension LimitSigns {

    // MARK: - Сетка повторов

    /// Пересечения линии с сеткой повторов. Почти меридиональный отрезок
    /// считается по параллелям сетки, почти широтный — по меридианам: шаг
    /// вдоль дороги — от limitSignRepeatMeters до √2 от него.
    static func gridCrossings(_ points: [CLLocationCoordinate2D],
                              spacing: Double = AppConfig.limitSignRepeatMeters)
        -> [(coordinate: CLLocationCoordinate2D, bearing: Double)] {
        guard points.count >= 2, spacing > 0 else { return [] }
        let latStep = spacing / Plane.metersPerDegree
        let lonStep = spacing / (Plane.metersPerDegree * cos(AppConfig.limitSignGridLatitude * .pi / 180))
        var out: [(CLLocationCoordinate2D, Double)] = []
        for (a, b) in zip(points, points.dropFirst()) {
            let dy = (b.latitude - a.latitude) * Plane.metersPerDegree
            let dx = (b.longitude - a.longitude) * Plane.metersPerDegree * cos(a.latitude * .pi / 180)
            guard dx != 0 || dy != 0 else { continue }
            let bearing = Plane.bearing(SIMD2(dx, dy))
            let byLatitude = abs(dy) >= abs(dx)
            let from = byLatitude ? a.latitude : a.longitude
            let to = byLatitude ? b.latitude : b.longitude
            let step = byLatitude ? latStep : lonStep
            guard from != to else { continue }
            // Полуинтервал по ходу отрезка (начало не входит, конец входит):
            // общая вершина двух отрезков считается один раз.
            let ascending = from < to
            var k = ascending ? (from / step).rounded(.down) : (from / step).rounded(.up)
            // Деление и умножение на шаг не точны: начало отрезка отсекаем сравнением, а не номером линии.
            while ascending ? k * step <= from : k * step >= from { k += ascending ? 1 : -1 }
            while ascending ? k * step <= to : k * step >= to {
                let t = (k * step - from) / (to - from)
                out.append((CLLocationCoordinate2D(latitude: a.latitude + (b.latitude - a.latitude) * t,
                                                   longitude: a.longitude + (b.longitude - a.longitude) * t),
                            bearing))
                k += ascending ? 1 : -1
            }
        }
        return out
    }

    static func normalized(_ degrees: Double) -> Double {
        let value = degrees.truncatingRemainder(dividingBy: 360)
        return value < 0 ? value + 360 : value
    }

    // MARK: - Плоскость и ломаная

    /// Плоскость в метрах вокруг точки: на десятке километров ошибка — доли процента.
    struct Plane: Sendable {
        static let metersPerDegree = 111_320.0
        let origin: CLLocationCoordinate2D
        let kx: Double

        init(_ origin: CLLocationCoordinate2D) {
            self.origin = origin
            kx = Self.metersPerDegree * cos(origin.latitude * .pi / 180)
        }

        func xy(_ c: CLLocationCoordinate2D) -> SIMD2<Double> {
            SIMD2((c.longitude - origin.longitude) * kx, (c.latitude - origin.latitude) * Self.metersPerDegree)
        }

        func coordinate(_ p: SIMD2<Double>) -> CLLocationCoordinate2D {
            CLLocationCoordinate2D(latitude: origin.latitude + p.y / Self.metersPerDegree,
                                   longitude: origin.longitude + p.x / kx)
        }

        static func bearing(_ v: SIMD2<Double>) -> Double {
            LimitSigns.normalized(atan2(v.x, v.y) * 180 / .pi)
        }

        /// Вперёд и вправо по азимуту.
        static func axes(_ bearing: Double) -> (ahead: SIMD2<Double>, right: SIMD2<Double>) {
            let r = bearing * .pi / 180
            return (SIMD2(sin(r), cos(r)), SIMD2(cos(r), -sin(r)))
        }
    }

    /// Ломаная в метрах с накопленной длиной.
    struct Line: Sendable {
        let points: [SIMD2<Double>]
        let cumulative: [Double]

        init(_ points: [SIMD2<Double>]) {
            self.points = points
            var sums: [Double] = [0]
            for (a, b) in zip(points, points.dropFirst()) { sums.append(sums[sums.count - 1] + simd_length(b - a)) }
            cumulative = sums
        }

        var length: Double { cumulative.last ?? 0 }

        /// Точка и азимут через `along` метров от начала по ходу (forward) или от конца против.
        func pose(at along: Double, forward: Bool) -> (point: SIMD2<Double>, bearing: Double) {
            guard points.count >= 2 else { return (points.first ?? .zero, 0) }
            let s = max(0, min(length, forward ? along : length - along))
            var i = 0
            while i < points.count - 2, cumulative[i + 1] < s { i += 1 }
            // Нулевые отрезки (повтор точки) азимута не дают — берём ближайший ненулевой.
            var j = i
            while j < points.count - 2, cumulative[j + 1] - cumulative[j] <= 0 { j += 1 }
            let a = points[i], b = points[i + 1]
            let piece = cumulative[i + 1] - cumulative[i]
            let point = piece > 0 ? a + (b - a) * ((s - cumulative[i]) / piece) : a
            let bearing = Plane.bearing(points[j + 1] - points[j])
            return (point, forward ? bearing : LimitSigns.normalized(bearing + 180))
        }

        /// Вершины после `along` (от начала по ходу или от конца против), до конца линии.
        func vertices(after along: Double, forward: Bool) -> [SIMD2<Double>] {
            let s = forward ? along : length - along
            return forward
                ? points.indices.filter { cumulative[$0] > s }.map { points[$0] }
                : points.indices.reversed().filter { cumulative[$0] < s }.map { points[$0] }
        }

        /// Ближайшая точка линии: она сама, расстояние, место вдоль и азимут отрезка.
        func project(_ p: SIMD2<Double>)
            -> (point: SIMD2<Double>, distance: Double, along: Double, bearing: Double)? {
            var best: (point: SIMD2<Double>, distance: Double, along: Double, bearing: Double)?
            for i in 0 ..< max(0, points.count - 1) {
                let a = points[i], d = points[i + 1] - a
                let len2 = simd_length_squared(d)
                guard len2 > 0 else { continue }
                let t = max(0, min(1, simd_dot(p - a, d) / len2))
                let closest = a + d * t
                let distance = simd_length(closest - p)
                if let current = best, current.distance <= distance { continue }
                best = (closest, distance, cumulative[i] + t * len2.squareRoot(), Plane.bearing(d))
            }
            return best
        }
    }

    // MARK: - Граф

    /// Дороги и их концы: узел — общая точка концов (ключ по 1e-5°, ~1 м).
    struct Graph {
        struct Prepared {
            let road: Road
            let line: Line
            let startKey: Int64
            let endKey: Int64
            /// Азимут выезда из начала и подъезда к концу — по первым и последним
            /// метрам: последний отрезок у перекрёстка бывает в метр длиной.
            let startBearing: Double
            let endBearing: Double
            let minimum: SIMD2<Double>
            let maximum: SIMD2<Double>
        }
        struct End {
            let road: Int
            let atStart: Bool
        }

        let plane: Plane
        let roads: [Prepared]
        let ends: [Int64: [End]]

        init(_ source: [Road], plane: Plane) {
            self.plane = plane
            var roads: [Prepared] = []
            var ends: [Int64: [End]] = [:]
            for road in source where road.cls != .pedestrian && road.points.count >= 2 {
                let line = Line(road.points.map(plane.xy))
                guard line.length > 0, let first = road.points.first, let last = road.points.last else { continue }
                let probe = min(AppConfig.limitSignBearingProbeMeters, line.length)
                let startBearing = Plane.bearing(line.pose(at: probe, forward: true).point - line.points[0])
                let endBearing = Plane.bearing(line.points[line.points.count - 1]
                                               - line.pose(at: line.length - probe, forward: true).point)
                let minimum = line.points.reduce(SIMD2(repeating: Double.infinity)) { simd_min($0, $1) }
                let maximum = line.points.reduce(SIMD2(repeating: -Double.infinity)) { simd_max($0, $1) }
                let prepared = Prepared(road: road, line: line, startKey: Self.key(first), endKey: Self.key(last),
                                        startBearing: startBearing, endBearing: endBearing,
                                        minimum: minimum, maximum: maximum)
                ends[prepared.startKey, default: []].append(End(road: roads.count, atStart: true))
                ends[prepared.endKey, default: []].append(End(road: roads.count, atStart: false))
                roads.append(prepared)
            }
            self.roads = roads
            self.ends = ends
        }

        static func key(_ c: CLLocationCoordinate2D) -> Int64 {
            Int64((c.latitude * 1e5).rounded()) << 32 | Int64(UInt32(truncatingIfNeeded: Int64((c.longitude * 1e5).rounded())))
        }

        /// Справа по ходу рядом идёт параллельная дорога не ниже классом — значит,
        /// точка на встречной проезжей части разделённой дороги: знак встал бы
        /// между проезжими частями и смотрел бы против движения. Односторонности
        /// в индексе нет, и это единственный признак. Дублёр (класс ниже)
        /// справа от проспекта знак проспекта не гасит.
        func againstTraffic(at point: SIMD2<Double>, facing: Double, cls: RoadClass, road: Int) -> Bool {
            let reach = LimitSigns.sideMeters(cls) + AppConfig.limitSignWrongSideMarginMeters
            let axes = Plane.axes(facing)
            for (index, other) in roads.enumerated() where index != road {
                guard point.x >= other.minimum.x - reach, point.x <= other.maximum.x + reach,
                      point.y >= other.minimum.y - reach, point.y <= other.maximum.y + reach,
                      Self.notMinor(other.road.cls, than: cls),
                      let hit = other.line.project(point), hit.distance <= reach else { continue }
                let turn = GeoMath.angleDifference(hit.bearing, facing)
                guard turn <= AppConfig.limitSignParallelDegrees
                        || turn >= 180 - AppConfig.limitSignParallelDegrees else { continue }
                let offset = hit.point - point
                // Сбоку, а не позади: продолжение той же дороги за узлом — не соседняя проезжая часть.
                if simd_dot(offset, axes.right) > AppConfig.limitSignBesideMinMeters,
                   abs(simd_dot(offset, axes.ahead)) <= AppConfig.limitSignBesideAlongMeters {
                    return true
                }
            }
            return false
        }

        /// Класс `other` не ниже `cls`; неизвестный класс (файл формата 1) сравним с любым.
        static func notMinor(_ other: RoadClass, than cls: RoadClass) -> Bool {
            guard other != .unknown, cls != .unknown else { return true }
            return other.stableCode <= cls.stableCode
        }
    }
}

// MARK: - Дороги области из индекса лимитов

extension LimitIndex {
    /// Сегменты, чья рамка задевает область, — целиком, в порядке индекса.
    nonisolated func roads(in box: LimitSigns.Box) -> [LimitSigns.Road] {
        let minLatCell = Int((box.minLatitude + 90) * 100), maxLatCell = Int((box.maxLatitude + 90) * 100)
        let minLonCell = Int((box.minLongitude + 180) * 100), maxLonCell = Int((box.maxLongitude + 180) * 100)
        guard maxLatCell >= minLatCell, maxLonCell >= minLonCell else { return [] }
        var found = Set<Int32>()
        for latCell in minLatCell ... maxLatCell {
            for lonCell in minLonCell ... maxLonCell {
                if let list = grid[latCell * 40_000 + lonCell] { found.formUnion(list) }
            }
        }
        let northWest = MKMapPoint(CLLocationCoordinate2D(latitude: box.maxLatitude, longitude: box.minLongitude))
        let southEast = MKMapPoint(CLLocationCoordinate2D(latitude: box.minLatitude, longitude: box.maxLongitude))
        return found.sorted().compactMap { index -> LimitSigns.Road? in
            let segment = segments[Int(index)]
            guard segment.maxX >= northWest.x, segment.minX <= southEast.x,
                  segment.maxY >= northWest.y, segment.minY <= southEast.y else { return nil }
            return LimitSigns.Road(limit: segment.limit, cls: segment.cls,
                                   points: points[segment.range].map(\.coordinate))
        }
    }
}
