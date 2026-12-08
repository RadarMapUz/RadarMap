//
//  OnboardingPermissions.swift
//  RadarMap
//
//  Разрешения онбординга по шагам: подсказка перед каждым окном iOS, одно
//  окно — один шаг (B2a–B2c), а когда окна больше не будет — путь через
//  Настройки (B2d «оставили „При использовании“», B2e отказ). Отказ в одном
//  шаге не останавливает следующий.
//
//  Слова окон iOS — `SystemDialogWords`: картинка повторяет настоящее окно
//  на языке системы, с тем же порядком кнопок.
//
//  Чистая логика — покрыто OnboardingPermissionsTests.
//

import Foundation

nonisolated enum OnboardingPermissions {

    enum Step: Hashable {
        /// Окно 1 — «При использовании приложения».
        case location
        /// Окно повышения до «Всегда» (iOS показывает его один раз).
        case always
        /// Окна геопозиции больше не будет — только Настройки.
        case settings(SettingsReason)
        case notifications
        case motion
        /// Всё решено.
        case done
    }

    enum SettingsReason: Hashable {
        /// Оставили «При использовании»: без фона.
        case whenInUse
        /// Запретили: без геопозиции вовсе.
        case denied
        /// Ограничено устройством (Службы геолокации, родительский контроль).
        case deviceLimited
    }

    /// Что показать сейчас. `skipped` — шаги, отложенные «Позже» (и путь
    /// через Настройки, от которого отказались).
    static func step(location: LocationAccessStep, whenInUse: Bool, notificationsAsked: Bool,
                     motionPending: Bool, skipped: Set<Step>) -> Step {
        switch location {
        case .askWhenInUse where !skipped.contains(.location):
            return .location
        case .askAlways where !skipped.contains(.always) && !skipped.contains(.location):
            return .always
        case .openSettings, .deviceLimited:
            let reason: SettingsReason = location == .deviceLimited ? .deviceLimited
                : whenInUse ? .whenInUse : .denied
            if !skipped.contains(.settings(reason)) { return .settings(reason) }
        default:
            break
        }
        if !notificationsAsked && !skipped.contains(.notifications) { return .notifications }
        if motionPending && !skipped.contains(.motion) { return .motion }
        return .done
    }

    /// «Шаг 2 из 4»: номер окна и сколько их всего; у пути через Настройки и
    /// у «всё готово» номера нет.
    static func number(of step: Step, motionRelevant: Bool) -> (index: Int, total: Int)? {
        let total = motionRelevant ? 4 : 3
        switch step {
        case .location: return (1, total)
        case .always: return (2, total)
        case .notifications: return (3, total)
        case .motion: return motionRelevant ? (4, total) : nil
        case .settings, .done: return nil
        }
    }
}

/// Слова системных окон и Настроек — на языке системы (iOS 26.2), а не
/// приложения: узбекского интерфейса у iOS нет, и человек с приложением на
/// узбекском увидит окно по-русски или по-английски. Проверять на устройстве
/// при каждом крупном выпуске iOS.
nonisolated struct SystemDialogWords: Equatable {
    let locationTitle: String
    let precise: String
    /// Кнопки окна 1 сверху вниз.
    let locationButtons: [String]
    /// Какую выбрать (индекс в `locationButtons`).
    let locationPick: Int
    let alwaysTitle: String
    /// Кнопки окна повышения сверху вниз.
    let alwaysButtons: [String]
    let alwaysPick: Int
    let notificationsTitle: String
    let motionTitle: String
    /// Кнопки уведомлений и движения слева направо.
    let pairButtons: [String]
    /// Путь в Настройках: «Настройки», «Геопозиция», «Всегда», «Точная геопозиция».
    let settingsApp: String
    let settingsLocation: String
    let settingsAlways: String
    let settingsPrecise: String
    let settingsPrivacyPath: String
    let settingsLocationServices: String
    /// Состояние переключателя: «вкл.».
    let on: String

    var whileUsing: String { locationButtons[locationPick] }
    var changeToAlways: String { alwaysButtons[alwaysPick] }

    /// `systemLanguage` — первый язык системы («ru-UZ», «en-US»…). Русский —
    /// для русского, английский — для остальных.
    static func forSystem(_ systemLanguage: String, app: String) -> SystemDialogWords {
        systemLanguage.lowercased().hasPrefix("ru") ? russian(app) : english(app)
    }

    static func russian(_ app: String) -> SystemDialogWords {
        SystemDialogWords(
            locationTitle: "Разрешить приложению «\(app)» использовать Вашу геопозицию?",
            precise: "Высокоточно: вкл.",
            locationButtons: ["Однократно", "При использовании приложения", "Запретить"],
            locationPick: 1,
            alwaysTitle: "Разрешить приложению «\(app)» также использовать Вашу геопозицию, даже когда Вы не работаете с ним?",
            alwaysButtons: ["Оставить «Только при использовании»", "Изменить на «Разрешать всегда»"],
            alwaysPick: 1,
            notificationsTitle: "Приложение «\(app)» запрашивает разрешение на отправку уведомлений",
            motionTitle: "Приложение «\(app)» запрашивает доступ к Вашим данным о движении и фитнесе.",
            pairButtons: ["Не разрешать", "Разрешить"],
            settingsApp: "Настройки",
            settingsLocation: "Геопозиция",
            settingsAlways: "Всегда",
            settingsPrecise: "Точная геопозиция",
            settingsPrivacyPath: "Конфиденциальность и безопасность → Службы геолокации",
            settingsLocationServices: "Службы геолокации",
            on: "вкл.")
    }

    static func english(_ app: String) -> SystemDialogWords {
        SystemDialogWords(
            locationTitle: "Allow “\(app)” to use your location?",
            precise: "Precise: On",
            locationButtons: ["Allow Once", "Allow While Using App", "Don’t Allow"],
            locationPick: 1,
            alwaysTitle: "Allow “\(app)” to also use your location even when you are not using the app?",
            alwaysButtons: ["Keep Only While Using", "Change to Always Allow"],
            alwaysPick: 1,
            notificationsTitle: "“\(app)” Would Like to Send You Notifications",
            motionTitle: "“\(app)” Would Like to Access Your Motion & Fitness Activity",
            pairButtons: ["Don’t Allow", "Allow"],
            settingsApp: "Settings",
            settingsLocation: "Location",
            settingsAlways: "Always",
            settingsPrecise: "Precise Location",
            settingsPrivacyPath: "Privacy & Security → Location Services",
            settingsLocationServices: "Location Services",
            on: "On")
    }
}
