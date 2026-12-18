//
//  SettingsView.swift
//  RadarMap
//
//  Корень настроек (переделка 08.12): четыре группы — «В дороге», «Моё»,
//  «Данные и приватность», «Приложение», — справа у строки ответ на вопрос,
//  ради которого заходят («Авто · +10 км/ч», «По солнцу», «Метан»), и поиск
//  по всем строкам. Проблема с разрешениями — та же строка «Разрешения»,
//  поднятая первой с янтарной плиткой; остальные плитки нейтральные. Шапка —
//  графитовая `BandHeader`, поле поиска — её продолжение; вложенные страницы —
//  стек с той же шапкой.
//  Страницы — SettingsPages.swift и соседние файлы, маршруты — SettingsRoute.
//

import SwiftUI
import UIKit

struct SettingsView: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    @State private var showFeedback = false
    /// DEBUG `-settingsPage <маршрут>` (SettingsRoute.page): страница сразу — на снимок без касаний.
    @State private var path = NavigationPath()
    @State private var query = ""

    /// Версия и номер сборки: первое, что спрашивают в ответ на письмо.
    static var appVersion: String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "—"
        let build = info?["CFBundleVersion"] as? String ?? "—"
        return "\(version) (\(build))"
    }

    /// Версия без номера сборки — справа у «О приложении».
    static var appVersionShort: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "—"
    }

    @FocusState private var searchFocused: Bool

    var body: some View {
        NavigationStack(path: $path) {
            List {
                if query.trimmingCharacters(in: .whitespaces).isEmpty {
                    groups
                } else {
                    results
                }
            }
            .scrollDismissesKeyboard(.immediately)
            .settingsListStyle()
            // Первая секция без заголовка: иначе под поиском пустая полоса ~35 pt.
            .contentMargins(.top, Theme.Space.tight, for: .scrollContent)
            // Поиск закреплён под шапкой, на её цвете: прокрутка и фокус поля не связаны.
            .safeAreaInset(edge: .top, spacing: 0) {
                BandHero {
                    SheetSearchField(text: $query, prompt: Text("Поиск в настройках"), focus: $searchFocused, onBand: true)
                }
            }
            // Заголовок остаётся подписью «Назад» у вложенных страниц.
            .bandChrome(Text("Настройки"), nav: .done({ dismiss() }), tint: Theme.Band.settings, cap: false)
            .navigationDestination(for: String.self) { SettingsRoute.page($0) }
            .onAppear {
                env.usage.noteScreen("settings")
                #if DEBUG
                let args = ProcessInfo.processInfo.arguments
                // «Мои места» — лист из «Ещё», не страница: его открывает карта
                // (MapScreen+DebugLaunch).
                if let i = args.firstIndex(of: "-settingsPage"), i + 1 < args.count, path.isEmpty,
                   args[i + 1] != "places" {
                    path.append(args[i + 1])
                }
                #endif
            }
            .sheet(isPresented: $showFeedback) {
                FeedbackFormView()
            }
        }
        .environment(\.bandTint, Theme.Band.settings)
        .sheetChrome()
    }

    // MARK: - Группы

    @ViewBuilder private var groups: some View {
        let settings = env.settings
        let permissionsOK = SettingsValues.permissionsOK(env)
        if !permissionsOK {
            Section {
                link(.permissions, value: String(localized: "Нужно внимание"), attention: true)
            }
            .listRowBackground(Theme.surface)
        }

        Section {
            link(.alerts, value: SettingsValues.alerts(settings))
            link(.trip, value: settings.tripStartMode.title)
            link(.route)
            link(.map, value: SettingsValues.appearance(settings.mapAppearance))
            link(.offline, value: SettingsValues.offline(env))
        } header: {
            FormHeader("В дороге")
        }
        .listRowBackground(Theme.surface)

        Section {
            link(.vehicle, value: settings.vehicleEnergy.title)
            link(.family, value: SettingsValues.family(env))
            link(.learning)
        } header: {
            FormHeader("Моё")
        }
        .listRowBackground(Theme.surface)

        Section {
            link(.history, value: env.cloud.isEnabled ? String(localized: "В iCloud") : String(localized: "На iPhone"))
            link(.privacy)
        } header: {
            FormHeader("Данные и приватность")
        }
        .listRowBackground(Theme.surface)

        Section {
            link(.language, value: settings.appLanguage.title)
            let notes = SettingsValues.notifications(env)
            link(.notifications, value: notes.value, attention: notes.attention)
            if permissionsOK {
                link(.permissions, value: String(localized: "Всё включено"))
            }
            link(.help)
            Button {
                showFeedback = true
            } label: {
                SettingsRow(.feedback)
            }
            .tint(Theme.textPrimary)
            link(.about, value: Self.appVersionShort)
        } header: {
            FormHeader("Приложение")
        }
        .listRowBackground(Theme.surface)
    }

    // MARK: - Поиск

    @ViewBuilder private var results: some View {
        let found = SettingsSearch.filter(
            SettingsSearchIndex.entries(voiceMode: env.settings.voiceMode,
                                        recordedVoice: env.alerts.recorded.offersSourceChoice,
                                        speedLimits: env.settings.speedLimitsEnabled,
                                        carLink: env.settings.tripStartMode != .manual,
                                        carLog: env.settings.carLog,
                                        voiceGender: env.alerts.recorded.genders.count > 1
                                            && env.alerts.recorded.isActive),
            query: query)
        if found.isEmpty {
            Section {
                EmptyState(symbol: "magnifyingglass", title: String(localized: "Ничего не нашли"),
                           message: String(localized: "Попробуйте другое слово."), card: false)
                    .listRowBackground(Color.clear)
            }
            .listRowBackground(Theme.surface)
        } else {
            Section {
                ForEach(found) { entry in
                    NavigationLink(value: entry.route) {
                        RowContent(title: entry.title, titleWeight: .regular, value: entry.page, valueKind: .choice)
                    }
                }
            }
            .listRowBackground(Theme.surface)
        }
    }

    private func link(_ item: SettingsItem, value: String? = nil, attention: Bool = false) -> some View {
        NavigationLink(value: item.route) {
            SettingsRow(item, value: value, attention: attention)
        }
    }
}

