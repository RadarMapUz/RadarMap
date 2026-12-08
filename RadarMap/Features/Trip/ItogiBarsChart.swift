//
//  ItogiBarsChart.swift
//  RadarMap
//
//  Столбики периода «Итогов» — один график на день, неделю и месяц (план 169):
//  часы дня, дни недели, числа месяца. Тап по столбику выбирает его, повторный
//  тап снимает выбор; над выбранным — его значение.
//

import SwiftUI

struct ItogiBarsChart: View {
    let bars: [DayBar]
    let unit: ItogiBarUnit
    @Binding var selected: Date?
    var now = Date()

    private let barMax: CGFloat = 64

    private var peak: Double { max(bars.map(\.km).max() ?? 0, 0.1) }
    private var selectable: Bool { unit != .hour }
    private var spacing: CGFloat {
        switch unit {
        case .weekday: return 8
        case .day:     return 3
        case .hour:    return 2
        }
    }

    var body: some View {
        VStack(spacing: 6) {
            HStack(alignment: .bottom, spacing: spacing) {
                ForEach(Array(bars.enumerated()), id: \.element.id) { index, bar in
                    column(bar, index: index)
                }
            }
            .frame(height: barMax + 22, alignment: .bottom)
            axis
        }
        .sensoryFeedback(.selection, trigger: selected)
    }

    // MARK: - Столбик

    @ViewBuilder private func column(_ bar: DayBar, index: Int) -> some View {
        let state = state(of: bar)
        let isSelected = selected.map { Calendar.current.isDate($0, inSameDayAs: bar.day) } ?? false
        let content = VStack(spacing: 4) {
            Group {
                if isSelected, bar.km > 0 {
                    Text(Formatting.decimal(bar.km))
                        .font(ChartStyle.valueFont)
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(1)
                        .fixedSize()
                } else {
                    mark(bar)
                }
            }
            .frame(height: 14, alignment: .bottom)
            shape(bar, state: state, isSelected: isSelected)
        }
        .frame(maxWidth: .infinity)
        .contentShape(Rectangle())

        if selectable, bar.trips > 0, state != .future {
            Button {
                withMotion(Motion.quick) { selected = isSelected ? nil : bar.day }
            } label: { content }
            .buttonStyle(PressableStyle(.choice))
            .accessibilityLabel(Text(label(bar)))
            .accessibilityAddTraits(isSelected ? [.isButton, .isSelected] : .isButton)
        } else {
            content
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text(label(bar)))
        }
    }

    private enum BarState { case data, empty, future }

    private func state(of bar: DayBar) -> BarState {
        let calendar = Calendar.current
        let future: Bool
        switch unit {
        case .hour: future = bar.day > now
        case .weekday, .day: future = bar.day > calendar.startOfDay(for: now)
        }
        if future { return .future }
        return bar.km > 0 ? .data : .empty
    }

    @ViewBuilder private func shape(_ bar: DayBar, state: BarState, isSelected: Bool) -> some View {
        let radius = unit == .weekday ? ChartStyle.barRadius : 2
        switch state {
        case .future:
            if unit == .weekday {
                RoundedRectangle(cornerRadius: 3, style: .continuous) // lint:allow ячейка графика мельче 28 pt
                    .strokeBorder(style: StrokeStyle(lineWidth: 1, dash: [3, 3]))
                    .foregroundStyle(ChartStyle.future)
                    .frame(height: 6)
            } else {
                Color.clear.frame(height: 3)
            }
        case .empty:
            RoundedRectangle(cornerRadius: 1.5, style: .continuous) // lint:allow ячейка графика мельче 28 pt
                .fill(ChartStyle.empty)
                .frame(height: 3)
        case .data:
            RoundedRectangle(cornerRadius: radius, style: .continuous)
                .fill(isSelected ? ChartStyle.selected
                      : (selected == nil ? ChartStyle.bar : ChartStyle.barMuted))
                .frame(height: max(4, CGFloat(bar.km / peak) * barMax))
        }
    }

    /// Точка над столбиком: превышение у камеры — красная, «на грани» — жёлтая.
    @ViewBuilder private func mark(_ bar: DayBar) -> some View {
        if bar.overPasses > 0 {
            Circle().fill(ChartStyle.over)
                .frame(width: ChartStyle.markDiameter, height: ChartStyle.markDiameter)
        } else if bar.edgePasses > 0 {
            Circle().fill(ChartStyle.edge)
                .frame(width: ChartStyle.markDiameter, height: ChartStyle.markDiameter)
        } else {
            Color.clear.frame(width: 1, height: 1)
        }
    }

    // MARK: - Ось

    @ViewBuilder private var axis: some View {
        switch unit {
        case .weekday:
            HStack(spacing: spacing) {
                ForEach(bars) { bar in
                    let today = Calendar.current.isDate(bar.day, inSameDayAs: now)
                    Text(Self.weekday(bar.day))
                        .font(ChartStyle.axisFont)
                        .foregroundStyle(today ? Theme.textPrimary : ChartStyle.axisColor)
                        .frame(maxWidth: .infinity)
                }
            }
        case .day:
            HStack(spacing: spacing) {
                ForEach(Array(bars.enumerated()), id: \.element.id) { index, bar in
                    Text(index % 7 == 0 ? "\(Calendar.current.component(.day, from: bar.day))" : "")
                        .font(ChartStyle.axisFont)
                        .foregroundStyle(ChartStyle.axisColor)
                        .fixedSize()
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        case .hour:
            HStack {
                ForEach(["00", "06", "12", "18", "24"], id: \.self) { hour in
                    Text(verbatim: hour)
                        .font(ChartStyle.axisFont)
                        .foregroundStyle(ChartStyle.axisColor)
                    if hour != "24" { Spacer(minLength: 0) }
                }
            }
        }
    }

    // MARK: - Подписи

    private func label(_ bar: DayBar) -> String {
        let when: String
        switch unit {
        case .hour: when = Formatting.clock(bar.day)
        case .weekday, .day: when = Formatting.dayTitle(bar.day)
        }
        guard bar.km > 0 else { return when + ", " + String(localized: "без поездок") }
        var text = when + ", " + Formatting.distance(bar.km * 1000)
        if bar.overPasses > 0 { text += ", " + ItogiWords.fines(bar.overPasses) }
        return text
    }

    static func weekday(_ day: Date) -> String {
        var calendar = Calendar.current
        calendar.locale = NumberFormat.locale
        return calendar.veryShortStandaloneWeekdaySymbols[calendar.component(.weekday, from: day) - 1]
    }
}
