//
//  SettingsMinePages.swift
//  RadarMap
//
//  Страницы группы «Моё»: «Приложение учится» и группа «Штрафы» страницы
//  «Машина». Дом, Работу и срок работы правят только в листе «Мои места» из
//  «Ещё» (язык дизайна, 4.7).
//

import SwiftUI
import UniformTypeIdentifiers
import UIKit

// MARK: - Приложение учится

/// Что приложение выучивает само. Эти вещи меняют поведение молча, поэтому
/// над каждым тумблером — что уже выучено (LearnedSummaryRows), а выключение,
/// стирающее выученное, спрашивает «Выключить и забыть?».
struct LearningSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var forget: ForgetRequest?
    @State private var forgetLearned: LearnedForget?

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                if settings.smartSilence { FamiliarCamerasLearned(forget: $forgetLearned) }
                SettingsToggle("Молчать у знакомых камер", caption: "6 спокойных проездов, от 3 разных дней — без голоса",
                               isOn: $settings.smartSilence)
                    .onChange(of: settings.smartSilence) { _, _ in
                        env.location.refreshFamiliarCameras()
                    }
                if settings.tripodHints { TripodPlacesLearned(forget: $forgetLearned) }
                SettingsToggle("Частые места треног", caption: "полосой на карте",
                               isOn: ForgetRequest.binding(settings.tripodHints, into: $forget,
                                                           message: tripodForgetMessage, set: setTripodHints))
                SettingsToggle("Говорить о них заранее",
                               caption: settings.tripodHints ? "в их обычное время" : "нужны частые места треног",
                               isOn: $settings.tripodHabitVoice)
                    .disabled(!settings.tripodHints)
                    // Выключили голос — журнал «где слышали» больше не нужен.
                    .onChange(of: settings.tripodHabitVoice) { _, on in
                        if !on { env.hotspots.clearHabit() }
                    }
            } header: {
                FormHeader("Камеры и треноги")
            }
            .listRowBackground(Theme.surface)

            Section {
                LearnedPlacesRows(forget: $forgetLearned)
                SettingsToggle("Подсказка «Домой»", caption: "и «На работу» по распорядку",
                               isOn: $settings.destinationSuggestions)
                    .onChange(of: settings.destinationSuggestions) { _, _ in
                        env.refreshLearnedPlaces()
                    }
                if settings.commuteLearning { CommuteLearned(forget: $forgetLearned) }
                SettingsToggle("Запоминать время дороги", caption: "для «приеду в 9:12»",
                               isOn: ForgetRequest.binding(settings.commuteLearning, into: $forget,
                                   message: String(localized: "Забудем время дороги дом — работа. Включите снова — начнём с нуля."),
                                   set: { on in
                                       settings.commuteLearning = on
                                       env.commuteLearningChanged()
                                   }))
                SettingsToggle("Напоминать, когда выезжать", caption: "по будням, если выгоднее раньше",
                               isOn: Binding(get: { settings.departureReminders },
                                             set: { env.setDepartureReminders($0) }))
                if settings.departureReminders { NotificationsOffNote() }
                if settings.parkedCarHint {
                    ParkedCarLearned(forget: $forgetLearned)
                    ArrivalSpotsLearned(forget: $forgetLearned)
                }
                SettingsToggle("Запоминать, где машина", caption: "метка после парковки",
                               isOn: ForgetRequest.binding(settings.parkedCarHint, into: $forget,
                                   message: String(localized: "Метка машины пропадёт с карты."),
                                   set: { on in
                                       settings.parkedCarHint = on
                                       if !on {
                                           env.location.forgetParkedCar()
                                           Storage.remove(.arrivalMemory)
                                       }
                                   }))
            } header: {
                FormHeader("Места и дорога")
            }
            .listRowBackground(Theme.surface)

            SettingsHelpLink(topic: "learning")
        }
        // Свой вид для каждого вопроса: два диалога на одной вьюхе спорят.
        .learnedForgetDialog($forgetLearned)
        .settingsPage("Приложение учится")
        .forgetDialog($forget)
    }

    private var tripodForgetMessage: String {
        let count = env.hotspots.spots.count + env.tripodMemory.ownPlaces.count
        guard count > 0 else {
            return String(localized: "Забудем места треног. Включите снова — начнём с нуля.")
        }
        return String(format: String(localized: "Забудем мест треног: %lld. Включите снова — начнём с нуля."), count)
    }

    private func setTripodHints(_ on: Bool) {
        env.settings.tripodHints = on
        if on {
            Task { await env.hotspots.refresh() }
        } else {
            env.hotspots.clear()
            env.tripodMemory.clear()
        }
    }
}

// MARK: - Штрафы

/// Госномер, портал штрафов и «Мои штрафы» — группа страницы «Машина». Номер
/// уходит только в буфер, не в адрес ссылки.
struct FineCheckSection: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.openURL) private var openURL
    @State private var copied = false

    var body: some View {
        @Bindable var settings = env.settings
        let plate = FineCheck.normalizedPlate(settings.licensePlate)
        Section {
            LabeledContent {
                TextField("01 A 123 BC", text: $settings.licensePlate)
                    .textInputAutocapitalization(.characters)
                    .autocorrectionDisabled()
                    .multilineTextAlignment(.trailing)
                    .onSubmit {
                        if let plate { settings.licensePlate = FineCheck.displayPlate(plate) }
                    }
            } label: {
                Text("Госномер")
            }
            if !settings.licensePlate.isEmpty, plate == nil {
                FormNote("Не похоже на номер Узбекистана — проверьте буквы и цифры.", tint: Theme.warning)
            }
            Button {
                if let plate {
                    UIPasteboard.general.setItems(
                        [[UTType.plainText.identifier: FineCheck.displayPlate(plate)]],
                        options: [.localOnly: true,
                                  .expirationDate: Date().addingTimeInterval(AppConfig.fineCheckClipboardSeconds)])
                    copied = true
                }
                openURL(AppConfig.fineCheckPortalURL)
            } label: {
                HStack(spacing: Theme.Space.gap) {
                    RowContent(title: String(localized: "Проверить на портале"), titleWeight: .regular,
                               caption: copied ? String(localized: "Номер скопирован — вставьте его на портале.") : nil)
                    Image(systemName: "arrow.up.right")
                        .font(.ui(12, .semibold))
                        .foregroundStyle(Theme.textTertiary)
                        .accessibilityHidden(true)
                }
                .contentShape(Rectangle())
            }
            .tint(Theme.textPrimary)
            .accessibilityHint(Text("Откроет портал госуслуг в браузере"))
            // «Мои штрафы» — уровнем стека настроек: листом поверх бывает только форма штрафа.
            NavigationLink {
                FinesScreen(pushed: true)
            } label: {
                let unpaid = env.fines.fines.count { !$0.isPaid }
                RowContent(title: String(localized: "Мои штрафы"), titleWeight: .regular,
                           value: unpaid > 0 ? String(format: String(localized: "не оплачено: %lld"), unpaid) : nil,
                           valueKind: .choice)
            }
            .tint(Theme.textPrimary)
        } header: {
            FormHeader("Штрафы")
        } footer: {
            FormFooter("Номер хранится только на телефоне; штрафы показывает портал.")
        }
        .listRowBackground(Theme.surface)
    }
}
