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
//    * знак рисуется справа от оси по ходу; знак, у которого справа рядом
//      параллельная дорога не ниже классом, стоял бы на встречной проезжей
//      части разделённой дороги (между проезжими частями) — его нет;
//    * потолок знаков — по видимой области, а не по посчитанной с запасом
//      (`visible`): иначе смены за краем экрана вытесняли бы повторы на нём.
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

    /// Все знаки области `box` (обычно — видимой с запасом); потолок —
    /// предохранитель, а не отбор: отбор для экрана делает `visible`.
    static func inView(_ roads: [Road], box: Box, focus: CLLocationCoordinate2D,
                       maxCount: Int = AppConfig.limitSignMaxInFrame) -> [Sign] {
        let plane = Plane(box.center)
        let graph = Graph(roads, plane: plane)
        var candidates: [Sign] = []
        for (index, road) in graph.roads.enumerated() {
            for forward in [true, false] {
                if let sign = start(of: index, forward: forward, in: graph) { candidates.append(sign) }
            }
            for crossing in gridCrossings(road.road.points) {
                let at = plane.xy(crossing.coordinate)
                for facing in [crossing.bearing, normalized(crossing.bearing + 180)]
                    where !graph.againstTraffic(at: at, facing: facing, cls: road.road.cls, road: index) {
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
        guard !graph.againstTraffic(at: pose.point, facing: pose.bearing, cls: road.road.cls, road: index)
        else { return nil }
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
        guard !samples.isEmpty else { return [] }
        let confirm = max(1, AppConfig.limitSignConfirmProbes)
        var confirmed = currentLimit(samples.prefix(confirm + 1).compactMap(\.limit))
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

    /// Текущий лимит — большинство первых проб, при равенстве — более поздняя:
    /// первая проба на съезде или в кармане не должна стать «текущим», иначе
    /// лимит, под которым водитель уже едет, нарисовался бы сменой. Пустая
    /// проба на перекрёстке не голосует.
    static func currentLimit(_ first: [Int]) -> Int? {
        var votes: [Int: Int] = [:]
        for limit in first { votes[limit, default: 0] += 1 }
        return first.reversed().max { (votes[$0] ?? 0) < (votes[$1] ?? 0) }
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
        // Ось у разделённой дороги может липнуть к встречной проезжей части
        // (она ближе на пару метров шума): своя — та, у которой справа нет
        // параллельной дороги; встречная берётся, только если своей нет.
        var best: (road: Int, along: Double, forward: Bool, distance: Double, against: Bool)?
        for (index, road) in graph.roads.enumerated() {
            guard let hit = road.line.project(me) else { continue }
            let forward: Bool
            if GeoMath.angleDifference(hit.bearing, course) <= AppConfig.limitSignMatchDegrees {
                forward = true
            } else if GeoMath.angleDifference(normalized(hit.bearing + 180), course) <= AppConfig.limitSignMatchDegrees {
                forward = false
            } else { continue }
            guard hit.distance <= AppConfig.limitSignSnapMeters else { continue }
            let travel = forward ? hit.bearing : normalized(hit.bearing + 180)
            let against = graph.againstTraffic(at: hit.point, facing: travel, cls: road.road.cls, road: index)
            if let current = best, (current.against ? 1 : 0, current.distance) <= (against ? 1 : 0, hit.distance) {
                continue
            }
            best = (index, hit.along, forward, hit.distance, against)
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

    /// Знаки для экрана: в видимой области (с полями), по виду и близости к
    /// центру экрана, не больше `maxCount`.
    static func visible(_ signs: [Sign], in box: Box, maxCount: Int = AppConfig.limitSignMaxInView) -> [Sign] {
        let plane = Plane(box.center)
        var ranked: [(sign: Sign, distance: Double)] = []
        for sign in signs where box.contains(sign.axisLatitude, sign.axisLongitude) {
            let at = plane.xy(CLLocationCoordinate2D(latitude: sign.axisLatitude, longitude: sign.axisLongitude))
            ranked.append((sign, simd_length_squared(at)))
        }
        ranked.sort { a, b in
            if a.sign.kind != b.sign.kind { return a.sign.kind.rawValue < b.sign.kind.rawValue }
            return a.distance < b.distance
        }
        return ranked.prefix(maxCount).map(\.sign)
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
}
