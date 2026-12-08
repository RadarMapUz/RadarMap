//
//  SettingsView.swift
//  RadarMap
//
//  Настройки — как «Настройки» iPhone: первый экран — короткий список
//  разделов с цветными иконками, каждый раздел — своя страница.
//
//  Раньше это был один экран на четырнадцать секций и три экрана высотой:
//  нужный тумблер искали прокруткой, а «Офлайн-карты» терялись в середине
//  «Карты». Список разделов читается за взгляд, справа у раздела — текущее
//  значение главного выбора (профиль, тема, язык), чтобы не заходить внутрь
//  ради проверки. Сами настройки и их поведение не менялись — только место.
//  Страницы — SettingsPages.swift.
//

import SwiftUI
import UIKit

struct SettingsView: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    @State private var showFeedback = false
    /// DEBUG `-settingsPage <alerts|alerts-more|speed|trip|history|route|map|places|learning|advanced|privacy|database|backup|language|energy|maintenance|help>`:
    /// открыть страницу раздела сразу — на снимок без касаний.
    @State private var path = NavigationPath()

    /// Версия и номер сборки: первое, что спрашивают в ответ на письмо.
    static var appVersion: String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "—"
        let build = info?["CFBundleVersion"] as? String ?? "—"
        return "\(version) (\(build))"
    }

    var body: some View {
        let settings = env.settings
        NavigationStack(path: $path) {
            List {
                Section {
                    link(.permissions, value: permissionsValue) { PermissionsSettingsPage() }
                    link(.alerts, value: settings.alertProfile.title) { AlertSettingsPage() }
                    link(.speed, value: settings.speedLimitsEnabled
                         ? Self.tolerance(settings.overspeedTolerance) : String(localized: "Выкл.")) {
                        SpeedSettingsPage()
                    }
                    link(.trip, value: settings.tripStartMode.title) { TripSettingsPage() }
                    // Раздел верхнего уровня с 21.10: «Расход и цены» в глубине
                    // «Поездки» было не найти. Без значения справа: длинное
                    // название с ним ломалось на две строки уже на 6,1".
                    link(.vehicle) { EnergySettingsPage() }
                    link(.route) { RouteSettingsPage() }
                }

                Section {
                    link(.map, value: settings.mapAppearance.title) { MapSettingsPage() }
                    link(.offline, value: offlineValue) { OfflineMapsView().settingsPage() }
                    link(.places) { PlacesSettingsPage() }
                }

                Section {
                    link(.learning) { LearningSettingsPage() }
                }

                Section {
                    link(.help) { HelpSettingsPage() }
                    Button {
                        showFeedback = true
                    } label: {
                        SettingsRow(.feedback)
                    }
                    .tint(Theme.textPrimary)
                    link(.advanced) { AdvancedSettingsPage() }
                    // Второй этаж (7.4): то, что меняют раз в год или не
                    // меняют никогда, — база, данные, язык, приватность,
                    // источники и версия. В корне было 19 строк, и нужная
                    // терялась среди справочных.
                    link(.about, value: Self.appVersionShort) { aboutPage }
                }
            }
            .settingsPage("Настройки")
            .navigationDestination(for: String.self) { Self.debugPage($0) }
            .onAppear {
                env.usage.noteScreen("settings")
                #if DEBUG
                let args = ProcessInfo.processInfo.arguments
                if let i = args.firstIndex(of: "-settingsPage"), i + 1 < args.count, path.isEmpty {
                    path.append(args[i + 1])
                }
                #endif
            }
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Готово") { dismiss() }
                }
            }
            .sheet(isPresented: $showFeedback) {
                FeedbackFormView()
            }
        }
    }

    /// Коротко справа у строки «Разрешения».
    private var permissionsValue: String {
        let location = env.location.accessStep == .done && env.location.hasFullAccuracy
        return location && env.notifications.authorizationStatus != .denied
            ? String(localized: "Всё включено") : String(localized: "Нужно внимание")
    }

    /// «О приложении» — второй этаж настроек.
    private var aboutPage: some View {
        let settings = env.settings
        return List {
            Section {
                link(.database, value: "v\(env.cameras.dbVersion)") { DatabaseSettingsPage() }
                // Резервная копия поездок. Ссылка пропала 28.08 при
                // переделке настроек («экран за рулём»), и полтора месяца
                // сохранить историю перед сменой телефона было нечем:
                // она живёт только здесь.
                link(.backup) { BackupSettingsPage() }
                link(.language, value: settings.appLanguage.title) { LanguageSettingsPage() }
                link(.privacy) { PrivacySettingsPage() }
            }
            Section {
                // Страница проекта: что это, откуда данные, политика,
                // возможность помочь. Внутрь приложения платёжная кнопка
                // не ставится намеренно — App Review отдельно смотрит на
                // ссылки, уводящие на стороннюю оплату (Guideline 3.1.1).
                // Здесь — обычная ссылка на сайт проекта.
                Link(destination: AppConfig.projectPageURL) {
                    SettingsRow(.project, accessory: "arrow.up.right")
                }
                .tint(Theme.textPrimary)
                // Источники — по строке со ссылкой (ODbL, CC BY, CC BY-SA
                // требуют сослаться), лицензии кода и шрифтов — полным
                // текстом (BSD требует воспроизвести его в поставке). 28.F.
                link(.openData) { DataSourcesPage() }
                link(.licenses) { LicensesPage() }
                SettingsRow(.version, value: Self.appVersion)
            } footer: {
                FormFooter("Карта — © OpenMapTiles © участники OpenStreetMap. Приложение бесплатное, без рекламы и без слежки.")
            }
        }
        .settingsPage("О приложении")
    }

    /// Версия без номера сборки — справа у «О приложении».
    static var appVersionShort: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "—"
    }

    @ViewBuilder private static func debugPage(_ name: String) -> some View {
        switch name {
        case "permissions": PermissionsSettingsPage()
        case "alerts": AlertSettingsPage()
        case "alerts-more": AlertExtrasPage()
        case "speed": SpeedSettingsPage()
        case "trip": TripSettingsPage()
        case "history": TripHistorySettingsPage()
        case "route": RouteSettingsPage()
        case "map": MapSettingsPage()
        #if DEBUG && canImport(MapLibre)
        case "roadpilot": RoadPilotPreview()
        #endif
        case "places": PlacesSettingsPage()
        case "learning": LearningSettingsPage()
        case "advanced", "battery": AdvancedSettingsPage()
        case "privacy": PrivacySettingsPage()
        case "database": DatabaseSettingsPage()
        case "backup": BackupSettingsPage()
        case "language": LanguageSettingsPage()
        case "energy", "fuel": EnergySettingsPage()
        case "journal": EnergyJournalPage()
        case "maintenance": MaintenancePage()
        case "family": FamilyShareSettingsPage()
        case "fines": Form { FineCheckSection() }.settingsPage("Штрафы")
        case "sources": DataSourcesPage()
        case "licenses": LicensesPage()
        case "license-maplibre": LicenseTextPage(license: .mapLibre)
        case "license-noto": LicenseTextPage(license: .notoSans)
        default: HelpSettingsPage()
        }
    }

    private func link<Page: View>(_ item: SettingsItem, value: String? = nil,
                                  @ViewBuilder page: @escaping () -> Page) -> some View {
        NavigationLink {
            page()
        } label: {
            SettingsRow(item, value: value)
        }
    }

    /// Справа у «Офлайн-карт»: сколько занято, если что-то скачано.
    private var offlineValue: String? {
        let used = env.offlineMaps.usedBytes
        return used > 0 ? OfflineMapsView.size(used) : nil
    }

    static func tolerance(_ value: Double) -> String {
        value == 0
            ? String(localized: "0 км/ч")
            : String(format: String(localized: "+%lld км/ч"), Int(value))
    }
}

