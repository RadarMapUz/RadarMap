//
//  SpeedHUDView.swift
//  RadarMap
//
//  Прибор скорости вне поездки (скорость 46 + знак лимита — TripSpeedBlock)
//  и общие правила облика ближайшей камеры — цвет значка по близости и
//  подпись под расстоянием.
//

import SwiftUI

struct SpeedHUDView: View {
    /// Прибор вне поездки, пока «похоже, едем» (MapMode.speedPlacement.top):
    /// та же часть скорости, что в верхней карточке поездки (TripSpeedBlock),
    /// своей панелью r20 — один облик прибора на всех местах.
    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        TripSpeedBlock()
            .background(Theme.surface)
            .clipShape(shape)
            .overlay(shape.strokeBorder(Theme.edgeOverMap, lineWidth: 1))
            .fixedSize()
    }

    /// Цвет значка по БЛИЗОСТИ. В зоне оповещения — облик тревоги
    /// (`alertTint`), на подходе — цвет типа (CameraEmblem: красная камера,
    /// графитовый ромб треноги), далеко — спокойный серый: яркий кружок при
    /// камере в десяти километрах читается как тревога, хотя ехать до неё
    /// двадцать минут. Форму (ромб у отметки водителей) держит глиф.
    /// Одно правило цвета на HUD и на чип камеры в навигации: камера не может
    /// быть «далёкой» в одном месте экрана и «тревожной» в другом.
    /// `alerting` — NearestCameraReadout.isAlerting: тревожный облик только
    /// у камеры, которая звучит; в радиусе без тревоги — облик типа.
    /// Свежая отметка водителей на подходе — янтарь (CameraEmblem, `now` — момент кадра).
    static func proximityGlyph(_ distance: Double, _ camera: Camera, radius: Double, alerting: Bool,
                               now: Date = Date()) -> Color {
        if alerting { return camera.kind.alertGlyphTint }
        guard distance <= radius * 3 else { return Theme.background }
        return CameraEmblemColors(camera.kind.glyph, alert: false, active: camera.isActiveLiveMark(now: now)).ink
    }

    static func proximityTint(_ distance: Double, _ camera: Camera, radius: Double, alerting: Bool,
                              now: Date = Date()) -> Color {
        if alerting { return camera.kind.alertTint }
        guard distance <= radius * 3 else { return Theme.textTertiary }
        return CameraEmblemColors(camera.kind.glyph, alert: false, active: camera.isActiveLiveMark(now: now)).fill
    }

    /// Кант: тёмный у янтаря свежей отметки на подходе, иначе белый (nil).
    static func proximityRim(_ distance: Double, _ camera: Camera, radius: Double, alerting: Bool,
                             now: Date = Date()) -> Color? {
        guard !alerting, distance <= radius * 3, camera.isActiveLiveMark(now: now) else { return nil }
        return CameraEmblemColors(camera.kind.glyph, alert: false, active: true).rim
    }

    /// Подпись под расстоянием. Когда позиция грубая (кэш при запуске, слабый
    /// сигнал в помещении), честно говорим об этом: иначе цифра выглядит живой.
    @ViewBuilder
    static func caption(for camera: Camera, location: LocationService) -> some View {
        if location.isPositionCoarse {
            Text("уточняем положение")
                .foregroundStyle(Theme.warning)
        } else if location.familiarCameraIDs.contains(camera.id) {
            // «Своя» камера: голоса о ней не будет — перечёркнутый динамик
            // и серое «без голоса» (docs/design_language.md, 4.1). Зелёная
            // галочка читалась как «всё в порядке», а не как «молчу».
            HStack(spacing: Theme.Space.tight) {
                Image(systemName: "speaker.slash.fill")
                    .accessibilityHidden(true)
                Text("без голоса")
            }
            .foregroundStyle(Theme.textSecondary)
        } else {
            // Без «по курсу» (4.2): водителю важно, что за камера, а не как
            // решил движок.
            Text(camera.kind.genitivePhrase)
                .foregroundStyle(Theme.textSecondary)
        }
    }
}
