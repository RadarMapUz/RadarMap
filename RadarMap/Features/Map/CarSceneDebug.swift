//
//  CarSceneDebug.swift
//  RadarMap
//
//  DEBUG `-carScene stand|city30|city50|road90|alert|turn|noRoute|yield`
//  (этап А плана 29.11): неподвижная сцена для кадров экрана машины и плитки —
//  `-carplayPreview [-carplayDashboard] -carplaySize WxH -logDriveFrame`,
//  снимает tools/car_frames/shoot.py. Что за сцена — CarScene; здесь фиксы.
//
//  Фиксы идут тем же конвейером, что от CLLocationManager (handleFix — то,
//  что делегат зовёт после перехода на главный поток): фильтр, гейты,
//  маршрут и тревога видят их как настоящие —
//  тревога `alert` настоящая, не нарисованная. Машина стоит на месте со
//  скоростью сцены; значок между фиксами вперёд не уезжает (скорость у
//  MarkerPredictor — ноль), поэтому кадр повторяем. Позицию симулятора
//  снимать (`simctl location clear`): иначе её фиксы спорят со сценой.
//

#if DEBUG
import CoreLocation
import Foundation
import MapKit
import os

@MainActor
enum CarSceneDebug {

    static let scene = CarScene.from(arguments: ProcessInfo.processInfo.arguments)

    private static let log = Logger(subsystem: "uz.radarmap.ios", category: "location")
    /// Сцена одна на процесс: экран карты может смонтироваться заново.
    private static var started = false

    /// `buildRoute` — построение маршрута экрана (MapScreen), как у `-demoRoute`.
    static func run(env: AppEnvironment, buildRoute: (CLLocationCoordinate2D) -> Void) async {
        guard let scene, !started else { return }
        started = true
        let place = AppConfig.carScenePlace
        var point = place
        var course = AppConfig.carSceneCourse
        log.notice("СЦЕНА \(scene.rawValue, privacy: .public) начало")
        // Экран и база камер встают первые секунды холодного старта.
        await Task.pause(seconds: 2)
        for _ in 0..<20 where env.cameras.cameras.isEmpty { await Task.pause(seconds: 0.5) }

        if let ahead = scene.cameraAhead {
            if let camera = env.cameras.nearest(to: place, limit: 40).first(where: {
                GeoMath.fastDistance(place.latitude, place.longitude, $0.lat, $0.lon)
                    <= AppConfig.carSceneCameraSearchMeters && $0.markerDirection != nil
            }) ?? env.cameras.nearest(to: place, limit: 1).first {
                course = CarScene.cameraHeading(direction: camera.markerDirection, axis: camera.axis,
                                                bearingFromPlace: GeoMath.bearing(from: place, to: camera.coordinate))
                point = GeoMath.destination(from: camera.coordinate, bearing: (course + 180).truncatingRemainder(dividingBy: 360),
                                            distanceMeters: ahead)
                log.notice("СЦЕНА камера \(camera.id, privacy: .public), курс \(Int(course), privacy: .public)")
            } else {
                log.error("СЦЕНА alert: камер рядом нет — стоим на месте")
            }
        }

        if scene.hasRoute {
            // Маршрут строится от живой точки: сначала встаём на место.
            fix(env, at: place, course: -1, speedKmh: 0)
            await Task.pause(seconds: 1)
            fix(env, at: place, course: -1, speedKmh: 0)
            buildRoute(AppConfig.carSceneDestination)
            for _ in 0..<60 where !env.route.isActive {
                await Task.pause(seconds: 0.5)
                fix(env, at: place, course: -1, speedKmh: 0)
            }
            if let variant = env.route.selected, variant.points.count >= 2 {
                env.location.startTrip()
                let line = RouteCut.Line(variant.points.map(\.coordinate))
                let maneuvers = variant.steps.filter { $0.kind?.isDrawable == true }.map(\.distanceAlong)
                let along = CarScene.standAlong(maneuvers: maneuvers, length: line.length, ahead: scene.maneuverAhead)
                if along == nil { log.error("СЦЕНА \(scene.rawValue, privacy: .public): манёвра на линии нет") }
                for step in CarScene.approach(to: along ?? AppConfig.carSceneRouteStartMeters) {
                    await Task.pause(seconds: 1)
                    let pose = line.pose(at: step)
                    fix(env, at: pose.coordinate, course: pose.bearing, speedKmh: max(scene.speedKmh, 30))
                }
                let pose = line.pose(at: along ?? AppConfig.carSceneRouteStartMeters)
                point = pose.coordinate
                course = pose.bearing
                // Старт поездки ведение возвращает — уступаем после него.
                if scene.yieldsGuidance { env.yieldGuidance() }
            } else {
                log.error("СЦЕНА \(scene.rawValue, privacy: .public): маршрут не построился — стоим без него")
            }
        } else {
            env.location.startTrip()
        }

        log.notice("СЦЕНА \(scene.rawValue, privacy: .public) держим, \(Int(scene.speedKmh), privacy: .public) км/ч")
        // Стоя курса у фикса нет — как у настоящего приёмника; курс держит стоянка.
        let heldCourse = scene.speedKmh > 0 ? course : -1
        while !Task.isCancelled {
            fix(env, at: point, course: heldCourse, speedKmh: scene.speedKmh)
            await Task.pause(seconds: 1)
        }
    }

    private static func fix(_ env: AppEnvironment, at point: CLLocationCoordinate2D, course: Double,
                            speedKmh: Double) {
        let moving = course >= 0 && speedKmh > 0
        let fix = CLLocation(coordinate: point, altitude: 0, horizontalAccuracy: 5, verticalAccuracy: 5,
                             course: moving ? course : -1, courseAccuracy: moving ? 5 : -1,
                             speed: speedKmh / 3.6, speedAccuracy: 1, timestamp: Date())
        // Сразу в конвейер фикса, без перехода делегата через Task: иначе
        // скорость значка обнулялась раньше, чем фикс её записывал, и стрелка
        // уезжала на ~40 м вперёд среза линии («хвост» под машиной).
        env.location.handleFix(LocationFilter.Fix(fix))
        // Значок не уезжает вперёд между фиксами: машина сцены стоит.
        if env.location.markerMotion?.speedMps != 0 { env.location.markerMotion?.speedMps = 0 }
    }
}
#endif
