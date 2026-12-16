//
//  CommuteQuestions.swift
//  RadarMap
//
//  Вопросы распорядка в карточке конца поездки (TripEndCard) после поездки
//  на работу и в листе «Дорога на работу» (запасной путь): срок «быть к 9:00»
//  и напоминания о выезде — одной строкой, с ответом в одно касание. Что
//  спрашивать — CommuteQuestion.
//

import SwiftUI

struct CommuteQuestionRow: View {
    @Environment(AppEnvironment.self) private var env
    let question: CommuteQuestion

    var body: some View {
        HStack(spacing: Theme.Space.gap) {
            IconBadge(symbol: symbol, tint: Theme.textSecondary, size: RowMetrics.badge)
            Text(verbatim: title)
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(2)
                .minimumScaleFactor(0.85)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: Theme.Space.tight)
            PillButton(title: String(localized: "Нет"), style: .quiet, touch: .cancel) { answer(false) }
            PillButton(title: String(localized: "Да"), systemImage: "checkmark") { answer(true) }
        }
    }

    private var symbol: String {
        switch question {
        case .arrivalTarget: return "clock.fill"
        case .departureReminder: return "bell.fill"
        }
    }

    private var title: String {
        switch question {
        case .arrivalTarget(let minute):
            return String(format: String(localized: "Вам нужно быть на работе к %@?"),
                          Formatting.clock(minuteOfDay: minute))
        case .departureReminder:
            return String(localized: "Напоминать, когда выезжать?")
        }
    }

    private func answer(_ yes: Bool) {
        switch question {
        case .arrivalTarget(let minute):
            env.settings.workTargetAsked = true
            if yes { env.settings.workArrivalTarget = ArrivalTarget(minute: minute) }
        case .departureReminder:
            env.setDepartureReminders(yes)
        }
    }
}
