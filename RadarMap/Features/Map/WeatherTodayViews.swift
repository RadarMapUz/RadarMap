//
//  WeatherTodayViews.swift
//  RadarMap
//
//  Погода главного экрана: карточка «Ливень · 6° / до 14:00 · на дорогах вода»
//  до «Понятно», потом чип «6°» в строке камеры — одна погода за раз
//  (docs/design_language.md, 4.1). Значок — квадратная плитка: круг со
//  значком на этой карте — камера. Рисунок значка — из набора (WeatherIconArt).
//

import SwiftUI

/// Значок погоды на квадратной плитке тона: холод — голубой, предупреждение —
/// янтарный, без явления — нейтральный.
struct WeatherGlyph: View {
    let symbol: String
    let tint: Color
    var size: CGFloat = 28
    /// Живой значок (`WeatherMotion`): несколько секунд после появления снег
    /// падает, дождь идёт, солнце поворачивается, потом значок встаёт.
    var live = false

    @State private var playing = false

    var body: some View {
        let motion = WeatherMotion(symbol: symbol)
        let shape = RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
        ZStack {
            if playing, let falling = motion.falling {
                TimelineView(.animation(minimumInterval: 1.0 / 30)) { context in
                    Canvas { canvas, area in
                        falling.draw(in: &canvas, size: area,
                                     time: context.date.timeIntervalSinceReferenceDate, color: tint)
                    }
                }
                .transition(.opacity)
            }
            let shown = playing ? motion.liveSymbol : symbol
            Group {
                if WeatherIconArt.isWeather(shown) {
                    WeatherIconView(name: shown, tint: tint, side: size * 0.56)
                } else {
                    Image(systemName: shown)
                        .symbolRenderingMode(.monochrome)
                        .font(.uiFree(size * 0.5, .semibold))
                        .foregroundStyle(tint)
                }
            }
            .id(shown)
            .transition(.opacity)
            .offset(y: playing && motion.falling != nil ? -size * 0.14 : 0)
            .modifier(WeatherSymbolMotion(effect: motion.effect, active: playing))
        }
        .frame(width: size, height: size)
        .background(Theme.weatherPlate(tint), in: shape)
        .clipShape(shape)
        .accessibilityHidden(true)
        .task(id: live ? symbol : nil) { await play() }
    }

    private func play() async {
        guard live, !Motion.isReduced, WeatherMotion(symbol: symbol).isLive else {
            playing = false
            return
        }
        withMotion(Motion.standard) { playing = true }
        try? await Task.sleep(for: AppConfig.weatherGlyphLiveDuration)
        withMotion(Motion.standard) { playing = false }
    }

    static func tint(_ hazard: WeatherToday.Hazard?) -> Color {
        guard let hazard else { return Theme.textSecondary }
        switch WeatherToday.tone(hazard) {
        case .cold:    return Theme.weatherCold
        case .warning: return Theme.warning
        }
    }
}

struct WeatherTodayChip: View {
    @Environment(AppEnvironment.self) private var env
    /// Карточка погоды на экране — чипа нет: градусы несёт она.
    var cardShown = false