// MARK: - Значения справа

/// Что стоит справа у строк корня — ответ на вопрос, ради которого заходят.
enum SettingsValues {
    static func alerts(_ settings: AppSettings) -> String {
        if settings.isMuted { return String(localized: "Без звука") }
        // Один словарь голоса везде: «Обо всех / При превышении / Без голоса».
        let voice = settings.voiceMode.title
        guard settings.speedLimitsEnabled else { return voice }
        return voice + " · " + tolerance(settings.overspeedTolerance)
    }

    static func tolerance(_ value: Double) -> String {
        value == 0
            ? String(localized: "0 км/ч")
            : String(format: String(localized: "+%lld км/ч"), Int(value))
    }

    /// «По солнцу» вместо «Авто»: в настройках «Авто» значит три разные вещи.
    static func appearance(_ value: MapAppearance) -> String {
        switch value {
        case .light: return String(localized: "Светлая")
        case .auto:  return String(localized: "По солнцу")
        case .dark:  return String(localized: "Тёмная")
        }
    }

    /// Скачанные области по имени, иначе — сколько занято.
    static func offline(_ env: AppEnvironment) -> String? {
        let service = env.offlineMaps
        guard service.usedBytes > 0 else { return nil }
        let language = OfflineMapsView.language(env.settings.appLanguage)
        let names = (service.catalog?.regions ?? []).filter {
            if case .ready = service.state(for: $0) { return true }
            if case .updateAvailable = service.state(for: $0) { return true }
            return false
        }.map { $0.title(language: language) }
        guard let first = names.first else { return OfflineMapsView.size(service.usedBytes) }
        return names.count > 1 ? first + " +\(names.count - 1)" : first
    }

    static func family(_ env: AppEnvironment) -> String? {
        env.family.circle.recipients.isEmpty ? nil : FamilyShareSettingsPage.summary(env.family.circle)
    }

    /// Одно правило для корня и страницы «Разрешения»: геолокация «Всегда» и
    /// точная, уведомления и движение не запрещены.
    static func permissionsOK(_ env: AppEnvironment) -> Bool {
        let notifications: Bool
        switch env.notifications.authorizationStatus {
        case .authorized, .provisional, .ephemeral: notifications = true
        default: notifications = false
        }
        let motion = !MotionService.isAvailable || env.motion.authorizationStatus == .authorized
        return env.location.accessStep == .done && env.location.hasFullAccuracy && notifications && motion
    }

    /// «4 из 5» или «Выключены» — уведомления выключены в iPhone.
    static func notifications(_ env: AppEnvironment) -> (value: String, attention: Bool) {
        if env.notifications.authorizationStatus == .denied {
            return (String(localized: "Выключены"), true)
        }
        let kinds = NotificationsSettingsPage.kinds(env.settings)
        let on = kinds.filter { $0 }.count
        return (String(format: String(localized: "%1$lld из %2$lld"), on, kinds.count), false)
    }
}

