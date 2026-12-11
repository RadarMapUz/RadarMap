//
//  ArrivalReached.swift
//  RadarMap
//
//  Приехали ли к цели маршрута (76, этап 2 плана 03.12). «По прямой до цели
//  ≤ 60 м» срабатывало на встречной стороне проспекта — цель через
//  разделительную, до разворота ещё километр — и на петле развязки,
//  проходящей рядом с финишем: маршрут снимался, «вы прибыли» звучало за
//  разворот до цели.
//
//  (А) У цели — близко по прямой И мало осталось по линии И курс совпадает с
//  линией (там, где машина, и на подъезде к цели): встречная сторона перед
//  близким разворотом не завершает. Мимо линии (дальше `rerouteDriftMeters`)
//  остаток ничего не значит — подъехали двором, другой улицей, — но там
//  нужны медленный ход и два фикса подряд: соседняя улица на 40 км/ч и
//  одиночный скачок GPS не завершают. (Б) «Финиш по линии пройден» с 11.12
//  маршрут не снимает — это начало последних метров (ArrivalPhase): линия
//  кончается у бордюра, цель во дворе. (В) Конец поездки — `onTripEnd`.
//  Чистая логика, ArrivalReachedTests.
//

import CoreLocation
import MapKit

nonisolated enum ArrivalReached {

    /// Почему маршрут снят — для журнала.
    enum Branch: String, Equatable, Sendable {
        case near = "А"
        case tripEnd = "В"
        case manualEnd = "ручной конец у цели"

        var reason: ArrivalPhase.Reason {
            switch self {
            case .near: return .near
            case .tripEnd: return .tripEnd
            case .manualEnd: return .manualEnd
            }
        }
    }

    /// Один фикс глазами прибытия.
    struct Fix: Equatable, Sendable {
        /// По прямой до цели.
        var destinationDistance: CLLocationDistance
        /// Остаток по линии маршрута.
        var remainingAlong: CLLocationDistance
        /// Отклонение от линии.
        var deviation: CLLocationDistance
        var speedKmh: Double = 0
        /// Курс, которому можно верить (LocationFilter); -1 — неизвестен.
        var course: CLLocationDirection = -1
        /// Направление линии там, куда спроецирована машина; nil — не знаем.
        var lineCourse: CLLocationDirection? = nil
        /// Направление линии в её ближайшей к цели точке; nil — не знаем.
        var approachCourse: CLLocationDirection? = nil
    }

    /// Подряд идущие фиксы «у цели мимо линии, медленно».
    struct Watch: Equatable, Sendable {
        private(set) var offLineFixes = 0

        mutating func observe(_ fix: Fix) -> Branch? {
            offLineFixes = ArrivalReached.isOffLineCandidate(fix) ? offLineFixes + 1 : 0
            return ArrivalReached.verdict(fix, offLineFixes: offLineFixes)
        }

        mutating func reset() { offLineFixes = 0 }
    }

    static func verdict(_ fix: Fix, offLineFixes: Int) -> Branch? {
        if fix.destinationDistance <= AppConfig.arrivalRadiusMeters {
            if fix.deviation > AppConfig.rerouteDriftMeters {
                if offLineFixes >= AppConfig.arrivalOffLineFixes { return .near }
            } else if fix.remainingAlong <= AppConfig.arrivalNearRemainingMeters, courseAgrees(fix) {
                return .near
            }
        }
        return nil
    }

    /// Линия кончилась, цель чуть в стороне (бывшая ветка Б) — последние
    /// метры, а не прибытие.
    static func lineEnded(_ fix: Fix) -> Bool {
        fix.remainingAlong < AppConfig.arrivalPassedRemainingMeters
            && fix.destinationDistance < AppConfig.arrivalPassedRadiusMeters
    }

    static func isOffLineCandidate(_ fix: Fix) -> Bool {
        fix.destinationDistance <= AppConfig.arrivalRadiusMeters
            && fix.deviation > AppConfig.rerouteDriftMeters
            && fix.speedKmh <= AppConfig.arrivalOffLineMaxKmh
    }

    /// Курс неизвестен — не глушим: во дворе и стоя его нет, а там и приезжают.
    static func courseAgrees(_ fix: Fix) -> Bool {
        guard fix.course >= 0, fix.course.isFinite else { return true }
        return [fix.lineCourse, fix.approachCourse].allSatisfy { line in
            line.map { GeoMath.angleDifference(fix.course, $0) <= AppConfig.arrivalCourseToleranceDegrees } ?? true
        }
    }

    /// Поездка кончилась при живом маршруте. Автоконец (180 с без «за
    /// рулём», обрыв связи с машиной) — признак парковки: прибытие у финиша
    /// линии или в зоне цели (`arrivalZoneMeters`), дальше — маршрут остаётся.
    /// Ручной конец рядом с целью — прибытие (иначе маршрут и так снимет
    /// NavigationFlow, без «Вы прибыли»).
    static func onTripEnd(_ end: NavigationFlow.TripEnd, remainingAlong: CLLocationDistance,
                          destinationDistance: CLLocationDistance) -> Branch? {
        switch end {
        case .manual:
            return remainingAlong < AppConfig.arrivalOnTripEndMeters
                || destinationDistance < AppConfig.arrivalOnTripEndMeters ? .manualEnd : nil
        case .auto:
            return remainingAlong <= AppConfig.arrivalOnTripEndAlongMeters
                || destinationDistance <= AppConfig.arrivalZoneMeters ? .tripEnd : nil
        case .passenger:
            return nil
        }
    }

    /// Направление линии в её ближайшей к цели точке. Смотрим хвост линии:
    /// встречная ветка перед разворотом лежит в нём же.
    static func approachCourse(_ pts: [MKMapPoint], destination: MKMapPoint) -> CLLocationDirection? {
        guard pts.count >= 2 else { return nil }
        let window = 2 * AppConfig.arrivalNearRemainingMeters
        var best: (index: Int, distance: Double)?
        var walked: CLLocationDistance = 0
        var i = pts.count - 2
        while i >= 0, walked <= window {
            let d = squaredDistance(destination, toSegment: pts[i], pts[i + 1])
            if best == nil || d < best!.distance { best = (i, d) }
            walked += pts[i].distance(to: pts[i + 1])
            i -= 1
        }
        guard let index = best?.index else { return nil }
        for j in index..<(pts.count - 1) {
            if let course = bearing(pts[j], pts[j + 1]) { return course }
        }
        for j in stride(from: index - 1, through: 0, by: -1) {
            if let course = bearing(pts[j], pts[j + 1]) { return course }
        }
        return nil
    }

    private static func squaredDistance(_ p: MKMapPoint, toSegment a: MKMapPoint, _ b: MKMapPoint) -> Double {
        let dx = b.x - a.x, dy = b.y - a.y
        let length = dx * dx + dy * dy
        let t = length > 0 ? max(0, min(1, ((p.x - a.x) * dx + (p.y - a.y) * dy) / length)) : 0
        let x = a.x + dx * t - p.x, y = a.y + dy * t - p.y
        return x * x + y * y
    }

    private static func bearing(_ a: MKMapPoint, _ b: MKMapPoint) -> CLLocationDirection? {
        let dx = b.x - a.x, dy = b.y - a.y
        guard dx != 0 || dy != 0 else { return nil }
        return (atan2(dx, -dy) * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
    }
}
