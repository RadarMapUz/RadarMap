//
//  SettingsMinePages.swift
//  RadarMap
//
//  Страницы группы «Моё»: «Мои места», «Приложение учится» и группа
//  «Штрафы» страницы «Машина». «Мои места» — тот же список, что лист из
//  «Ещё» (MyPlacesList), плюс срок работы; недавние — только в поиске.
//

import SwiftUI
import UniformTypeIdentifiers
import UIKit

// MARK: - Дом и работа

struct PlacesSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var undo: PlaceUndo?

    var body: some View {
        // Касание строки здесь ничего не строит: из Настроек не едут, правка —
        // «Изменить» справа, как в листе.
        MyPlacesList(actions: PlaceActions(), undo: $undo) {
            if hasWork {
                arrivalTargetSection
            }
        }
        .settingsPage("Мои места")
        .placeUndoToast($undo)
    }

    /// Работа известна — заданная или выученная: срок без работы не к чему.
    private var hasWork: Bool {
        env.settings.place(for: .work) != nil || env.learnedPlaces.contains { $0.kind == .work }
    }

    /// «Быть на работе к 9:00» (8.6): запас в дороге вместо «как обычно».
    private var arrivalTargetSection: some View {
        let settings = env.settings
        let learns = settings.commuteLearning
        let enabled = Binding<Bool>(
            get: { settings.workArrivalTarget != nil },
            set: { on in
                settings.workTargetAsked = true
                settings.workArrivalTarget = on
                    ? ArrivalTarget(minute: env.workTargetSuggestion ?? AppConfig.arrivalTargetDefaultMinute)
                    : nil
            })
        let time = Binding<Date>(
            get: {
                let minute = settings.workArrivalTarget?.minute ?? AppConfig.arrivalTargetDefaultMinute
                return Calendar.current.date(bySettingHour: minute / 60, minute: minute % 60, second: 0,
                                             of: Date()) ?? Date()
            },
            set: { settings.workArrivalTarget?.minute = Commute.minuteOfDay($0) })
        let saturday = Binding<Bool>(
            get: { settings.workArrivalTarget?.saturday ?? false },
            set: { settings.workArrivalTarget?.saturday = $0 })
        return Section {
            SettingsToggle("Быть на работе к сроку",
                           caption: learns ? nil : "нужно «Запоминать время дороги» в «Приложение учится»",
                           isOn: enabled)
            if settings.workArrivalTarget != nil {
                DatePicker("Срок", selection: time, displayedComponents: .hourAndMinute)
                SettingsToggle("И по субботам", isOn: saturday)
            }
        } footer: {
            FormFooter("В дороге будет видно, успеваете ли: «с запасом 9 мин» или «впритык».")
        }
        .disabled(!learns)
    }
}

// MARK: - Приложение учится

/// Что приложение выучивает само. Эти вещи меняют поведение молча, поэтому
/// у каждой — тумблер с подписью, а выключение, стирающее выученное,
/// спрашивает «Выключить и забыть?».
struct LearningSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var forget: ForgetRequest?

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                SettingsToggle("Молчать у знакомых камер", caption: "6 спокойных проездов — без голоса",
                               isOn: $settings.smartSilence)
                    .onChange(of: settings.smartSilence) { _, _ in
                        env.location.refreshFamiliarCameras()
                    }
                SettingsToggle("Частые места треног", caption: "полосой на карте",
                               isOn: ForgetRequest.binding(settings.tripodHints, into: $forget,
                                                           message: tripodForgetMessage, set: setTripodHints))
                SettingsToggle("Говорить о них заранее",
                               caption: settings.tripodHints ? "в их обычное время" : "нужны частые места треног",
                               isOn: $settings.tripodHabitVoice)
                    .disabled(!settings.tripodHints)
            } header: {
                FormHeader("Камеры и треноги")
            }

            Section {
                SettingsToggle("Подсказка «Домой»", caption: "и «На работу» по распорядку",
                               isOn: $settings.destinationSuggestions)
                    .onChange(of: settings.destinationSuggestions) { _, _ in
                        env.refreshLearnedPlaces()
                    }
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
                SettingsToggle("Запоминать, где машина", caption: "метка после парковки",
                               isOn: ForgetRequest.binding(settings.parkedCarHint, into: $forget,
                                   message: String(localized: "Метка машины пропадёт с карты."),
                                   set: { on in
                                       settings.parkedCarHint = on
                                       if !on { env.location.forgetParkedCar() }
                                   }))
            } header: {
                FormHeader("Места и дорога")
            }

            SettingsHelpLink(topic: "learning")
        }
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
    }
}
