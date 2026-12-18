//
//  ItogiPeriodHero.swift
//  RadarMap
//
//  Герой «Итогов» (docs/design_language.md, 4.9): «Пробег», километры 46,
//  «за рулём · поездки», вердикт у камер одной строкой, график по дням и
//  строка «Карта проездов». Касание столбика выбирает день: число и подписи —
//  про него, справа чип «Чт, 3 дек ×» — единственный способ снять выбор.
//

import SwiftUI

struct ItogiPeriodHero<MapRow: View>: View {
    let period: StatsPeriod
    let distanceMeters: Double
    let movingDuration: TimeInterval
    let trips: Int
    /// Вердикт окна у камер; nil — камер по пути не было, строки нет.
    let verdict: CameraVerdict?
    let bars: [DayBar]
    let unit: ItogiBarUnit
    @Binding var selectedDay: Date?
    /// Первый день с поездкой: дни до него — пусто, не «—» (их не было).
    var firstDay: Date? = nil
    /// Факты выбранного дня: метры, время за рулём, поездки и вердикт.
    let dayFacts: (Date) -> (meters: Double, moving: TimeInterval, trips: Int, verdict: CameraVerdict?)
    @ViewBuilder var mapRow: MapRow

    /// В цветной шапке (BandHero): без карточки, белым.
    @Environment(\.onBand) private var onBand

    var body: some View {
        let stack = VStack(alignment: .leading, spacing: 0) {
            titleRow
            headline
                .padding(.top, Theme.Space.tight)
            if !bars.isEmpty {
                ItogiBarsChart(bars: bars, unit: unit, selected: $selectedDay, firstDay: firstDay)
                    .padding(.top, Theme.Space.edge)
            }
            mapRow
        }
        if onBand {
            stack
        } else {
            stack.statCard()
        }
    }

    private var secondary: Color { onBand ? Theme.Band.ink : Theme.textSecondary }

    // MARK: - Заголовок и чип дня

    private var titleRow: some View {
        HStack(spacing: Theme.Space.gap) {
            Text("Пробег")
                .font(.ui(15, .semibold))
                .foregroundStyle(secondary)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: Theme.Space.gap)
            if let day = selectedDay {
                dayChip(day)
                    .transition(.scale(scale: 0.8, anchor: .trailing).combined(with: .opacity))
            }
        }
        .frame(minHeight: Theme.controlSize)
        .padding(.vertical, -Theme.Space.gap)
    }

    // MARK: - Число, время и вердикт

    private var headline: some View {
        let facts = selectedDay.map(dayFacts)
        let meters = facts?.meters ?? distanceMeters
        let moving = facts?.moving ?? movingDuration
        let count = facts?.trips ?? trips
        let verdict = facts.map(\.verdict) ?? self.verdict
        let parts = Self.split(Formatting.distance(meters))
        return VStack(alignment: .leading, spacing: Theme.Space.tight) {
            HStack(alignment: .firstTextBaseline, spacing: Theme.Space.tight) {
                Text(parts.number)
                    .font(.numeral(TypeRole.hero, .bold))
                    .foregroundStyle(onBand ? Theme.onAccentFill
                                     : (selectedDay == nil ? Theme.textPrimary : Theme.accent))
                    .contentTransition(.numericText())
                Text(parts.unit)
                    .font(.ui(15, .semibold))
                    .foregroundStyle(secondary)
            }
            .motionAnimation(Motion.quick, value: meters)
            .accessibilityElement(children: .combine)
            Text(Self.factsLine(moving: moving, count: count))
                .font(.ui(15))
                .foregroundStyle(secondary)
                .fixedSize(horizontal: false, vertical: true)
            if let verdict {
                ItogiVerdictLine(verdict: verdict)
                    .padding(.top, Theme.Space.tight)
            }
            if selectedDay != nil {
                Text(totalLine)
                    .font(.ui(15))
                    .foregroundStyle(secondary)
            }
        }
    }

    /// «Чт, 3 дек ×» — единственный способ снять выбор дня. На цвете шапки —
    /// белая плашка, иначе — чип выбора.
    @ViewBuilder private func dayChip(_ day: Date) -> some View {
        let clear = { withMotion(Motion.standard) { selectedDay = nil } }
        Group {
            if onBand {
                Button(action: clear) {
                    HStack(spacing: Theme.Space.tight) {
                        Text(verbatim: Self.shortDay(day))
                        Image(systemName: "xmark").font(.ui(12, .bold))
                    }
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.Band.itogi)
                    .padding(.horizontal, Theme.Space.inset)
                    .frame(minHeight: Theme.controlSize - Theme.Space.gap)
                    .background(Theme.onAccentFill,
                                in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                    .tapTarget()
                }
                .buttonStyle(PressableStyle(.choice))
            } else {
                ChoiceChip(title: LocalizedStringKey(Self.shortDay(day)), systemImage: "xmark", isSelected: true,
                           action: clear)
            }
        }
        .accessibilityLabel(Text(String(format: String(localized: "%@. Снять выбор дня"),
                                        Formatting.dayTitle(day))))
    }

    /// «3 ч 10 мин за рулём · 9 поездок» — одна запись на «Итоги», виджет и
    /// карточку конца поездки. Время не режем: узбекский уходит во вторую строку.
    static func factsLine(moving: TimeInterval, count: Int) -> String {
        Formatting.unbreakable(Formatting.duration(moving)) + " " + String(localized: "за рулём")
            + " · \(count)\u{00A0}" + Formatting.tripsLabel(count)
    }

    /// «из 248 км за неделю» под днём — итог окна строкой.
    private var totalLine: String {
        let total = Formatting.distance(distanceMeters)
        return period == .month
            ? String(format: String(localized: "из %@ за месяц"), total)
            : String(format: String(localized: "из %@ за неделю"), total)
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

/// «✓ Без превышений у камер» / «▲ Штрафуемых превышений: 2» — вердикт одной
/// строкой: цвет и глиф — второй носитель смысла, слово — первый.
struct ItogiVerdictLine: View {
    let verdict: CameraVerdict

    @Environment(\.onBand) private var onBand

    var body: some View {
        let tint = onBand ? (verdict.isClean ? Theme.onAccentFill : Theme.Band.over)
                          : (verdict.isClean ? Theme.success : Theme.danger)
        Label {
            Text(verdict.title)
                .foregroundStyle(onBand ? Theme.onAccentFill : Theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
        } icon: {
            Image(systemName: verdict.symbol)
                .foregroundStyle(tint)
        }
        .font(.ui(15, .semibold))
        .accessibilityElement(children: .combine)
    }
}
