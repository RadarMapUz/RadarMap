//
//  SettingsPages.swift
//  RadarMap
//
//  Страницы группы «В дороге»: «Камеры и звук» (влиты бывшие «Скорость» и
//  «Дополнительно»), «Поездка», «Маршрут и погода», «Карта и тема», и
//  сводная «Уведомления». Каркас — доска «Настройки», 08.12.
//

import SwiftUI
import UIKit

// MARK: - Камеры и звук

struct CamerasSoundPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            if settings.isMutedUntilTripEnd {
                // Выключен вне поездки — вернётся на старте следующей.
                let inTrip = env.location.isTripActive
                Section {
                    RowContent(symbol: "speaker.slash.fill", tone: Theme.attentionTone,
                               title: inTrip ? String(localized: "Звук выключен до конца поездки")
                                             : String(localized: "Звук выключен до начала поездки"),
                               caption: inTrip ? String(localized: "Вернётся сам, когда поездка закончится.")
                                               : String(localized: "Вернётся сам, когда поездка начнётся."))
                    Button("Включить сейчас") { settings.setMuted(false) }
                }
                .listRowBackground(Theme.surface)
            }

            // Голос — один словарь везде (онбординг, быстрые тумблеры, машина):
            // «Обо всех / При превышении / Без голоса». Профили «Авто/Город/
            // Трасса/Тихий/Свой» называли ту же настройку вторым набором слов.
            Section {
                ForEach(VoiceMode.allCases) { mode in
                    SettingsChoiceRow(title: mode.title, selected: settings.voiceMode == mode) {
                        settings.cancelPendingUnmute()
                        settings.voiceMode = mode
                    }
                }
            } header: {
                FormHeader("Голос о камерах")
            } footer: {
                // «Обо всех» — с длиной фраз: она прямо под этой сноской.
                FormFooter(verbatim: settings.voiceMode == .always
                           ? String(localized: "Говорит о каждой камере. Длина фраз — ниже: «Авто» сама различает город и трассу.")
                           : settings.voiceMode.detail)
            }
            .listRowBackground(Theme.surface)

            // «Без голоса» прячет только длину фраз и ночной режим: диктором и
            // его голосом читаются ещё повороты и превышение. «Длина фраз» —
            // выбор режима «Обо всех», при других режимах его не показываем.
            if settings.voiceMode != .off || env.alerts.recorded.isAvailable || Self.debugVoice {
                Section {
                    if settings.voiceMode == .always {
                        SettingsSegment("Длина фраз", selection: $settings.alertMode,
                                        choices: AlertMode.allCases, label: \.title)
                    }
                    if settings.voiceMode != .off {
                        SettingsToggle("Ночью короче", caption: "после заката «Камера, 300 метров»",
                                       isOn: $settings.nightVoice)
                    }
                    if env.alerts.recorded.isAvailable {
                        // У узбекского голоса iOS нет: «Системный» читал бы турецким
                        // синтезатором — выбора не даём, звучит запись.
                        if env.alerts.recorded.offersSourceChoice {
                            SettingsSegment("Голос диктора", selection: Binding(
                                get: { VoiceSource.effective(choice: settings.voiceSourceChoice, packAvailable: true) },
                                set: { settings.voiceSourceChoice = $0 }),
                                options: [.init(value: .recorded, label: String(localized: "Записанный")),
                                          .init(value: .system, label: String(localized: "Системный"))])
                        }
                        if env.alerts.recorded.genders.count > 1, env.alerts.recorded.isActive {
                            SettingsSegment("Голос", selection: Binding(
                                get: { settings.voiceGender },
                                set: {
                                    settings.voiceGender = $0
                                    env.alerts.recorded.reload()
                                }),
                                choices: VoiceGender.allCases, label: \.title)
                        }
                    }
                    #if DEBUG
                    Toggle(isOn: Binding(
                        get: { settings.placeholderVoiceAllowed },
                        set: {
                            settings.placeholderVoice = $0
                            env.alerts.recorded.reload()
                        })) {
                        Text(verbatim: "Заглушка записанного голоса (отладка)")
                    }
                    #endif
                } header: {
                    FormHeader("Как говорить")
                }
                .listRowBackground(Theme.surface)
            }

            Section {
                VStack(alignment: .leading, spacing: Theme.Space.gap) {
                    RowContent(title: String(localized: "Громкость голоса и сигнала"), titleWeight: .regular,
                               value: EnergyText.percent(settings.alertVolume), valueKind: .choice)
                    HStack(spacing: Theme.Space.gap) {
                        Image(systemName: "speaker.fill").foregroundStyle(Theme.textSecondary)
                            .accessibilityHidden(true)
                        Slider(value: $settings.alertVolume, in: 0.2...1.0)
                            .tint(Theme.accent)
                            .accessibilityLabel(Text("Громкость голоса и сигнала"))
                        Image(systemName: "speaker.wave.3.fill").foregroundStyle(Theme.textSecondary)
                            .accessibilityHidden(true)
                    }
                }
                .padding(.vertical, Theme.Space.tight)
                SettingsToggle("Сигнал у камеры", caption: "бип и звук уведомления", isOn: Binding(
                    get: { settings.soundEnabled },
                    set: {
                        settings.cancelPendingUnmute()
                        settings.soundEnabled = $0
                    }))
                SettingsToggle("Вибрация у камеры", isOn: $settings.hapticsEnabled)
                AlertSampleRow()
            } header: {
                FormHeader("Звук")
            }
            .listRowBackground(Theme.surface)

            Section {
                SettingsToggle("Лимиты скорости", caption: "знак лимита и фраза о превышении",
                               isOn: $settings.speedLimitsEnabled)
                if settings.speedLimitsEnabled {
                    SettingsSegment("Допуск к лимиту, км/ч", selection: $settings.overspeedTolerance,
                                    choices: [0.0, 5, 10, 15, 20],
                                    label: { $0 == 0 ? "0" : "+\(Int($0))" })
                    SettingsSegment("Голос о превышении", selection: $settings.overspeedVoice,
                                    choices: OverspeedVoice.allCases, label: \.title)
                }
            } header: {
                FormHeader("Превышение")
            }
            .listRowBackground(Theme.surface)

            Section {
                SettingsSegment("Уведомления о камерах", selection: $settings.backgroundAlerts,
                                options: [.init(value: .all, label: String(localized: "Все")),
                                          .init(value: .radarsOnly, label: String(localized: "Радары и треноги")),
                                          .init(value: .off, label: String(localized: "Выкл."))])
                if settings.backgroundAlerts != .off { NotificationsOffNote() }
                let hidden = env.cameras.hiddenIDs.count
                if hidden > 0 {
                    SettingsLinkRow(title: String(localized: "Скрытые камеры"), value: "\(hidden)", route: "hidden")
                }
            } header: {
                FormHeader("Когда поездка не идёт")
            }
            .listRowBackground(Theme.surface)

            SettingsHelpLink(topic: "voice")
        }
        .settingsPage("Камеры и звук")
    }

    /// Отладочный тумблер заглушки голоса держит секцию «Как говорить».
    private static var debugVoice: Bool {
        #if DEBUG
        true
        #else
        false
        #endif
    }
}

