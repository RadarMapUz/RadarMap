//
//  TripMute.swift
//  RadarMap
//
//  «Без звука» из окна оповещения — до конца поездки (решение владельца 07.12).
//  До этого кнопка глушила звук насовсем: одно касание у одной камеры — и все
//  следующие поездки шли молча, хотя молчание о настоящей камере хуже лишнего
//  предупреждения.
//
//  С 08.12 круг звука на карте глушит так же — до конца поездки (решение
//  владельца), и под ним встаёт плашка «Вернуть». Тумблеры и Siri
//  по-прежнему глушат насовсем: там человек выбирает сам и видит выбор. Ручное касание любой из них отменяет
//  отложенный возврат. Возврат — на конце поездки или на старте следующей
//  (если приложение закрыли посреди поездки), и только если звук всё ещё
//  выключен: включённый руками звук трогать незачем.
//

import Foundation

nonisolated enum TripMute {
    enum Event: Equatable {
        /// «Без звука» в окне оповещения.
        case muteFromAlert
        /// Звук выключили кнопкой на карте, тумблером, Siri.
        case muteByHand
        /// Звук включили вручную где угодно.
        case unmuteByHand
        case tripStarted
        case tripEnded
    }

    struct Outcome: Equatable {
        /// Ждёт ли выключенный звук возврата в конце поездки.
        let pending: Bool
        /// Вернуть звук сейчас.
        let restore: Bool
    }

    /// Одно имя на телефоне — «Без звука»: окно камеры, круг звука на карте,
    /// плашка «Вернуть», меню звука (08.12). Вне поездки звук вернётся на
    /// старте следующей (`tripStarted`), и подпись говорит ровно это.
    static func title(isTripActive: Bool) -> String {
        isTripActive ? String(localized: "Без звука до конца поездки")
                     : String(localized: "Без звука до начала поездки")
    }

    static func next(pending: Bool, isMuted: Bool, on event: Event) -> Outcome {
        switch event {
        case .muteFromAlert:
            return Outcome(pending: true, restore: false)
        case .muteByHand, .unmuteByHand:
            return Outcome(pending: false, restore: false)
        case .tripStarted, .tripEnded:
            return Outcome(pending: false, restore: pending && isMuted)
        }
    }
}
