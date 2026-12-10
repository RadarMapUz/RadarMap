//
//  WeatherTodayViews.swift
//  RadarMap
//
//  Погода главного экрана: карточка «Ливень · 6° / до 14:00 · на дорогах вода»
//  до «Понятно», потом чип «6°» в строке камеры — одна погода за раз
//  (docs/design_language.md, 4.1). Значок — квадратная плитка: круг со
//  значком на этой карте — камера.
//

import SwiftUI

/// Значок погоды на квадратной плитке тона: холод — голубой, предупреждение —
/// янтарный, без явления — нейтральный.
struct WeatherGlyph: View {
    let symbol: String
    let tint: Color
    var size: CGFloat = 28

    var body: some View {
        Image(systemName: symbol)
            .symbolRenderingMode(.monochrome)
            .font(.uiFree(size * 0.5, .semibold))
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(Theme.weatherPlate(tint),
                        in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
            .accessibilityHidden(true)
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

/// «Ливень · 6°» / «до 14:00 · на дорогах вода» и «Понятно».
struct WeatherTodayCard: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let weather = env.weatherToday
        if weather.isEnabled, let window = weather.card {
            let now = Date()
            HStack(spacing: Theme.Space.inset) {
                WeatherGlyph(symbol: WeatherToday.symbol(window.hazard), tint: WeatherGlyph.tint(window.hazard),
                             size: 36)
                VStack(alignment: .leading, spacing: 0) {
                    Text(window.cardTitle(now: now, current: weather.reading?.temperature))
                        .font(.dense(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                    let detail = window.detail(now: now, generated: weather.generated ?? now)
                    if !detail.isEmpty {
                        Text(detail)
                            .font(.dense(15))
                            .foregroundStyle(Theme.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .combine)
                Button {
                    withMotion(.easeOut(duration: 0.2)) { weather.dismissCard() }
                } label: {
                    Text("Понятно")
                        .font(.dense(15, .semibold))
                        .foregroundStyle(Theme.accent)
                        .padding(.horizontal, Theme.Space.inset)
                        .frame(minHeight: Theme.controlSize)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle(.cancel))
            }
            .padding(.leading, Theme.Space.inset).padding(.trailing, Theme.Space.tight).padding(.vertical, Theme.Space.gap)
            .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
            .transition(.move(edge: .top).combined(with: .opacity))
        }
    }
}
