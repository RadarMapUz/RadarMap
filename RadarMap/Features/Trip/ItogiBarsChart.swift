//
//  ItogiBarsChart.swift
//  RadarMap
//
//  Столбики периода «Итогов» — один график на день, неделю и месяц: часы
//  дня, дни недели, числа месяца (docs/design_language.md, 4.9). Столбики
//  графита, выбранный синий, над ним — его километры; прошедший день без
//  поездок — «—», будущий — пусто. Точка над столбиком — штрафуемое
//  превышение у камеры, полый кружок — «на грани»; легенда — только тех
//  точек, что есть на графике. Пунктира среднего и линии максимума нет:
//  графику 72 pt хватает самих столбиков. Та же кодировка — в виджете.
//

import SwiftUI

struct ItogiBarsChart: View {
    let bars: [DayBar]
    let unit: ItogiBarUnit
    @Binding var selected: Date?
    /// Первый день с поездкой: столбики раньше — пусто, без «—».
    var firstDay: Date? = nil
    var now = Date()

    /// Час под пальцем: у дня выбор не меняет итог, только показывает значение.
    @State private var scrubbedHour: Date?
    /// График в цветной шапке «Итогов»: белые столбики, жёлтые точки.
    @Environment(\.onBand) private var onBand

    private let barMax: CGFloat = 72

    private var peak: Double { max(bars.map(\.km).max() ?? 0, 0.1) }
    private var anySelected: Bool { unit == .hour ? scrubbedHour != nil : selected != nil }
    /// У недели между столбиками шаг сетки; у месяца и часов столбики уже
    /// пальца — зазор волосяной.
    private var spacing: CGFloat {
        unit == .weekday ? Theme.Space.gap : 0
    }

    var body: some View {
        VStack(spacing: Theme.Space.tight) {
            HStack(alignment: .bottom, spacing: spacing) {
                ForEach(bars) { bar in
                    column(bar)
                }
            }
            .frame(height: barMax + 18, alignment: .bottom)
            .overlay {
                if unit != .weekday {
                    GeometryReader { geo in
                        Color.clear
                            .contentShape(Rectangle())
                            .gesture(SpatialTapGesture().onEnded { value in
                                pick(at: value.location.x, width: geo.size.width, toggle: true)
                            })
                            // Протяжка — только вбок: вертикальное движение остаётся прокрутке.
                            .simultaneousGesture(DragGesture(minimumDistance: 8).onChanged { value in
                                guard abs(value.translation.width) > abs(value.translation.height) else { return }
                                pick(at: value.location.x, width: geo.size.width, toggle: false)
                            })
                    }
                }
            }
            axis
            legend
                .padding(.top, Theme.Space.tight)
        }
        .sensoryFeedback(.selection, trigger: selected)
        .sensoryFeedback(.selection, trigger: scrubbedHour)
        .onChange(of: bars) { scrubbedHour = nil }
    }

    // MARK: - Выбор по полосе

    private func pick(at x: CGFloat, width: CGFloat, toggle: Bool) {
        guard !bars.isEmpty, width > 0 else { return }
        let index = min(bars.count - 1, max(0, Int(x / width * CGFloat(bars.count))))
        let bar = bars[index]
        guard bar.trips > 0, state(of: bar) != .future else { return }
        if unit == .hour {
            withMotion(Motion.quick) {
                scrubbedHour = toggle && scrubbedHour == bar.day ? nil : bar.day
            }
            return
        }
        let same = selected.map { Calendar.current.isDate($0, inSameDayAs: bar.day) } ?? false
        guard !(same && !toggle) else { return }
        withMotion(Motion.quick) { selected = same ? nil : bar.day }
    }

    // MARK: - Столбик

    @ViewBuilder private func column(_ bar: DayBar) -> some View {
        let state = state(of: bar)
        let isSelected = unit == .hour
            ? scrubbedHour == bar.day
            : selected.map { Calendar.current.isDate($0, inSameDayAs: bar.day) } ?? false
        let content = VStack(spacing: Theme.Space.tight) {
            Group {
                if isSelected, bar.km > 0 {
                    Text(Self.value(bar.km))
                        .font(ChartStyle.valueFont)
                        .foregroundStyle(onBand ? Theme.onAccentFill : Theme.accent)
                        .lineLimit(1)
                        .fixedSize()
                } else if state == .empty, unit == .weekday {
                    Text(verbatim: "—")
                        .font(ChartStyle.valueFont)
                        .foregroundStyle(onBand ? Theme.Band.inkMuted : Theme.textTertiary)
                } else {
                    mark(bar)
                }
            }
            .frame(height: 14, alignment: .bottom)
            shape(bar, state: state, isSelected: isSelected)
        }
        .frame(maxWidth: .infinity)
        .contentShape(Rectangle())

        if unit == .day, bar.trips > 0, state != .future {
            // Касание берёт полоса; VoiceOver выбирает день действием.
            content
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text(label(bar)))
                .accessibilityAddTraits(isSelected ? [.isButton, .isSelected] : .isButton)
                .accessibilityAction {
                    withMotion(Motion.quick) { selected = isSelected ? nil : bar.day }
                }
        } else if unit == .weekday, bar.trips > 0, state != .future {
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
        if bar.km <= 0, let firstDay, bar.day < calendar.startOfDay(for: firstDay) { return .future }
        return bar.km > 0 ? .data : .empty
    }

