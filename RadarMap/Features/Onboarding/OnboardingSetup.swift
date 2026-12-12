//
//  OnboardingSetup.swift
//  RadarMap
//
//  Третий экран знакомства (B3) — два выбора с готовыми значениями: список с
//  галкой и строкой-пояснением под каждым режимом (узбекские имена в
//  сегмент не влезали). Пройти можно одним нажатием.
//

import SwiftUI
import UIKit

extension View {
    /// Блоки входят снизу по очереди; при «Уменьшении движения» просто появляются.
    func onboardingEntrance(index: Int, shown: Bool) -> some View {
        opacity(shown ? 1 : 0)
            .offset(y: shown ? 0 : 12)
            .motionAnimation(.easeOut(duration: 0.4).delay(0.08 + Double(index) * 0.09), value: shown)
    }
}

// MARK: - Настройки

struct OnboardingSetupPage: View {
    /// Экран виден: волна голоса не считает кадры за кадром, блоки входят по очереди.
    var playing = true
    @Environment(AppEnvironment.self) private var env
    @State private var showsSample = false

    private enum TripStart: Hashable { case itself, button }

    var body: some View {
        let settings = env.settings
        let start: TripStart = settings.tripStartMode == .manual ? .button : .itself
        VStack(alignment: .leading, spacing: Theme.Space.section) {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text("Настроим под вас")
                    .font(.ui(24, .bold))
                    .foregroundStyle(Theme.textPrimary)
                Text("Поменять можно в Настройках")
                    .font(.ui(15))
                    .foregroundStyle(Theme.textSecondary)
            }

            VStack(alignment: .leading, spacing: Theme.Space.gap) {
                header("Голос о камерах")
                OnboardingChoiceList(options: VoiceMode.allCases, selected: settings.voiceMode,
                                     title: Self.title, note: Self.note) { settings.voiceMode = $0 }
                OnboardingVoicePreview(mode: settings.voiceMode, playing: playing)
                SecondaryButton(title: "Показать пример оповещения", systemImage: "play.rectangle.fill") {
                    showsSample = true
                }
                .disabled(!AlertSample.canShow(isTripActive: env.location.isTripActive,
                                               isApproachingCamera: env.location.isApproachingCamera))
            }
            .onboardingEntrance(index: 0, shown: playing)

            VStack(alignment: .leading, spacing: Theme.Space.gap) {
                header("Начало поездки")
                OnboardingChoiceList(options: [TripStart.itself, .button], selected: start,
                                     title: { $0 == .itself ? "Само" : "Кнопкой" },
                                     note: { $0 == .itself ? "В своей машине начнётся сама, в чужой спросит"
                                                           : "Только когда нажмёте кнопку на карте" }) {
                    let mode: TripStartMode = $0 == .itself ? .smart : .manual
                    settings.tripStartMode = mode
                    env.setTripStartMode(mode)
                }
            }
            .onboardingEntrance(index: 1, shown: playing)

            if !env.location.isAlwaysAuthorized {
                alwaysWarning
            }
        }
        .padding(.horizontal, Theme.Space.edge)
        .padding(.vertical, Theme.Space.edge)
        .alertSample(isPresented: $showsSample)
    }

    private func header(_ text: LocalizedStringKey) -> some View {
        Text(text).font(.ui(15, .semibold)).foregroundStyle(Theme.textPrimary)
    }

    /// Без «Всегда» — обычным текстом и ссылкой, без жёлтого: жёлтая на
    /// странице одна, «Открыть карту».
    private var alwaysWarning: some View {
        HStack(alignment: .center, spacing: Theme.Space.gap) {
            FormNote(env.location.isAuthorized ? "Без «Всегда» в фоне камеры молчат"
                                               : "Без геопозиции камер не будет",
                     symbol: "exclamationmark.triangle.fill", tint: Theme.warning)
            Spacer(minLength: Theme.Space.tight)
            Button {
                guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
                UIApplication.shared.open(url)
            } label: {
                Text("Настройки")
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.accent)
                    .tapTarget()
            }
            .buttonStyle(PressableStyle())
        }
    }

    /// Имена — те же, что у звука в машине; «Без голоса» — потому что режим
    /// молчит и сигналом (VoiceDirector: `.off` — тишина, только вибрация).
    private static func title(_ mode: VoiceMode) -> LocalizedStringKey {
        switch mode {
        case .always: return "Обо всех"
        case .smart:  return "При превышении"
        case .off:    return "Без голоса"
        }
    }

    /// Ничего сверх кода: «При превышении» в городе молчит в лимите, но на
    /// трассе говорит (AlertPolicy), и о внезапном радаре — всегда.
    private static func note(_ mode: VoiceMode) -> LocalizedStringKey {
        switch mode {
        case .always: return "О каждой камере, в городе коротко"
        case .smart:  return "В городе молчит, пока едете в лимите. Скажет при превышении, о внезапном радаре и на трассе"
        case .off:    return "Без слов: камеру покажет панель, предупредит вибрация"
        }
    }
}

