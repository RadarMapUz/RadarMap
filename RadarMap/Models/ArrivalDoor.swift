//
//  ArrivalDoor.swift
//  RadarMap
//
//  Хвост до двери (план 03.12, 2.5): линия кончилась дальше
//  `arrivalDoorGapMeters` от выбранной точки — после прибытия флаг цели и
//  пунктир от конца линии остаются, пока не встанем у цели или не уедем на
//  `arrivalDoorLeaveMeters`. В последних метрах (ArrivalPhase) — карточка и
//  голос «Цель справа, 120 метров». Сторона цели — по векторному произведению курса
//  и вектора на цель. Чистая логика, ArrivalDoorTests.
//

import CoreLocation

nonisolated struct ArrivalDoor: Sendable {

    enum Side: Equatable, Sendable { case left, right }

    /// Шаг последних метров (RouteStep.lastMeters): сторона цели; nil — по
    /// курсу не понять (впереди, позади, стоим без курса).
    struct Approach: Equatable, Sendable {
        let side: Side?
    }

    let destination: CLLocationCoordinate2D
    let routeEnd: CLLocationCoordinate2D
    let side: Side?

    /// nil — линия довела до самой цели, хвоста нет.
    static func make(routeEnd: CLLocationCoordinate2D, destination: CLLocationCoordinate2D,
                     here: CLLocationCoordinate2D?, course: CLLocationDirection?) -> ArrivalDoor? {
        guard distance(routeEnd, destination) > AppConfig.arrivalDoorGapMeters else { return nil }
        let side = here.flatMap { from in course.flatMap { side(from: from, course: $0, to: destination) } }
        return ArrivalDoor(destination: destination, routeEnd: routeEnd, side: side)
    }

    /// Знак векторного произведения единичных векторов курса и направления
    /// на цель; почти впереди или позади — стороны нет.
    static func side(from here: CLLocationCoordinate2D, course: CLLocationDirection,
                     to target: CLLocationCoordinate2D) -> Side? {
        guard course >= 0, course.isFinite, distance(here, target) >= 1 else { return nil }
        let cross = sin((GeoMath.bearing(from: here, to: target) - course) * .pi / 180)
        let dead = sin(AppConfig.arrivalDoorSideDeadDegrees * .pi / 180)
        if cross > dead { return .right }
        if cross < -dead { return .left }
        return nil
    }

    /// Держать ли флаг дальше: встали у цели или уехали — нет.
    func keeps(here: CLLocationCoordinate2D, speedKmh: Double) -> Bool {
        let meters = Self.distance(here, destination)
        if meters > AppConfig.arrivalDoorLeaveMeters { return false }
        return !(meters <= AppConfig.arrivalRadiusMeters && speedKmh < AppConfig.movementSeenSpeedKmh)
    }

    static func phrase(_ side: Side?) -> String {
        switch side {
        case .right: return String(localized: "Вы рядом, цель справа")
        case .left: return String(localized: "Вы рядом, цель слева")
        case nil: return String(localized: "Вы прибыли")
        }
    }

    /// Карточка манёвра в последних метрах (телефон и CarPlay).
    static func approachText(_ side: Side?) -> String {
        switch side {
        case .right: return String(localized: "Цель справа")
        case .left: return String(localized: "Цель слева")
        case nil: return String(localized: "Цель рядом")
        }
    }

    /// Голос на входе в последние метры: «Цель справа, 120 метров».
    static func approachPhrase(_ side: Side?, meters: CLLocationDistance) -> String {
        let spoken = spokenMeters(meters)
        switch side {
        case .right: return String(format: String(localized: "Цель справа, %lld метров"), spoken)
        case .left: return String(format: String(localized: "Цель слева, %lld метров"), spoken)
        case nil: return String(format: String(localized: "До цели %lld метров"), spoken)
        }
    }

    /// Десятками и не меньше десяти: все числа на ноль — «метров» без склонений.
    static func spokenMeters(_ meters: CLLocationDistance) -> Int {
        max(10, Int((meters / 10).rounded()) * 10)
    }

    private static func distance(_ a: CLLocationCoordinate2D, _ b: CLLocationCoordinate2D) -> Double {
        GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude)
    }
}
