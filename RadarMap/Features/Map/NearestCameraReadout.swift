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
//  Правило цвета одно: красный — тот же факт, что окно тревоги и тактильный
//  сигнал (LocationService.isApproachingCamera: в радиусе, на скорости от
//  directionalMinSpeedKmh, с живым сигналом; поездка не нужна), плюс
//  позиция не грубая. Окно встаёт и у своей камеры (молчит только голос),
//  значит, и красное у неё есть. Без тревоги — облик типа и обычная цифра:
//  стоя у дома красный кружок рядом с «без голоса» спорил сам с собой
//  (снимок 08.12). Пороги и логика оповещения здесь не решаются — только
//  читаются.
//

import SwiftUI

struct NearestCameraReadout: View {
    @Environment(AppEnvironment.self) private var env

    /// Красить ли тревогой: идёт тревога (`approaching` —
    /// LocationService.isApproachingCamera), камера в радиусе оповещения и
    /// позиция не грубая (цифра от кэша при запуске на красный права не имеет).
    nonisolated static func isAlerting(distance: Double, radius: Double, positionCoarse: Bool,
                                       approaching: Bool) -> Bool {
        approaching && distance <= radius && !positionCoarse
    }

    var body: some View {
        let _ = Perf.event(Perf.Name.cameraChip)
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
        let alerting = Self.isAlerting(distance: distance, radius: radius,
                                       positionCoarse: location.isPositionCoarse,
                                       approaching: location.isApproachingCamera)
        // Отметка погасла стоя, без фикса, — значок перекрашивается и тогда.
        _ = env.cameras.liveLookRevision
        let now = Date()
        return HStack(spacing: Theme.Space.gap) {
            CameraCoinView(glyph: camera.kind.glyph,
                           fill: SpeedHUDView.proximityTint(distance, camera, radius: radius, alerting: alerting,
                                                            now: now),
                           ink: SpeedHUDView.proximityGlyph(distance, camera, radius: radius, alerting: alerting,
                                                            now: now),
                           rim: SpeedHUDView.proximityRim(distance, camera, radius: radius, alerting: alerting,
                                                          now: now),
                           side: 30, shadow: false)
            Text(Formatting.distance(distance))
                .font(.denseNumeral(19, .bold))
                .monospacedDigit()
                .lineLimit(1)
                .fixedSize()
                .foregroundStyle(alerting ? Theme.danger : Theme.textPrimary)
                .liveNumber()
            SpeedHUDView.caption(for: camera, location: location)
                .font(.dense(15, .semibold))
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
        HStack(spacing: Theme.Space.gap) {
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
        HStack(spacing: Theme.Space.tight) {
            Image(systemName: "checkmark.shield.fill")
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
            Text("Камер рядом нет")
                .font(.dense(15, .regular))
                .foregroundStyle(Theme.textSecondary)
        }
        .padding(.leading, Theme.Space.gap)
    }
}