/// «Прослушать и показать пример»: полноэкранный пример со звуком. В поездке
/// пример перекрыл бы настоящее оповещение — строка гаснет и говорит почему.
struct AlertSampleRow: View {
    @Environment(AppEnvironment.self) private var env
    /// DEBUG `-alertSample` (вместе с `-settingsPage alerts`) — пример открыт сразу, на снимок.
    @State private var shown = Self.openedAtLaunch

    private static var openedAtLaunch: Bool {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains("-alertSample")
        #else
        false
        #endif
    }

    var body: some View {
        let allowed = AlertSample.canShow(isTripActive: env.location.isTripActive,
                                          isApproachingCamera: env.location.isApproachingCamera)
        Button {
            shown = true
        } label: {
            RowContent(symbol: "play.circle.fill", tint: allowed ? Theme.textSecondary : Theme.textTertiary,
                       title: String(localized: "Прослушать и показать пример"), titleWeight: .regular,
                       caption: allowed ? nil : String(localized: "недоступно в поездке"))
                .contentShape(Rectangle())
        }
        .disabled(!allowed)
        .alertSample(isPresented: $shown)
    }
}

// MARK: - Поездка

struct TripSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            CarOnlyOfferSection()

            Section {
                ForEach(TripStartMode.allCases) { mode in
                    SettingsChoiceRow(title: mode.title, caption: Self.caption(mode),
                                      selected: settings.tripStartMode == mode) {
                        guard settings.tripStartMode != mode else { return }
                        settings.tripStartMode = mode
                        env.setTripStartMode(mode)
                    }
                }
            } header: {
                FormHeader("Старт поездки")
            }
            .listRowBackground(Theme.surface)

            if settings.tripStartMode != .manual {
                CarLinkDevicesSection()
            }

            Section {
                SettingsToggle("Не гасить экран", isOn: $settings.keepScreenOn)
                    .onChange(of: settings.keepScreenOn) { _, keepOn in
                        if env.location.isTripActive {
                            UIApplication.shared.isIdleTimerDisabled = keepOn
                        }
                    }
                SettingsToggle("Работаю водителем", caption: Self.workCaption(on: settings.workDriverMode,
                                                                                shifts: env.workShifts.count),
                               isOn: $settings.workDriverMode)
                    .onChange(of: settings.workDriverMode) { _, _ in env.refreshLearnedPlaces() }
            } header: {
                FormHeader("В поездке")
            }
            .listRowBackground(Theme.surface)

            SettingsHelpLink(topic: "trip")
        }
        .settingsPage("Поездка")
    }

    /// Подпись режима — по коду: что он делает на самом деле.
    static func caption(_ mode: TripStartMode) -> String {
        switch mode {
        case .auto:    return String(localized: "сама, как поедете, — и в такси")
        case .smart:   return String(localized: "сама в своей машине, в чужой спросит")
        case .carOnly: return String(localized: "по Bluetooth и CarPlay")
        case .manual:  return String(localized: "только кнопкой")
        }
    }

    /// Выключен — что даст; включён — что уже делает. Одной строкой и на узбекском.
    static func workCaption(on: Bool, shifts: Int) -> LocalizedStringResource {
        guard on else { return "смены в «Итогах», голос короче" }
        return shifts > 0 ? "смен в «Итогах»: \(shifts)" : "смена начнётся с первой поездки"
    }
}

