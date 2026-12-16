//
//  ActivityRouteFeed.swift
//  RadarMap
//
//  Ведение по маршруту для плашки Live Activity (этап Д плана 16.12).
//  Раскладка полосы маршрута — та же, что у полосы хода на телефоне
//  (RouteRailState → RouteProgressBar), но живёт без экрана: плашка нужна
//  именно когда телефон заблокирован. Считается вне главного потока раз на
//  маршрут, новые пробки и новый набор камер; на тике — только чтение.
//

import Foundation

@MainActor
final class ActivityRouteFeed {
    /// Без isolated deinit — см. LiveActivityService.
    nonisolated deinit {}

    private let rail = RouteRailState()
    private var key: Key?

    private struct Key: Equatable {
        var route: ObjectIdentifier
        var traffic: Int
        var cameras: Int
    }

    /// Состояние ведения; nil — маршрута нет.
    func guidance(route: RouteService, traffic: TrafficService, now: Date) -> CameraActivityAttributes.Guidance? {
        guard route.isActive, let variant = route.selected else {
            if key != nil {
                key = nil
                rail.clear()
            }
            return nil
        }
        let fresh = Key(route: ObjectIdentifier(variant.polyline),
                        traffic: traffic.isShown ? traffic.revision : -1,
                        cameras: variant.cameras.count)
        if fresh != key {
            // Другой маршрут — прежняя раскладка уже чужая: до пересчёта полоса серая.
            if fresh.route != key?.route { rail.clear() }
            key = fresh
            let cameras = variant.cameras.filter(\.countsAsOurs).map {
                RouteProgressBar.CameraInput(id: $0.camera.id, along: $0.distanceAlong, kind: $0.camera.kind)
            }
            let snapshot = traffic.isShown ? traffic.snapshot : nil
            Task { [rail] in await rail.refresh(route: variant.points, snapshot: snapshot, cameras: cameras) }
        }
        return ActivityGuidance.make(step: route.nextStep, street: route.nextStepStreetName(),
                                     stepMeters: route.nextStepDistance,
                                     layout: rail.layout, progress: route.progressAlong,
                                     routeMeters: variant.distance, leftMeters: route.remainingDistance,
                                     eta: route.arrival, now: now)
    }
}
