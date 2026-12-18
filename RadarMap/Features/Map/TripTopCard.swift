//
//  TripTopCard.swift
//  RadarMap
//
//  Верх поездки — одна карточка r20 (docs/design_language.md, 4.2). Синяя
//  часть — манёвр: стрелка, «300 м» (38), инструкция (19, до двух строк),
//  ряд полос. Нейтральная часть в той же карточке — скорость 46 с «км/ч»,
//  знак ограничения, разделитель, монета и «302 м» до камеры (30). При
//  превышении часть со скоростью заливается красным с белыми цифрами — тем же
//  правилом с гистерезисом, что прибор в машине (TripScreenLayout.speedIsOver).
//  Без маршрута остаётся только нейтральная строка.
//
//  Карточка не прячет и не двигает ничего по ситуации: постоянное место у
//  скорости и камеры (принцип 7). Скорость, дистанции и камера меняются
//  каждый фикс — каждая часть своим листом (ARCHITECTURE.md, правило 13):
//  пересобирается лист, а не экран с картой.
//

import SwiftUI

struct TripTopCard: View {
    @Environment(AppEnvironment.self) private var env
    /// Карточка камеры внизу на экране — дистанцию сверху не повторяем.
    var alertCardShown = false
    /// Манёвр, ряд полос которого уже нарисован на схеме развязки.
    @State private var insetLanesFor: Double?

    var body: some View {
        let mode = MapMode.current(isTripActive: env.location.isTripActive, hasRoute: env.route.isActive)
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        VStack(spacing: 0) {
            // Синяя часть — только в навигации и только когда есть что сказать.
            ManeuverBannerGate(insetLanesFor: insetLanesFor)
            // Врезка сложной развязки на подъезде — полосой под манёвром.
            JunctionInsetSlot(onLanesShown: { insetLanesFor = $0 })
            // Скорость и камера одной строкой, а не влезают (SE, узбекский,
            // трёхзначная скорость, крупный шрифт) — камера второй строкой под
            // скоростью: цифра до камеры не режется никогда. Раскладка сама
            // меряет обе части по разу — без второй копии листов тика.
            TripSpeedRowLayout {
                TripSpeedBlock()
                Rectangle().fill(Theme.stroke)
                TripCameraBlock(mode: mode, alertCardShown: alertCardShown)
            }
        }
        // Сплошная, не стекло: под карточкой едет карта (аудит 11.10).
        .background(Theme.surface)
        .clipShape(shape)
        .overlay(shape.strokeBorder(Theme.edgeOverMap, lineWidth: 1))
    }
}

/// Строка скорости: [скорость | разделитель | камера] в ряд, если влезают,
/// иначе камера под скоростью через линию. Подвиды — ровно три в этом
/// порядке; камера без содержимого (не на подходе) — нулевой ширины, тогда и
/// разделителя нет. Скорость получает всю высоту ряда: красная заливка
/// превышения закрывает её целиком.
private struct TripSpeedRowLayout: Layout {
    private func measure(_ subviews: Subviews) -> (speed: CGSize, camera: CGSize) {
        (subviews[0].sizeThatFits(.unspecified), subviews[2].sizeThatFits(.unspecified))
    }

