//
//  CurbZones.swift
//  RadarMap
//
//  Зоны камер «остановка запрещена» и автобусной полосы (этап 3 плана панели):
//  линия вдоль бордюра на карте и подсказки водителю.
//
//  Подсказки — не предупреждение о камере (оно идёт своим путём и ничем не
//  отключается), а совет: «вы стоите там, где снимает камера» и «у цели
//  остановка запрещена». Поэтому здесь действует правило подсказок, а не
//  камер: нет доказательства (скорость, точка, часы) — молчим.
//
//  Чистая логика; CurbZonesTests.
//

import Foundation
import CoreLocation
import MapKit

nonisolated enum CurbZones {

    /// Один участок вдоль бордюра у камеры.
    struct Zone: Sendable {
        let cameraID: Int
        let isBus: Bool
        /// `[lat, lon]`, как в записи камеры.
        let points: [[Double]]
        let hours: CameraHours?

        var coordinates: [CLLocationCoordinate2D] {
            points.map { CLLocationCoordinate2D(latitude: $0[0], longitude: $0[1]) }
        }

        func isActive(at date: Date) -> Bool { hours?.isActive(at: date) ?? true }
    }

    /// Зоны камер, у которых они есть. Остановка важнее автобусной полосы:
    /// камера с обоими видами рисуется зоной остановки.
    static func zones(_ cameras: [Camera]) -> [Zone] {
        cameras.compactMap { camera in
            guard camera.hasCurbZone, let zone = camera.zone, let checks = camera.checks else { return nil }
            return Zone(cameraID: camera.id, isBus: !checks.contains(.stop), points: zone, hours: camera.hours)
        }
    }

    /// Расстояние от точки до ломаной зоны, метры; nil — в зоне меньше двух точек.
    static func distance(from coordinate: CLLocationCoordinate2D, to points: [[Double]]) -> Double? {
        guard points.count >= 2 else { return nil }
        let metersPerLon = 111_320.0 * cos(coordinate.latitude * .pi / 180)
        let flat = points.map { (x: ($0[1] - coordinate.longitude) * metersPerLon,
                                 y: ($0[0] - coordinate.latitude) * 111_320.0) }
        var best = Double.greatestFiniteMagnitude
        for index in 1..<flat.count {
            let a = flat[index - 1], b = flat[index]
            let dx = b.x - a.x, dy = b.y - a.y
            let length2 = dx * dx + dy * dy
            let t = length2 > 0 ? max(0, min(1, -(a.x * dx + a.y * dy) / length2)) : 0
            let px = a.x + t * dx, py = a.y + t * dy
            best = min(best, (px * px + py * py).squareRoot())
        }
        return best
    }

    // MARK: - Стоим в зоне

    /// Следит, сколько машина стоит у зоны «остановка запрещена». Подсказка —
    /// один раз на камеру за поездку; её выдача и «уже сказали» — снаружи.
    struct StandWatch {
        private var since: [Int: Date] = [:]

        mutating func reset() { since.removeAll() }

        /// Камера, у зоны которой стоим дольше `AppConfig.curbStandSeconds`.
        mutating func update(coordinate: CLLocationCoordinate2D, speedKmh: Double, tripActive: Bool,
                             zones: [Zone], now: Date) -> Int? {
            guard tripActive, speedKmh >= 0, speedKmh < AppConfig.curbStandMaxKmh else {
                since.removeAll()
                return nil
            }
            var hit: Int?
            var present = Set<Int>()
            for zone in zones where !zone.isBus && zone.isActive(at: now) {
                guard let d = distance(from: coordinate, to: zone.points),
                      d <= AppConfig.curbZoneToleranceMeters else { continue }
                present.insert(zone.cameraID)
                let start = since[zone.cameraID] ?? now
                since[zone.cameraID] = start
                if hit == nil, now.timeIntervalSince(start) >= AppConfig.curbStandSeconds { hit = zone.cameraID }
            }
            since = since.filter { present.contains($0.key) }
            return hit
        }
    }

    // MARK: - Маршрут заканчивается в зоне

    /// Камера, в зоне «остановка запрещена» которой кончается маршрут.
    static func zoneAtDestination(_ destination: CLLocationCoordinate2D, zones: [Zone], now: Date) -> Int? {
        zones.first { zone in
            guard !zone.isBus, zone.isActive(at: now),
                  let d = distance(from: destination, to: zone.points) else { return false }
            return d <= AppConfig.curbRouteEndMeters
        }?.cameraID
    }
}

/// Зоны вокруг машины для карты CarPlay: пересчёт при смене клетки 0,02° или
/// набора камер, а не на каждом кадре. Тот же построитель, что у телефона.
@MainActor
final class CurbZoneCache {
    private var key = ""
    private var zones: [CurbZones.Zone] = []

    func zones(near coordinate: CLLocationCoordinate2D, store: CameraStore) -> [CurbZones.Zone] {
        let cell = String(format: "%d_%d_%d", Int((coordinate.latitude * 50).rounded(.down)),
                          Int((coordinate.longitude * 50).rounded(.down)), store.revision)
        if cell == key { return zones }
        key = cell
        let span = 0.1
        let region = MKCoordinateRegion(center: coordinate,
                                        span: MKCoordinateSpan(latitudeDelta: span, longitudeDelta: span))
        zones = CurbZones.zones(store.cameras(in: region, limit: 1500).filter(\.hasCurbZone))
        return zones
    }
}
