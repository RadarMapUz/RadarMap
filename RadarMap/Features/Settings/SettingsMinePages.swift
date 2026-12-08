//
//  SettingsMinePages.swift
//  RadarMap
//
//  Страницы группы «Моё»: «Дом и работа», «Приложение учится» и группа
//  «Штрафы» страницы «Машина». Избранное и недавние — лист «Мои места» на
//  карте, здесь только два слота и срок работы.
//

import SwiftUI
import UniformTypeIdentifiers
import UIKit

// MARK: - Дом и работа

struct PlacesSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var assignSlot: PlaceSlot?
    /// «Выбрать на карте» — тот же экран, что у «Моих мест» в баре.
    @State private var pickSlot: PlaceSlot?
    /// Адреса выученных мест — для строки «Похоже, дом здесь».
    @State private var learnedTitles: [PlaceSlot: String] = [:]

    var body: some View {
        Form {
            ForEach(PlaceSlot.allCases) { slot in
                Section {
                    placeRow(slot)
                    if env.settings.place(for: slot) == nil, let learned = learned(slot),
                       let title = learnedTitles[slot] {
                        suggestionRow(slot, learned: learned, title: title)
                    }
                } header: {
                    FormHeader(verbatim: slot.name)
                } footer: {
                    if slot == PlaceSlot.allCases.last {
                        FormFooter("Адрес — поиском или точкой на карте.")
                    }
                }
            }
            if hasWork {
                arrivalTargetSection
            }
        }
        .settingsPage("Дом и работа")
        .sheet(item: $assignSlot) { slot in
            SearchView(initialAssign: slot)
        }
        .fullScreenCover(item: $pickSlot) { slot in
            PlacePickerMap(slot: slot, start: .init(for: slot, env: env))
        }
        .task(id: env.learnedPlaces.map(\.id)) { await resolveLearnedTitles() }
    }

    private func learned(_ slot: PlaceSlot) -> FrequentPlaces.Place? {
        env.learnedPlaces.first { $0.kind.rawValue == slot.rawValue }
    }

    private func resolveLearnedTitles() async {
        for slot in PlaceSlot.allCases where env.settings.place(for: slot) == nil {
            guard let place = learned(slot) else { continue }
            learnedTitles[slot] = await PlaceTitle.resolve(place.coordinate, env: env)
        }
    }

    /// Работа известна — заданная или выученная: срок без работы не к чему.
    private var hasWork: Bool {
        env.settings.place(for: .work) != nil || env.learnedPlaces.contains { $0.kind == .work }
    }

    private func placeRow(_ slot: PlaceSlot) -> some View {
        let place = env.settings.place(for: slot)
        return HStack(spacing: RowMetrics.gap) {
            RowContent(symbol: slot.symbol, tint: place == nil ? Theme.textSecondary : Theme.accent,
                       title: place?.title ?? slot.notSetTitle, titleWeight: .regular)
            PlaceAssignMenu(onSearch: { assignSlot = slot }, onMap: { pickSlot = slot },
                            onCurrent: PlaceTitle.currentAssigner(slot, env: env)) {
                PlaceAssignLabel(isSet: place != nil)
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            if place != nil {
                Button(role: .destructive) {
                    env.settings.setPlace(nil, for: slot)
                } label: {
                    Label("Удалить", systemImage: "trash")
                }
            }
        }
    }

    /// Выученное место — одной строкой и только когда догадка уверенная.
    private func suggestionRow(_ slot: PlaceSlot, learned: FrequentPlaces.Place, title: String) -> some View {
        HStack(spacing: RowMetrics.gap) {
            RowContent(title: slot == .home ? String(localized: "Похоже, дом здесь:")
                                            : String(localized: "Похоже, работа здесь:"),
                       titleWeight: .regular, caption: title)
            PillButton(title: String(localized: "Сохранить")) {
                env.settings.setPlace(SavedPlace(title: title, lat: learned.lat, lon: learned.lon), for: slot)
            }
        }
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
                SettingsExplainer([
                    "Камеру, которую вы проезжаете шесть и больше раз за месяц и ни разу с превышением, приложение перестаёт называть вслух. На карте у неё галочка; одно превышение — и она снова говорит.",
                    "Места треног — где разные водители в разные дни отмечали треногу. Это память о прошлом, а не отметка: стоит ли тренога сейчас, приложение не знает.",
                ])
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
                SettingsExplainer([
                    "Дом и работа определяются по распорядку: куда вы приезжаете вечером и куда утром буднего дня.",
                    "Время дороги запоминается по участкам — из него прогноз «приеду в 9:12, как обычно».",
                    "Метка машины забывается, когда вы вернулись к ней, начали поездку или прошло трое суток.",
                    "Всё считается на телефоне и никуда не отправляется.",
                ])
            } header: {
                FormHeader("Места и дорога")
            }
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
    @State private var showsFines = false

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
                HStack(spacing: 8) {
                    RowContent(title: String(localized: "Проверить на портале"), titleWeight: .regular,
                               caption: copied ? String(localized: "Номер скопирован — вставьте его на портале.") : nil)
                    Image(systemName: "arrow.up.right")
                        .font(.rounded(12, .semibold))
                        .foregroundStyle(Theme.textTertiary)
                        .accessibilityHidden(true)
                }
                .contentShape(Rectangle())
            }
            .tint(Theme.textPrimary)
            .accessibilityHint(Text("Откроет портал госуслуг в браузере"))
            Button {
                showsFines = true
            } label: {
                let unpaid = env.fines.fines.count { !$0.isPaid }
                HStack(spacing: 8) {
                    RowContent(title: String(localized: "Мои штрафы"), titleWeight: .regular,
                               value: unpaid > 0 ? String(format: String(localized: "не оплачено: %lld"), unpaid) : nil,
                               valueKind: .choice)
                    Image(systemName: "chevron.right")
                        .font(.rounded(12, .semibold))
                        .foregroundStyle(Theme.textTertiary)
                        .accessibilityHidden(true)
                }
                .contentShape(Rectangle())
            }
            .tint(Theme.textPrimary)
        } header: {
            FormHeader("Штрафы")
        } footer: {
            FormFooter("Номер хранится только на телефоне; штрафы показывает портал.")
        }
        .sheet(isPresented: $showsFines) { FinesScreen() }
    }
}