/// Выбор из 2–3 вариантов: строка с именем, пояснение под ним и галка у
/// выбранного. Строки не ниже 44, узбекские имена переносятся, а не режутся.
/// `selected` nil — ещё не выбрано; `badge` — плитка значка слева.
struct OnboardingChoiceList<Option: Hashable>: View {
    let options: [Option]
    let selected: Option?
    let title: (Option) -> LocalizedStringKey
    let note: (Option) -> LocalizedStringKey
    let pick: (Option) -> Void
    var badge: ((Option) -> (symbol: String, tone: IconTone))? = nil

    var body: some View {
        VStack(spacing: 0) {
            ForEach(Array(options.enumerated()), id: \.element) { index, option in
                if index > 0 {
                    Divider().overlay(Theme.stroke)
                        .padding(.leading, RowMetrics.dividerLeading(hasSymbol: badge != nil))
                }
                let isOn = option == selected
                Button {
                    withMotion(Motion.standard) { pick(option) }
                } label: {
                    HStack(spacing: RowMetrics.gap) {
                        if let badge {
                            let look = badge(option)
                            IconBadge(symbol: look.symbol, size: RowMetrics.badge, tone: look.tone)
                        }
                        VStack(alignment: .leading, spacing: Theme.Space.tight) {
                            Text(title(option))
                                .font(.ui(15, .semibold))
                                .foregroundStyle(Theme.textPrimary)
                            Text(note(option))
                                .font(.ui(12))
                                .foregroundStyle(Theme.textSecondary)
                        }
                        .fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: Theme.Space.gap)
                        Image(systemName: "checkmark")
                            .font(.ui(15, .bold))
                            .foregroundStyle(Theme.accent)
                            .opacity(isOn ? 1 : 0)
                            .scaleEffect(isOn ? 1 : 0.4)
                            .motionAnimation(Motion.release, value: isOn)
                            .accessibilityHidden(true)
                    }
                    .padding(.horizontal, RowMetrics.horizontal)
                    .padding(.vertical, Theme.Space.gap)
                    .frame(minHeight: Theme.controlSize)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle(.choice))
                .accessibilityAddTraits(isOn ? .isSelected : [])
            }
        }
        .statCard(padding: 0)
        .sensoryFeedback(.selection, trigger: selected)
    }
}

/// Что услышит водитель: фраза выбранного режима и волна голоса.
private struct OnboardingVoicePreview: View {
    let mode: VoiceMode
    let playing: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: Theme.Space.inset) {
            Image(systemName: mode == .off ? "speaker.slash.fill" : "speaker.wave.2.fill")
                .font(.ui(19, .semibold))
                .foregroundStyle(mode == .off ? Theme.textSecondary : Theme.accent)
                .frame(width: 26)
            Text(phrase)
                .font(.ui(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(2)
                .minimumScaleFactor(0.8)
                .frame(maxWidth: .infinity, alignment: .leading)
                .id(mode)
                .transition(.opacity.combined(with: .offset(y: 6)))
            if mode != .off {
                OnboardingVoiceBars(playing: playing && !reduceMotion)
                    .transition(.opacity)
            }
        }
        .padding(.horizontal, Theme.Space.edge)
        .padding(.vertical, Theme.Space.inset)
        .frame(minHeight: 60)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .accessibilityElement(children: .combine)
    }

    private var phrase: LocalizedStringKey {
        switch mode {
        case .smart:  return "«Камера, 300 метров. Ваша скорость 72, лимит 60»"
        case .always: return "«Камера, 300 метров»"
        case .off:    return "Только панель и вибрация"
        }
    }
}

/// Столбики голоса — по времени, а не из случайных чисел: одинаковы на каждом кадре.
struct OnboardingVoiceBars: View {
    let playing: Bool

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 20, paused: !playing)) { context in
            let t = playing ? context.date.timeIntervalSinceReferenceDate : 0
            HStack(spacing: Theme.Space.tight) {
                ForEach(0..<5, id: \.self) { index in
                    Capsule()
                        .fill(Theme.accent)
                        .frame(width: 3, height: 6 + 14 * abs(sin(t * 4.2 + Double(index) * 0.9)))
                }
            }
            .frame(height: 22)
        }
        .accessibilityHidden(true)
    }
}