    var body: some View {
        let weather = env.weatherToday
        if !cardShown, weather.isEnabled, weather.showsChip, let reading = weather.reading {
            let hazard = reading.main?.hazard
            let symbol = hazard.map(WeatherToday.symbol) ?? WeatherToday.symbol(code: reading.code,
                                                                               daylight: env.interfaceIsDaylight)
            let reopens = reading.main != nil && weather.card == nil && !weather.isTripActive
            Button {
                if reopens { withMotion(.easeOut(duration: 0.2)) { weather.reopenCard() } }
            } label: {
                HStack(spacing: Theme.Space.gap) {
                    WeatherGlyph(symbol: symbol, tint: WeatherGlyph.tint(hazard))
                    if let temperature = reading.temperature {
                        Text(WeatherToday.degrees(temperature))
                            .font(.dense(15, .semibold))
                            .monospacedDigit()
                            .foregroundStyle(Theme.textPrimary)
                    }
                }
                // Справка высотой 36, вровень с чипом камеры; когда чип
                // открывает карточку, мишень 44 — шире рамки, не выше вида.
                .mapChip(glyph: true, trailing: reading.temperature == nil ? Theme.Space.gap : Theme.Space.inset)
                .contentShape(Rectangle().inset(by: -(Theme.controlSize - 36) / 2))
            }
            .buttonStyle(PressableStyle())
            .allowsHitTesting(reopens)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Self.label(reading))
            .transition(.opacity)
        }
    }

    private static func label(_ reading: WeatherToday.Reading) -> String {
        let parts = [reading.temperature.map { WeatherToday.degrees($0) },
                     reading.main.map { $0.title(now: Date()) }].compactMap { $0 }
        return String(format: String(localized: "Погода: %@"), parts.joined(separator: ", "))
    }
}

/// «Ливень · 6°» / «до 14:00 · на дорогах вода» и крестик «Понятно» — одна
/// строка справки (MapInfoCard): подпись не переносится, кнопка словом не
/// отнимает у неё ширину.
struct WeatherTodayCard: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let weather = env.weatherToday
        if weather.isEnabled, let window = weather.card {
            let now = Date()
            MapInfoCard(closeLabel: "Понятно",
                        onClose: { withMotion(.easeOut(duration: 0.2)) { weather.dismissCard() } }) {
                WeatherGlyph(symbol: WeatherToday.symbol(window.hazard), tint: WeatherGlyph.tint(window.hazard),
                             size: MapInfoGlyph.side, live: !weather.isTripActive)
            } texts: {
                MapInfoText(title: window.cardTitle(now: now, current: weather.reading?.temperature),
                            details: window.detailVariants(now: now, generated: weather.generated ?? now))
            }
            .transition(.move(edge: .top).combined(with: .opacity))
        }
    }
}

private struct WeatherSymbolMotion: ViewModifier {
    let effect: WeatherMotion.Effect
    let active: Bool

    @ViewBuilder
    func body(content: Content) -> some View {
        if active, effect != .none {
            TimelineView(.animation) { context in
                let time = context.date.timeIntervalSinceReferenceDate
                switch effect {
                case .none:    content
                case .rotate:  content.rotationEffect(.degrees(time * 36))
                case .breathe: content.scaleEffect(1 + 0.07 * sin(time * 3))
                case .wiggle:  content.offset(x: 1.2 * sin(time * 5))
                }
            }
        } else {
            content
        }
    }
}

extension WeatherMotion.Falling {
    /// Снежинки, капли или дождь с вспышкой — в нижней части плитки, под облаком.
    func draw(in canvas: inout GraphicsContext, size: CGSize, time: TimeInterval, color: Color) {
        let top = size.height * 0.5
        let span = size.height - top + 2
        for drop in WeatherMotion.drops(for: self) {
            let progress = (time * drop.speed + drop.phase).truncatingRemainder(dividingBy: 1)
            let y = top + progress * span
            let fade = 1 - progress * 0.7
            switch self {
            case .snow:
                let x = size.width * drop.x + sin(time * 2 + drop.phase * 6) * 1.5
                canvas.fill(Path(ellipseIn: CGRect(x: x - 1.3, y: y - 1.3, width: 2.6, height: 2.6)),
                            with: .color(color.opacity(fade)))
            case .rain, .storm:
                let x = size.width * drop.x - progress * 2
                var streak = Path()
                streak.move(to: CGPoint(x: x, y: y))
                streak.addLine(to: CGPoint(x: x - 1, y: y + 4))
                canvas.stroke(streak, with: .color(color.opacity(fade)),
                              style: StrokeStyle(lineWidth: 1.4, lineCap: .round))
            }
        }
        if self == .storm, WeatherMotion.isFlash(time: time) {
            canvas.fill(Path(CGRect(origin: .zero, size: size)), with: .color(color.opacity(0.35)))
        }
    }
}