    private func fitsInRow(_ sizes: (speed: CGSize, camera: CGSize), width: CGFloat?) -> Bool {
        guard let width, sizes.camera.width > 0 else { return true }
        return sizes.speed.width + 1 + sizes.camera.width <= width
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let sizes = measure(subviews)
        let hasCamera = sizes.camera.width > 0
        if fitsInRow(sizes, width: proposal.width) {
            let width = sizes.speed.width + (hasCamera ? 1 + sizes.camera.width : 0)
            return CGSize(width: proposal.width ?? width, height: max(sizes.speed.height, sizes.camera.height))
        }
        return CGSize(width: proposal.width ?? max(sizes.speed.width, sizes.camera.width),
                      height: sizes.speed.height + 1 + sizes.camera.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let sizes = measure(subviews)
        let hasCamera = sizes.camera.width > 0
        if fitsInRow(sizes, width: bounds.width) {
            let height = bounds.height
            subviews[0].place(at: CGPoint(x: bounds.minX, y: bounds.minY), anchor: .topLeading,
                              proposal: ProposedViewSize(width: sizes.speed.width, height: height))
            let divider = CGPoint(x: bounds.minX + sizes.speed.width, y: bounds.midY)
            subviews[1].place(at: divider, anchor: .leading,
                              proposal: ProposedViewSize(width: hasCamera ? 1 : 0,
                                                         height: hasCamera ? Theme.controlSize : 0))
            subviews[2].place(at: CGPoint(x: divider.x + 1, y: bounds.midY), anchor: .leading,
                              proposal: ProposedViewSize(sizes.camera))
        } else {
            subviews[0].place(at: CGPoint(x: bounds.minX, y: bounds.minY), anchor: .topLeading,
                              proposal: ProposedViewSize(width: bounds.width, height: sizes.speed.height))
            let line = bounds.minY + sizes.speed.height
            subviews[1].place(at: CGPoint(x: bounds.minX, y: line), anchor: .topLeading,
                              proposal: ProposedViewSize(width: bounds.width, height: 1))
            subviews[2].place(at: CGPoint(x: bounds.minX, y: line + 1), anchor: .topLeading,
                              proposal: ProposedViewSize(width: bounds.width, height: sizes.camera.height))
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
    /// Заливка была на прошлом кадре — гистерезис (TripScreenLayout.speedIsOver).
    @State private var wasOver = false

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
        let over = TripScreenLayout.speedIsOver(speedKmh: location.speedKmh, line: env.speedLimits.overspeedLine,
                                                limitShown: limit, isOverspeeding: env.speedLimits.isOverspeeding,
                                                wasOver: wasOver, isSignalStale: stale)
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
                // Единица уступает первой: цифра скорости не сжимается.
                Text("км/ч")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(over ? Theme.onAccentFill : Theme.textSecondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                // Энергосбережение iOS: точность GPS снижена — янтарный глиф без
                // кольца и заливки (2.4); голос о камерах — как всегда.
                // Превышение — не только заливкой: треугольник читается и
                // при дейтеранопии, и на солнце («Кобальт», 5.4).
                if over {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .font(.dense(15, .semibold))
                        .foregroundStyle(Theme.onAccentFill)
                        .accessibilityHidden(true)
                }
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
                SpeedLimitSign(limit: limit, diameter: 46,
                               isAssumed: env.speedLimits.isCurrentLimitAssumed)
                    .transition(.scale.combined(with: .opacity))
            }
        }
        .padding(.horizontal, Theme.Space.inset)
        .padding(.vertical, Theme.Space.gap)
        // Вся высота, что дал ряд (TripSpeedRowLayout), — заливка без щели.
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .background { if over { Theme.dangerFill } }
        .onChange(of: over, initial: true) { _, now in if now != wasOver { wasOver = now } }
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
        if let limit {
            parts.append(String(format: String(localized: "Лимит %lld"), limit))
        } else if env.settings.speedLimitsEnabled {
            parts.append(String(localized: "Ограничение неизвестно"))
        }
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
    var alertCardShown = false

    var body: some View {
        let _ = Perf.event(Perf.Name.cameraChip)
        let location = env.location
        let camera = location.displayNearestCamera
        let distance = camera == nil ? nil : location.displayDistanceToNearest
        let shown = TripScreenLayout.showsTripCamera(mode: mode, distance: distance,
                                                     isAlerting: location.alertLevel >= 1,
                                                     isSignalStale: location.isSignalStale,
                                                     alertCardShown: alertCardShown)
        ZStack(alignment: .leading) {
            if shown {
                Group {
                    if location.isSignalStale {
                        stale(authorized: location.isAuthorized)
                    } else if let camera, let distance {
                        readout(camera: camera, distance: distance, location: location)
                    }
                }
                .padding(.horizontal, Theme.Space.inset)
                .padding(.vertical, Theme.Space.gap)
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
        let familiar = location.isQuietFamiliar(camera.id)
        // Отметка погасла стоя, без фикса, — значок перекрашивается и тогда.
        _ = env.cameras.liveLookRevision
        let now = Date()
        let side: CGFloat = 30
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
                .font(.denseNumeral(30, .bold))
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