// MARK: - Маршрут и погода

struct RouteSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var forget: ForgetRequest?

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                SettingsToggle("Повороты голосом", isOn: $settings.turnByTurnVoice)
                SettingsToggle("Предлагать варианты", isOn: $settings.routeAlternatives)
                SettingsToggle("Учитывать мои поездки",
                               caption: settings.routeAlternatives
                                   ? "знакомые дороги — выше" : "работает, когда предлагаются варианты",
                               isOn: $settings.personalRoutes)
                    .disabled(!settings.routeAlternatives)
                SettingsToggle("Время прибытия по моей езде", caption: "считается на телефоне",
                               isOn: ForgetRequest.binding(settings.personalPace, into: $forget,
                                   message: String(localized: "Забудем расчёт прибытия по вашей езде. Включите снова — начнём с нуля."),
                                   set: { on in
                                       settings.personalPace = on
                                       if !on { env.personalPace.erase() }
                                   }))
            } header: {
                FormHeader("Маршрут")
            }
            .listRowBackground(Theme.surface)

            Section {
                SettingsToggle("Погода на карте", caption: "и фраза при старте в опасный день",
                               isOn: $settings.weatherToday)
                    .onChange(of: settings.weatherToday) { _, _ in
                        Task { await env.weatherToday.refresh() }
                    }
                SettingsToggle("Погода утром",
                               caption: settings.weatherToday ? "за 30 минут до выезда на работу" : "нужна погода на карте",
                               isOn: $settings.weatherMorning)
                    .disabled(!settings.weatherToday)
                    .onChange(of: settings.weatherMorning) { _, _ in env.refreshWeatherMorning() }
                if settings.weatherToday, settings.weatherMorning { NotificationsOffNote() }
                if settings.weatherToday, !env.config.current.isWeatherTodayEnabled { ServerPausedNote() }
                SettingsToggle("На перевалах", caption: "Камчик, Тахтакарача — одна фраза",
                               isOn: $settings.roadWeatherAlerts)
                    .onChange(of: settings.roadWeatherAlerts) { _, _ in
                        Task { await env.roadWeather.refresh() }
                    }
                if settings.roadWeatherAlerts, !env.config.current.isRoadWeatherEnabled { ServerPausedNote() }
            } header: {
                FormHeader("Погода")
            } footer: {
                FormFooter("Прогноз, а не факт: о камерах приложение предупреждает всегда.")
            }
            .listRowBackground(Theme.surface)

            SettingsHelpLink(topic: "route")
        }
        .settingsPage("Маршрут и погода")
        .forgetDialog($forget)
    }
}

