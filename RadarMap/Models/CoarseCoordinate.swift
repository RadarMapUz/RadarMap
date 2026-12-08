//
//  CoarseCoordinate.swift
//  RadarMap
//
//  Координата с шагом (LocationService.coarseCoordinate) для вью, которым
//  точность фикса не нужна: док «Домой · 25 мин» и плашка «нет сети».
//

import CoreLocation

nonisolated enum CoarseCoordinate {
    /// Переписать ли грубую точку `old` новой `new`: появление и пропажа
    /// позиции — всегда, иначе — когда ушли дальше шага.
    static func moved(from old: CLLocationCoordinate2D?, to new: CLLocationCoordinate2D?,
                      step: CLLocationDistance = AppConfig.coarseCoordinateStepMeters) -> Bool {
        switch (old, new) {
        case (nil, nil): return false
        case let (old?, new?):
            return GeoMath.fastDistance(old.latitude, old.longitude, new.latitude, new.longitude) > step
        default: return true
        }
    }
}
