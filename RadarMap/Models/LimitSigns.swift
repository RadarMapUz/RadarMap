//
//  LimitSigns.swift
//  RadarMap
//
//  Знаки «60» на карте, как у Яндекс Навигатора: там, где лимит дороги
//  меняется, и повтором на длинном перегоне. Только лимиты из подписанного
//  набора (LimitIndex) — догадки по классу дороги знаком не рисуются.
//
//  Как думает водитель:
//    * знак стоит в начале участка и смотрит на того, кто въезжает: на
//      стыке 60 → 40 едущий туда видит «40», едущий обратно — «60»;
//    * смена считается только по продолжению дороги (поворот не круче
//      limitSignContinueDegrees); поворот на улицу с другим лимитом или
//      начало размеченной дороги — знак въезда, если участок не короче
//      limitSignEntryMinMeters и в узле нет дороги того же лимита;
//    * повтор — где дорога пересекает общую на всю страну сетку
//      (limitSignRepeatMeters): место повтора не зависит ни от области
//      экрана, ни от того, откуда едем, и знак не прыгает при сдвиге карты;
//    * у разделённой дороги две проезжие части дают два одинаковых знака
//      рядом — остаётся правый по ходу (правостороннее движение): он и
//      стоит у нашей проезжей части;
//    * знак рисуется справа от оси по ходу.
//  В поездке — только знаки по пути впереди (маршрут или текущая дорога),
//  в обзоре — все в области. Чистая логика; покрыто LimitSignsTests.
//

import CoreLocation
import Foundation
import MapKit
import simd

