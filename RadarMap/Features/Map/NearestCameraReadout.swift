//
//  NearestCameraReadout.swift
//  RadarMap
//
//  «До камеры» — ОДИН облик на трёх местах (33H3, 28.10, выбор владельца):
//  чип на стоянке (IdleCameraChip), блок HUD в поездке (SpeedHUDView) и чип
//  под карточкой манёвра (NavigationHUD). До этого один и тот же факт был
//  нарисован трижды по-разному: стоя — чёрное число 17 pt в строку, в
//  поездке — число 23 pt, красное, с полосой, в навигации — SF Pro 17 в
//  строку и без полосы. Водитель видел три прибора там, где прибор один.
//
//  Правило цвета одно: красный = сейчас прозвучит или звучит. Камера в
//  радиусе оповещения, позиция живая (не грубый фикс), мы едем (поездка или
//  «похоже, едем») и камера не своя (у своей голоса нет). Иначе — облик типа
//  и обычная цифра, где бы чип ни стоял: красный кружок у дома рядом с
//  «без голоса» спорил сам с собой (снимок 08.12). Пороги и логика
//  оповещения здесь не решаются — только читаются (LocationService).
//

import SwiftUI

struct NearestCameraReadout: View {
    @Environment(AppEnvironment.self) private var env

    /// Может ли камера сейчас звучать: едем, и она не своя. Стоя без поездки
    /// голоса нет вообще, у своей камеры — тоже.
    nonisolated static func mayAlarm(tripActive: Bool, probablyDriving: Bool, familiar: Bool) -> Bool {
        (tripActive || probablyDriving) && !familiar
    }

    /// Красить ли тревогой: камера в радиусе оповещения, позиция не грубая
    /// (цифра от кэша при запуске на красный права не имеет) и камера может
    /// звучать (`mayAlarm`).
    nonisolated static func isAlerting(distance: Double, radius: Double, positionCoarse: Bool,
                                       mayAlarm: Bool) -> Bool {
        distance <= radius && !positionCoarse && mayAlarm
    }

    var body: some View {
        let location = env.location
        // Геолокацию ещё не спрашивали — «камер рядом нет» было бы неправдой.
        if location.isSignalStale || location.authorizationStatus == .notDetermined {
            stale(location)
        } else if let camera = location.displayNearestCamera,
                  let distance = location.displayDistanceToNearest {
            readout(camera: camera, distance: distance, location: location)
        } else {
            clear
        }
    }

    // MARK: - Камера

    /// Одна строка (каркасы 1, 2, 3): значок, «360 м» 19, подпись 15 и стрелка
    /// на камеру. Стрелка — и у чипа: стоя без неё не понять, где камера —
    /// впереди, сбоку или позади.
    private func readout(camera: Camera, distance: Double, location: LocationService) -> some View {
        let radius = location.effectiveAlertRadius
        let may = Self.mayAlarm(tripActive: location.isTripActive, probablyDriving: location.isProbablyDriving,
                                familiar: location.familiarCameraIDs.contains(camera.id))
        let alerting = Self.isAlerting(distance: distance, radius: radius,
                                       positionCoarse: location.isPositionCoarse, mayAlarm: may)
        return HStack(spacing: 8) {
            CameraCoinView(glyph: camera.kind.glyph,
                           fill: SpeedHUDView.proximityTint(distance, camera, radius: radius, alerting: alerting),
                           ink: SpeedHUDView.proximityGlyph(distance, camera, radius: radius, alerting: alerting),
                           side: 30, shadow: false)
            Text(Formatting.distance(distance))
                .font(.denseNumeral(19, .bold))
                .monospacedDigit()
                .lineLimit(1)
                .fixedSize()
                .foregroundStyle(alerting ? Theme.danger : Theme.textPrimary)
                .liveNumber()
            SpeedHUDView.caption(for: camera, location: location)
                .font(.dense(15, .medium))
                .lineLimit(1)
                .truncationMode(.tail)
            // Мёртвая зона: почти по курсу — строго вверх, без дрожи.
            if let rel = location.relativeBearingToNearest {
                let angle = CameraDirection.arrowAngle(relativeBearing: rel)
                Image(systemName: "arrow.up")
                    .font(.dense(15, .bold))
                    .foregroundStyle(alerting ? camera.kind.alertTint : Theme.textSecondary)
                    .rotationEffect(.degrees(angle))
                    .motionAnimation(.easeOut(duration: 0.3), value: Int(angle / 10))
                    .accessibilityHidden(true)
            }
        }
    }

    // MARK: - Нет сигнала

    private func stale(_ location: LocationService) -> some View {
        // Фиксов нет: показывать старое расстояние как живое — врать водителю.
        // Причину и кнопку уже показывает плашка над картой — здесь коротко.
        HStack(spacing: 8) {
            Image(systemName: location.isAuthorized ? Icon.noGPSSignal : Icon.noLocationAccess)
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.warning)
                .frame(width: 30, height: 30)
                .background(Theme.quietFill, in: Circle())
            (location.isAuthorized ? Text("Нет сигнала GPS") : Text("Оповещений нет"))
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
        }
    }

    // MARK: - Камер нет

    private var clear: some View {
        HStack(spacing: 6) {
            Image(systemName: "checkmark.shield.fill")
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
            Text("Камер рядом нет")
                .font(.dense(15, .medium))
                .foregroundStyle(Theme.textSecondary)
        }
        .padding(.leading, 7)
    }
}
