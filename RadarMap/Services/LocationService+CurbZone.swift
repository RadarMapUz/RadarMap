//
//  LocationService+CurbZone.swift
//  RadarMap
//
//  Подсказки про зоны «остановка запрещена» (этап 3 плана панели): мы стоим
//  в зоне дольше минуты или маршрут кончается в ней. Один раз на камеру за
//  поездку, ниже камеры по приоритету. Решение — в чистом `CurbZones`.
//

import CoreLocation
import Foundation

extension LocationService {

    /// Зоны камер базы; список из трёх тысяч камер на каждом фиксе не
    /// фильтруем — перечитываем раз в минуту или при смене числа камер.
    private func curbZones(now: Date) -> [CurbZones.Zone] {
        let all = repository.cameras
        if let cache = curbZoneCache, cache.count == all.count, now.timeIntervalSince(cache.at) < 60 {
            return cache.zones
        }
        let zones = CurbZones.zones(all)
        curbZoneCache = (all.count, now, zones)
        return zones
    }

    func announceCurbZoneIfNeeded(from coordinate: CLLocationCoordinate2D) {
        guard isTripActive, settings.voiceEnabled, settings.voiceMode != .off else { return }
        let now = Date()
        let zones = curbZones(now: now)
        guard !zones.isEmpty else { return }
        if let id = curbStandWatch.update(coordinate: coordinate, speedKmh: speedKmh, tripActive: true,
                                          zones: zones, now: now),
           voicedCurb.insert(id).inserted {
            alerts.speak(VoiceText.text(.cameraStop))
            return
        }
        guard let route, route.isActive, let destination = route.destinationCoordinate,
              GeoMath.fastDistance(coordinate.latitude, coordinate.longitude,
                                   destination.latitude, destination.longitude)
                <= AppConfig.curbRouteEndApproachMeters else { return }
        let key = String(format: "%.4f,%.4f", destination.latitude, destination.longitude)
        guard curbRouteEndKey != key else { return }
        curbRouteEndKey = key
        if let id = CurbZones.zoneAtDestination(destination, zones: zones, now: now),
           voicedCurb.insert(id).inserted {
            alerts.speak(String(localized: "У цели остановка запрещена: камера"))
        }
    }
}
