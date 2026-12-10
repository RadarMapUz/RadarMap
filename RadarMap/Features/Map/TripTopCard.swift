//
//  TripTopCard.swift
//  RadarMap
//
//  Верх поездки — одна карточка r20 (docs/design_language.md, 4.2). Синяя
//  часть — манёвр: стрелка, «300 м» (38), инструкция (19, до двух строк),
//  ряд полос. Нейтральная часть в той же карточке — скорость 46 с «км/ч»,
//  знак ограничения, разделитель, монета и «302 м» до камеры (30). При
//  превышении часть со скоростью заливается красным с белыми цифрами — тем же
//  правилом, что прибор в машине (TripScreenLayout.speedIsOver). Без маршрута
//  остаётся только нейтральная строка.
//
//  Карточка не прячет и не двигает ничего по ситуации: постоянное место у
//  скорости и камеры (принцип 7). Скорость, дистанции и камера меняются
//  каждый фикс — каждая часть своим листом (ARCHITECTURE.md, правило 13):
//  пересобирается лист, а не экран с картой.
//

import SwiftUI

struct TripTopCard: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let mode = MapMode.current(isTripActive: env.location.isTripActive, hasRoute: env.route.isActive)
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        VStack(spacing: 0) {
            // Синяя часть — только в навигации и только когда есть что сказать.
            ManeuverBannerGate()
            // Не влезает на SE с трёхзначной скоростью и крупным шрифтом —
            // знак и дистанция ступенью меньше, ничего не сжимается и не режется.
            ViewThatFits(in: .horizontal) {
                TripSpeedRow(mode: mode, compact: false)
                TripSpeedRow(mode: mode, compact: true)
            }
        }
        // Сплошная, не стекло: под карточкой едет карта (аудит 11.10).
        .background(Theme.surface)
        .clipShape(shape)
        .overlay(shape.strokeBorder(Theme.edgeOverMap, lineWidth: 1))
    }
}

/// Нейтральная строка: скорость со знаком слева, камера справа от разделителя.
private struct TripSpeedRow: View {
    let mode: MapMode
    let compact: Bool

    var body: some View {
        HStack(spacing: 0) {
            TripSpeedBlock(compact: compact)
            TripCameraBlock(mode: mode, compact: compact)
            Spacer(minLength: 0)
        }
    }
}

/// Скорость 46 с «км/ч» и знак лимита — ОДИН облик на телефоне (верхняя
/// карточка поездки и прибор «похоже, едем» в покое) и тот же смысл в машине.
/// Превышение — красная заливка с белой цифрой (это штраф): не только цветом
/// цифры — красная цифра против графитовой днём и при протанопии ночью почти
/// не отличается, а заливка меняет светлоту всей части (PaletteTests).
struct TripSpeedBlock: View {
    @Environment(AppEnvironment.self) private var env
    /// Знак ступенью меньше — когда строка не влезает (TripTopCard).
    var compact = false

    /// Скорость и знак — только когда едем (поездка или «похоже, едем»).
    /// Стоя «0 км/ч» — не факт, а пустое место в самом заметном углу (5.7).
    nonisolated static func showsSpeed(isTripActive: Bool, isProbablyDriving: Bool) -> Bool {
        isTripActive || isProbablyDriving
    }

    var body: some View {
        let _ = Perf.event(Perf.Name.speedHUD)
        let location = env.location
        let stale = location.isSignalStale
        let limit = env.settings.speedLimitsEnabled ? env.speedLimits.currentLimit : nil
        let over = TripScreenLayout.speedIsOver(limitShown: limit, isOverspeeding: env.speedLimits.isOverspeeding,
                                                isSignalStale: stale)
        let ink = over ? Theme.onAccentFill : Theme.textPrimary
        HStack(spacing: Theme.Space.gap) {
            HStack(alignment: .firstTextBaseline, spacing: Theme.Space.tight) {
                // Нет фиксов — «—»: старая цифра выглядела бы живой. Почему —
                // говорит камера рядом («Нет сигнала GPS»).
                Text(verbatim: stale ? "—" : "\(Int(location.speedKmh.rounded()))")
                    .font(.denseNumeral(46, .bold))
                    .monospacedDigit()
                    .lineLimit(1)
                    .fixedSize()
                    .foregroundStyle(ink)
                    .liveNumber()
                Text("км/ч")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(over ? Theme.onAccentFill : Theme.textSecondary)
                    .fixedSize()
                // Энергосбережение iOS: точность GPS снижена — янтарный глиф без
                // кольца и заливки (2.4); голос о камерах — как всегда.
                if location.isLowPowerMode, !stale {
                    Image(systemName: "battery.25percent")
                        .font(.dense(15, .semibold))
                        .foregroundStyle(over ? Theme.onAccentFill : Theme.warning)
                        .accessibilityHidden(true)
                }
            }
            // Знак лимита дороги, по которой едем. Без фиксов знака нет:
            // лимит прошлой дороги рядом с «—» — догадка.
            if !stale, let limit {
                SpeedLimitSign(limit: limit, diameter: compact ? 38 : 46,
                               isAssumed: env.speedLimits.isCurrentLimitAssumed)
                    .transition(.scale.combined(with: .opacity))
            }
        }
        .padding(.horizontal, Theme.Space.inset)
        .padding(.vertical, Theme.Space.gap)
        .background { if over { Theme.dangerFill } }
        .motionAnimation(Motion.standard, value: limit)
        // VoiceOver: прибор — одна связная фраза, а не россыпь цифр.
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilitySummary(stale: stale, limit: limit, lowPower: location.isLowPowerMode))
    }

    /// «Скорость 47 км/ч. Лимит 60» — для VoiceOver.
    private func accessibilitySummary(stale: Bool, limit: Int?, lowPower: Bool) -> String {
        if stale { return String(localized: "Нет сигнала GPS") }
        var parts = [String(format: String(localized: "Скорость %lld км/ч"),
                            Int(env.location.speedKmh.rounded()))]
        if let limit { parts.append(String(format: String(localized: "Лимит %lld"), limit)) }
        if lowPower { parts.append(String(localized: "энергосбережение")) }
        return parts.joined(separator: ". ")
    }
}