// MARK: - Строка раздела

/// Раздел настроек: иконка, цвет плитки, название. Один список вместо
/// разбросанных по строкам `Label(systemImage:)` — цвета разделов не
/// повторяются у соседей и не спорят с цветами камер.
enum SettingsItem {
    case permissions, alerts, speed, trip, vehicle, route
    case map, offline, places
    case learning, advanced, privacy
    case database, backup, language
    case help, feedback, project, version, openData, licenses, about

    var title: String {
        switch self {
        case .permissions: return String(localized: "Разрешения")
        case .alerts:   return String(localized: "Оповещения и звук")
        case .speed:    return String(localized: "Скорость")
        case .trip:     return String(localized: "Поездка")
        case .vehicle:  return String(localized: "Машина и расходы")
        case .route:    return String(localized: "Маршрут")
        case .map:      return String(localized: "Карта")
        case .offline:  return String(localized: "Офлайн-карты")
        case .places:   return String(localized: "Мои места")
        case .learning: return String(localized: "Приложение учится")
        case .advanced: return String(localized: "Для опытных")
        case .privacy:  return String(localized: "Конфиденциальность")
        case .database: return String(localized: "База камер")
        case .backup:   return String(localized: "Мои данные")
        case .language: return String(localized: "Язык")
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
        case .speed:    return "gauge.with.dots.needle.67percent"
        case .trip:     return "car.fill"
        case .vehicle:  return "fuelpump.fill"
        case .route:    return "arrow.triangle.turn.up.right.diamond.fill"
        case .map:      return "map.fill"
        case .offline:  return "arrow.down.circle.fill"
        case .places:   return Icon.myPlaces
        case .learning: return "sparkles"
        case .advanced: return "wrench.and.screwdriver.fill"
        case .privacy:  return "hand.raised.fill"
        case .database: return "camera.fill"
        case .backup:   return "externaldrive.fill"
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

    /// Значок раздела — серый, красный только у «Оповещений» (это камера).
    var tint: Color { self == .alerts ? Theme.Icon.camera : Theme.textSecondary }
}

struct SettingsRow: View {
    private let item: SettingsItem
    private let value: String?
    private let accessory: String?

    init(_ item: SettingsItem, value: String? = nil, accessory: String? = nil) {
        self.item = item
        self.value = value
        self.accessory = accessory
    }

    var body: some View {
        HStack(spacing: 8) {
            RowContent(symbol: item.symbol, tint: item.tint, title: item.title,
                       value: value, valueKind: .choice)
            if let accessory {
                Image(systemName: accessory)
                    .font(.rounded(12, .semibold))
                    .foregroundStyle(Theme.textTertiary)
                    .accessibilityHidden(true)
            }
        }
        .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] + 42 }
        .contentShape(Rectangle())
    }
}

