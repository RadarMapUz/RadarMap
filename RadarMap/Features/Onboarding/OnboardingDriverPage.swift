//
//  OnboardingDriverPage.swift
//  RadarMap
//
//  Третий экран знакомства: «Как вы ездите?» — для себя или водителем
//  (такси, доставка). Выбор пишется в `workDriverMode`; вопрос необязательный,
//  «Пропустить» — то же, что «Для себя». Пояснения — только о том, что режим
//  делает в коде: смены в «Итогах», короче голос, без «Домой» и дороги на работу.
//

import SwiftUI

struct OnboardingDriverPage: View {
    /// Экран виден: блоки входят по очереди.
    var playing = true
    /// Ответ дан на этом экране; до него галки нет, если режим не был включён раньше.
    @Binding var answered: Bool
    @Environment(AppEnvironment.self) private var env

    enum Profile: Hashable { case personal, work }

    var body: some View {
        let work = env.settings.workDriverMode
        let selected: Profile? = work ? .work : (answered ? .personal : nil)
        VStack(alignment: .leading, spacing: 0) {
            Text("Как вы ездите?")
                .font(.ui(24, .bold))
                .foregroundStyle(Theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.bottom, Theme.Space.gap)
            Text("От этого зависят «Итоги» и подсказки на карте")
                .font(.ui(15))
                .foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.bottom, Theme.Space.section)

            OnboardingChoiceList(options: [Profile.personal, .work], selected: selected,
                                 title: Self.title, note: Self.note,
                                 pick: { choose($0) },
                                 badge: { $0 == .work ? (symbol: Icon.shifts, tone: IconTone.amber)
                                                      : (symbol: "person.fill", tone: IconTone.blue) })
                .onboardingEntrance(index: 0, shown: playing)
                .padding(.bottom, Theme.Space.section)

            OnboardingDriverPreview(work: selected == .work)
                .onboardingEntrance(index: 1, shown: playing)

            Spacer(minLength: Theme.Space.edge)
        }
        .padding(.horizontal, Theme.Space.edge)
        .padding(.top, Theme.Space.section)
    }

    private func choose(_ profile: Profile) {
        answered = true
        let work = profile == .work
        guard env.settings.workDriverMode != work else { return }
        env.settings.workDriverMode = work
        // Как тумблер в Настройках: выученные Дом/Работа следуют за режимом.
        env.refreshLearnedPlaces()
    }

    private static func title(_ profile: Profile) -> LocalizedStringKey {
        profile == .work ? "Работаю водителем" : "Для себя"
    }

    private static func note(_ profile: Profile) -> LocalizedStringKey {
        profile == .work ? "Такси, доставка. День — одной сменой, голос короче"
                         : "Время дороги на работу и подсказка «Домой»"
    }
}

/// Что появится в «Итогах»: смена водителя или дорога на работу — тем же
/// значком и словами, что в самих «Итогах». Высота одна у обоих вариантов.
private struct OnboardingDriverPreview: View {
    let work: Bool

    var body: some View {
        let name: LocalizedStringKey = work ? "Смена" : "Дорога на работу"
        let length: LocalizedStringKey = work ? "\(10) ч \(30) мин" : "\(39) мин"
        let details: LocalizedStringKey = work ? "8:10–18:40 · 212 км · 18 поездок" : "обычно, по вашим поездкам"
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            Text("В «Итогах»")
                .font(.ui(12, .semibold))
                .foregroundStyle(Theme.textSecondary)
            HStack(spacing: RowMetrics.gap) {
                IconBadge(symbol: work ? Icon.shifts : "briefcase.fill", size: RowMetrics.badge,
                          tone: .amber)
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    HStack(alignment: .firstTextBaseline, spacing: Theme.Space.gap) {
                        Text(name)
                            .font(.ui(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                        Spacer(minLength: Theme.Space.gap)
                        Text(length)
                            .font(.ui(15, .bold).monospacedDigit())
                            .foregroundStyle(Theme.textPrimary)
                    }
                    Text(details)
                        .font(.ui(12))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                }
            }
            .id(work)
            .transition(.opacity)
        }
        .padding(.horizontal, Theme.Space.edge)
        .padding(.vertical, Theme.Space.inset)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .motionAnimation(Motion.standard, value: work)
        .accessibilityElement(children: .combine)
    }
}
