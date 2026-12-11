//
//  LimitSignPlan.swift
//  RadarMap
//
//  Когда и что считать для знаков лимита на карте (EngineLimitSigns):
//  обзор — все знаки области с запасом, поездка при слежении — путь впереди
//  (маршрут или текущая дорога). Пересчёт — не на фиксе: в обзоре, когда
//  видимая область вышла из посчитанной, в поездке — через
//  limitSignRecomputeMeters пути. Чистая логика; покрыто LimitSignPlanTests.
//

import CoreLocation
import Foundation

nonisolated enum LimitSignPlan {

    enum Mode: Equatable, Sendable {
        case none, view, route, road
    }

    /// Что знает карта на этом применении модели — только то, от чего зависит расчёт.
    struct Situation: Sendable {
        var hasIndex: Bool
        var revision: Int
        /// Видимая область.
        var view: LimitSigns.Box
        var zoom: Double
        /// Карта следит за машиной (не осмотр пальцем).
        var following: Bool
        var driving: Bool
        var routeKey: [Double]
        var routeProgress: Double
        var coordinate: CLLocationCoordinate2D
        var course: Double
    }

    /// С чего посчитан набор.
    struct Basis: Sendable {
        var mode: Mode
        var revision: Int
        /// Обзор: посчитанная область (видимая с запасом).
        var frame: LimitSigns.Box?
        var anchor: CLLocationCoordinate2D
        var progress: Double
        var routeKey: [Double]
        var course: Double
    }

    /// Ключ линии маршрута; пусто — маршрута нет.
    static func routeKey(_ route: [CLLocationCoordinate2D]) -> [Double] {
        guard route.count >= 2, let first = route.first, let last = route.last else { return [] }
        return [Double(route.count), first.latitude, first.longitude, last.latitude, last.longitude]
    }

    /// Обзор — все знаки области; поездка при слежении — путь впереди:
    /// маршрут, без него — текущая дорога по курсу; без курса — ничего.
    static func mode(_ s: Situation) -> Mode {
        guard s.hasIndex, s.zoom >= AppConfig.limitSignMinZoom - AppConfig.limitSignZoomLead else { return .none }
        if s.driving, s.following {
            if !s.routeKey.isEmpty { return .route }
            return s.course >= 0 ? .road : .none
        }
        return s.view.sizeMeters <= AppConfig.limitSignMaxViewMeters ? .view : .none
    }

    static func needsRecompute(_ basis: Basis?, _ s: Situation, mode: Mode) -> Bool {
        guard let basis, basis.mode == mode, basis.revision == s.revision else { return mode != .none }
        switch mode {
        case .none:
            return false
        case .view:
            return !(basis.frame?.contains(s.view) ?? false)
        case .route:
            return basis.routeKey != s.routeKey
                || abs(s.routeProgress - basis.progress) >= AppConfig.limitSignRecomputeMeters
        case .road:
            return GeoMath.fastDistance(basis.anchor.latitude, basis.anchor.longitude,
                                        s.coordinate.latitude, s.coordinate.longitude)
                >= AppConfig.limitSignRecomputeMeters
                || GeoMath.angleDifference(basis.course, s.course) > AppConfig.limitSignContinueDegrees
        }
    }

    static func basis(for s: Situation, mode: Mode) -> Basis {
        Basis(mode: mode, revision: s.revision,
              frame: mode == .view ? s.view.padded(by: AppConfig.limitSignViewPadShare) : nil,
              anchor: s.coordinate, progress: s.routeProgress, routeKey: s.routeKey, course: s.course)
    }
}
