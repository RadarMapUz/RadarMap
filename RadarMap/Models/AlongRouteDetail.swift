//
//  AlongRouteDetail.swift
//  RadarMap
//
//  Номера домов и заведения в поездке — только вдоль своего пути, как у
//  Яндекса (владелец, 14.12). Весь квартал с номерами на ходу — шум; нужны
//  дома, мимо которых едешь. Здесь — полоса вдоль маршрута впереди (или вдоль
//  курса без маршрута) и когда её переписывать; фильтр `within` по ней ставит
//  EngineAlongRoute. Только картинка.
//

import CoreLocation

nonisolated enum AlongRouteDetail {

    /// Где стояла полоса, когда её писали: по маршруту — пройденные метры, без
    /// маршрута — точка и курс.
    struct Anchor: Equatable, Sendable {
        var route: ObjectIdentifier?
        var progress: Double
        var latitude: Double
        var longitude: Double
        var course: Double
    }

    /// Полоса ±`halfWidth` вокруг линии от `from` до `to` метров пути —
    /// замкнутое кольцо; nil — линии на этом отрезке нет.
    static func corridor(route: [CLLocationCoordinate2D], cumulative: [Double], from: Double, to: Double,
                         halfWidth: Double) -> [CLLocationCoordinate2D]? {
        guard route.count >= 2, cumulative.count == route.count, to > from else { return nil }
        let start = max(0, from), end = min(cumulative[cumulative.count - 1], to)
        guard end - start > 1 else { return nil }
        var line = [point(at: start, route: route, cumulative: cumulative)]
        for index in route.indices where cumulative[index] > start && cumulative[index] < end {
            // Частые точки изгиба дают рваный край и петли на внутренней
            // стороне поворота — реже шага они не нужны.
            let last = line[line.count - 1]
            if GeoMath.fastDistance(last.latitude, last.longitude, route[index].latitude, route[index].longitude)
                >= AppConfig.alongRouteVertexStepMeters {
                line.append(route[index])
            }
        }
        line.append(point(at: end, route: route, cumulative: cumulative))
        return ribbon(line, halfWidth: halfWidth)
    }

    /// Без маршрута — прямоугольник по курсу: `behind` назад, `ahead` вперёд.
    static func straight(origin: CLLocationCoordinate2D, course: Double, ahead: Double, behind: Double,
                         halfWidth: Double) -> [CLLocationCoordinate2D] {
        let back = GeoMath.destination(from: origin, bearing: course + 180, distanceMeters: behind)
        let front = GeoMath.destination(from: origin, bearing: course, distanceMeters: ahead)
        return ribbon([back, front], halfWidth: halfWidth) ?? []
    }

    /// Переписать фильтр: появилась или пропала полоса, сменился маршрут,
    /// проехали шаг или повернули. На тике — нет: смена фильтра —
    /// перерасстановка подписей слоя.
    static func needsRewrite(_ old: Anchor?, _ new: Anchor?) -> Bool {
        guard let old, let new else { return (old == nil) != (new == nil) }
        if old.route != new.route { return true }
        if new.route != nil { return abs(new.progress - old.progress) >= AppConfig.alongRouteRewriteMeters }
        let moved = GeoMath.fastDistance(old.latitude, old.longitude, new.latitude, new.longitude)
        let turned = abs((new.course - old.course + 540).truncatingRemainder(dividingBy: 360) - 180)
        return moved >= AppConfig.alongRouteRewriteMeters || turned >= AppConfig.alongRouteRewriteDegrees
    }

    private static func point(at along: Double, route: [CLLocationCoordinate2D],
                              cumulative: [Double]) -> CLLocationCoordinate2D {
        guard let next = cumulative.firstIndex(where: { $0 >= along }), next > 0 else { return route[0] }
        let a = route[next - 1], b = route[next]
        let span = cumulative[next] - cumulative[next - 1]
        let t = span > 0 ? (along - cumulative[next - 1]) / span : 0
        return CLLocationCoordinate2D(latitude: a.latitude + (b.latitude - a.latitude) * t,
                                      longitude: a.longitude + (b.longitude - a.longitude) * t)
    }

    /// Левая кромка вперёд, правая назад — кольцо. Нормаль в точке — по
    /// среднему направлению соседних отрезков, в метрах местной плоскости.
    private static func ribbon(_ line: [CLLocationCoordinate2D], halfWidth: Double) -> [CLLocationCoordinate2D]? {
        guard line.count >= 2 else { return nil }
        let lat0 = line[0].latitude
        let kx = cos(lat0 * .pi / 180) * 111_320, ky = 111_320.0
        let xy = line.map { ((($0.longitude - line[0].longitude) * kx), (($0.latitude - lat0) * ky)) }
        var left: [CLLocationCoordinate2D] = []
        var right: [CLLocationCoordinate2D] = []
        for index in xy.indices {
            let prev = xy[max(0, index - 1)], next = xy[min(xy.count - 1, index + 1)]
            var dx = next.0 - prev.0, dy = next.1 - prev.1
            let length = (dx * dx + dy * dy).squareRoot()
            guard length > 0 else { continue }
            dx /= length
            dy /= length
            let (x, y) = xy[index]
            for (sign, side) in [(1.0, 0), (-1.0, 1)] {
                let px = x - dy * halfWidth * sign, py = y + dx * halfWidth * sign
                let coordinate = CLLocationCoordinate2D(latitude: lat0 + py / ky,
                                                        longitude: line[0].longitude + px / kx)
                if side == 0 { left.append(coordinate) } else { right.append(coordinate) }
            }
        }
        guard left.count >= 2 else { return nil }
        let ring = left + right.reversed()
        return ring + [ring[0]]
    }
}