// MARK: - Строка раздела

/// Раздел настроек: иконка, название, маршрут. Плитки нейтральные, как в
/// iOS; янтарная — только у строки, требующей внимания.
enum SettingsItem {
    case permissions, alerts, trip, vehicle, route
    case map, offline, family
    case learning, history, privacy, notifications
    case database, language
    case help, feedback, project, version, openData, licenses, about

    var title: String {
        switch self {
        case .permissions: return String(localized: "Разрешения")
        case .alerts:   return String(localized: "Камеры и звук")
        case .trip:     return String(localized: "Поездка")
        case .vehicle:  return String(localized: "Машина")
        case .route:    return String(localized: "Маршрут и погода")
        case .map:      return String(localized: "Карта и тема")
        case .offline:  return String(localized: "Офлайн-карты")
        case .family:   return String(localized: "Близкие видят прибытие")
        case .learning: return String(localized: "Приложение учится")
        case .history:  return String(localized: "История поездок")
        case .privacy:  return String(localized: "Конфиденциальность")
        case .notifications: return String(localized: "Уведомления")
        case .database: return String(localized: "База камер")
        case .language: return "Язык · Til"
        case .help:     return String(localized: "Помощь")
        case .feedback: return String(localized: "Написать разработчику")
        case .project:  return String(localized: "Страница проекта")
        case .version:  return String(localized: "Версия")
        case .openData: return String(localized: "Источники данных")
        case .licenses: return String(localized: "Лицензии")
        case .about:    return String(localized: "О приложении")
        }
    }

    var symbol: String {
        switch self {
        case .permissions: return "checkmark.shield.fill"
        case .alerts:   return "bell.badge.fill"
        case .trip:     return "car.fill"
        case .vehicle:  return "fuelpump.fill"
        case .route:    return "arrow.triangle.turn.up.right.diamond.fill"
        case .map:      return "map.fill"
        case .offline:  return "arrow.down.circle.fill"
        case .family:   return "person.2.fill"
        case .learning: return "sparkles"
        case .history:  return "clock.arrow.circlepath"
        case .privacy:  return "hand.raised.fill"
        case .notifications: return "bell.fill"
        case .database: return "camera.fill"
        case .language: return "globe"
        case .help:     return "questionmark.circle.fill"
        case .feedback: return "envelope.fill"
        case .project:  return "safari.fill"
        case .version:  return "info.circle.fill"
        case .openData: return "doc.text.fill"
        case .licenses: return "checkmark.seal.fill"
        case .about:    return "info.circle.fill"
        }
    }

    var route: String {
        switch self {
        case .permissions: return "permissions"
        case .alerts:   return "alerts"
        case .trip:     return "trip"
        case .vehicle:  return "energy"
        case .route:    return "route"
        case .map:      return "map"
        case .offline:  return "offline"
        case .family:   return "family"
        case .learning: return "learning"
        case .history:  return "history"
        case .privacy:  return "privacy"
        case .notifications: return "notifications"
        case .database: return "database"
        case .language: return "language"
        case .help:     return "help"
        case .feedback: return "feedback"
        case .project:  return "project"
        case .version:  return "version"
        case .openData: return "sources"
        case .licenses: return "licenses"
        case .about:    return "about"
        }
    }

}

struct SettingsRow: View {
    private let item: SettingsItem
    private let value: String?
    private let accessory: String?
    private let attention: Bool

    init(_ item: SettingsItem, value: String? = nil, accessory: String? = nil, attention: Bool = false) {
        self.item = item
        self.value = value
        self.accessory = accessory
        self.attention = attention
    }

    var body: some View {
        HStack(spacing: Theme.Space.gap) {
            RowContent(symbol: item.symbol, tone: attention ? Theme.attentionTone : .neutral, title: item.title,
                       value: value, valueKind: .choice, valueTint: attention ? Theme.warning : nil)
            if let accessory {
                Image(systemName: accessory)
                    .font(.ui(12, .semibold))
                    .foregroundStyle(Theme.textTertiary)
                    .accessibilityHidden(true)
            }
        }
        .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] + RowMetrics.badge + RowMetrics.gap }
        .contentShape(Rectangle())
    }
}

// MARK: - Маршруты страниц