/// Камера справа от скорости: монета и «302 м» (30), у своей камеры —
/// перечёркнутый динамик (голоса не будет). Когда видна — TripScreenLayout
/// .showsTripCamera; цвет — то же правило близости, что у чипа на стоянке
/// (NearestCameraReadout), логика оповещений здесь только читается.
private struct TripCameraBlock: View {
    @Environment(AppEnvironment.self) private var env
    let mode: MapMode
    let compact: Bool

    var body: some View {
        let _ = Perf.event(Perf.Name.cameraChip)
        let location = env.location
        let camera = location.displayNearestCamera
        let distance = camera == nil ? nil : location.displayDistanceToNearest
        let shown = TripScreenLayout.showsTripCamera(mode: mode, distance: distance,
                                                     isAlerting: location.alertLevel >= 1,
                                                     isSignalStale: location.isSignalStale)
        HStack(spacing: 0) {
            if shown {
                Rectangle()
                    .fill(Theme.stroke)
                    .frame(width: 1, height: Theme.controlSize)
                Group {
                    if location.isSignalStale {
                        stale(authorized: location.isAuthorized)
                    } else if let camera, let distance {
                        readout(camera: camera, distance: distance, location: location)
                    }
                }
                .padding(.horizontal, Theme.Space.inset)
                .transition(.opacity)
            }
        }
        .motionAnimation(Motion.standard, value: shown)
    }

    private func readout(camera: Camera, distance: Double, location: LocationService) -> some View {
        let radius = location.effectiveAlertRadius
        let alerting = NearestCameraReadout.isAlerting(distance: distance, radius: radius,
                                                       positionCoarse: location.isPositionCoarse,
                                                       approaching: location.isApproachingCamera)
        let familiar = location.familiarCameraIDs.contains(camera.id)
        // Отметка погасла стоя, без фикса, — значок перекрашивается и тогда.
        _ = env.cameras.liveLookRevision
        let now = Date()
        let side: CGFloat = compact ? 24 : 30
        return HStack(spacing: Theme.Space.gap) {
            CameraCoinView(glyph: camera.kind.glyph,
                           fill: SpeedHUDView.proximityTint(distance, camera, radius: radius, alerting: alerting,
                                                            now: now),
                           ink: SpeedHUDView.proximityGlyph(distance, camera, radius: radius, alerting: alerting,
                                                            now: now),
                           rim: SpeedHUDView.proximityRim(distance, camera, radius: radius, alerting: alerting,
                                                          now: now),
                           side: side)
            Text(Formatting.distance(distance))
                .font(.denseNumeral(compact ? 24 : 30, .bold))
                .monospacedDigit()
                .lineLimit(1)
                .fixedSize()
                .foregroundStyle(alerting ? Theme.danger : Theme.textPrimary)
                .liveNumber()
            if familiar {
                Image(systemName: "speaker.slash.fill")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: [camera.kind.displayName, Formatting.distance(distance),
                                            familiar ? String(localized: "без голоса") : nil]
            .compactMap { $0 }.joined(separator: ", ")))
    }

    /// Фиксов нет: показывать старое расстояние как живое — врать водителю.
    private func stale(authorized: Bool) -> some View {
        HStack(spacing: Theme.Space.gap) {
            Image(systemName: authorized ? Icon.noGPSSignal : Icon.noLocationAccess)
                .font(.dense(19, .semibold))
                .foregroundStyle(Theme.warning)
                .accessibilityHidden(true)
            (authorized ? Text("Нет сигнала GPS") : Text("Оповещений нет"))
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}
