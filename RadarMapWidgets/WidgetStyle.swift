//
//  WidgetStyle.swift
//  RadarMapWidgets
//
//  Общее для виджетов: цвет с учётом режима системы, столбики дней. В
//  тонированном и «Прозрачном» режимах и в ночном
//  StandBy система отбрасывает цвет и оставляет альфу, поэтому заливка под
//  белым значком становится сплошным пятном, а все цвета текста — одним:
//  иерархию там несёт только альфа.
//
//  Сетка и радиусы — те же токены, что в приложении (`Theme.Space`, три
//  радиуса), кегли — мини-шкала `Font.widget` (Shared/WidgetType):
//  DesignLintTests проверяет и виджеты.
//

import SwiftUI
import WidgetKit

/// Токены приложения для виджетов: сам `Theme` (DesignSystem) в расширение
/// не входит, а значения обязаны совпадать (docs/design_language.md, 2.1–2.2).
enum Theme {
    static let cornerPanel: CGFloat = 20
    static let cornerInner: CGFloat = 12
    static let cornerSmall: CGFloat = 8

    enum Space {
        static let tight: CGFloat = 4
        static let gap: CGFloat = 8
        static let inset: CGFloat = 12
        static let edge: CGFloat = 16
        static let section: CGFloat = 24
    }
}

extension SW {
    /// В режимах системы цвета нет — только белый с альфой.
    static let monoInk = Color.white // lint:allow режимы системы оставляют только альфу белого
}

extension View {
    /// Цвет переднего плана: свой в полном цвете, белый с альфой `mono` в
    /// режимах системы. `accent` — эта деталь берёт цвет тонирования.
    func ink(_ full: Color, mono: Double = 1, accent: Bool = false) -> some View {
        modifier(WidgetInk(full: full, mono: mono, accent: accent))
    }

    /// Подложка детали: своя в полном цвете, еле заметная в режимах системы.
    func wash<S: Shape>(_ full: Color, in shape: S, mono: Double = 0.14) -> some View {
        modifier(WidgetWash(full: full, shape: shape, mono: mono))
    }
}

private struct WidgetInk: ViewModifier {
    @Environment(\.widgetRenderingMode) private var mode
    let full: Color
    let mono: Double
    let accent: Bool

    func body(content: Content) -> some View {
        if mode == .fullColor {
            content.foregroundStyle(full)
        } else {
            content.foregroundStyle(SW.monoInk.opacity(mono)).widgetAccentable(accent)
        }
    }
}

private struct WidgetWash<S: Shape>: ViewModifier {
    @Environment(\.widgetRenderingMode) private var mode
    let full: Color
    let shape: S
    let mono: Double

    func body(content: Content) -> some View {
        content.background(mode == .fullColor ? full : SW.monoInk.opacity(mono), in: shape)
    }
}

/// Семь дней столбиками: ездовой день — синий цвета маршрута, сегодня — он же
/// в полную силу (выбранный день героя «Итогов»); серые столбики не говорили
/// ничего (владелец 12.12). Под каждым днём
/// еле заметная дорожка, чтобы неделя читалась целиком и будущие дни были
/// местом, а не дырой. Прошедший день без поездок — «—», точка над столбиком —
/// штрафуемое превышение у камер (только когда есть с чем сравнить,
/// WidgetWeek.marksOverspeedDays); её объясняет строка вердикта рядом.
/// `values` — километры над столбиками (большой виджет), `labels` — дни.
struct WidgetDayBars: View {
    let distances: [Double]
    let overspeed: [Bool]
    let today: Int?
    var labels = true
    var values = false
    /// Ширина столбика: широкие скруглённые плашки читались кнопками.
    var barWidth: CGFloat = 16

    var body: some View {
        let heights = WidgetWeek.barHeights(distances)
        let marks = WidgetWeek.marksOverspeedDays(distances)
        let fines = WidgetWeek.padded(overspeed)
        let days = WidgetWeek.padded(distances)
        let names = WidgetWeek.dayLabels()
        HStack(alignment: .bottom, spacing: Theme.Space.tight) {
            ForEach(0..<7, id: \.self) { index in
                let future = today.map { index > $0 } ?? false
                let isToday = index == today
                VStack(spacing: Theme.Space.tight) {
                    if values {
                        Text(verbatim: days[index] >= 1000 ? "\(Int((days[index] / 1000).rounded()))" : " ")
                            .font(.widgetNumeral(12, .semibold))
                            .ink(isToday ? SW.accent : SW.secondary, mono: isToday ? 1 : 0.6, accent: isToday)
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                    }
                    column(height: heights[index], fine: marks && fines[index],
                           empty: heights[index] == 0 && !future, isToday: isToday)
                    if labels {
                        Text(index < names.count ? names[index] : "")
                            .font(.widget(12, isToday ? .bold : .semibold))
                            .ink(isToday ? SW.accent : SW.tertiary, mono: isToday ? 1 : 0.6, accent: isToday)
                    }
                }
                .frame(maxWidth: .infinity)
            }
        }
        .accessibilityHidden(true)
    }