/// Страница по маршруту: корень, поиск, «Помощь» и DEBUG `-settingsPage`
/// ведут одними и теми же словами. Старые имена (`speed`, `advanced`,
/// `backup`, …) ведут туда, куда переехало их содержимое.
enum SettingsRoute {
    @ViewBuilder static func page(_ name: String) -> some View {
        switch name {
        case "permissions": PermissionsSettingsPage()
        case "alerts", "alerts-more", "speed": CamerasSoundPage()
        case "trip": TripSettingsPage()
        case "history", "advanced", "battery", "backup": TripHistorySettingsPage()
        case "route", "weather": RouteSettingsPage()
        case "map": MapSettingsPage()
        case "offline": OfflineMapsView().settingsPage("Офлайн-карты")
        #if DEBUG && canImport(MapLibre)
        case "roadpilot": RoadPilotPreview()
        #endif
        case let name where name.hasPrefix("help:"): HelpSettingsPage(open: String(name.dropFirst(5)))
        case "learning": LearningSettingsPage()
        case "privacy": PrivacySettingsPage()
        case "notifications": NotificationsSettingsPage()
        case "database": DatabaseSettingsPage()
        case "hidden": HiddenCamerasPage()
        case "language": LanguageSettingsPage()
        case "energy", "fuel", "vehicle": EnergySettingsPage()
        case "journal": EnergyJournalPage()
        case "maintenance": MaintenancePage()
        case "family": FamilyShareSettingsPage()
        case "fines": Form { FineCheckSection() }.settingsPage("Штрафы")
        case "about": AboutSettingsPage()
        case "sources": DataSourcesPage()
        case "licenses": LicensesPage()
        case "license-maplibre": LicenseTextPage(license: .mapLibre)
        case "license-noto": LicenseTextPage(license: .notoSans)
        default: HelpSettingsPage()
        }
    }
}

extension View {
    /// Общий вид списка настроек: шрифт 15, поля 16, секции через 24
    /// (сетка 2.1), фон приложения.
    func settingsListStyle() -> some View {
        self
            .font(.ui(15))
            .listSectionSpacing(Theme.Space.section)
            .contentMargins(.horizontal, Theme.Space.edge, for: .scrollContent)
            .scrollContentBackground(.hidden)
            .background(Theme.background)
    }

    /// Страница настроек: вид списка и цветная шапка с заголовком, «назад» слева.
    func settingsPage(_ title: LocalizedStringKey) -> some View {
        settingsPage(Text(title))
    }

    func settingsPage(_ title: Text) -> some View {
        settingsListStyle().bandChrome(title)
    }
}

// MARK: - Строки форм

/// Тумблер настроек: название и подпись — что он делает, одной строкой.
struct SettingsToggle: View {
    private let title: LocalizedStringResource
    private let caption: LocalizedStringResource?
    @Binding private var isOn: Bool

    init(_ title: LocalizedStringResource, caption: LocalizedStringResource? = nil, isOn: Binding<Bool>) {
        self.title = title
        self.caption = caption
        _isOn = isOn
    }

    var body: some View {
        Toggle(isOn: $isOn) {
            RowContent(title: String(localized: title), titleWeight: .regular,
                       caption: caption.map { String(localized: $0) })
        }
        .tint(Theme.accent)
    }
}

/// Выбор из немногих вариантов: название над сегментом.
struct SettingsSegment<Value: Hashable>: View {
    struct Option {
        let value: Value
        let label: String
    }

    private let title: LocalizedStringResource
    private let caption: LocalizedStringResource?
    @Binding private var selection: Value
    private let options: [Option]

    init(_ title: LocalizedStringResource, caption: LocalizedStringResource? = nil,
         selection: Binding<Value>, options: [Option]) {
        self.title = title
        self.caption = caption
        _selection = selection
        self.options = options
    }

    /// Варианты и подпись к каждому.
    init(_ title: LocalizedStringResource, caption: LocalizedStringResource? = nil,
         selection: Binding<Value>, choices: [Value], label: (Value) -> String) {
        self.init(title, caption: caption, selection: selection,
                  options: choices.map { Option(value: $0, label: label($0)) })
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            RowContent(title: String(localized: title), titleWeight: .regular,
                       caption: caption.map { String(localized: $0) })
            Picker(String(localized: title), selection: $selection) {
                ForEach(options, id: \.value) { Text($0.label).tag($0.value) }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
        }
        .padding(.vertical, Theme.Space.tight)
    }
}

