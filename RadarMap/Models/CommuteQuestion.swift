//
//  CommuteQuestion.swift
//  RadarMap
//
//  Какой вопрос о распорядке задать в карточке конца поездки: только после
//  поездки на работу, по одному, и только пока на него не отвечали.
//  Чистое решение: состояние — параметрами, покрыто CommuteQuestionTests.
//

import Foundation

nonisolated enum CommuteQuestion: Equatable, Sendable {
    /// «Вам нужно быть на работе к 9:00?» — минута срока.
    case arrivalTarget(minute: Int)
    /// «Напоминать, когда выезжать?»
    case departureReminder

    struct State: Sendable {
        /// Свежая запись — поездка на работу (Commute.Summary.last).
        var tripWasToWork: Bool
        var targetSuggestion: Int?
        var targetIsSet: Bool
        var targetAsked: Bool
        var reminderAvailable: Bool
        var remindersOn: Bool
        var remindersAsked: Bool
    }

    static func next(_ state: State) -> CommuteQuestion? {
        guard state.tripWasToWork else { return nil }
        if let minute = state.targetSuggestion, !state.targetIsSet, !state.targetAsked {
            return .arrivalTarget(minute: minute)
        }
        if state.reminderAvailable, !state.remindersOn, !state.remindersAsked {
            return .departureReminder
        }
        return nil
    }
}