    @ViewBuilder private func shape(_ bar: DayBar, state: BarState, isSelected: Bool) -> some View {
        switch state {
        case .future, .empty:
            Color.clear.frame(height: 3)
        case .data:
            // Узкие столбики месяца и часов — прямоугольники: радиус 8 у
            // столбика в 6 pt превратил бы его в каплю.
            Group {
                if unit == .weekday {
                    RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
                        .fill(fill(isSelected))
                } else {
                    // Волосяной зазор между соседями — сжатием, а не полем.
                    Rectangle()
                        .fill(fill(isSelected))
                        .scaleEffect(x: 0.7)
                }
            }
            .frame(height: max(4, CGFloat(bar.km / peak) * barMax))
        }
    }

    private func fill(_ isSelected: Bool) -> Color {
        if onBand {
            return isSelected ? Theme.onAccentFill : (anySelected ? Theme.Band.barMuted : Theme.Band.bar)
        }
        return isSelected ? ChartStyle.selected : (anySelected ? ChartStyle.barMuted : ChartStyle.bar)
    }

    private var overInk: Color { onBand ? Theme.Band.over : ChartStyle.over }

    /// Точка над столбиком: превышение у камеры — красная, «на грани» — полый
    /// красный кружок (штрафа нет, но это про камеру и скорость).
    @ViewBuilder private func mark(_ bar: DayBar) -> some View {
        if bar.overPasses > 0 {
            Circle().fill(overInk)
                .frame(width: ChartStyle.markDiameter, height: ChartStyle.markDiameter)
        } else if bar.edgePasses > 0 {
            Circle().strokeBorder(overInk, lineWidth: 1.2)
                .frame(width: ChartStyle.markDiameter + 1, height: ChartStyle.markDiameter + 1)
        } else {
            Color.clear.frame(width: 1, height: 1)
        }
    }

    /// Легенда — только тех точек, что есть на графике.
    @ViewBuilder private var legend: some View {
        let over = bars.contains { $0.overPasses > 0 }
        let edge = bars.contains { $0.overPasses == 0 && $0.edgePasses > 0 }
        if over || edge {
            ChartLegend(items: [
                over ? ChartLegendItem.dot(overInk, String(localized: "штрафуемое превышение у камеры")) : nil,
                edge ? ChartLegendItem.ring(overInk, String(localized: "на грани: +2…5 км/ч, штрафа нет")) : nil,
            ].compactMap { $0 })
        }
    }

    /// «24» и «3,6»: от десяти километров десятые — шум.
    nonisolated static func value(_ km: Double) -> String {
        let whole = km >= 10 || abs(km - km.rounded()) < 0.05
        return Formatting.decimal(km, digits: whole ? 0 : 1)
    }

    // MARK: - Ось

    @ViewBuilder private var axis: some View {
        switch unit {
        case .weekday:
            HStack(spacing: spacing) {
                ForEach(bars) { bar in
                    let today = Calendar.current.isDate(bar.day, inSameDayAs: now)
                    let chosen = selected.map { Calendar.current.isDate($0, inSameDayAs: bar.day) } ?? false
                    Text(Self.weekday(bar.day))
                        .font(today || chosen ? .ui(12, .bold) : ChartStyle.axisFont)
                        .foregroundStyle(axisInk(chosen: chosen, today: today, future: state(of: bar) == .future))
                        .frame(maxWidth: .infinity)
                }
            }
        case .day:
            HStack(spacing: spacing) {
                ForEach(Array(bars.enumerated()), id: \.element.id) { index, bar in
                    Text(index % 7 == 0 ? "\(Calendar.current.component(.day, from: bar.day))" : "")
                        .font(ChartStyle.axisFont)
                        .foregroundStyle(onBand ? Theme.Band.ink : ChartStyle.axisColor)
                        .fixedSize()
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        case .hour:
            HStack {
                ForEach(["00", "06", "12", "18", "24"], id: \.self) { hour in
                    Text(verbatim: hour)
                        .font(ChartStyle.axisFont)
                        .foregroundStyle(onBand ? Theme.Band.ink : ChartStyle.axisColor)
                    if hour != "24" { Spacer(minLength: 0) }
                }
            }
        }
    }

    private func axisInk(chosen: Bool, today: Bool, future: Bool) -> Color {
        if onBand {
            return chosen || today ? Theme.onAccentFill : (future ? Theme.Band.inkMuted : Theme.Band.ink)
        }
        return chosen ? Theme.accent : today ? Theme.textPrimary : (future ? ChartStyle.future : ChartStyle.axisColor)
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
        Formatting.weekdaySymbols()[Calendar.current.component(.weekday, from: day) - 1]
    }
}
