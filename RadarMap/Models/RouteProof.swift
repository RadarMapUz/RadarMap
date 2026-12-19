//
//  RouteProof.swift
//  RadarMap
//
//  Маршрут как доказательство «камера не наша» (поездка 19.12).
//
//  До этого маршрут в гейтах доказывал только «наша»: камера вне маршрута
//  судилась геометрией текущего курса. Камера прямо по курсу за нашим
//  поворотом оставалась «нашей», пока мы не повернули, — голос называл её,
//  а на карте её на нашем пути не было. На стоянке гейты выключены вовсе,
//  и ближайшей становилась камера соседней улицы: панель показывала её, а
//  карта отъезжала, чтобы удержать её в кадре.
//
//  Правило асимметрии остаётся: глушит только доказательство. Доказательство
//  здесь — мы на линии маршрута (фикс не дальше `routeProofMaxDeviationMeters`)
//  и камера дальше `routeProofLateralMeters` от всей линии впереди. Проскочили
//  поворот — фикс уходит с линии, и доказательства нет уже через десятки
//  метров, без ожидания подтверждённого схода и перестройки.
//

import CoreLocation
import MapKit

nonisolated struct RouteProof: Sendable {
    /// Линия маршрута от чуть позади машины до горизонта впереди.
    let points: [MKMapPoint]

    /// - Parameters:
    ///   - points: точки варианта; `cumulative` — их накопленная длина, м.
    ///   - progress: пройдено по линии, м (RouteService.progressAlong).
    ///   - car: текущий фикс — он сам и проверяется на линии.
    ///   - accuracy: погрешность фикса, м (≤ 0 — неизвестна).
    /// - Returns: nil — доказательства нет: линия пуста или мы не на ней.
    static func make(points: [MKMapPoint], cumulative: [CLLocationDistance],
                     progress: CLLocationDistance, car: CLLocationCoordinate2D,
                     accuracy: CLLocationAccuracy) -> RouteProof? {
        guard points.count >= 2, cumulative.count == points.count else { return nil }
        // На плохом фиксе «мы на линии» не доказано: точка в каньоне держится
        // сдвинутой в одну сторону.
        guard accuracy > 0, accuracy <= AppConfig.courseProofMaxAccuracyMeters else { return nil }
        let from = max(0, progress - AppConfig.routeProofBehindMeters)
        let to = progress + AppConfig.routeProofHorizonMeters
        var slice: [MKMapPoint] = []
        for index in points.indices {
            // Отрезок целиком позади — мимо; точка входит, если её отрезок
            // доходит до `from` (последняя — всегда).
            let end = index + 1 < points.count ? cumulative[index + 1] : cumulative[index]
            if end < from { continue }
            slice.append(points[index])
            if cumulative[index] > to { break }
        }
        guard slice.count >= 2 else { return nil }
        let proof = RouteProof(points: slice)
        guard proof.distance(to: MKMapPoint(car)) <= AppConfig.routeProofMaxDeviationMeters else { return nil }
        return proof
    }

    /// Камера вне маршрута доказанно не на нашем пути: дальше порога от всей
    /// линии впереди. Внезапные точки (их ставил человек на ходу) и камеры с
    /// непроверенной позицией этим не глушатся — их координата сама под
    /// вопросом.
    func excludes(_ camera: Camera) -> Bool {
        guard !camera.kind.isSudden, camera.needsReview != true else { return false }
        return distance(to: MKMapPoint(camera.coordinate)) > AppConfig.routeProofLateralMeters
    }

    /// Расстояние от точки до линии, м.
    func distance(to point: MKMapPoint) -> CLLocationDistance {
        var best = CLLocationDistance.infinity
        for index in 0..<(points.count - 1) {
            let a = points[index], b = points[index + 1]
            let dx = b.x - a.x, dy = b.y - a.y
            let length2 = dx * dx + dy * dy
            let t = length2 > 0 ? min(1, max(0, ((point.x - a.x) * dx + (point.y - a.y) * dy) / length2)) : 0
            let foot = MKMapPoint(x: a.x + t * dx, y: a.y + t * dy)
            best = min(best, foot.distance(to: point))
        }
        return best
    }
}