// MARK: - Карта и тема

struct MapSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                Picker("Тема", selection: $settings.mapAppearance) {
                    ForEach([MapAppearance.light, .auto, .dark]) {
                        Text(SettingsValues.appearance($0)).tag($0)
                    }
                }
                .pickerStyle(.segmented)
                .labelsHidden()
            } header: {
                FormHeader("Тема")
            }
            .listRowBackground(Theme.surface)

            Section {
                CursorStylePicker(selection: $settings.cursorStyle)
            } header: {
                FormHeader("Значок на карте")
            }
            .listRowBackground(Theme.surface)

            Section {
                SettingsSegment("Камеры на карте", selection: $settings.filter,
                                options: [.init(value: .all, label: String(localized: "Все")),
                                          .init(value: .radars, label: String(localized: "Радары")),
                                          .init(value: .cameras, label: String(localized: "Нарушения"))])
                #if DEBUG && canImport(MapLibre)
                NavigationLink(value: "roadpilot") { Text(verbatim: "Пилот дорог · черновик") }
                #endif
            } header: {
                FormHeader("На карте")
            } footer: {
                FormFooter("Фильтр скрывает только значки, голос — обо всех.")
            }
            .listRowBackground(Theme.surface)
        }
        .settingsPage("Карта и тема")
    }
}

// MARK: - Уведомления

