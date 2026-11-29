//
//  CarScene.swift
//  RadarMap
//
//  Сцены кадров экрана машины (DEBUG `-carScene <имя>`, этап А плана 29.11):
//  место, курс, скорость и маршрут, которые держатся неподвижно, чтобы кадр
//  и строка «КАДР» повторялись от прогона к прогону. Здесь — только решение
//  «что за сцена и где встать»; фиксы подаёт CarSceneDebug. Чистая, покрыта
//  CarSceneTests.
//

import Foundation

nonisolated enum CarScene: String, CaseIterable, Sendable {
    case stand, city30, city50, road90, alert, turn, noRoute, yield

    /// Скорость фиксов сцены, км/ч.
    var speedKmh: Double {
        switch self {
        case .stand:                   0
        case .city30, .turn:           30
        case .city50, .alert, .noRoute, .yield: 50
        case .road90:                  90
        }
    }

    /// С маршрутом и начатой поездкой (ведение).
    var hasRoute: Bool { self != .alert && self != .noRoute }

    /// Камера впереди, м (`alert`).
    var cameraAhead: Double? { self == .alert ? AppConfig.carSceneCameraMeters : nil }

    /// Манёвр впереди, м (`turn`).
    var maneuverAhead: Double? { self == .turn ? AppConfig.carSceneManeuverMeters : nil }

    /// Ведение уступлено другому навигатору (Р8).
    var yieldsGuidance: Bool { self == .yield }

    /// Сцена из аргументов запуска; неизвестное имя — nil (сцены нет).
    static func from(arguments: [String]) -> CarScene? {
        guard let index = arguments.firstIndex(of: "-carScene"), index + 1 < arguments.count else { return nil }
        return CarScene(rawValue: arguments[index + 1])
    }

    /// Где встать на линии маршрута, м от начала. Без манёвра — чуть дальше
    /// начала; с манёвром — за `ahead` до первого рисуемого манёвра, позади
    /// которого до прошлого манёвра не меньше `carSceneManeuverGapMeters`
    /// (иначе ближайшим станет тот). nil — такого манёвра на линии нет.
    static func standAlong(maneuvers: [Double], length: Double, ahead: Double?) -> Double? {
        let start = min(AppConfig.carSceneRouteStartMeters, max(0, length / 2))
        guard let ahead else { return start }
        let sorted = maneuvers.filter { $0.isFinite && $0 > 0 }.sorted()
        for (previous, turn) in zip([0] + sorted, sorted) {
            let at = turn - ahead
            if at >= start, at - previous >= AppConfig.carSceneManeuverGapMeters { return at }
        }
        return nil
    }

    /// Подъезд к `target` (м по линии) шагами не длиннее `step`: точки по
    /// порядку, последняя — сама цель.
    static func approach(to target: Double, step: Double = AppConfig.carSceneStepMeters) -> [Double] {
        guard target > 0, step > 0 else { return [max(0, target)] }
        let count = Int((target / step).rounded(.up))
        return (1...count).map { min(target, Double($0) * step) }
    }

    /// Курс подъезда к камере: её направление съёмки, если доказано, иначе
    /// ось дороги — та из двух сторон, что ближе к направлению от места на
    /// камеру; без оси — само это направление.
    static func cameraHeading(direction: Int?, axis: Int?, bearingFromPlace: Double) -> Double {
        if let direction { return normalized(Double(direction)) }
        guard let axis else { return normalized(bearingFromPlace) }
        let a = normalized(Double(axis)), b = normalized(Double(axis) + 180)
        return GeoMath.angleDifference(a, bearingFromPlace) <= GeoMath.angleDifference(b, bearingFromPlace) ? a : b
    }

    private static func normalized(_ degrees: Double) -> Double {
        let d = degrees.truncatingRemainder(dividingBy: 360)
        return d < 0 ? d + 360 : d
    }
}
