//
//  TripCameraScope.swift
//  RadarMap
//
//  Какие камеры карта рисует в поездке (владелец, 12.12: «отдаляю карту —
//  показывает радары по всему городу»). Вне поездки — все. В поездке — камеры
//  пути (маршрут впереди, ближайшая, тревожная — их отбирает вызывающий) и:
//  с маршрутом — всё в 300 м вокруг машины; без маршрута — всё в 1 км и по
//  ходу дороги на 3 км. Только картинка: голос и тревоги идут по всей базе.
//  Чистое правило — TripCameraScopeTests.
//

import CoreLocation

nonisolated struct TripCameraScope: Equatable, Sendable {
    let latitude: Double
    let longitude: Double
    /// Курс, округлённый до шага; nil — неизвестен.
    let course: Double?
    let routeActive: Bool

    init(origin: CLLocationCoordinate2D, course: Double?, routeActive: Bool) {
        let step = AppConfig.tripCamerasOriginStepDegrees
        latitude = (origin.latitude / step).rounded() * step
        longitude = (origin.longitude / step).rounded() * step
        if let course, course >= 0 {
            let courseStep = AppConfig.tripCamerasCourseStepDegrees
            self.course = ((course / courseStep).rounded() * courseStep).truncatingRemainder(dividingBy: 360)
        } else {
            self.course = nil
        }
        self.routeActive = routeActive
    }

    /// Рисовать ли камеру, кроме камер пути, которые вызывающий оставляет всегда.
    func shows(latitude lat: Double, longitude lon: Double) -> Bool {
        let distance = GeoMath.fastDistance(latitude, longitude, lat, lon)
        if routeActive { return distance <= AppConfig.tripCamerasRouteRadiusMeters }
        if distance <= AppConfig.tripCamerasRadiusMeters { return true }
        guard let course, distance <= AppConfig.tripCamerasAheadMeters else { return false }
        let bearing = GeoMath.bearing(from: CLLocationCoordinate2D(latitude: latitude, longitude: longitude),
                                      to: CLLocationCoordinate2D(latitude: lat, longitude: lon))
        let angle = (bearing - course) * .pi / 180
        let along = distance * cos(angle)
        let lateral = abs(distance * sin(angle))
        return along > 0 && lateral <= AppConfig.tripCamerasAheadLateralMeters
    }

    /// Камеры, которые карта рисует: `keep` (путь, тревога) — всегда, прочие — по правилу.
    func visible(_ cameras: [Camera], keep: Set<Int>) -> [Camera] {
        cameras.filter { keep.contains($0.id) || shows(latitude: $0.lat, longitude: $0.lon) }
    }

    /// Маршрут построен — только камеры маршрута (владелец, 14.12: «по всей
    /// карте при постройке маршрута не нужно, только по своему маршруту»).
    /// `route` — камеры показанных вариантов: при выборе всех, в пути выбранного;
    /// `keep` (путь, тревога) остаётся всегда — тревожная камера видна и вне
    /// маршрута. nil — маршрута нет, решает `scope`.
    static func drawn(_ cameras: [Camera], route: Set<Int>?, scope: TripCameraScope?,
                      keep: Set<Int>) -> [Camera] {
        if let route { return cameras.filter { keep.contains($0.id) || route.contains($0.id) } }
        return scope?.visible(cameras, keep: keep) ?? cameras
    }
}