extension View {
    /// Общий вид страницы настроек: шрифт 15, поля 16, секции через 16,
    /// фон приложения, заголовок посередине.
    func settingsPage(_ title: LocalizedStringKey? = nil) -> some View {
        self
            .font(.rounded(15))
            .listSectionSpacing(16)
            .contentMargins(.horizontal, 16, for: .scrollContent)
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .backport.scrollEdgeEffectStyle(.hard, for: .top)
            .modifier(SettingsTitle(title: title))
    }
}

private struct SettingsTitle: ViewModifier {
    let title: LocalizedStringKey?

    func body(content: Content) -> some View {
        if let title {
            content
                .navigationTitle(title)
                .navigationBarTitleDisplayMode(.inline)
        } else {
            content.navigationBarTitleDisplayMode(.inline)
        }
    }
}

/// «Как это работает» — подробности, спрятанные за одной строкой.
///
/// Сноски страниц настроек выросли до трёх абзацев под каждой секцией
/// (снимки 12.10: экран «Поездка» — две трети серого текста). Текст нужен,
/// но не каждому и не каждый раз: строка раскрывается касанием, а сноска
/// под секцией остаётся в одно предложение. Так экран читается за взгляд, а
/// объяснение не потеряно.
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
                .padding(.vertical, 6)
        } label: {
            Label(title, systemImage: symbol)
                .font(.rounded(15))
                .foregroundStyle(Theme.accent)
        }
        .tint(Theme.accent)
    }
}


/// Пункты с точками — общий вид «Как это работает» и ответов «Помощи».
struct ExplainerBullets: View {
    let lines: [Text]

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Circle().fill(Theme.textTertiary).frame(width: 5, height: 5)
                        .padding(.top, 6)
                    line
                        .font(.rounded(15))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }
}
