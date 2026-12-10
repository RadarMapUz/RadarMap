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
                .font(.uiFree(TypeRole.figure, .bold))
                .foregroundStyle(Theme.textPrimary)
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .minimumScaleFactor(0.6)
                .padding(.top, Theme.Space.section)
                .padding(.horizontal, Theme.Space.section)
            Text("Достижение получено")
                .font(.uiFree(19, .semibold))
                .foregroundStyle(Theme.textSecondary)
                .padding(.top, Theme.Space.gap)
            Spacer(minLength: Theme.Space.edge)
            Text(facts)
                .font(.uiFree(15))
                .foregroundStyle(Theme.textSecondary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, Theme.Space.section)
                .padding(.bottom, Theme.Space.edge)
        }
    }

    /// «12 400 км всего · 350 проездов в лимите · 18 поездок подряд без штрафа»:
    /// число — по локали приложения, слово — по правилам множественного числа.
    private var facts: String {
        [Formatting.distance(lifetime.distanceMeters) + " " + String(localized: "всего"),
         Self.count(lifetime.camerasInLimit) + " " + Self.inLimitLabel(lifetime.camerasInLimit),
         Self.count(lifetime.bestStreak) + " " + Self.streakLabel(lifetime.bestStreak)]
            .joined(separator: " · ")
    }

    private static func count(_ value: Int) -> String {
        Formatting.unbreakable(Formatting.decimal(Double(value), digits: 0))
    }

    static func inLimitLabel(_ count: Int) -> String {
        switch PluralRu.form(count) {
        case .one:  String(localized: "проезд в лимите")
        case .few:  String(localized: "проезда в лимите")
        case .many: String(localized: "проездов в лимите")
        }
    }

    static func streakLabel(_ count: Int) -> String {
        switch PluralRu.form(count) {
        case .one:  String(localized: "поездка подряд без штрафа")
        case .few:  String(localized: "поездки подряд без штрафа")
        case .many: String(localized: "поездок подряд без штрафа")
        }
    }
}
