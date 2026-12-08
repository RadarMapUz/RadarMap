//
//  QuickTogglesBar.swift
//  RadarMap
//
//  Меню «Оповещения» (каркас 12): долгое нажатие на круг звука или касание
//  прибора. Заглушить до конца поездки, сменить режим голоса, сигнал и
//  вибрацию — не отрывая глаз от дороги и не лазая в Настройки.
//

import SwiftUI

struct QuickTogglesBar: View {
    @Environment(AppEnvironment.self) private var env
    let onClose: () -> Void

    var body: some View {
        @Bindable var settings = env.settings
        VStack(alignment: .leading, spacing: 12) {
            MapPopoverHeader(title: "Оповещения", onClose: onClose)

            // Первой строкой — то же «Без звука», что круг на карте и окно
            // камеры (TripMute): одно имя и одно поведение на всём телефоне.
            muteRow

            // Голос — одна шкала «молча → умно → обо всех». Переключают её
            // именно в дороге («хватит болтать»), поэтому место ей здесь.
            VStack(alignment: .leading, spacing: 6) {
                Picker("Голос", selection: $settings.voiceMode) {
                    ForEach(VoiceMode.allCases) { mode in
                        Text(mode.title).tag(mode)
                    }
                }
                .pickerStyle(.segmented)
                .controlSize(.large)
                .frame(minHeight: Theme.controlSize)
                // Описание выбранного — всегда: без него «Умно» читают как
                // «молчит о треноге», а оно о внезапных точках как раз говорит.
                Text(settings.voiceMode.detail)
                    .font(.dense(12))
                    .foregroundStyle(Theme.textTertiary)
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
                    .font(.dense(15, .medium))
                    .foregroundStyle(Theme.warning)
                    .fixedSize(horizontal: false, vertical: true)
            }

            // Сели пассажиром, а поездка уже стартовала — выход в одно касание.
            // Обрывает запись — поэтому разрушающая, с подписью о цене.
            if env.location.isTripActive {
                VStack(spacing: 6) {
                    QuietButton(title: "Я пассажир — завершить без записи", role: .destructive) {
                        env.location.markPassenger()
                        onClose()
                    }
                    Text("Поездка не сохранится")
                        .font(.dense(12))
                        .foregroundStyle(Theme.textTertiary)
                        .frame(maxWidth: .infinity)
                }
                .padding(.top, 4)
            }
        }
        .typeDensity(.dense)
        .padding(14)
        // Сплошная панель, не стекло: над картой, которая едет, стекло
        // пересчитывает размытие каждый её кадр (правило 13.10, 4.2).
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerLarge, style: .continuous))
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