/// Одна точка ответа на «как это выключить»: каждый вид уведомлений. Тумблер
/// живёт у своей функции, здесь — переход к нему с состоянием («Погода утром»
/// стояла тумблером дважды); «Итоги недели» живут только здесь.
struct NotificationsSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.scenePhase) private var scenePhase

    /// Включён ли каждый вид — для «4 из 5» в корне.
    static func kinds(_ settings: AppSettings) -> [Bool] {
        [settings.backgroundAlerts != .off, settings.weeklyDigest,
         settings.weatherToday && settings.weatherMorning, settings.departureReminders,
         settings.maintenanceReminders]
    }

    var body: some View {
        @Bindable var settings = env.settings
        let denied = env.notifications.authorizationStatus == .denied
        Form {
            Section {
                RowContent(symbol: denied ? "bell.slash.fill" : "bell.badge.fill",
                           tone: denied ? Theme.attentionTone : nil,
                           title: String(localized: "Уведомления iPhone"), titleWeight: .regular,
                           value: denied ? String(localized: "Выключены") : String(localized: "Включены"),
                           valueKind: .choice, valueTint: denied ? Theme.warning : nil)
                if denied {
                    Button("Открыть настройки iPhone") { SettingsLinks.openSystemSettings() }
                }
            }
            .listRowBackground(Theme.surface)

            Section {
                SettingsLinkRow(title: String(localized: "О камерах без поездки"),
                                value: Self.backgroundTitle(settings.backgroundAlerts), route: "alerts")
                SettingsToggle("Итоги недели", caption: "по воскресеньям", isOn: $settings.weeklyDigest)
                    .onChange(of: settings.weeklyDigest) { _, enabled in
                        if !enabled { env.notifications.cancelWeeklyDigest() }
                    }
                SettingsLinkRow(title: String(localized: "Погода утром"),
                                value: Self.onOff(settings.weatherToday && settings.weatherMorning), route: "route")
                SettingsLinkRow(title: String(localized: "Когда выезжать на работу"),
                                value: Self.onOff(settings.departureReminders), route: "learning")
                SettingsLinkRow(title: String(localized: "Обслуживание машины"),
                                value: Self.onOff(settings.maintenanceReminders), route: "maintenance")
            }
            .listRowBackground(Theme.surface)
            .disabled(denied)
        }
        .settingsPage("Уведомления")
        .task { await env.notifications.refreshStatus() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { Task { await env.notifications.refreshStatus() } }
        }
    }

    static func onOff(_ on: Bool) -> String {
        on ? String(localized: "Вкл.") : String(localized: "Выкл.")
    }

    static func backgroundTitle(_ mode: BackgroundAlertMode) -> String {
        switch mode {
        case .all:        return String(localized: "Все камеры")
        case .radarsOnly: return String(localized: "Радары и треноги")
        case .off:        return String(localized: "Выкл.")
        }
    }
}

// MARK: - Помощники

enum SettingsLinks {
    static func openSystemSettings() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }
}

/// «Выключить и забыть?» — тумблер, чьё выключение стирает выученное.
struct ForgetRequest: Identifiable {
    let id = UUID()
    let message: String
    let confirm: () -> Void

    /// Включение — сразу; выключение — только после подтверждения.
    static func binding(_ value: Bool, into request: Binding<ForgetRequest?>, message: String,
                        set: @escaping (Bool) -> Void) -> Binding<Bool> {
        Binding(get: { value }, set: { on in
            if on {
                set(true)
            } else {
                request.wrappedValue = ForgetRequest(message: message) { set(false) }
            }
        })
    }
}

extension View {
    func forgetDialog(_ request: Binding<ForgetRequest?>) -> some View {
        confirmationDialog("Выключить и забыть?",
                           isPresented: Binding(get: { request.wrappedValue != nil },
                                                set: { if !$0 { request.wrappedValue = nil } }),
                           titleVisibility: .visible, presenting: request.wrappedValue) { pending in
            Button("Выключить и забыть", role: .destructive) { pending.confirm() }
            Button("Отмена", role: .cancel) {}
        } message: { pending in
            Text(pending.message)
        }
    }
}

/// Уведомления запрещены в iOS — строка у тумблеров, которые без них молчат,
/// и кнопка в настройки iPhone.
struct NotificationsOffNote: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        if env.notifications.authorizationStatus == .denied {
            Button {
                SettingsLinks.openSystemSettings()
            } label: {
                RowContent(symbol: "bell.slash.fill", tone: Theme.attentionTone,
                           title: String(localized: "Уведомления выключены в iPhone"), titleWeight: .regular,
                           caption: String(localized: "Открыть настройки iPhone"))
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle(.row))
        }
    }
}

/// Функцию временно выключили на сервере (пульт): тумблер включён, а она
/// молчит. Камер не касается никогда — их пульт выключить не может.
struct ServerPausedNote: View {
    var body: some View {
        FormNote("Временно выключено на сервере — включится само",
                 symbol: "pause.circle.fill", tint: Theme.textSecondary)
    }
}
