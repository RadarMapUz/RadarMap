//
//  CommuteQuestion.swift
//  RadarMap
//
//  Какой вопрос о распорядке задать: только о дороге на работу, по одному, и
//  только пока на него не отвечали. Главное место — карточка конца поездки на
//  работу; запасное — лист «Дорога на работу»: после автостопа с погашенным
//  экраном карточки нет, и без него вопрос не прозвучал бы никогда.
//  Чистое решение: состояние — параметрами, покрыто CommuteQuestionTests.
//

import Foundation

nonisolated enum CommuteQuestion: Equatable, Sendable {
    /// «Вам нужно быть на работе к 9:00?» — минута срока.
    case arrivalTarget(minute: Int)
    /// «Напоминать, когда выезжать?»
    case departureReminder

    /// Где спрашивают.
    enum Place: Equatable, Sendable {
        /// Карточка конца поездки; `wasToWork` — свежая запись это поездка на
        /// работу (Commute.Summary.last).
        case tripEnd(wasToWork: Bool)
        /// Лист дороги этого направления.
        case commute(Commute.Direction)

        var isAboutWork: Bool {
            switch self {
            case .tripEnd(let wasToWork): return wasToWork
            case .commute(let direction): return direction == .toWork
            }
        }
    }

    struct State: Sendable {
        var place: Place
        var targetSuggestion: Int?
        var targetIsSet: Bool
        var targetAsked: Bool
        var reminderAvailable: Bool
        var remindersOn: Bool
        var remindersAsked: Bool
    }

    static func next(_ state: State) -> CommuteQuestion? {
        guard state.place.isAboutWork else { return nil }
        if let minute = state.targetSuggestion, !state.targetIsSet, !state.targetAsked {
            return .arrivalTarget(minute: minute)
        }
        if state.reminderAvailable, !state.remindersOn, !state.remindersAsked {
            return .departureReminder
        }
        return nil
    }
}
