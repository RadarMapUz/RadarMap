//
//  ChartParts.swift
//  RadarMap
//
//  Детали графиков по ChartStyle: выноска выбора, легенда, подсказка, полоса прогресса.
//

import SwiftUI

/// Выноска над выбранной точкой: значение и подпись.
struct ChartCallout: View {
    let value: String
    let caption: String

    var body: some View {
        VStack(spacing: 1) {
            Text(value)
                .font(ChartStyle.valueFont)
                .foregroundStyle(Theme.textPrimary)
            Text(caption)
                .font(.rounded(12))
                .foregroundStyle(Theme.textTertiary)
        }
        .lineLimit(1)
        .fixedSize()
        .padding(.horizontal, 8).padding(.vertical, 5)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
            .stroke(Theme.stroke, lineWidth: 1))
    }
}

/// Образец и подпись одного пункта легенды.
struct ChartLegendItem: View, Identifiable {
    enum Swatch { case dot, ring, dash, band }

    let swatch: Swatch
    let color: Color
    let title: String

    var id: String { title }

    static func dot(_ color: Color, _ title: String) -> ChartLegendItem {
        ChartLegendItem(swatch: .dot, color: color, title: title)
    }
    static func ring(_ color: Color, _ title: String) -> ChartLegendItem {
        ChartLegendItem(swatch: .ring, color: color, title: title)
    }
    static func dash(_ title: String, color: Color = ChartStyle.reference) -> ChartLegendItem {
        ChartLegendItem(swatch: .dash, color: color, title: title)
    }
    static func band(_ title: String, color: Color = ChartStyle.band) -> ChartLegendItem {
        ChartLegendItem(swatch: .band, color: color, title: title)
    }

    var body: some View {
        HStack(spacing: 5) {
            sample
            Text(title)
                .font(.rounded(12))
                .foregroundStyle(Theme.textSecondary)
        }
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder private var sample: some View {
        switch swatch {
        case .dot:
            Circle().fill(color).frame(width: 8, height: 8)
        case .ring:
            Circle().strokeBorder(color, lineWidth: 2).frame(width: 8, height: 8)
        case .dash:
            Capsule().fill(color).frame(width: 12, height: ChartStyle.referenceStroke + 1)
        case .band:
            Capsule().fill(color).frame(width: 12, height: 8)
        }
    }
}

/// Легенда: строкой, а если не влезает — столбиком.
struct ChartLegend: View {
    let items: [ChartLegendItem]

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 14) {
                ForEach(items) { $0 }
                Spacer(minLength: 0)
            }
            VStack(alignment: .leading, spacing: 6) {
                ForEach(items) { $0 }
            }
        }
    }
}

/// Подсказка «коснитесь графика» для аксессуара `CardHeader`.
struct ChartHint: View {
    var body: some View {
        HStack(spacing: 4) {
            Image(systemName: "hand.tap.fill")
            Text("коснитесь графика")
        }
        .font(.rounded(12))
        .foregroundStyle(Theme.textTertiary)
    }
}

/// Полоса прогресса: 6 pt, капсула, дорожка `quietFill`.
struct MeterBar: View {
    let value: Double
    var tint: Color = Theme.accent

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(ChartStyle.band)
                Capsule().fill(tint)
                    .frame(width: geo.size.width * min(max(value, 0), 1))
            }
        }
        .frame(height: 6)
        .accessibilityElement()
        .accessibilityValue(Text(value, format: .percent.precision(.fractionLength(0))))
    }
}
