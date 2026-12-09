//
//  CarDaylight.swift
//  RadarMap
//
//  День или ночь на экране машины в «Авто»: основа — солнце, сигнал машины
//  слушаем, только если он сменился посреди подключения (тоннель, фары).
//  Постоянно «тёмный» сигнал солнце не перебивает.
//

import Observation
import UIKit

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

/// Одно решение о теме на всё подключение CarPlay: основной экран, плитка и
/// приборка читают его отсюда и не расходятся. Сигнал машины — `contentStyle`
/// основной сцены; трейт плитки/приборки — только пока основная не подключена.
@Observable
final class CarThemeSource {
    static let shared = CarThemeSource()

    @ObservationIgnored private var state = CarDaylight()
    @ObservationIgnored private var mainConnected = false
    @ObservationIgnored private(set) var carDark: Bool?
    @ObservationIgnored private var lastDecision: CarDaylight.Decision?
    /// Растёт, когда решение сменилось. Плитка и приборка пересчитывают тему
    /// по нему: их трейт мог прийти раньше сигнала основной сцены, и они
    /// оставались на старом решении до следующего солнца.
    private(set) var revision = 0

    /// `.unspecified` — сигнала нет, а не «светлая».
    nonisolated static func dark(from style: UIUserInterfaceStyle) -> Bool? {
        switch style {
        case .dark: return true
        case .light: return false
        default: return nil
        }
    }

    /// Подключение сцены. Плитка/приборка при живой основной ничего не сбрасывают.
    func connect(main: Bool, dark: Bool?) {
        if main {
            mainConnected = true
        } else if mainConnected {
            return
        }
        state = CarDaylight()
        carDark = dark
    }

    func disconnectMain() { mainConnected = false }

    /// `onScreen == false` — сцена в фоне: iOS дёргает трейт при снимках в обеих темах.
    func signal(dark: Bool?, fromMain: Bool, onScreen: Bool = true) {
        guard onScreen, fromMain || !mainConnected else { return }
        carDark = dark
    }

    func decide(appearance: MapAppearance, sunDay: Bool) -> CarDaylight.Decision {
        let decision = state.decide(appearance: appearance, sunDay: sunDay, carDark: carDark)
        if decision != lastDecision {
            lastDecision = decision
            revision &+= 1
        }
        return decision
    }

    func reset() {
        state = CarDaylight()
        mainConnected = false
        carDark = nil
        lastDecision = nil
    }
}