/// Вариант из списка с подписью и галочкой у выбранного.
struct SettingsChoiceRow: View {
    let title: String
    var caption: String? = nil
    var symbol: String? = nil
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: RowMetrics.gap) {
                // Выбор — галочкой, тон плитки — по смыслу варианта, не по выбору.
                RowContent(symbol: symbol, title: title, titleWeight: .regular, caption: caption)
                Image(systemName: "checkmark")
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.onSelected)
                    .opacity(selected ? 1 : 0)
                    .scaleEffect(selected ? 1 : 0.4)
                    .motionAnimation(Motion.release, value: selected)
                    .accessibilityHidden(true)
            }
            .contentShape(Rectangle())
        }
        .tint(Theme.textPrimary)
        // Выбранная строка — своя подложка и галочка: выбор виден и без цвета.
        .listRowBackground(selected ? Theme.selectedSurface : Theme.surface)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// Строка-переход к другой странице настроек со значением справа.
struct SettingsLinkRow: View {
    let title: String
    var caption: String? = nil
    var value: String? = nil
    var valueTint: Color? = nil
    let route: String

    var body: some View {
        NavigationLink(value: route) {
            RowContent(title: title, titleWeight: .regular, caption: caption,
                       value: value, valueKind: .choice, valueTint: valueTint)
        }
    }
}

/// Действие, уводящее из приложения (портал, сайт): стрелка ↗ вместо шеврона.
struct SettingsExternalRow: View {
    let title: String
    var caption: String? = nil
    let url: URL

    var body: some View {
        Link(destination: url) {
            HStack(spacing: Theme.Space.gap) {
                RowContent(title: title, titleWeight: .regular, caption: caption)
                Image(systemName: "arrow.up.right")
                    .font(.ui(12, .semibold))
                    .foregroundStyle(Theme.textTertiary)
                    .accessibilityHidden(true)
            }
            .contentShape(Rectangle())
        }
        .tint(Theme.textPrimary)
    }
}

/// Красное необратимое действие строкой: «Удалить всю историю», «Убрать».
struct SettingsDangerRow: View {
    let title: LocalizedStringResource
    let action: () -> Void

    var body: some View {
        Button(role: .destructive, action: action) {
            Text(title)
                .foregroundStyle(Theme.danger)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
        }
    }
}

/// Одна ссылка внизу страницы настроек: подробности — в «Помощи», сразу у
/// нужного вопроса. До 10.12 под каждой секцией стояло своё «Как это
/// работает» — третий слой серого после подписи и сноски.
struct SettingsHelpLink: View {
    /// Вопрос «Помощи» (`HelpSettingsPage.Item.id`).
    let topic: String

    var body: some View {
        Section {
            NavigationLink(value: "help:" + topic) {
                RowContent(title: String(localized: "Подробнее — в «Помощи»"), titleWeight: .regular)
            }
        }
        .listRowBackground(Theme.surface)
    }
}

/// Подробности за одной строкой: расчёт с числами («Как посчитано» на
/// странице «Машина») и справки «Итогов». В Настройках «Как это работает»
/// больше нет — там `SettingsHelpLink`.
struct SettingsExplainer: View {
    private let lines: [Text]
    private let title: LocalizedStringKey
    private let symbol: String
    @State private var expanded = false

    init(_ lines: [LocalizedStringKey], title: LocalizedStringKey = "Как это работает",
         symbol: String = "questionmark.circle") {
        self.lines = lines.map { Text($0) }
        self.title = title
        self.symbol = symbol
    }

    /// Готовые строки (расчёт с числами), не ключи перевода.
    init(verbatim lines: [String], title: LocalizedStringKey, symbol: String) {
        self.lines = lines.map { Text(verbatim: $0) }
        self.title = title
        self.symbol = symbol
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-energyFormula") { _expanded = State(initialValue: true) }
        #endif
    }

    var body: some View {
        DisclosureGroup(isExpanded: $expanded) {
            ExplainerBullets(lines: lines)
                .padding(.vertical, Theme.Space.tight)
        } label: {
            Label(title, systemImage: symbol)
                .font(.ui(15))
                .foregroundStyle(Theme.accent)
        }
        .tint(Theme.accent)
    }
}

/// Пункты с точками — общий вид «Как это работает» и ответов «Помощи».
struct ExplainerBullets: View {
    let lines: [Text]

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                HStack(alignment: .firstTextBaseline, spacing: Theme.Space.gap) {
                    Circle().fill(Theme.textTertiary).frame(width: 5, height: 5)
                        .padding(.top, Theme.Space.tight)
                    line
                        .font(.ui(15))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }
}
