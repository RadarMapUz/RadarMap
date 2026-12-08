//
//  ItogiCalendarPage.swift
//  RadarMap
//
//  Один календарь поездок (каркас 08.12, окно 9): вход — синяя дата в шапке
//  «Итогов», страница стека. Клетка — дата, километры под ней и точка:
//  красная — штрафуемое превышение у камеры, полый красный кружок — «на
//  грани»; рамка — сегодня. Сумма месяца в заголовке равна сумме клеток.
//  Тап по дню с поездками выбирает его на главном листе.
//

import SwiftUI

struct ItogiCalendarPage: View {
    let days: [TripDay]
    let onPick: (Date) -> Void

    @State private var months: [ItogiCalendar.Month] = []

    private let columns = Array(repeating: GridItem(.flexible(), spacing: 4), count: 7)

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 24) {
                ForEach(months) { month in
                    monthView(month)
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 16)
        }
        .defaultScrollAnchor(.bottom)
        .safeAreaInset(edge: .top, spacing: 0) { weekdays }
        .safeAreaInset(edge: .bottom, spacing: 0) { legend }
        .background(Theme.background)
        .navigationTitle("Календарь")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: days) {
            months = ItogiCalendar.months(days: days, now: Date())
        }
    }

    /// Подписи дней — с понедельника, как сетка (ItogiCalendar.months).
    private var weekdays: some View {
        let symbols = Formatting.weekdaySymbols()
        let ordered = Array(symbols[1...]) + [symbols[0]]
        return LazyVGrid(columns: columns, spacing: 0) {
            ForEach(Array(ordered.enumerated()), id: \.offset) { _, symbol in
                Text(symbol)
                    .font(.rounded(12, .semibold))
                    .foregroundStyle(Theme.textTertiary)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(Theme.background)
        .accessibilityHidden(true)
    }

    private func monthView(_ month: ItogiCalendar.Month) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text(month.start.formatted(.dateTime.month(.wide).year().locale(NumberFormat.locale)))
                    .font(.rounded(19, .bold))
                    .foregroundStyle(Theme.textPrimary)
                Spacer(minLength: 8)
                if month.km > 0 {
                    Text(Formatting.distance(month.km * 1000))
                        .font(.rounded(15, .semibold).monospacedDigit())
                        .foregroundStyle(Theme.textSecondary)
                }
            }
            .padding(.horizontal, 6)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
            LazyVGrid(columns: columns, spacing: 4) {
                ForEach(0..<month.leading, id: \.self) { _ in Color.clear.frame(height: 1) }
                ForEach(month.cells) { cell in
                    dayCell(cell)
                }
            }
        }
    }

    private func dayCell(_ cell: ItogiCalendar.Cell) -> some View {
        let isToday = Calendar.current.isDateInToday(cell.day)
        let driven = cell.km > 0
        let shape = RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
        return Button {
            onPick(cell.day)
        } label: {
            VStack(spacing: 2) {
                Text("\(Calendar.current.component(.day, from: cell.day))")
                    .font(.rounded(15, isToday ? .bold : .medium))
                    .foregroundStyle(cell.isFuture ? Theme.textTertiary : Theme.textPrimary)
                Text(kmText(cell))
                    .font(.numeral(12, .semibold).monospacedDigit())
                    .foregroundStyle(driven ? Theme.textSecondary : Theme.textTertiary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                mark(cell)
                    .frame(height: 6)
            }
            .frame(maxWidth: .infinity, minHeight: 56)
            .overlay {
                if isToday { shape.strokeBorder(Theme.textSecondary, lineWidth: 1) }
            }
            .contentShape(shape)
        }
        .buttonStyle(PressableStyle(.choice))
        .disabled(!driven)
        .accessibilityLabel(Text(accessibility(cell)))
    }

    /// Км под датой; прошедший день без поездок — «—», будущий — пусто.
    private func kmText(_ cell: ItogiCalendar.Cell) -> String {
        if cell.isFuture { return " " }
        guard cell.km > 0 else { return "—" }
        return ItogiBarsChart.value(cell.km)
    }

    @ViewBuilder private func mark(_ cell: ItogiCalendar.Cell) -> some View {
        let side = ChartStyle.markDiameter + 1
        if cell.over {
            Circle().fill(ChartStyle.over).frame(width: side, height: side)
        } else if cell.edge {
            Circle().strokeBorder(ChartStyle.over, lineWidth: 1.2).frame(width: side, height: side)
        } else {
            Color.clear.frame(width: 1, height: 1)
        }
    }

    private func accessibility(_ cell: ItogiCalendar.Cell) -> String {
        var text = Formatting.dayTitle(cell.day)
        guard cell.km > 0 else { return text + ", " + String(localized: "без поездок") }
        text += ", " + Formatting.distance(cell.km * 1000)
        if cell.over { text += ", " + String(localized: "штрафуемое превышение") }
        else if cell.edge { text += ", " + String(localized: "на грани") }
        return text
    }

    private var legend: some View {
        HStack(spacing: 14) {
            Text("под датой — км")
                .font(.rounded(12, .medium))
                .foregroundStyle(Theme.textSecondary)
            ChartLegendItem.dot(ChartStyle.over, String(localized: "превышение"))
            ChartLegendItem.ring(ChartStyle.over, String(localized: "на грани"))
        }
        .lineLimit(1)
        .minimumScaleFactor(0.8)
        .frame(maxWidth: .infinity)
        .padding(.vertical, 10)
        .background(Theme.background)
    }
}
