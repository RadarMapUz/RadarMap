//
//  ItogiWeekChart.swift
//  RadarMap
//
//  Карточка выбранной недели (вариант Е, 07.12): итог одной фразой, семь дней
//  с километрами над столбиками, доля дороги домой и на работу. Вместо прежнего
//  графика с осью и линией среднего: при одном дне поездок «ср. 23,9 км»
//  совпадала с этим днём и читалась целью.
//
//  Тап по дню — день наверху и «Открыть день», как было у прежнего графика.
//

import SwiftUI

struct ItogiWeekChart: View {
    let bars: [DayBar]
    let rangeTitle: String
    let distanceMeters: Double
    let trips: Int
    let movingDuration: TimeInterval
    var comparison: ItogiWeekStrip.Comparison = .unknown
    var onOpenDay: ((Date) -> Void)? = nil
    /// Смахнули карточку: −1 — прошлая неделя, +1 — следующая.
    var onShift: ((Int) -> Void)? = nil
    var now = Date()

    @State private var selected: Date?

    private let barMax: CGFloat = 56

    private var peakKm: Double { max(bars.map(\.km).max() ?? 0, 1) }
    private var commuteKm: Double { bars.reduce(0) { $0 + $1.commuteKm } }
    private var totalKm: Double { bars.reduce(0) { $0 + $1.km } }
    private var selectedBar: DayBar? { bars.first { $0.day == selected } }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            header
            days
            if commuteKm > 0 { split }
            if let bar = selectedBar, let onOpenDay, bar.trips > 0 {
                Divider().overlay(Theme.stroke)
                Button { onOpenDay(bar.day) } label: {
                    HStack {
                        Text("Открыть день").font(.rounded(15, .semibold)).foregroundStyle(Theme.accent)
                        Spacer(minLength: 8)
                        Image(systemName: "chevron.right")
                            .font(.rounded(13, .semibold))
                            .foregroundStyle(Theme.textTertiary)
                    }
                    .frame(minHeight: Theme.controlSize)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle(.row))
            }
        }
        .contentShape(Rectangle())
        // Вбок — сменить неделю; вертикальное движение остаётся прокрутке листа.
        .simultaneousGesture(DragGesture(minimumDistance: 24).onEnded { value in
            let dx = value.translation.width
            guard let onShift, abs(dx) > 60, abs(dx) > abs(value.translation.height) * 1.5 else { return }
            onShift(dx < 0 ? 1 : -1)
        })
        .sensoryFeedback(.selection, trigger: selected)
        .onChange(of: bars) { selected = nil }
    }

    // MARK: - Итог

    private var header: some View {
        HStack(alignment: .top, spacing: 8) {
            VStack(alignment: .leading, spacing: 4) {
                Text(selectedBar.map { Formatting.dayTitle($0.day) } ?? rangeTitle)
                    .font(.rounded(12, .medium))
                    .foregroundStyle(Theme.textSecondary)
                (Text(Formatting.distance((selectedBar?.km ?? distanceMeters / 1000) * 1000))
                    .font(.numeral(24, .heavy))
                 + Text(verbatim: " ")
                 + Text(String(format: String(localized: "за %@"), tripsText(selectedBar?.trips ?? trips)))
                    .font(.rounded(24, .semibold)))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
                    .contentTransition(.opacity)
                if let line = subtitle {
                    Text(line)
                        .font(.rounded(15))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: 0)
            if selectedBar != nil {
                Button {
                    withMotion(Motion.standard) { selected = nil }
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.rounded(19))
                        .foregroundStyle(Theme.textTertiary)
                        .tapTarget()
                }
                .buttonStyle(PressableStyle(.cancel))
                .accessibilityLabel(Text("Сбросить выбор"))
            }
        }
        .accessibilityElement(children: .contain)
    }

    private var subtitle: String? {
        if let bar = selectedBar {
            return bar.overPasses > 0 ? ItogiWords.fines(bar.overPasses) : nil
        }
        let time = Formatting.duration(movingDuration) + " " + String(localized: "за рулём")
        guard let words = Self.comparisonText(comparison) else { return time }
        return time + " · " + words
    }

    /// «за 1 поездку / 2 поездки / 5 поездок» — винительный, не «за 1 поездка».
    private func tripsText(_ count: Int) -> String {
        let word: String
        switch PluralRu.form(count) {
        case .one:  word = String(localized: "поездку")
        case .few:  word = String(localized: "поездки")
        case .many: word = String(localized: "поездок")
        }
        return "\(count)\u{00A0}" + word
    }

    static func comparisonText(_ comparison: ItogiWeekStrip.Comparison) -> String? {
        switch comparison {
        case .ongoing: return String(localized: "неделя идёт")
        case .usual:   return String(localized: "как обычно")
        case .more(let meters):
            return String(format: String(localized: "на %@ больше обычного"), Formatting.distance(meters))
        case .less(let meters):
            return String(format: String(localized: "на %@ меньше обычного"), Formatting.distance(meters))
        case .unknown: return nil
        }
    }

    // MARK: - Дни

    private var days: some View {
        HStack(alignment: .bottom, spacing: 6) {
            ForEach(bars) { bar in
                dayColumn(bar)
            }
        }
        .frame(height: barMax + 36, alignment: .bottom)
    }

    private func dayColumn(_ bar: DayBar) -> some View {
        let calendar = Calendar.current
        let future = bar.day > calendar.startOfDay(for: now)
        let today = calendar.isDate(bar.day, inSameDayAs: now)
        let dim = selected == nil || selected == bar.day ? 1.0 : 0.35
        return Button {
            guard bar.trips > 0 else { return }
            withMotion(Motion.quick) { selected = selected == bar.day ? nil : bar.day }
        } label: {
            VStack(spacing: 4) {
                Text(bar.km > 0 ? (bar.hasOverspeed ? "▲" : "") + Self.km(bar.km) : " ")
                    .font(.numeral(12, .semibold).monospacedDigit())
                    .foregroundStyle(bar.hasOverspeed ? Theme.danger : Theme.textSecondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                stack(bar, future: future)
                Text(Self.weekday(bar.day))
                    .font(.rounded(12, today ? .bold : .regular))
                    .foregroundStyle(today ? Theme.accent : Theme.textTertiary)
            }
            .frame(maxWidth: .infinity)
            .opacity(dim)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.choice))
        .disabled(bar.trips == 0)
        .accessibilityLabel(Text(Formatting.dayTitle(bar.day) + ", "
                                 + (bar.km > 0 ? Formatting.distance(bar.km * 1000) : String(localized: "без поездок"))))
    }

    @ViewBuilder private func stack(_ bar: DayBar, future: Bool) -> some View {
        if future {
            RoundedRectangle(cornerRadius: 3, style: .continuous)
                .strokeBorder(style: StrokeStyle(lineWidth: 1, dash: [3, 3]))
                .foregroundStyle(Theme.textTertiary.opacity(0.5))
                .frame(height: 5)
        } else if bar.km <= 0 {
            RoundedRectangle(cornerRadius: 2, style: .continuous)
                .fill(Theme.stroke)
                .frame(height: 4)
        } else {
            let height = max(6, CGFloat(bar.km / peakKm) * barMax)
            let commuteShare = commuteKm > 0 ? min(1, bar.commuteKm / bar.km) : 1
            VStack(spacing: 0) {
                if commuteShare < 1 {
                    Rectangle()
                        .fill(LinearGradient(colors: [Theme.Stats.otherTop, Theme.Stats.other],
                                             startPoint: .top, endPoint: .bottom))
                        .frame(height: height * (1 - commuteShare))
                }
                if commuteShare > 0 {
                    Rectangle()
                        .fill(LinearGradient(colors: [Theme.Stats.commuteTop, Theme.Stats.commute],
                                             startPoint: .top, endPoint: .bottom))
                        .frame(height: height * commuteShare)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
        }
    }

    // MARK: - Дом и работа

    private var split: some View {
        let other = max(0, totalKm - commuteKm)
        return VStack(alignment: .leading, spacing: 8) {
            GeometryReader { proxy in
                HStack(spacing: 0) {
                    Rectangle().fill(Theme.Stats.commute)
                        .frame(width: proxy.size.width * CGFloat(commuteKm / max(totalKm, 0.001)))
                    Rectangle().fill(Theme.Stats.other)
                }
            }
            .frame(height: 6)
            .clipShape(Capsule())
            HStack(alignment: .firstTextBaseline) {
                legend(String(localized: "Дом и работа"), commuteKm, Theme.Stats.commute)
                Spacer(minLength: 8)
                if other >= 0.05 {
                    legend(String(localized: "Другие"), other, Theme.Stats.other)
                }
            }
        }
    }

    private func legend(_ title: String, _ km: Double, _ tint: Color) -> some View {
        HStack(spacing: 6) {
            Circle().fill(tint).frame(width: 8, height: 8)
            Text(title).font(.rounded(15)).foregroundStyle(Theme.textSecondary)
            Text(Formatting.distance(km * 1000))
                .font(.numeral(15, .semibold).monospacedDigit())
                .foregroundStyle(Theme.textPrimary)
        }
        .accessibilityElement(children: .combine)
    }

    // MARK: - Подписи

    private static func km(_ km: Double) -> String {
        Formatting.decimal(km)
    }

    private static func weekday(_ day: Date) -> String {
        var calendar = Calendar.current
        calendar.locale = NumberFormat.locale
        return calendar.veryShortStandaloneWeekdaySymbols[calendar.component(.weekday, from: day) - 1]
    }
}
