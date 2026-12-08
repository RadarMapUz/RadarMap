//
//  ItogiBarsChart.swift
//  RadarMap
//
//  Столбики периода «Итогов» — один график на день, неделю и месяц (план 169):
//  часы дня, дни недели, числа месяца. Тап по столбику выбирает его, повторный
//  тап снимает выбор; над выбранным — его значение. У месяца и часов столбики
//  уже пальца: там касание и протяжка по всей полосе берут ближайший столбик.
//  Над столбиками недели и часов — их километры, пунктир — средний день;
//  у месяца — число над максимумом и выбранным и линия максимума. Прошедший
//  день без поездок — «—» без столбика, будущий — пусто. Под графиком —
//  легенда только тех точек, что на нём есть (каркас 08.12: «на грани» —
//  полый красный кружок, жёлтого нет).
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

    private let barMax: CGFloat = 72

    private var peak: Double { max(bars.map(\.km).max() ?? 0, 0.1) }
    private var anySelected: Bool { unit == .hour ? scrubbedHour != nil : selected != nil }
    private var spacing: CGFloat {
        switch unit {
        case .weekday: return 8
        case .day:     return 3
        case .hour:    return 2
        }
    }

    private var average: Double? { Self.dailyAverage(bars, unit: unit, now: now) }
    private var labeled: Set<Int> {
        var set = Self.labeledColumns(bars, unit: unit)
        if let peak = Self.peakColumn(bars, unit: unit) { set.insert(peak) }
        return set
    }

    var body: some View {
        VStack(spacing: 6) {
            header
                .padding(.bottom, 2)
            HStack(alignment: .bottom, spacing: spacing) {
                ForEach(Array(bars.enumerated()), id: \.element.id) { index, bar in
                    column(bar, index: index)
                }
            }
            .frame(height: barMax + 22, alignment: .bottom)
            .overlay(alignment: .bottom) {
                if unit == .day, Self.peakColumn(bars, unit: unit) != nil {
                    peakLine
                        .padding(.bottom, barMax)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
            .overlay(alignment: .bottom) {
                if let average {
                    averageLine
                        .padding(.bottom, CGFloat(average / peak) * barMax)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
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
                .padding(.top, 6)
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

    @ViewBuilder private func column(_ bar: DayBar, index: Int) -> some View {
        let state = state(of: bar)
        let isSelected = unit == .hour
            ? scrubbedHour == bar.day
            : selected.map { Calendar.current.isDate($0, inSameDayAs: bar.day) } ?? false
        let showValue = bar.km > 0 && state != .future && (isSelected || labeled.contains(index))
        let showDash = state == .empty && unit == .weekday
        let content = VStack(spacing: 4) {
            Group {
                if showValue {
                    HStack(spacing: 3) {
                        if unit != .day { mark(bar) }
                        Text(Self.value(bar.km))
                            .font(ChartStyle.valueFont)
                            .foregroundStyle(isSelected ? Theme.textPrimary
                                             : (anySelected ? Theme.textTertiary : Theme.textSecondary))
                    }
                    .lineLimit(1)
                    .fixedSize()
                } else if showDash {
                    Text(verbatim: "—")
                        .font(ChartStyle.valueFont)
                        .foregroundStyle(Theme.textTertiary)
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
        let radius = unit == .weekday ? ChartStyle.barRadius : 2
        switch state {
        case .future, .empty:
            Color.clear.frame(height: 3)
        case .data:
            RoundedRectangle(cornerRadius: radius, style: .continuous)
                .fill(isSelected ? ChartStyle.selected
                      : (anySelected ? ChartStyle.barMuted : ChartStyle.bar))
                .frame(height: max(4, CGFloat(bar.km / peak) * barMax))
        }
    }

    /// Точка над столбиком: превышение у камеры — красная, «на грани» — полый
    /// красный кружок (штрафа нет, но это про камеру и скорость).
    @ViewBuilder private func mark(_ bar: DayBar) -> some View {
        if bar.overPasses > 0 {
            Circle().fill(ChartStyle.over)
                .frame(width: ChartStyle.markDiameter, height: ChartStyle.markDiameter)
        } else if bar.edgePasses > 0 {
            Circle().strokeBorder(ChartStyle.over, lineWidth: 1.2)
                .frame(width: ChartStyle.markDiameter + 1, height: ChartStyle.markDiameter + 1)
        } else {
            Color.clear.frame(width: 1, height: 1)
        }
    }

    // MARK: - Заголовок и средний день

    private var header: some View {
        HStack(spacing: 8) {
            Text(unit == .hour ? String(localized: "По часам, км") : String(localized: "Километры по дням"))
                .font(.rounded(12, .semibold))
                .foregroundStyle(Theme.textSecondary)
            Spacer(minLength: 8)
            if let average {
                HStack(spacing: 6) {
                    DashedRule()
                        .stroke(ChartStyle.reference,
                                style: StrokeStyle(lineWidth: 1.5, dash: ChartStyle.referenceDash))
                        .frame(width: 14, height: 2)
                    Text(String(localized: "в среднем \(Formatting.distance(average * 1000)) за день"))
                        .font(.rounded(12, .semibold))
                        .foregroundStyle(Theme.textTertiary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                }
            }
        }
        .accessibilityElement(children: .combine)
    }

    /// Линия максимума месяца — без подписи в поле графика: в конце месяца
    /// она наезжала на числа над столбиками. Величина — в легенде.
    private var peakLine: some View {
        Rectangle()
            .fill(ChartStyle.grid)
            .frame(height: 1)
    }

    /// Легенда точек — только тех, что есть на графике; у месяца — ещё линия.
    @ViewBuilder private var legend: some View {
        let over = bars.contains { $0.overPasses > 0 }
        let edge = bars.contains { $0.overPasses == 0 && $0.edgePasses > 0 }
        let peakShown = unit == .day && Self.peakColumn(bars, unit: unit) != nil
        if over || edge || peakShown {
            ChartLegend(items: [
                over ? ChartLegendItem.dot(ChartStyle.over, unit == .day ? String(localized: "штрафуемое превышение")
                                                                        : String(localized: "штрафуемое превышение у камеры")) : nil,
                edge ? ChartLegendItem.ring(ChartStyle.over, String(localized: "на грани: +2…5 км/ч, штрафа нет")) : nil,
                peakShown ? ChartLegendItem.dash(String(format: String(localized: "линия сверху — максимум месяца, %@"),
                                                        Formatting.distance(peak * 1000)),
                                                 color: ChartStyle.grid) : nil,
            ].compactMap { $0 })
        }
    }

    private var averageLine: some View {
        DashedRule()
            .stroke(ChartStyle.reference,
                    style: StrokeStyle(lineWidth: 1.5, dash: ChartStyle.referenceDash))
            .frame(height: 2)
    }

    /// Средний день — по прошедшим дням периода, пустые тоже в счёт. Меньше двух
    /// дней с поездками — не среднее, а сам день, и линии нет.
    nonisolated static func dailyAverage(_ bars: [DayBar], unit: ItogiBarUnit, now: Date,
                                         calendar: Calendar = .current) -> Double? {
        guard unit != .hour else { return nil }
        let today = calendar.startOfDay(for: now)
        let past = bars.filter { $0.day <= today }
        guard past.filter({ $0.km > 0 }).count >= 2 else { return nil }
        return past.reduce(0) { $0 + $1.km } / Double(past.count)
    }

    /// Чьи километры подписаны всегда: у недели — каждого дня с поездками, у часов —
    /// через один, чтобы соседние подписи не наезжали; у месяца — только выбранный.
    nonisolated static func labeledColumns(_ bars: [DayBar], unit: ItogiBarUnit) -> Set<Int> {
        var result = Set<Int>()
        switch unit {
        case .day:
            break
        case .weekday:
            for (index, bar) in bars.enumerated() where bar.km > 0 { result.insert(index) }
        case .hour:
            for (index, bar) in bars.enumerated() where bar.km > 0 && !result.contains(index - 1) {
                result.insert(index)
            }
        }
        return result
    }

    /// Месяц подписывает свой максимум — точку отсчёта для 31 столбика без чисел.
    nonisolated static func peakColumn(_ bars: [DayBar], unit: ItogiBarUnit) -> Int? {
        guard unit == .day else { return nil }
        guard let index = bars.indices.max(by: { bars[$0].km < bars[$1].km }), bars[index].km > 0 else { return nil }
        return index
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
                    Text(Self.weekday(bar.day))
                        .font(today ? .rounded(12, .heavy) : ChartStyle.axisFont)
                        .foregroundStyle(today ? Theme.textPrimary
                                         : (state(of: bar) == .future ? ChartStyle.future : ChartStyle.axisColor))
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
        Formatting.weekdaySymbols()[Calendar.current.component(.weekday, from: day) - 1]
    }
}

/// Горизонтальная линия по середине рамки — под пунктир.
private struct DashedRule: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.minX, y: rect.midY))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
        return path
    }
}
