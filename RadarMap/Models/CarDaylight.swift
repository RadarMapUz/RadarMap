//
//  CarDaylight.swift
//  RadarMap
//
//  День или ночь на экране машины в «Авто»: основа — солнце, сигнал машины
//  слушаем, только если он сменился посреди подключения (тоннель, фары).
//  Постоянно «тёмный» сигнал солнце не перебивает.
//

import Foundation

nonisolated struct CarDaylight: Equatable {

    struct Decision: Equatable {
        let day: Bool
        let reason: String
    }

    private var lastCarDark: Bool?
    private var lastSunDay: Bool?
    /// Решение машины после её смены; сбрасывается сменой солнца.
    private var carOverrideDay: Bool?

    /// `carDark` — nil, пока сигнала машины нет. Первое значение — только
    /// точка отсчёта, переключением считается следующее отличное от него.
    mutating func decide(appearance: MapAppearance, sunDay: Bool, carDark: Bool?) -> Decision {
        let sunChanged = lastSunDay != nil && lastSunDay != sunDay
        lastSunDay = sunDay
        if sunChanged { carOverrideDay = nil }

        if let carDark {
            if let last = lastCarDark, last != carDark { carOverrideDay = !carDark }
            lastCarDark = carDark
        }

        switch appearance {
        case .dark:
            carOverrideDay = nil
            return Decision(day: false, reason: "ручная тема «Ночь»")
        case .light:
            carOverrideDay = nil
            return Decision(day: true, reason: "ручная тема «День»")
        case .auto:
            if let car = carOverrideDay {
                return Decision(day: car, reason: "машина переключила тему")
            }
            return Decision(day: sunDay, reason: "солнце")
        }
    }
}
