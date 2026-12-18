//
//  SettingsAppPages.swift
//  RadarMap
//
//  «Конфиденциальность», «Язык · Til», «О приложении», «База камер»,
//  «Скрытые камеры». Сноски конфиденциальности — по коду (UsageStats,
//  TrafficProbes): у каждого тумблера своя, и правдивая.
//

import SwiftUI

// MARK: - Конфиденциальность

struct PrivacySettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        Form {
            Section {
                SettingsToggle("Отправлять статистику",
                               caption: "обезличенно, раз в сутки: счётчики, модель телефона и версия — без координат и маршрутов",
                               isOn: $settings.usageStatsEnabled)
                SettingsToggle("Помогать с пробками",
                               caption: "в поездке — куски пути с координатами и скоростью, без начала, конца и дома",
                               isOn: $settings.trafficContribution)
                if settings.trafficContribution, !env.config.current.isTrafficEnabled { ServerPausedNote() }
                SettingsToggle("Не называть цель", caption: "на экране блокировки «Дорога» вместо «Домой»",
                               isOn: $settings.lockScreenPrivate)
                    .onChange(of: settings.lockScreenPrivate) { _, _ in
                        env.lockScreenPrivacyChanged()
                    }
                SettingsExternalRow(title: String(localized: "Политика конфиденциальности"),
                                    url: AppConfig.privacyPolicyURL)
            }
            .listRowBackground(Theme.surface)
            SettingsHelpLink(topic: "privacy")
        }
        .settingsPage("Конфиденциальность")
    }
}

// MARK: - Язык

struct LanguageSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let settings = env.settings
        Form {
            Section {
                ForEach(AppLanguage.allCases) { language in
                    SettingsChoiceRow(title: language.title, selected: settings.appLanguage == language) {
                        settings.appLanguage = language
                    }
                }
            } footer: {
                FormFooter("Язык сменится после перезапуска.")
            }
            .listRowBackground(Theme.surface)
        }
        .settingsPage("Язык · Til")
    }
}

// MARK: - О приложении

struct AboutSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        Form {
            Section {
                SettingsRow(.version, value: SettingsView.appVersion)
                NavigationLink(value: SettingsItem.database.route) {
                    SettingsRow(.database, value: "v\(env.cameras.dbVersion)")
                }
                // Обычная ссылка на сайт проекта: платёжной кнопки внутри
                // приложения нет намеренно (App Review, Guideline 3.1.1).
                Link(destination: AppConfig.projectPageURL) {
                    SettingsRow(.project, accessory: "arrow.up.right")
                }
                .tint(Theme.textPrimary)
                NavigationLink(value: SettingsItem.openData.route) { SettingsRow(.openData) }
                NavigationLink(value: SettingsItem.licenses.route) { SettingsRow(.licenses) }
            } footer: {
                FormFooter("Бесплатно, без рекламы и без слежки.")
            }
            .listRowBackground(Theme.surface)
        }
        .settingsPage("О приложении")
    }
}

// MARK: - База камер

struct DatabaseSettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        Form {
            Section {
                LabeledContent("Версия базы", value: "v\(env.cameras.dbVersion)")
                LabeledContent("Своих камер", value: "\(env.cameras.custom.count)")
                if !env.cameras.hiddenIDs.isEmpty {
                    SettingsLinkRow(title: String(localized: "Скрытые камеры"),
                                    value: "\(env.cameras.hiddenIDs.count)", route: "hidden")
                }
                Button {
                    Task { await env.sync.check(force: true) }
                } label: {
                    HStack(spacing: Theme.Space.gap) {
                        Text("Проверить обновления")
                        Spacer(minLength: Theme.Space.gap)
                        syncStatusView
                    }
                    .contentShape(Rectangle())
                }
                .disabled(env.sync.state == .checking || env.sync.state == .downloading)
                if env.sync.state == .failed { syncFailureView }
            } footer: {
                if let checkedCaption { FormFooter(verbatim: checkedCaption) }
            }
            .listRowBackground(Theme.surface)
        }
        .settingsPage("База камер")
    }

    private var checkedCaption: String? {
        env.sync.lastCheckDate.map {
            String(format: String(localized: "Проверено %@."), Formatting.dateAndClock($0))
        }
    }

    @ViewBuilder private var syncStatusView: some View {
        switch env.sync.state {
        case .checking, .downloading:
            ProgressView().controlSize(.small)
        case .upToDate:
            Label("Актуальна", systemImage: "checkmark.circle.fill")
                .font(.ui(12)).foregroundStyle(Theme.success).labelStyle(.titleAndIcon)
        case .updated:
            Label("Обновлено", systemImage: "arrow.down.circle.fill")
                .font(.ui(12)).foregroundStyle(Theme.accent).labelStyle(.titleAndIcon)
        case .failed, .idle:
            EmptyView()
        }
    }

    /// Подпись, разбор, место — не «сеть»: своя причина и значок (S23).
    private var syncFailureView: some View {
        let failure = env.sync.failure ?? .network
        return Label { Text(verbatim: failure.message) } icon: { Image(systemName: failure.symbol) }
            .font(.ui(12)).foregroundStyle(Theme.warning).labelStyle(.titleAndIcon)
            .fixedSize(horizontal: false, vertical: true)
    }
}

// MARK: - Скрытые камеры

/// Камеры, которые человек скрыл у себя. Скрытая камера МОЛЧИТ — поэтому
/// список говорит об этом прямо и возвращает камеру одним касанием;
/// «Вернуть все» — сразу, с отменой.
struct HiddenCamerasPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var restored: [Camera] = []

    var body: some View {
        let cameras = env.cameras.hiddenCameras
        Form {
            if !restored.isEmpty {
                Section {
                    HStack(spacing: RowMetrics.gap) {
                        RowContent(symbol: "checkmark.circle.fill",
                                   title: String(format: String(localized: "Вернули: %lld"), restored.count),
                                   titleWeight: .regular)
                        PillButton(title: String(localized: "Отменить")) {
                            for camera in restored { env.cameras.hide(camera) }
                            restored = []
                        }
                    }
                }
                .listRowBackground(Theme.surface)
            }
            if cameras.isEmpty, restored.isEmpty {
                Section {
                    EmptyState(symbol: "eye.slash", title: String(localized: "Скрытых камер нет"), card: false)
                        .listRowBackground(Color.clear)
                }
                .listRowBackground(Theme.surface)
            } else if !cameras.isEmpty {
                Section {
                    ForEach(cameras) { camera in
                        HStack(spacing: Theme.Space.inset) {
                            CameraIcon(kind: camera.kind, side: 30)
                            RowContent(title: camera.displayTitle, titleWeight: .regular,
                                       caption: camera.kind.displayName)
                            PillButton(title: String(localized: "Вернуть")) { env.cameras.unhide(id: camera.id) }
                        }
                    }
                    if cameras.count > 1 {
                        Button("Вернуть все") {
                            restored = cameras
                            env.cameras.unhideAll()
                        }
                    }
                } footer: {
                    FormFooter("Скрытая камера молчит.")
                }
                .listRowBackground(Theme.surface)
            }
        }
        .settingsPage("Скрытые камеры")
    }
}
