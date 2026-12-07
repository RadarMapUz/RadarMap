//
//  ItogiPeriodHero.swift
//  RadarMap
//
//  Итог периода — вариант А «Карта периода» (план 169, выбор 08.12): первым
//  пробег и время за рулём, под ними снимок карты маршрутов и столбики. Тап по
//  дню меняет число на дневное и подсвечивает маршруты этого дня на карте.
//

import SwiftUI

struct ItogiPeriodHero<MapContent: View>: View {
    let period: StatsPeriod
    let distanceMeters: Double
    let movingDuration: TimeInterval
    let trips: Int
    /// «на 18 км больше обычного» / «неделя идёт»; nil — без строки.
    let comparison: String?
    let bars: [DayBar]
    let unit: ItogiBarUnit
    @Binding var selectedDay: Date?
    /// Факты выбранного дня: метры, время за рулём, поездки.
    let dayFacts: (Date) -> (meters: Double, moving: TimeInterval, trips: Int)
    var onOpenDay: ((Date) -> Void)? = nil
    @ViewBuilder var map: MapContent

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            headline
            map
                .padding(.top, 16)
            if !bars.isEmpty {
                ItogiBarsChart(bars: bars, unit: unit, selected: $selectedDay)
                    .padding(.top, 16)
            }
            if let day = selectedDay, let onOpenDay {
                Divider().overlay(Theme.stroke).padding(.top, 12)
                Button { onOpenDay(day) } label: {
                    HStack {
                        Text("Открыть день")
                            .font(.rounded(15, .semibold))
                            .foregroundStyle(Theme.accent)
                        Spacer(minLength: 8)
                        Image(systemName: "chevron.right")
                            .font(.rounded(12, .semibold))
                            .foregroundStyle(Theme.textTertiary)
                    }
                    .frame(minHeight: Theme.controlSize)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle(.row))
            }
        }
        .padding(16)
        .statCard(padding: 0, radius: Theme.cornerMedium)
    }

    // MARK: - Число и время

    private var headline: some View {
        let facts = selectedDay.map(dayFacts)
        let meters = facts?.meters ?? distanceMeters
        let moving = facts?.moving ?? movingDuration
        let count = facts?.trips ?? trips
        let parts = Self.split(Formatting.distance(meters))
        return VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline, spacing: 4) {
                Text(parts.number)
                    .font(.numeral(38, .heavy))
                    .foregroundStyle(Theme.textPrimary)
                    .contentTransition(.numericText())
                Text(parts.unit)
                    .font(.rounded(19, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                Spacer(minLength: 8)
                if selectedDay != nil {
                    Button {
                        withMotion(Motion.standard) { selectedDay = nil }
                    } label: {
                        Text(period == .month ? String(localized: "Весь месяц") : String(localized: "Вся неделя"))
                            .font(.rounded(12, .semibold))
                            .foregroundStyle(Theme.accent)
                            .tapTarget()
                    }
                    .buttonStyle(PressableStyle())
                }
            }
            .motionAnimation(Motion.quick, value: meters)
            factsLine(moving: moving, count: count, day: selectedDay)
            if selectedDay == nil, let comparison {
                Text(comparison)
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textTertiary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .accessibilityElement(children: .combine)
    }

    /// «Чт, 3 дек · 1 ч 20 мин за рулём · 3 поездки» — время жирнее: это
    /// второе главное число экрана.
    private func factsLine(moving: TimeInterval, count: Int, day: Date?) -> some View {
        let prefix = day.map { Self.shortDay($0) + " · " } ?? ""
        let rest = " " + String(localized: "за рулём") + " · \(count)\u{00A0}" + Formatting.tripsLabel(count)
        return (Text(prefix).foregroundStyle(Theme.textSecondary)
                + Text(Formatting.unbreakable(Formatting.duration(moving)))
                    .font(.rounded(15, .semibold)).foregroundStyle(Theme.textPrimary)
                + Text(rest).foregroundStyle(Theme.textSecondary))
            .font(.rounded(15))
            .fixedSize(horizontal: false, vertical: true)
    }

    static func shortDay(_ day: Date) -> String {
        day.formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated)
            .locale(Formatting.numberLocale))
    }

    /// «252 км» → «252» и «км»: число крупно, единица тише.
    static func split(_ text: String) -> (number: String, unit: String) {
        guard let space = text.lastIndex(where: { $0 == "\u{00A0}" || $0 == " " }) else {
            return (text, "")
        }
        return (String(text[..<space]), String(text[text.index(after: space)...]))
    }
}