    /// Дорожка на всю высоту, столбик дня снизу, точка штрафа — в дорожке
    /// над ним (отдельный ряд под точки съедал высоту у самих дней).
    private func column(height: Double, fine: Bool, empty: Bool, isToday: Bool) -> some View {
        GeometryReader { proxy in
            let full = proxy.size.height
            let bar = height > 0 ? max(barWidth * 0.5, full * height) : 0
            ZStack(alignment: .bottom) {
                RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
                    .ink(SW.ink.opacity(0.06), mono: 0.12)
                if bar > 0 {
                    RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
                        .ink(isToday ? SW.accent : SW.accent.opacity(0.42),
                             mono: isToday ? 1 : 0.5, accent: true)
                        .frame(height: bar)
                } else if empty {
                    Text(verbatim: "—")
                        .font(.widget(12, .semibold))
                        .ink(SW.tertiary, mono: 0.6)
                        .padding(.bottom, Theme.Space.tight)
                }
                if fine {
                    Circle()
                        .ink(SW.camera, accent: true)
                        .frame(width: barWidth * 0.4, height: barWidth * 0.4)
                        .padding(.bottom, bar + Theme.Space.tight)
                }
            }
            .frame(width: min(barWidth, proxy.size.width))
            .frame(maxWidth: .infinity)
        }
    }
}

/// Строка статуса: значок цвета состояния и одна фраза — вердикт у камер или
/// явление погоды. Значок второй носитель смысла, слово — первый.
struct WidgetStatus: View {
    let symbol: String
    let tint: Color
    let text: String
    var lines = 1

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: Theme.Space.tight) {
            Image(systemName: symbol)
                .font(.widget(12, .bold))
                .ink(tint, accent: true)
            Text(verbatim: text)
                .font(.widget(12, .semibold))
                .ink(SW.primary)
                .lineLimit(lines)
                .minimumScaleFactor(0.85)
                .fixedSize(horizontal: false, vertical: lines > 1)
        }
        .accessibilityElement(children: .combine)
    }
}

/// Кнопка действия виджета: жёлтая — одна на виджет (главное действие),
/// остальные — спокойная подложка. Высота — контрол приложения (44).
struct WidgetAction: View {
    let title: String?
    let symbol: String
    var primary = false
    /// Слово для VoiceOver у кнопки-значка.
    var label: String? = nil

    var body: some View {
        HStack(spacing: Theme.Space.tight) {
            Image(systemName: symbol)
                .font(.widget(15, .bold))
                .ink(primary ? SW.onAction : SW.accent, accent: !primary)
            if let title {
                Text(verbatim: title)
                    .font(.widget(15, .semibold))
                    .ink(primary ? SW.onAction : SW.primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
        }
        .frame(maxWidth: title == nil ? 44 : .infinity, minHeight: 44)
        .frame(width: title == nil ? 44 : nil)
        .wash(primary ? SW.action : SW.quiet,
              in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous),
              mono: primary ? 0.24 : 0.12)
        .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: title ?? label ?? ""))
    }
}

/// Стрелка главного действия: виджет действует, а не только показывает. В режимах
/// системы — символ с прорезью, а не залитый круг.
struct WidgetGo: View {
    @Environment(\.widgetRenderingMode) private var mode
    var size: CGFloat = 26

    var body: some View {
        if mode == .fullColor {
            Image(systemName: "arrow.up.right")
                .font(.widgetFigure(size * 0.46, .bold))
                .foregroundStyle(SW.onAction)
                .frame(width: size, height: size)
                .background(SW.action, in: Circle())
        } else {
            Image(systemName: "arrow.up.right.circle.fill")
                .font(.widgetFigure(size * 0.92, .regular))
                .foregroundStyle(SW.monoInk)
                .widgetAccentable()
                .frame(width: size, height: size)
        }
    }
}
