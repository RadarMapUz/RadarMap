//
//  OnboardingPermissionStep.swift
//  RadarMap
//
//  Один шаг разрешений (B2a–B2e): зачем — одной фразой, что выбрать, и
//  картинка окна iOS с его настоящими словами и порядком кнопок на языке
//  системы (`SystemDialogWords`). Картинка неподвижна: прежняя меняла кадр
//  каждые 2,8 с, и второй кадр не успевали дочитать.
//

import SwiftUI

struct OnboardingPermissionStep: View {
    struct Summary: Identifiable {
        let icon: String
        let title: LocalizedStringKey
        let granted: Bool
        var id: String { icon }
    }

    let step: OnboardingPermissions.Step
    let motionRelevant: Bool
    /// Низкий экран (SE): без текста из Info.plist в картинке окна.
    var compact = false
    var summary: [Summary] = []

    private var words: SystemDialogWords { .forSystem(Self.systemLanguage, app: Self.appName) }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let number = OnboardingPermissions.number(of: step, motionRelevant: motionRelevant) {
                Text("Разрешение \(number.index) из \(number.total)")
                    .font(.ui(12, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                    .padding(.bottom, Theme.Space.tight)
            }
            Text(title)
                .font(.ui(24, .bold))
                .foregroundStyle(Theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.bottom, Theme.Space.gap)
            if let lead {
                Text(lead)
                    .font(.ui(15))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.bottom, Theme.Space.inset)
            }
            content
            Spacer(minLength: Theme.Space.edge)
        }
        .padding(.horizontal, Theme.Space.edge)
        .padding(.top, Theme.Space.section)
    }

    // MARK: - Тексты шага

    private var title: LocalizedStringKey {
        switch step {
        case .location: return "Где вы — чтобы видеть камеры впереди"
        case .always: return "Чтобы предупреждать с погашенным экраном"
        case .notifications: return "Сигнал о камере, когда поездка не идёт"
        case .motion: return "Чтобы поездка начиналась сама"
        case .settings(.whenInUse): return "С погашенным экраном камеры будут молчать"
        case .settings: return "Без геопозиции камер не будет"
        case .done: return "Разрешения готовы"
        }
    }

    private var lead: LocalizedStringKey? {
        switch step {
        case .location:
            return "Сейчас iOS спросит. Выберите «\(words.whileUsing)»."
        case .always:
            return "iOS спросит ещё раз. Выберите «\(words.changeToAlways)». Это окно iOS показывает один раз."
        case .notifications, .motion:
            return "Сейчас iOS спросит. Выберите «\(words.pairButtons[1])»."
        case .settings(.whenInUse):
            return "Без «Всегда» в кармане и в фоне предупреждений нет. Окно iOS больше не появится — только Настройки."
        case .settings(.deviceLimited):
            return "Службы геолокации выключены или ограничены в настройках устройства."
        case .settings:
            return "Приложение не знает, где вы, и не может предупредить. Окно iOS больше не появится — включить можно в Настройках."
        case .done:
            return "Поменять можно в Настройках."
        }
    }

    // MARK: - Содержимое

    @ViewBuilder private var content: some View {
        switch step {
        case .location:
            preciseNote.padding(.bottom, Theme.Space.inset)
            dialog(SystemDialogPicture(title: words.locationTitle,
                                       message: compact ? nil : Self.usage("NSLocationWhenInUseUsageDescription"),
                                       precise: words.precise,
                                       buttons: words.locationButtons, pick: words.locationPick))
            privacyNote.padding(.top, Theme.Space.inset)
        case .always:
            dialog(SystemDialogPicture(title: words.alwaysTitle,
                                       message: compact ? nil
                                           : Self.usage("NSLocationAlwaysAndWhenInUseUsageDescription"),
                                       buttons: words.alwaysButtons, pick: words.alwaysPick))
        case .notifications:
            dialog(SystemDialogPicture(title: words.notificationsTitle,
                                       buttons: words.pairButtons, pick: 1, horizontal: true))
        case .motion:
            dialog(SystemDialogPicture(title: words.motionTitle,
                                       message: compact ? nil : Self.usage("NSMotionUsageDescription"),
                                       buttons: words.pairButtons, pick: 1, horizontal: true))
        case .settings(let reason):
            settingsPath(reason)
        case .done:
            VStack(spacing: Theme.Space.gap) {
                ForEach(summary) { row in
                    HStack(spacing: Theme.Space.inset) {
                        IconBadge(symbol: row.icon, size: RowMetrics.badge)
                        Text(row.title)
                            .font(.ui(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                        Spacer(minLength: Theme.Space.gap)
                        Image(systemName: row.granted ? "checkmark.circle.fill" : "minus.circle")
                            .font(.ui(19))
                            .foregroundStyle(row.granted ? Theme.success : Theme.textTertiary)
                            .accessibilityLabel(row.granted ? Text("Разрешено") : Text("Не разрешено"))
                    }
                    .frame(minHeight: Theme.controlSize)
                }
            }
            .padding(.horizontal, Theme.Space.edge)
            .statCard(padding: 0)
        }
    }

    /// «Высокоточно» не выключать: без него точность — километры, а коридор
    /// камер считает метры. Код точность не перепроверяет — защита здесь.
    private var preciseNote: some View {
        HStack(alignment: .top, spacing: Theme.Space.inset) {
            IconBadge(symbol: "scope", size: RowMetrics.badge, tone: Theme.attentionTone)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text("Плашку «\(words.precise)» не трогайте")
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Text("Без неё точность — километры, и камеру впереди не определить")
                    .font(.ui(12))
                    .foregroundStyle(Theme.textSecondary)
            }
            .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var privacyNote: some View {
        Label("История, дом и работа остаются на этом iPhone", systemImage: "lock.shield.fill")
            .font(.ui(12, .regular))
            .foregroundStyle(Theme.textSecondary)
    }

    private func dialog(_ picture: SystemDialogPicture) -> some View {
        VStack(spacing: Theme.Space.gap) {
            picture
            Text("Окно iOS — на языке системы")
                .font(.ui(12))
                .foregroundStyle(Theme.textTertiary)
        }
        .frame(maxWidth: .infinity)
    }

    /// Путь в Настройках словами Настроек (B2d, B2e).
    private func settingsPath(_ reason: OnboardingPermissions.SettingsReason) -> some View {
        let lines: [String] = switch reason {
        case .whenInUse:
            ["\(words.settingsApp) → \(Self.appName)", words.settingsLocation, words.settingsAlways,
             "\(words.settingsPrecise) — \(words.on)"]
        case .denied:
            ["\(words.settingsApp) → \(Self.appName)", "\(words.settingsLocation) → \(words.settingsAlways)",
             "\(words.settingsPrecise) — \(words.on)"]
        case .deviceLimited:
            ["\(words.settingsApp) → \(words.settingsPrivacyPath)", "\(words.settingsLocationServices) — \(words.on)"]
        }
        return VStack(alignment: .leading, spacing: Theme.Space.gap) {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                    if index > 0 {
                        Divider().overlay(Theme.stroke).padding(.leading, RowMetrics.dividerLeading)
                    }
                    HStack(spacing: RowMetrics.gap) {
                        Text(verbatim: "\(index + 1)")
                            .font(.ui(15, .bold).monospacedDigit())
                            .foregroundStyle(Theme.accent)
                            .frame(width: RowMetrics.badge, height: RowMetrics.badge)
                            .background(Theme.quietFill, in: Circle())
                        Text(verbatim: line)
                            .font(.ui(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 0)
                    }
                    .padding(.horizontal, RowMetrics.horizontal)
                    .frame(minHeight: Theme.controlSize)
                }
            }
            .padding(.vertical, Theme.Space.tight)
            .statCard(padding: 0)
            Text(reason == .deviceLimited ? "Слова в Настройках — системные"
                                          : "Страница приложения в Настройках открывается сразу, слова там системные")
                .font(.ui(12))
                .foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    // MARK: - Система

    static var appName: String {
        (Bundle.main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String)
            ?? (Bundle.main.object(forInfoDictionaryKey: "CFBundleName") as? String) ?? "RadarMap"
    }

    /// Язык окон iOS — системы (Storage.systemLanguage). Не прочитался —
    /// русский: у большинства телефонов в Узбекистане система на нём, а язык
    /// приложения здесь заведомо не тот (узбекского интерфейса у iOS нет).
    static var systemLanguage: String {
        Storage.systemLanguage() ?? "ru"
    }

    /// Текст из Info.plist, который iOS покажет в окне.
    static func usage(_ key: String) -> String? {
        (Bundle.main.localizedInfoDictionary?[key] ?? Bundle.main.infoDictionary?[key]) as? String
    }
}

/// Картинка системного окна: заголовок, текст, кнопки в порядке iOS; нужная
/// подсвечена и отмечена стрелкой.
struct SystemDialogPicture: View {
    let title: String
    var message: String? = nil
    /// Карта с плашкой «Высокоточно» — первое окно геопозиции.
    var precise: String? = nil
    let buttons: [String]
    let pick: Int
    /// Две кнопки в ряд (уведомления, движение).
    var horizontal = false

    var body: some View {
        VStack(spacing: 0) {
            VStack(spacing: Theme.Space.tight) {
                Text(verbatim: title)
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                if let message {
                    Text(verbatim: message)
                        .font(.ui(12))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(3)
                }
                if let precise {
                    ZStack(alignment: .topLeading) {
                        RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
                            .fill(Theme.Scene.grass)
                        Image(systemName: "location.fill")
                            .font(.ui(15))
                            .foregroundStyle(Theme.accent)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                        Text(verbatim: precise)
                            .font(.ui(12, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                            .padding(.horizontal, Theme.Space.gap)
                            .padding(.vertical, Theme.Space.tight)
                            .background(Theme.surface,
                                        in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
                            .padding(Theme.Space.tight)
                    }
                    .frame(height: 64)
                }
            }
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            .padding(Theme.Space.inset)
            Divider().overlay(Theme.stroke)
            if horizontal {
                HStack(spacing: 0) {
                    ForEach(Array(buttons.enumerated()), id: \.offset) { index, title in
                        if index > 0 { Divider().overlay(Theme.stroke) }
                        button(title, picked: index == pick)
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
            } else {
                ForEach(Array(buttons.enumerated()), id: \.offset) { index, title in
                    if index > 0 { Divider().overlay(Theme.stroke) }
                    button(title, picked: index == pick)
                }
            }
        }
        .frame(maxWidth: 290)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: ([title] + buttons).joined(separator: ". ")))
    }

    private func button(_ title: String, picked: Bool) -> some View {
        HStack(spacing: Theme.Space.gap) {
            Text(verbatim: title)
                .font(.ui(15, picked ? .bold : .regular))
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            if picked {
                Image(systemName: "arrow.left")
                    .font(.ui(12, .bold))
                    .accessibilityHidden(true)
            }
        }
        .foregroundStyle(Theme.accent)
        .frame(maxWidth: .infinity, minHeight: 40)
        .padding(.horizontal, Theme.Space.gap)
        .background(picked ? Theme.accent.opacity(0.12) : Color.clear)
    }
}
