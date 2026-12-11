//
//  CommuteQuestions.swift
//  RadarMap
//
//  Вопросы распорядка на экране «Дорога на работу»: срок «быть к 9:00» и
//  напоминания о выезде — по одному разу, когда есть о чём спросить.
//

import SwiftUI

/// «Вам нужно быть на работе к 9:00?» — один раз, когда распорядок уже
/// виден по поездкам (ArrivalTarget.suggestion). Без ответа «да» срока нет,
/// и призрак не говорит «позже срока» никогда.
struct ArrivalTargetQuestion: View {
    let minute: Int
    let onAnswer: (Bool) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            HStack(alignment: .top, spacing: Theme.Space.inset) {
                IconBadge(symbol: "clock.fill", tint: Theme.textSecondary, size: 30)
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    Text(String(format: String(localized: "Вам нужно быть на работе к %@?"),
                                Formatting.clock(minuteOfDay: minute)))
                        .font(.ui(15, .bold))
                        .foregroundStyle(Theme.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                    Text("Тогда в дороге будет видно, успеваете ли: «с запасом» или «впритык». Срок останется на телефоне.")
                        .font(.ui(12))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            HStack(spacing: Theme.Space.gap) {
                PillButton(title: String(localized: "Нет"), style: .quiet, fill: true, touch: .cancel) { onAnswer(false) }
                PillButton(title: String(localized: "Да"), systemImage: "checkmark", fill: true) { onAnswer(true) }
            }
        }
        .statCard()
    }
}

/// «Напоминать, когда выезжать?» — один раз, когда есть что напомнить:
/// выгодное время выезда или срок «быть к 9:00» (DepartureReminder).
struct DepartureReminderOffer: View {
    let onAnswer: (Bool) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            HStack(alignment: .top, spacing: Theme.Space.inset) {
                IconBadge(symbol: "bell.fill", tint: Theme.textSecondary, size: 30)
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    Text("Напоминать, когда выезжать?")
                        .font(.ui(15, .bold))
                        .foregroundStyle(Theme.textPrimary)
                    Text(String(format: String(localized: "По будням, за %lld мин до выезда — только когда выехать в другое время выгоднее или нужно успеть к сроку. По вашим поездкам, на телефоне."),
                                AppConfig.departureReminderLeadMinutes))
                        .font(.ui(12))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            HStack(spacing: Theme.Space.gap) {
                PillButton(title: String(localized: "Не нужно"), style: .quiet, fill: true) { onAnswer(false) }
                PillButton(title: String(localized: "Напоминать"), systemImage: "bell", fill: true) { onAnswer(true) }
            }
        }
        .statCard()
    }
}
