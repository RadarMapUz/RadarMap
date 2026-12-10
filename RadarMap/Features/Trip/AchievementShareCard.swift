//
//  AchievementShareCard.swift
//  RadarMap
//
//  «1 000 км» / «5 чистых подряд» — карточка достижения.
//
//  Километрами и рейтингом делятся редко, а вот взятой планкой — охотно:
//  это про человека, а не про цифру. Карточка живёт на общем каркасе
//  (ShareCardShell): шапка, подвал и оба формата те же, что у поездки и
//  периода. Значок — плоский круг без ореола; пожизненные цифры — одной
//  строкой, а не плитками.
//
//  Делиться можно только ВЗЯТЫМ достижением: картинка «осталось 170 км»
//  никому не интересна, а полоса прогресса наружу выглядит как жалоба.
//

import SwiftUI

struct AchievementShareCard: View {
    let badge: Achievement
    /// Пожизненные цифры под достижением: они и есть его контекст.
    let lifetime: LifetimeStats
    var format: ShareFormat = .feed

    var body: some View {
        ShareCardShell(subtitle: String(localized: "Достижение"), format: format) {
            Spacer(minLength: Theme.Space.section)
            ZStack {
                Circle()
                    .fill(Theme.accentFill)
                    .frame(width: 150, height: 150)
                Image(systemName: badge.icon)
                    .font(.uiFree(64, .semibold))
                    .foregroundStyle(Theme.onAccentFill)
            }
            .accessibilityHidden(true)
            Text(badge.title)
                .font(.ui(TypeRole.figure, .bold))
                .foregroundStyle(Theme.textPrimary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, Theme.Space.section)
                .padding(.horizontal, Theme.Space.section)
            Text("Достижение получено")
                .font(.ui(19, .semibold))
                .foregroundStyle(Theme.textSecondary)
                .padding(.top, Theme.Space.gap)
            Spacer(minLength: Theme.Space.edge)
            Text(facts)
                .font(.ui(15))
                .foregroundStyle(Theme.textSecondary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, Theme.Space.section)
                .padding(.bottom, Theme.Space.edge)
        }
    }

    /// «12 400 км всего · 350 проездов в лимите · 18 поездок подряд без штрафа».
    private var facts: String {
        [Formatting.distance(lifetime.distanceMeters) + " " + String(localized: "всего"),
         "\(lifetime.camerasInLimit) " + String(localized: "проездов в лимите"),
         "\(lifetime.bestStreak) " + String(localized: "поездок подряд без штрафа")]
            .joined(separator: " · ")
    }
}
