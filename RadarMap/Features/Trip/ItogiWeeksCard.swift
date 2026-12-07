//
//  ItogiWeeksCard.swift
//  RadarMap
//
//  «Ваши недели» — лента выбора недели в «Итогах» (вариант Е, 07.12). Лента
//  листается пальцем, как любая горизонтальная лента; выбранная неделя —
//  синяя плитка. Пунктир — обычная неделя водителя, у идущей недели пунктиром
//  дорисовано, сколько до неё осталось.
//

import SwiftUI

struct ItogiWeeksCard: View {
    let strip: ItogiWeekStrip.Strip
    /// Начало выбранной недели.
    let selected: Date
    let onSelect: (Date) -> Void
    let onCalendar: () -> Void

    @Namespace private var pill

    private let barMax: CGFloat = 96
    private let columnWidth: CGFloat = 50

    private var peakMeters: Double {
        max(strip.weeks.map(\.distanceMeters).max() ?? 0, strip.usualMeters ?? 0, 10_000) * 1.08
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            header
            ScrollViewReader { proxy in
                ScrollView(.horizontal) {
                    HStack(spacing: 6) {
                        ForEach(strip.weeks) { week in
                            column(week).id(week.start)
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.top, 4)
                    .padding(.bottom, 10)
                    .overlay(alignment: .bottom) { usualLine }
                }
                .scrollIndicators(.hidden)
                .mask(LinearGradient(stops: [.init(color: .clear, location: 0),
                                             .init(color: .black, location: 0.08),
                                             .init(color: .black, location: 1)],
                                     startPoint: .leading, endPoint: .trailing))
                .onAppear { proxy.scrollTo(selected, anchor: .center) }
                .onChange(of: selected) { _, start in
                    withMotion(Motion.standard) { proxy.scrollTo(start, anchor: .center) }
                }
            }
        }
        .padding(.top, 14)
        .padding(.bottom, 2)
        .statCard(padding: 0)
    }

    private var header: some View {
        HStack(spacing: 8) {
            Text("Ваши недели")
                .font(.rounded(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
            Spacer(minLength: 8)
            if let usual = strip.usualMeters {
                HStack(spacing: 6) {
                    DashedRule().frame(width: 16, height: 2)
                    Text(String(format: String(localized: "обычно %@"), Formatting.distance(usual)))
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textTertiary)
                }
                .accessibilityElement(children: .combine)
            }
            Button(action: onCalendar) {
                Image(systemName: "calendar")
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(Theme.accent)
                    .tapTarget()
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel(Text("Календарь поездок"))
        }
        .padding(.leading, 16)
        .padding(.trailing, 6)
        .frame(height: 24)
    }

    @ViewBuilder private var usualLine: some View {
        if let usual = strip.usualMeters {
            DashedRule()
                .frame(height: 2)
                .padding(.horizontal, 12)
                // От низа ленты: отступ ленты, отступ плитки, строка километров, столбик.
                .padding(.bottom, 10 + 10 + 25 + height(for: usual) - 1)
                .allowsHitTesting(false)
        }
    }

    private func height(for meters: Double) -> CGFloat {
        max(6, CGFloat(meters / peakMeters) * barMax)
    }

    private func column(_ week: ItogiWeekStrip.Week) -> some View {
        let on = week.start == selected
        let bar = height(for: week.distanceMeters)
        let ghost = week.isCurrent ? strip.usualMeters.map(height(for:)) : nil
        return Button { onSelect(week.start) } label: {
            VStack(spacing: 0) {
                VStack(spacing: 1) {
                    Text(week.isCurrent ? String(localized: "сейчас") : Self.dayText(week.start))
                        .font(.numeral(week.isCurrent ? 12 : 15, .bold))
                        .foregroundStyle(on ? Theme.onAccentFill : Theme.textPrimary)
                    Text(week.isCurrent ? String(localized: "идёт") : Self.monthText(week.start))
                        .font(.rounded(12, .medium))
                        .foregroundStyle(on ? Theme.onAccentFillSecondary : Theme.textTertiary)
                }
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                Spacer(minLength: 8)
                ZStack(alignment: .bottom) {
                    if let ghost, ghost > bar {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .strokeBorder(style: StrokeStyle(lineWidth: 1.5, dash: [3, 3]))
                            .foregroundStyle(on ? Theme.onAccentFill.opacity(0.55) : Theme.Stats.commuteTop.opacity(0.6))
                            .frame(width: 26, height: ghost)
                    }
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(on ? AnyShapeStyle(Theme.onAccentFill)
                                 : AnyShapeStyle(LinearGradient(colors: [Theme.Stats.commuteTop, Theme.Stats.commute],
                                                                startPoint: .top, endPoint: .bottom)))
                        .frame(width: 26, height: week.distanceMeters > 0 ? bar : 4)
                        .opacity(week.distanceMeters > 0 ? 1 : 0.3)
                }
                .frame(height: max(bar, ghost ?? 0), alignment: .bottom)
                HStack(spacing: 3) {
                    Text(Self.kmText(week.distanceMeters))
                        .font(.numeral(15, .bold).monospacedDigit())
                        .foregroundStyle(on ? Theme.onAccentFill : Theme.textSecondary)
                    if week.hasFine {
                        Circle()
                            .fill(Theme.danger)
                            .frame(width: 6, height: 6)
                    }
                }
                .padding(.top, 7)
                .frame(height: 25)
            }
            .padding(.vertical, 10)
            .frame(width: columnWidth, height: 184)
            .background {
                // Одна плитка переезжает к выбранной неделе, а не гаснет и
                // загорается на новом месте: видно, откуда и куда листнули.
                if on {
                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                        .fill(Theme.accentFill)
                        .shadow(color: Theme.accentFill.opacity(0.45), radius: 11, y: 6)
                        .matchedGeometryEffect(id: "weekPill", in: pill)
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        }
        .buttonStyle(PressableStyle(.choice))
        .accessibilityLabel(Text(Self.accessibility(week)))
        .accessibilityAddTraits(on ? [.isButton, .isSelected] : .isButton)
    }

    // MARK: - Подписи

    private static func dayText(_ start: Date) -> String {
        "\(Calendar.current.component(.day, from: start))"
    }

    /// «нояб», «дек» — на языке приложения, без точки сокращения.
    private static func monthText(_ start: Date) -> String {
        start.formatted(.dateTime.month(.abbreviated).locale(NumberFormat.locale))
            .trimmingCharacters(in: CharacterSet(charactersIn: "."))
    }

    /// Целые километры: в ленте важна величина, десятые — в карточке недели.
    private static func kmText(_ meters: Double) -> String {
        "\(Int((meters / 1000).rounded()))"
    }

    private static func accessibility(_ week: ItogiWeekStrip.Week) -> String {
        var text = StatsPeriod.week.rangeTitle(containing: week.start) + ", " + Formatting.distance(week.distanceMeters)
        if week.isCurrent { text += ", " + String(localized: "идёт") }
        if week.hasFine { text += ", " + String(localized: "есть превышение") }
        return text
    }
}

/// Пунктирная линия «обычной недели».
private struct DashedRule: View {
    var body: some View {
        GeometryReader { proxy in
            Path { path in
                path.move(to: CGPoint(x: 0, y: proxy.size.height / 2))
                path.addLine(to: CGPoint(x: proxy.size.width, y: proxy.size.height / 2))
            }
            .stroke(Theme.textTertiary.opacity(0.6), style: StrokeStyle(lineWidth: 1.5, dash: [4, 4]))
        }
    }
}
