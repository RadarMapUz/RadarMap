//
//  OnboardingPermissionStep.swift
//  RadarMap
//
//  Один шаг разрешений (B2a–B2e): зачем — одной фразой, что выбрать, и
//  картинка окна iOS с его настоящими словами и порядком кнопок на языке
//  системы (`SystemDialogWords`). Картинка неподвижна: прежняя меняла кадр
//  каждые 2,8 с, и второй кадр не успевали дочитать.
//

import CoreFoundation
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
                Text("Шаг \(number.index) из \(number.total)")
                    .font(.rounded(12, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                    .padding(.bottom, 6)
            }
            Text(title)
                .font(.rounded(24, .bold))
                .foregroundStyle(Theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.bottom, 8)
            if let lead {
                Text(lead)
                    .font(.rounded(15))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.bottom, 14)
            }
            content
            Spacer(minLength: 16)
        }
        .padding(.horizontal, 20)
        .padding(.top, 24)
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
            preciseNote.padding(.bottom, 14)
            dialog(SystemDialogPicture(title: words.locationTitle,
                                       message: compact ? nil : Self.usage("NSLocationWhenInUseUsageDescription"),
                                       precise: words.precise,
                                       buttons: words.locationButtons, pick: words.locationPick))
            privacyNote.padding(.top, 14)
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
            VStack(spacing: 10) {
                ForEach(summary) { row in
                    HStack(spacing: 12) {
                        IconBadge(symbol: row.icon, tint: Theme.accent, size: RowMetrics.badge)
                        Text(row.title)
                            .font(.rounded(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                        Spacer(minLength: 8)
                        Image(systemName: row.granted ? "checkmark.circle.fill" : "minus.circle")
                            .font(.rounded(19))
                            .foregroundStyle(row.granted ? Theme.success : Theme.textTertiary)
                            .accessibilityLabel(row.granted ? Text("Разрешено") : Text("Не разрешено"))
                    }
                    .frame(minHeight: Theme.controlSize)
                }
            }
            .padding(.horizontal, 16)
            .statCard(padding: 0)
        }
    }

    /// «Высокоточно» не выключать: без него точность — километры, а коридор
    /// камер считает метры. Код точность не перепроверяет — защита здесь.
    private var preciseNote: some View {
        HStack(alignment: .top, spacing: 12) {
            IconBadge(symbol: "scope", tint: Theme.warning, size: RowMetrics.badge)
            VStack(alignment: .leading, spacing: 2) {
                Text("Плашку «\(words.precise)» не трогайте")
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Text("Без неё точность — километры, и камеру впереди не определить")
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textSecondary)
            }
            .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var privacyNote: some View {
        Label("История, дом и работа остаются на этом iPhone", systemImage: "lock.shield.fill")
            .font(.rounded(12, .medium))
            .foregroundStyle(Theme.textSecondary)
    }

    private func dialog(_ picture: SystemDialogPicture) -> some View {
        VStack(spacing: 8) {
            picture
            Text("Окно iOS — на языке системы")
                .font(.rounded(12))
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
        return VStack(alignment: .leading, spacing: 10) {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                    if index > 0 {
                        Divider().overlay(Theme.stroke).padding(.leading, RowMetrics.dividerLeading)
                    }
                    HStack(spacing: RowMetrics.gap) {
                        Text(verbatim: "\(index + 1)")
                            .font(.rounded(15, .bold).monospacedDigit())
                            .foregroundStyle(Theme.accent)
                            .frame(width: RowMetrics.badge, height: RowMetrics.badge)
                            .background(Theme.quietFill, in: Circle())
                        Text(verbatim: line)
                            .font(.rounded(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 0)
                    }
                    .padding(.horizontal, RowMetrics.horizontal)
                    .frame(minHeight: Theme.controlSize)
                }
            }
            .padding(.vertical, 4)
            .statCard(padding: 0)
            Text(reason == .deviceLimited ? "Слова в Настройках — системные"
                                          : "Страница приложения в Настройках открывается сразу, слова там системные")
                .font(.rounded(12))
                .foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    // MARK: - Система

    static var appName: String {
        (Bundle.main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String)
            ?? (Bundle.main.object(forInfoDictionaryKey: "CFBundleName") as? String) ?? "RadarMap"
    }

    /// Первый язык системы, а не приложения: выбор RU/UZ в приложении пишет
    /// свой `AppleLanguages`, а окна iOS идут на языке телефона.
    static var systemLanguage: String {
        let global = CFPreferencesCopyValue("AppleLanguages" as CFString, kCFPreferencesAnyApplication,
                                            kCFPreferencesCurrentUser, kCFPreferencesAnyHost) as? [String]
        return global?.first ?? Locale.preferredLanguages.first ?? "ru"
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
            VStack(spacing: 6) {
                Text(verbatim: title)
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                if let message {
                    Text(verbatim: message)
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(3)
                }
                if let precise {
                    ZStack(alignment: .topLeading) {
                        RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
                            .fill(Theme.Scene.grass)
                        Image(systemName: "location.fill")
                            .font(.rounded(15))
                            .foregroundStyle(Theme.accent)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                        Text(verbatim: precise)
                            .font(.rounded(12, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 4)
                            .background(Theme.surface, in: Capsule())
                            .padding(6)
                    }
                    .frame(height: 64)
                }
            }
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            .padding(14)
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
        .background {
            RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous)
                .fill(Theme.surface)
                .shadow(color: Color(white: 0).opacity(0.1), radius: 8, y: 2)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: ([title] + buttons).joined(separator: ". ")))
    }

    private func button(_ title: String, picked: Bool) -> some View {
        HStack(spacing: 6) {
            Text(verbatim: title)
                .font(.rounded(15, picked ? .bold : .regular))
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            if picked {
                Image(systemName: "arrow.left")
                    .font(.rounded(12, .bold))
                    .accessibilityHidden(true)
            }
        }
        .foregroundStyle(Theme.accent)
        .frame(maxWidth: .infinity, minHeight: 40)
        .padding(.horizontal, 8)
        .background(picked ? Theme.accent.opacity(0.12) : Color.clear)
    }
}
