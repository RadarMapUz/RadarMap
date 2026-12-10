//
//  SpeedHUDView.swift
//  RadarMap
//
//  Прибор скорости (скорость 46 + знак лимита) и общие правила облика
//  ближайшей камеры — цвет значка по близости и подпись под расстоянием.
//

import SwiftUI

struct SpeedHUDView: View {
    @Environment(AppEnvironment.self) private var env
    /// Строка под манёвром в поездке (10.12): скорость 30 и знак 38 в высоту
    /// чипа камеры рядом; вне поездки — прибор 46.
    var compact = false

    /// Скорость и знак лимита — только когда едем (поездка или «похоже,
    /// едем»). Стоя «0 км/ч» — не факт, а пустое место в самом заметном углу
    /// экрана (5.7); остаётся ближайшая камера.
    nonisolated static func showsSpeed(isTripActive: Bool, isProbablyDriving: Bool) -> Bool {
        isTripActive || isProbablyDriving
    }

    /// Прибор скорости — ОДИН облик на всех местах (каркасы 2, 2б, 3): сверху
    /// вне поездки и компактно в строке под манёвром в поездке (10.12). Скорость 46 — главное число на
    /// ходу, рядом знак лимита 46. До этого их было три: 26/34 в HUD сверху,
    /// 24 в круге внизу и 23 у камеры — один факт тремя приборами.
    ///
    /// Превышение — красная заливка прибора с белой цифрой (это штраф): не
    /// только цветом цифры — красная цифра против графитовой днём и при
    /// протанопии ночью почти не отличается, а заливка меняет светлоту всей
    /// панели (PaletteTests). Пульс знака и виньетка по краям убраны: три
    /// красных сигнала одного факта читались тревогой сильнее камеры.
    var body: some View {
        let _ = Perf.event(Perf.Name.speedHUD)
        let location = env.location
        let stale = location.isSignalStale
        let over = !stale && env.speedLimits.isOverspeeding
        HStack(spacing: compact ? 8 : 10) {
            VStack(alignment: .leading, spacing: -4) {
                HStack(alignment: .firstTextBaseline, spacing: compact ? 3 : 4) {
                    // Нет фиксов — «—»: старая цифра выглядела бы живой.
                    Text(verbatim: stale ? "—" : "\(Int(location.speedKmh.rounded()))")
                        .font(.denseNumeral(compact ? 30 : 46, .bold))
                        .monospacedDigit()
                        .lineLimit(1)
                        .foregroundStyle(over ? Theme.onAccentFill : Theme.textPrimary)
                        .liveNumber()
                    Text("км/ч")
                        .font(.dense(compact ? 12 : 15, .semibold))
                        .foregroundStyle(over ? Theme.onAccentFill : Theme.textSecondary)
                        .lineLimit(1)
                }
                // Состояние — словом под скоростью, а не молнией 12 pt без слова.
                if stale {
                    Text("нет сигнала GPS")
                        .font(.dense(12, .semibold))
                        .foregroundStyle(Theme.warning)
                        .lineLimit(1)
                } else if location.isLowPowerMode {
                    // Энергосбережение iOS: точность GPS снижена (голос о камерах — как всегда).
                    Text("энергосбережение")
                        .font(.dense(12, .semibold))
                        .foregroundStyle(Theme.warning)
                        .lineLimit(1)
                }
            }
            .fixedSize()
            // Знак лимита дороги, по которой едем (данные OSM с нашего сервера).
            // Без фиксов знака нет: лимит прошлой дороги рядом с «—» — догадка.
            if !stale, env.settings.speedLimitsEnabled, let limit = env.speedLimits.currentLimit {
                SpeedLimitSign(limit: limit, diameter: compact ? 38 : 46,
                               isAssumed: env.speedLimits.isCurrentLimitAssumed)
                    .transition(.scale.combined(with: .opacity))
            }
        }
        .padding(.leading, compact ? 12 : 14)
        .padding(.trailing, compact ? 4 : 8)
        .padding(.vertical, compact ? 3 : 0)
        .frame(minHeight: compact ? Theme.controlSize : 62)
        // Сплошная, не стекло: под прибором едет карта (см. SolidPanel).
        .liftedBackground(over ? AnyShapeStyle(Theme.dangerFill) : AnyShapeStyle(Theme.surface),
                          in: RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous)
            .strokeBorder(Theme.edgePanel, lineWidth: 1))
        .fixedSize()
        .motionAnimation(Motion.standard, value: env.speedLimits.currentLimit)
        // VoiceOver: прибор — одна связная фраза, а не россыпь цифр.
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilitySummary)
    }

    /// «Скорость 47 км/ч. Лимит 60» — для VoiceOver.
    private var accessibilitySummary: String {
        if env.location.isSignalStale { return String(localized: "Нет сигнала GPS") }
        var parts = [String(format: String(localized: "Скорость %lld км/ч"),
                            Int(env.location.speedKmh.rounded()))]
        if env.settings.speedLimitsEnabled, let limit = env.speedLimits.currentLimit {
            parts.append(String(format: String(localized: "Лимит %lld"), limit))
        }
        return parts.joined(separator: ". ")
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
            // «Своя» камера: голоса о ней не будет, и человек должен видеть
            // почему — иначе тишина читается как поломка. Коротко и с
            // галочкой: «своя камера — без голоса» на ширине HUD обрезалось
            // до «без голо…», то есть ровно до непонятного.
            HStack(spacing: 3) {
                Image(systemName: "checkmark")
                    .fontWeight(.bold)
                Text("без голоса")
            }
            .foregroundStyle(Theme.success)
        } else if location.isDirectionalFilteringActive {
            Text(String(format: String(localized: "%@ по курсу"), camera.kind.genitivePhrase))
                .foregroundStyle(Theme.textSecondary)
        } else {
            Text(camera.kind.genitivePhrase)
                .foregroundStyle(Theme.textSecondary)
        }
    }
}
