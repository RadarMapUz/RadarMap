//
//  CameraZoneDisplay.swift
//  RadarMap
//
//  Зона замера камеры (CameraZone, 28.B) — одно решение на телефон и
//  машину, рядом с CameraOnLineDisplay.
//
//  С маршрутом — зоны всех камер линии: один проход по камерам маршрута на
//  маршрут (вариант), запомненный по объекту линии; цель среди них карта
//  выбирает сама по прогрессу и тревоге. Без маршрута — осевая у камеры HUD,
//  кончается там, где нарисован её значок. Движок пишет источники только на
//  смене зон, цели или осевой (EngineRouteLine, EngineCameraZone).
//
//  Только картинка: ни один сервис это не читает.
//

import CoreLocation
import MapKit

extension AppEnvironment {

    /// Зоны маршрута или цель и осевая без маршрута; показывает ли осевую
    /// карта, решает CameraZone.Latch.
    func cameraZone(line: CameraOnLine.Display) -> CameraZone.Shot {
        if route.isActive {
            return CameraZone.Shot(target: nil, band: nil,
                                   route: CameraZoneRoutes.shared.zones(polyline: route.polyline,
                                                                        cameras: { route.camerasOnRoute },
                                                                        spots: { route.cameraSpotsOnRoute }))
        }
        guard let nearest = location.displayNearestCamera else { return .none }
        // Курс дороги под машиной, без прижима — курс значка.
        let heading = location.displayRoadBearing ?? location.displayCourse
        return CameraZone.Shot(target: nearest.id,
                               band: CameraZone.band(camera: nearest, heading: heading,
                                                     anchor: line.points[nearest.id]?.coordinate))
    }
}

/// Зоны камер маршрута: один проход по камерам на маршрут (вариант).
@MainActor
final class CameraZoneRoutes {
    static let shared = CameraZoneRoutes()

    /// Сильная ссылка: адрес снятой линии может достаться новой.
    private var line: MKPolyline?
    private var count = -1
    private var value: [CameraZone.RouteZone] = []

    func zones(polyline: MKPolyline?, cameras: () -> [RouteService.RouteCamera],
               spots: () -> [Int: CameraOnLine.Spot]) -> [CameraZone.RouteZone] {
        guard let polyline else { return [] }
        let list = cameras()
        if line === polyline, list.count == count { return value }
        line = polyline
        count = list.count
        value = CameraZone.routeZones(list.map {
            CameraZone.RouteCameraInput(id: $0.id, along: $0.distanceAlong,
                                        recordsPasses: $0.camera.kind.recordsPasses, oncoming: $0.provenOncoming)
        }, spots: spots())
        return value
    }
}
