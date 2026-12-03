//
//  WeatherTodayViews.swift
//  RadarMap
//
//  Погода главного экрана (план 03.12, этап 3): чип у HUD — значок на цветной
//  плашке и «−2°» — и карточка одной строкой «Сегодня гололёд · до 10:00».
//  Сплошная поверхность с тенью у формы, без стекла: под ними живая карта.
//

import SwiftUI

/// Значок погоды на плашке тона: холод — голубой, предупреждение — янтарный,
/// без явления — нейтральный.
struct WeatherGlyph: View {
    let symbol: String
    let tint: Color
    var size: CGFloat = 28

    var body: some View {
        Image(systemName: symbol)
            .symbolRenderingMode(.monochrome)
            .font(.system(size: size * 0.5, weight: .semibold))
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(Theme.weatherPlate(tint), in: Circle())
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

    var body: some View {
        let weather = env.weatherToday
        if weather.isEnabled, weather.showsChip, let reading = weather.reading {
            let hazard = reading.main?.hazard
            let symbol = hazard.map(WeatherToday.symbol) ?? WeatherToday.symbol(code: reading.code,
                                                                               daylight: env.interfaceIsDaylight)
            let reopens = reading.main != nil && weather.card == nil && !weather.isTripActive
            Button {
                if reopens { withAnimation(.easeOut(duration: 0.2)) { weather.reopenCard() } }
            } label: {
                HStack(spacing: 6) {
                    WeatherGlyph(symbol: symbol, tint: WeatherGlyph.tint(hazard))
                    if let temperature = reading.temperature {
                        Text(WeatherToday.degrees(temperature))
                            .font(.dense(15, .semibold))
                            .monospacedDigit()
                            .foregroundStyle(Theme.textPrimary)
                    }
                }
                .padding(.leading, 8)
                .padding(.trailing, reading.temperature == nil ? 8 : 12)
                .frame(minHeight: Theme.controlSize)
                .liftedBackground(Theme.surface, in: Capsule())
                .overlay(Capsule().strokeBorder(Theme.edgePanel, lineWidth: 1))
                .contentShape(Capsule())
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

/// «Сегодня гололёд» / «до 10:00 · тормозной путь длиннее» и «Понятно».
struct WeatherTodayCard: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let weather = env.weatherToday
        if weather.isEnabled, let window = weather.card {
            let now = Date()
            HStack(spacing: 12) {
                WeatherGlyph(symbol: WeatherToday.symbol(window.hazard), tint: WeatherGlyph.tint(window.hazard),
                             size: 36)
                VStack(alignment: .leading, spacing: 2) {
                    Text(window.title(now: now))
                        .font(.dense(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                    let detail = window.detail(now: now, generated: weather.generated ?? now)
                    if !detail.isEmpty {
                        Text(detail)
                            .font(.dense(12))
                            .foregroundStyle(Theme.textSecondary)
                            .lineLimit(2)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .combine)
                Button {
                    withAnimation(.easeOut(duration: 0.2)) { weather.dismissCard() }
                } label: {
                    Text("Понятно")
                        .font(.dense(15, .semibold))
                        .foregroundStyle(Theme.accent)
                        .padding(.horizontal, 12)
                        .frame(minHeight: Theme.controlSize)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle(.cancel))
            }
            .padding(.leading, 10).padding(.trailing, 4).padding(.vertical, 6)
            .liftedBackground(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous)
                .strokeBorder(Theme.edgePanel, lineWidth: 1))
            .transition(.move(edge: .top).combined(with: .opacity))
        }
    }
}
