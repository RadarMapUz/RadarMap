//
//  ItogiPeriodHero.swift
//  RadarMap
//
//  Герой «Итогов» по каркасу 08.12: «Пробег» — километры крупно, «за рулём ·
//  поездки», под временем «из них в пробках ›», сравнение с обычной неделей,
//  график по дням с легендой точек и строка «Карта проездов». Касание
//  столбика выбирает день: число и подписи — про него, справа чип «Чт, 3 дек ×»
//  — единственный способ снять выбор.
//

import SwiftUI

struct ItogiPeriodHero<MapRow: View>: View {
    let period: StatsPeriod
    let distanceMeters: Double
    let movingDuration: TimeInterval
    let trips: Int
    /// «на 18 км больше обычного» / «неделя идёт»; nil — без строки.
    let comparison: String?
    /// Время в пробках окна; nil — строки нет.
    let jamSeconds: TimeInterval?
    var onJams: (() -> Void)? = nil
    let bars: [DayBar]
    let unit: ItogiBarUnit
    @Binding var selectedDay: Date?
    /// Первый день с поездкой: дни до него — пусто, не «—» (их не было).
    var firstDay: Date? = nil
    /// Факты выбранного дня: метры, время за рулём, поездки.
    let dayFacts: (Date) -> (meters: Double, moving: TimeInterval, trips: Int)
    @ViewBuilder var mapRow: MapRow

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            titleRow
            headline
                .padding(.top, 4)
            if !bars.isEmpty {
                ItogiBarsChart(bars: bars, unit: unit, selected: $selectedDay, firstDay: firstDay)
                    .padding(.top, 16)
            }
            mapRow
        }
        .padding(16)
        .statCard(padding: 0, radius: Theme.cornerMedium)
    }

    // MARK: - Заголовок и чип дня

    private var titleRow: some View {
        HStack(spacing: 8) {
            Text("Пробег")
                .font(.rounded(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 8)
            if let day = selectedDay {
                Button {
                    withMotion(Motion.standard) { selectedDay = nil }
                } label: {
                    HStack(spacing: 6) {
                        Text(Self.shortDay(day))
                        Image(systemName: "xmark")
                            .font(.rounded(12, .bold))
                    }
                    .font(.rounded(12, .semibold))
                    .foregroundStyle(Theme.onAccentFill)
                    .padding(.horizontal, 10)
                    .frame(minHeight: 28)
                    .background(Theme.accentFill, in: Capsule())
                    .tapTarget()
                }
                .buttonStyle(PressableStyle(.choice))
                .accessibilityLabel(Text(String(format: String(localized: "%@. Снять выбор дня"),
                                                Formatting.dayTitle(day))))
            }
        }
        .frame(minHeight: 28)
    }

    // MARK: - Число и время

    private var headline: some View {
        let facts = selectedDay.map(dayFacts)
        let meters = facts?.meters ?? distanceMeters
        let moving = facts?.moving ?? movingDuration
        let count = facts?.trips ?? trips
        let parts = Self.split(Formatting.distance(meters))
        return VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .firstTextBaseline, spacing: 4) {
                Text(parts.number)
                    .font(.numeral(38, .heavy))
                    .foregroundStyle(selectedDay == nil ? Theme.textPrimary : Theme.accent)
                    .contentTransition(.numericText())
                Text(parts.unit)
                    .font(.rounded(19, .semibold))
                    .foregroundStyle(Theme.textSecondary)
            }
            .motionAnimation(Motion.quick, value: meters)
            .accessibilityElement(children: .combine)
            factsLine(moving: moving, count: count)
            if selectedDay != nil {
                Text(totalLine)
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textTertiary)
            } else {
                jamsLink
                if let comparison {
                    Text(comparison)
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textTertiary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    /// «8 ч 30 мин за рулём · 14 поездок» — время жирнее: это второе
    /// главное число экрана. Узбекский может уйти во вторую строку — время не режем.
    private func factsLine(moving: TimeInterval, count: Int) -> some View {
        let rest = " " + String(localized: "за рулём") + " · \(count)\u{00A0}" + Formatting.tripsLabel(count)
        return (Text(Formatting.unbreakable(Formatting.duration(moving)))
                    .font(.rounded(15, .semibold)).foregroundStyle(Theme.textPrimary)
                + Text(rest).foregroundStyle(Theme.textSecondary))
            .font(.rounded(15))
            .fixedSize(horizontal: false, vertical: true)
    }

    /// «из 248 км за неделю» под днём — итог окна строкой.
    private var totalLine: String {
        let total = Formatting.distance(distanceMeters)
        return period == .month
            ? String(format: String(localized: "из %@ за месяц"), total)
            : String(format: String(localized: "из %@ за неделю"), total)
    }

    /// «из них 2 ч 10 мин в пробках ›» — вход в страницу пробок.
    @ViewBuilder private var jamsLink: some View {
        if let jamSeconds, jamSeconds >= AppConfig.jamMinPeriodSeconds, let onJams {
            Button(action: onJams) {
                HStack(spacing: 4) {
                    Text(String(format: String(localized: "из них %@ в пробках"),
                                Formatting.unbreakable(Formatting.duration(jamSeconds))))
                        .font(.rounded(12, .semibold))
                    Image(systemName: "chevron.right")
                        .font(.rounded(12, .bold))
                        .accessibilityHidden(true)
                }
                .foregroundStyle(Theme.accent)
                .frame(minHeight: Theme.controlSize)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .padding(.vertical, -10)
        }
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
