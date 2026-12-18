//
//  PermissionsSettingsPage.swift
//  RadarMap
//
//  Разрешения одним списком: выданное — фактом, проблемное — оранжевым с
//  подписью, что без него не работает, и одна кнопка в Настройки iPhone.
//  Отказ в окне iOS не отменить из приложения; по возвращении статусы
//  обновляются сами.
//

import CoreMotion
import SwiftUI
import UIKit
import UserNotifications

struct PermissionsSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        let location = env.location
        let always = location.authorizationStatus == .authorizedAlways
        let locationOK = location.accessStep == .done
        let motionShown = MotionService.isAvailable
        let motionOK = env.motion.authorizationStatus == .authorized
        let allOK = SettingsValues.permissionsOK(env)
        Form {
            Section {
                row("location.fill", String(localized: "Геолокация"), locationValue, ok: locationOK,
                    caption: locationOK || always ? nil : String(localized: "без «Всегда» нет автостарта"))
                if location.isAuthorized {
                    row("scope", String(localized: "Точная геопозиция"),
                        location.hasFullAccuracy ? String(localized: "Включена") : String(localized: "Выключена"),
                        ok: location.hasFullAccuracy,
                        caption: location.hasFullAccuracy ? nil : String(localized: "камеры определяются неточно"))
                }
                row("bell.badge.fill", String(localized: "Уведомления"), notificationsValue, ok: notificationsOK,
                    caption: notificationsOK ? nil : String(localized: "без них нет уведомлений о камерах вне поездки"))
                if motionShown {
                    row("figure.walk.motion", String(localized: "Движение и фитнес"), motionValue, ok: motionOK,
                        caption: String(localized: "чтобы поездка начиналась сама"))
                }
            }
            .listRowBackground(Theme.surface)
            if !allOK {
                Section {
                    SecondaryButton(title: "Открыть настройки iPhone") { fix() }
                        .listRowBackground(Color.clear)
                        .listRowInsets(EdgeInsets())
                }
                .listRowBackground(Theme.surface)
            }
        }
        .settingsPage("Разрешения")
        .task { await refresh() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { Task { await refresh() } }
        }
    }

    /// Одна кнопка: сначала то, что iOS ещё может спросить окном, потом —
    /// Настройки iPhone (отказ в окне из приложения не отменить).
    private func fix() {
        let location = env.location
        // Отказ в геолокации окном не исправить — сразу в Настройки iPhone.
        if location.authorizationStatus == .denied || location.authorizationStatus == .restricted {
            SettingsLinks.openSystemSettings()
        } else if location.authorizationStatus == .notDetermined
            || (location.authorizationStatus == .authorizedWhenInUse && location.accessStep != .done) {
            location.takeAccessStep()
        } else if location.isAuthorized && !location.hasFullAccuracy {
            location.requestPreciseLocation()
        } else if env.notifications.authorizationStatus == .notDetermined {
            env.notifications.requestAuthorization()
        } else if MotionService.isAvailable, env.motion.authorizationStatus == .notDetermined {
            Task { await env.motion.requestAuthorizationResult() }
        } else {
            SettingsLinks.openSystemSettings()
        }
    }

    private func refresh() async {
        env.motion.refreshAuthorization()
        await env.notifications.refreshStatus()
    }

    private var notificationsOK: Bool {
        switch env.notifications.authorizationStatus {
        case .authorized, .provisional, .ephemeral: return true
        default: return false
        }
    }

    private var locationValue: String {
        switch env.location.authorizationStatus {
        case .authorizedAlways: return String(localized: "Всегда")
        case .authorizedWhenInUse: return String(localized: "При использовании")
        case .notDetermined: return String(localized: "Не спрашивали")
        default: return String(localized: "Выключено")
        }
    }

    private var notificationsValue: String {
        if notificationsOK { return String(localized: "Включены") }
        return env.notifications.authorizationStatus == .notDetermined
            ? String(localized: "Не спрашивали") : String(localized: "Выключены")
    }

    private var motionValue: String {
        switch env.motion.authorizationStatus {
        case .authorized: return String(localized: "Включено")
        case .notDetermined: return String(localized: "Не спрашивали")
        default: return String(localized: "Выключено")
        }
    }

    /// Выданное — строка-факт без шеврона; проблема — оранжевым с подписью,
    /// что без неё не работает.
    private func row(_ icon: String, _ title: String, _ value: String, ok: Bool, caption: String?) -> some View {
        RowContent(symbol: icon, tone: ok ? nil : Theme.attentionTone, title: title,
                   titleWeight: .regular, caption: caption, value: value, valueKind: .choice,
                   valueTint: ok ? nil : Theme.warning)
    }
}
