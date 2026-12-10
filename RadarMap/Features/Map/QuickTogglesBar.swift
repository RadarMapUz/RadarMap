//
//  QuickTogglesBar.swift
//  RadarMap
//
//  Меню «Звук и сигнал» (каркас 12) — строкой «…» поездки, единственный вход
//  (docs/design_language.md, дубль 11). Заглушить до конца поездки, сменить
//  режим голоса, сигнал и вибрацию — не лазая в Настройки.
//

import SwiftUI

struct QuickTogglesBar: View {
    @Environment(AppEnvironment.self) private var env
    let onClose: () -> Void

    var body: some View {
        @Bindable var settings = env.settings
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            MapPopoverHeader(title: "Звук и сигнал", onClose: onClose)

            // Первой строкой — то же «Без звука», что круг на карте и окно
            // камеры (TripMute): одно имя и одно поведение на всём телефоне.
            muteRow

            // Голос — одна шкала «Обо всех / При превышении / Без голоса»
            // (порядок — VoiceMode.allCases). Переключают её
            // именно в дороге («хватит болтать»), поэтому место ей здесь.
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                // Узбекские названия на SE в сегмент не влезают — тогда
                // столбиком из трёх строк 44, а не обрезанные слова.
                ViewThatFits(in: .horizontal) {
                    Picker("Голос", selection: $settings.voiceMode) {
                        ForEach(VoiceMode.allCases) { mode in
                            Text(mode.title).tag(mode)
                        }
                    }
                    .pickerStyle(.segmented)
                    .controlSize(.large)
                    .fixedSize()
                    .frame(minHeight: Theme.controlSize)
                    VStack(spacing: Theme.Space.tight) {
                        ForEach(VoiceMode.allCases) { mode in
                            voiceRow(mode, selected: settings.voiceMode == mode) { settings.voiceMode = mode }
                        }
                    }
                }
                // Описание выбранного — всегда: без него «Умно» читают как
                // «молчит о треноге», а оно о внезапных точках как раз говорит.
                Text(settings.voiceMode.detail)
                    .font(.dense(15))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            VStack(spacing: 0) {
                // «Сигнал» — писк у камеры, голос — шкалой выше.
                toggleRow("Сигнал у камеры", Icon.alertSignal, isOn: $settings.soundEnabled)
                Divider().overlay(Theme.stroke)
                toggleRow("Вибрация", Icon.vibration, isOn: $settings.hapticsEnabled)
            }

            // Ни голоса, ни писка, ни вибрации — камера остаётся только на
            // экране. Не запрещаем, но говорим прямо.
            if settings.voiceMode == .off && !settings.soundEnabled && !settings.hapticsEnabled {
                Label("У камер — только экран", systemImage: "eye.fill")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.warning)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .typeDensity(.dense)
        .padding(Theme.Space.inset)
        // Сплошная панель, не стекло: над картой, которая едет, стекло
        // пересчитывает размытие каждый её кадр (правило 13.10, 4.2).
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        // Таймер простоя — от любого переключения внутри (MapPopoverCard).
        .mapPopoverCard(activity: Activity(sound: settings.soundEnabled, haptics: settings.hapticsEnabled,
                                           voice: settings.voiceMode),
                        onClose: onClose)
    }

    private var muteRow: some View {
        let muted = env.settings.isMuted
        return PillButton(title: muted ? String(localized: "Включить звук")
                                       : TripMute.title(isTripActive: env.location.isTripActive),
                          systemImage: muted ? "speaker.wave.2.fill" : "speaker.slash.fill",
                          style: muted ? .accent : .quiet, fill: true) {
            if muted {
                env.settings.setMuted(false)
            } else {
                env.settings.setMuted(true, untilTripEnd: true)
                env.alerts.hush()
            }
        }
    }

    /// То, что меняют касания внутри карточки: сменилось — отсчёт простоя заново.
    private struct Activity: Equatable {
        let sound: Bool
        let haptics: Bool
        let voice: VoiceMode
    }

    /// Режим голоса строкой — когда сегмент не влез: выбор залит синим.
    private func voiceRow(_ mode: VoiceMode, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(verbatim: mode.title)
                .font(.dense(15, .semibold))
                .foregroundStyle(selected ? Theme.onAccentFill : Theme.textPrimary)
                .frame(maxWidth: .infinity, minHeight: Theme.controlSize)
                .background(selected ? AnyShapeStyle(Theme.accentFill) : AnyShapeStyle(Theme.quietFill),
                            in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(PressableStyle(.choice))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func toggleRow(_ title: LocalizedStringKey, _ icon: String,
                           isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            Label {
                Text(title)
                    .font(.dense(15))
                    .foregroundStyle(Theme.textPrimary)
            } icon: {
                Image(systemName: icon)
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
            }
        }
        .frame(minHeight: Theme.controlSize)
    }
}