nonisolated enum LimitSigns {

    /// Приоритет: смена важнее въезда, въезд — повтора.
    enum Kind: Int, Sendable {
        case change = 0, entry = 1, reminder = 2
    }

    struct Sign: Equatable, Sendable {
        let limit: Int
        let kind: Kind
        /// Азимут движения, для которого знак стоит.
        let facing: Double
        /// Точка на оси дороги.
        let axisLatitude: Double
        let axisLongitude: Double
        /// Где рисовать: справа от оси по ходу.
        let latitude: Double
        let longitude: Double
    }

    struct Road: Sendable {
        let limit: Int
        let cls: RoadClass
        let points: [CLLocationCoordinate2D]
    }

    /// Точка пути с лимитом под ней (nil — дорога без данных).
    struct Sample: Sendable {
        let coordinate: CLLocationCoordinate2D
        let bearing: Double
        let limit: Int?
        let cls: RoadClass
    }

    struct Box: Equatable, Sendable {
        var minLatitude: Double
        var maxLatitude: Double
        var minLongitude: Double
        var maxLongitude: Double

        init(minLatitude: Double, maxLatitude: Double, minLongitude: Double, maxLongitude: Double) {
            self.minLatitude = minLatitude
            self.maxLatitude = maxLatitude
            self.minLongitude = minLongitude
            self.maxLongitude = maxLongitude
        }

        init(region: MKCoordinateRegion) {
            self.init(minLatitude: region.center.latitude - region.span.latitudeDelta / 2,
                      maxLatitude: region.center.latitude + region.span.latitudeDelta / 2,
                      minLongitude: region.center.longitude - region.span.longitudeDelta / 2,
                      maxLongitude: region.center.longitude + region.span.longitudeDelta / 2)
        }

        func contains(_ latitude: Double, _ longitude: Double) -> Bool {
            latitude >= minLatitude && latitude <= maxLatitude
                && longitude >= minLongitude && longitude <= maxLongitude
        }

        func contains(_ other: Box) -> Bool {
            other.minLatitude >= minLatitude && other.maxLatitude <= maxLatitude
                && other.minLongitude >= minLongitude && other.maxLongitude <= maxLongitude
        }

        /// Шире на долю размера с каждой стороны.
        func padded(by share: Double) -> Box {
            let dLat = (maxLatitude - minLatitude) * share, dLon = (maxLongitude - minLongitude) * share
            return Box(minLatitude: minLatitude - dLat, maxLatitude: maxLatitude + dLat,
                       minLongitude: minLongitude - dLon, maxLongitude: maxLongitude + dLon)
        }

        var center: CLLocationCoordinate2D {
            CLLocationCoordinate2D(latitude: (minLatitude + maxLatitude) / 2,
                                   longitude: (minLongitude + maxLongitude) / 2)
        }

        /// Большая сторона, метры.
        var sizeMeters: Double {
            let height = (maxLatitude - minLatitude) * Plane.metersPerDegree
            let width = (maxLongitude - minLongitude) * Plane.metersPerDegree * cos(center.latitude * .pi / 180)
            return max(height, width)
        }
    }

    // MARK: - Обзор: все знаки области

    static func inView(_ roads: [Road], box: Box, focus: CLLocationCoordinate2D,
                       maxCount: Int = AppConfig.limitSignMaxInView) -> [Sign] {
        let plane = Plane(box.center)
        let graph = Graph(roads, plane: plane)
        var candidates: [Sign] = []
        for (index, road) in graph.roads.enumerated() {
            for forward in [true, false] {
                if let sign = start(of: index, forward: forward, in: graph) { candidates.append(sign) }
            }
            for crossing in gridCrossings(road.road.points) {
                for facing in [crossing.bearing, normalized(crossing.bearing + 180)] {
                    candidates.append(sign(limit: road.road.limit, kind: .reminder, at: crossing.coordinate,
                                           facing: facing, cls: road.road.cls))
                }
            }
        }
        candidates.removeAll { !box.contains($0.axisLatitude, $0.axisLongitude) }
        return thinned(candidates, focus: focus, plane: plane, maxCount: maxCount)
    }

    /// Знак в начале дороги `index` для въезжающего в неё (смена или въезд); nil — знак не нужен.
    private static func start(of index: Int, forward: Bool, in graph: Graph) -> Sign? {
        let road = graph.roads[index]
        let node = forward ? road.startKey : road.endKey
        let leave = forward ? road.startBearing : normalized(road.endBearing + 180)
        var best: (turn: Double, limit: Int)?
        var sameLimitAtNode = false
        for end in graph.ends[node, default: []] where end.road != index {
            let other = graph.roads[end.road]
            if other.road.limit == road.road.limit { sameLimitAtNode = true }
            // Подъезд по соседней дороге к узлу: со стороны её конца — по ходу, с начала — против.
            let arrive = end.atStart ? normalized(other.startBearing + 180) : other.endBearing
            let turn = GeoMath.angleDifference(arrive, leave)
            guard turn <= AppConfig.limitSignContinueDegrees else { continue }
            if let current = best, current.turn <= turn { continue }
            best = (turn, other.road.limit)
        }
        let kind: Kind
        if let best {
            guard best.limit != road.road.limit else { return nil }
            kind = .change
        } else {
            guard !sameLimitAtNode, road.line.length >= AppConfig.limitSignEntryMinMeters else { return nil }
            kind = .entry
        }
        let along = min(AppConfig.limitSignInsetMeters, road.line.length / 2)
        let pose = road.line.pose(at: along, forward: forward)
        return sign(limit: road.road.limit, kind: kind, at: graph.plane.coordinate(pose.point),
                    facing: pose.bearing, cls: road.road.cls)
    }

    // MARK: - Поездка: знаки по пути впереди

    /// Знаки по пути впереди: смены, въезды после участка без данных и
    /// повторы. Новый лимит подтверждают `limitSignConfirmProbes` проб
    /// подряд — одна проба на съезде у перекрёстка это шум. Лимит под первой
    /// пробой — текущий: его показывает знак у скорости, на карте он не нужен.
    static func ahead(_ samples: [Sample], step: Double = AppConfig.limitSignProbeStepMeters,
                      maxCount: Int = AppConfig.limitSignMaxAhead) -> [Sign] {
        guard let first = samples.first else { return [] }
        let confirm = max(1, AppConfig.limitSignConfirmProbes)
        // Лимит в первых пробах — текущий (одна проба на перекрёстке бывает пустой).
        var confirmed = first.limit ?? samples.prefix(confirm + 1).lazy.compactMap(\.limit).first
        var lastKnown = 0
        var marks: [(along: Double, sign: Sign)] = []
        var reminders: [(along: Double, sign: Sign)] = []
        for i in samples.indices.dropFirst() {
            let sample = samples[i]
            // Отрезок до пробы целиком на подтверждённом лимите — повтор на пересечении сетки.
            if let current = confirmed, samples[i - 1].limit == current, sample.limit == current {
                for crossing in gridCrossings([samples[i - 1].coordinate, sample.coordinate]) {
                    reminders.append((Double(i - 1) * step,
                                      sign(limit: current, kind: .reminder, at: crossing.coordinate,
                                           facing: crossing.bearing, cls: sample.cls)))
                }
            }
            guard let limit = sample.limit else {
                if Double(i - lastKnown) * step >= AppConfig.limitSignGapResetMeters { confirmed = nil }
                continue
            }
            lastKnown = i
            guard limit != confirmed else { continue }
            let window = samples[i ..< min(samples.count, i + confirm)]
            guard window.count == confirm, window.allSatisfy({ $0.limit == limit }) else { continue }
            marks.append((Double(i) * step,
                          sign(limit: limit, kind: confirmed == nil ? .entry : .change, at: sample.coordinate,
                               facing: sample.bearing, cls: sample.cls)))
            confirmed = limit
        }
        var out = marks
        for reminder in reminders {
            let clearOfMarks = marks.allSatisfy { abs($0.along - reminder.along) >= AppConfig.limitSignRepeatClearMeters }
            let clearOfReminders = out.allSatisfy {
                $0.sign.kind != .reminder || abs($0.along - reminder.along) >= AppConfig.limitSignRepeatMeters / 2
            }
            if clearOfMarks, clearOfReminders { out.append(reminder) }
        }
        return out.sorted { $0.along < $1.along }.prefix(maxCount).map(\.sign)
    }

    /// Пробы через `step` по линии пути от её начала, не дальше `meters`.
    static func samples(along path: [CLLocationCoordinate2D], meters: Double = AppConfig.limitSignAheadMeters,
                        step: Double = AppConfig.limitSignProbeStepMeters,
                        limit: (CLLocationCoordinate2D, Double) -> (limit: Int, cls: RoadClass)?) -> [Sample] {
        guard path.count >= 2, step > 0 else { return [] }
        let plane = Plane(path[0])
        let line = Line(path.map(plane.xy))
        var out: [Sample] = []
        var along = 0.0
        while along <= min(meters, line.length) {
            let pose = line.pose(at: along, forward: true)
            let coordinate = plane.coordinate(pose.point)
            let hit = limit(coordinate, pose.bearing)
            out.append(Sample(coordinate: coordinate, bearing: pose.bearing, limit: hit?.limit,
                              cls: hit?.cls ?? .unknown))
            along += step
        }
        return out
    }

    /// Часть линии маршрута от `along` метров на `meters` вперёд.
    static func slice(_ route: [CLLocationCoordinate2D], from along: Double,
                      meters: Double = AppConfig.limitSignAheadMeters) -> [CLLocationCoordinate2D] {
        guard route.count >= 2 else { return [] }
        var travelled = 0.0
        var out: [CLLocationCoordinate2D] = []
        for (a, b) in zip(route, route.dropFirst()) {
            let length = GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude)
            defer { travelled += length }
            guard length > 0, travelled + length > along else { continue }
            if out.isEmpty {
                let t = max(0, (along - travelled) / length)
                out.append(CLLocationCoordinate2D(latitude: a.latitude + (b.latitude - a.latitude) * t,
                                                  longitude: a.longitude + (b.longitude - a.longitude) * t))
            }
            out.append(b)
            if travelled + length >= along + meters { break }
        }
        return out.count >= 2 ? out : []
    }

    /// Без маршрута: пробы по текущей дороге впереди — по её линии и дальше
    /// по продолжению в узлах. Дорога под машиной — ближе `limitSignSnapMeters`
    /// и по курсу; нет такой — проб нет (знаков не рисуем, а не гадаем).
    static func roadAhead(_ roads: [Road], from position: CLLocationCoordinate2D, course: Double,
                          meters: Double = AppConfig.limitSignAheadMeters,
                          step: Double = AppConfig.limitSignProbeStepMeters) -> [Sample] {
        guard course >= 0, step > 0 else { return [] }
        let plane = Plane(position)
        let graph = Graph(roads, plane: plane)
        let me = plane.xy(position)
        var best: (road: Int, along: Double, forward: Bool, distance: Double)?
        for (index, road) in graph.roads.enumerated() {
            guard let hit = road.line.project(me) else { continue }
            let forward: Bool
            if GeoMath.angleDifference(hit.bearing, course) <= AppConfig.limitSignMatchDegrees {
                forward = true
            } else if GeoMath.angleDifference(normalized(hit.bearing + 180), course) <= AppConfig.limitSignMatchDegrees {
                forward = false
            } else { continue }
            guard hit.distance <= AppConfig.limitSignSnapMeters else { continue }
            if let current = best, current.distance <= hit.distance { continue }
            best = (index, hit.along, forward, hit.distance)
        }
        guard let best else { return [] }

        // Путь по дорогам: точки с лимитом участка, который к ним ведёт.
        var points: [(point: SIMD2<Double>, limit: Int, cls: RoadClass)] = []
        var visited: Set<Int> = [best.road]
        var current = best.road, forward = best.forward
        var startAlong = best.along
        var travelled = 0.0
        while true {
            let road = graph.roads[current]
            let line = road.line
            let from = forward ? startAlong : line.length - startAlong
            if points.isEmpty { points.append((line.pose(at: from, forward: forward).point, road.road.limit, road.road.cls)) }
            for vertex in line.vertices(after: from, forward: forward) {
                if let last = points.last { travelled += simd_length(vertex - last.point) }
                points.append((vertex, road.road.limit, road.road.cls))
            }
            guard travelled < meters else { break }
            let node = forward ? road.endKey : road.startKey
            let arrive = forward ? road.endBearing : normalized(road.startBearing + 180)
            var next: (road: Int, forward: Bool, turn: Double)?
            for end in graph.ends[node, default: []] where !visited.contains(end.road) {
                let other = graph.roads[end.road]
                let leave = end.atStart ? other.startBearing : normalized(other.endBearing + 180)
                let turn = GeoMath.angleDifference(arrive, leave)
                guard turn <= AppConfig.limitSignContinueDegrees else { continue }
                if let current = next, current.turn <= turn { continue }
                next = (end.road, end.atStart, turn)
            }
            guard let next else { break }
            visited.insert(next.road)
            current = next.road
            forward = next.forward
            startAlong = forward ? 0 : graph.roads[current].line.length
        }

        // Пробы через `step` по сшитому пути.
        guard points.count >= 2 else { return [] }
        var out: [Sample] = []
        var along = 0.0, base = 0.0
        for (a, b) in zip(points, points.dropFirst()) {
            let length = simd_length(b.point - a.point)
            guard length > 0 else { continue }
            let bearing = Plane.bearing(b.point - a.point)
            while along <= base + length, along <= meters {
                let point = a.point + (b.point - a.point) * ((along - base) / length)
                out.append(Sample(coordinate: plane.coordinate(point), bearing: bearing, limit: b.limit, cls: b.cls))
                along += step
            }
            base += length
        }
        return out
    }

    // MARK: - Отбор

    /// Порядок — по виду, затем по близости к фокусу. Одинаковый знак того же
    /// направления ближе `limitSignDedupeMeters` — второй проезжей части:
    /// остаётся правый по ходу. Повтор не ставится ближе
    /// `limitSignRepeatClearMeters` к любому знаку того же направления.
    static func thinned(_ candidates: [Sign], focus: CLLocationCoordinate2D, plane: Plane,
                        maxCount: Int) -> [Sign] {
        let me = plane.xy(focus)
        func axis(_ sign: Sign) -> SIMD2<Double> {
            plane.xy(CLLocationCoordinate2D(latitude: sign.axisLatitude, longitude: sign.axisLongitude))
        }
        let ordered = candidates.map { ($0, axis($0)) }.sorted { a, b in
            if a.0.kind != b.0.kind { return a.0.kind.rawValue < b.0.kind.rawValue }
            let da = simd_length_squared(a.1 - me), db = simd_length_squared(b.1 - me)
            if da != db { return da < db }
            if a.0.axisLatitude != b.0.axisLatitude { return a.0.axisLatitude < b.0.axisLatitude }
            if a.0.axisLongitude != b.0.axisLongitude { return a.0.axisLongitude < b.0.axisLongitude }
            return a.0.facing < b.0.facing
        }
        var kept: [(sign: Sign, at: SIMD2<Double>)] = []
        for (candidate, at) in ordered {
            var merged = false
            var blocked = false
            for k in kept.indices {
                let other = kept[k]
                guard GeoMath.angleDifference(other.sign.facing, candidate.facing) <= AppConfig.limitSignSameFacingDegrees
                else { continue }
                let distance = simd_length(at - other.at)
                if other.sign.limit == candidate.limit, other.sign.kind == candidate.kind,
                   distance < AppConfig.limitSignDedupeMeters {
                    // Правее по ходу — тот, что у нашей проезжей части.
                    let right = SIMD2(cos(candidate.facing * .pi / 180), -sin(candidate.facing * .pi / 180))
                    if simd_dot(at - other.at, right) > 0 { kept[k] = (candidate, at) }
                    merged = true
                    break
                }
                if candidate.kind == .reminder, distance < AppConfig.limitSignRepeatClearMeters {
                    blocked = true
                    break
                }
            }
            if merged || blocked { continue }
            guard kept.count < maxCount else { break }
            kept.append((candidate, at))
        }
        return kept.map(\.sign)
    }

    // MARK: - Знак на месте

    /// Сдвиг вправо от оси: у магистрали проезжая часть шире.
    static func sideMeters(_ cls: RoadClass) -> Double {
        cls.isMajor ? AppConfig.limitSignSideMajorMeters : AppConfig.limitSignSideMinorMeters
    }

    static func sign(limit: Int, kind: Kind, at axis: CLLocationCoordinate2D, facing: Double,
                     cls: RoadClass) -> Sign {
        let placed = GeoMath.destination(from: axis, bearing: normalized(facing + 90),
                                         distanceMeters: sideMeters(cls))
        return Sign(limit: limit, kind: kind, facing: normalized(facing),
                    axisLatitude: axis.latitude, axisLongitude: axis.longitude,
                    latitude: placed.latitude, longitude: placed.longitude)
    }

    // MARK: - Сетка повторов

    /// Широта отсчёта шага сетки по долготе — Ташкент: сетка одна на всю
    /// страну, и шаг не должен зависеть от того, где открыта карта.
    static let gridReferenceLatitude = 41.3

    /// Пересечения линии с сеткой повторов. Почти меридиональный отрезок
    /// считается по параллелям сетки, почти широтный — по меридианам: шаг
    /// вдоль дороги — от limitSignRepeatMeters до √2 от него.
    static func gridCrossings(_ points: [CLLocationCoordinate2D],
                              spacing: Double = AppConfig.limitSignRepeatMeters)
        -> [(coordinate: CLLocationCoordinate2D, bearing: Double)] {
        guard points.count >= 2, spacing > 0 else { return [] }
        let latStep = spacing / Plane.metersPerDegree
        let lonStep = spacing / (Plane.metersPerDegree * cos(gridReferenceLatitude * .pi / 180))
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

    // MARK: - Геометрия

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

        /// Ближайшая точка линии: расстояние, место вдоль и азимут отрезка.
        func project(_ p: SIMD2<Double>) -> (distance: Double, along: Double, bearing: Double)? {
            var best: (distance: Double, along: Double, bearing: Double)?
            for i in 0 ..< max(0, points.count - 1) {
                let a = points[i], d = points[i + 1] - a
                let len2 = simd_length_squared(d)
                guard len2 > 0 else { continue }
                let t = max(0, min(1, simd_dot(p - a, d) / len2))
                let distance = simd_length(a + d * t - p)
                if let current = best, current.distance <= distance { continue }
                best = (distance, cumulative[i] + t * len2.squareRoot(), Plane.bearing(d))
            }
            return best
        }
    }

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
        }
        struct End {
            let road: Int
            let atStart: Bool
        }

        static let bearingProbeMeters = 20.0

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
                let probe = min(Self.bearingProbeMeters, line.length)
                let startBearing = Plane.bearing(line.pose(at: probe, forward: true).point - line.points[0])
                let endBearing = Plane.bearing(line.points[line.points.count - 1]
                                               - line.pose(at: line.length - probe, forward: true).point)
                let prepared = Prepared(road: road, line: line, startKey: Self.key(first), endKey: Self.key(last),
                                        startBearing: startBearing, endBearing: endBearing)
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
