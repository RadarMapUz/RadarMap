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

/// Семь дней столбиками — та же кодировка, что у графика героя «Итогов»:
/// столбики графита, прошедший день без поездок — «—», будущий — пусто,
/// точка над столбиком — штрафуемое превышение у камеры (только когда есть с
/// чем сравнить, WidgetWeek.marksOverspeedDays). Сегодня — жирная подпись.
struct WidgetDayBars: View {
    let distances: [Double]
    let overspeed: [Bool]
    let today: Int?
    let height: CGFloat

    var body: some View {
        let heights = WidgetWeek.barHeights(distances)
        let marks = WidgetWeek.marksOverspeedDays(distances)
        let fines = WidgetWeek.padded(overspeed)
        let labels = WidgetWeek.dayLabels()
        HStack(alignment: .bottom, spacing: Theme.Space.gap) {
            ForEach(0..<7, id: \.self) { index in
                let future = today.map { index > $0 } ?? false
                VStack(spacing: Theme.Space.tight) {
                    Group {
                        if marks && fines[index] {
                            Circle().ink(SW.camera, accent: true).frame(width: 5, height: 5)
                        } else if heights[index] == 0, !future {
                            Text(verbatim: "—")
                                .font(.widget(12, .semibold))
                                .ink(SW.tertiary, mono: 0.6)
                        } else {
                            Color.clear.frame(width: 1, height: 1)
                        }
                    }
                    .frame(height: 12, alignment: .bottom)
                    RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
                        .ink(heights[index] > 0 ? SW.secondary.opacity(0.6) : .clear,
                             mono: heights[index] > 0 ? 0.55 : 0)
                        .frame(height: heights[index] > 0 ? max(4, height * heights[index]) : 0)
                        .frame(height: height, alignment: .bottom)
                    Text(index < labels.count ? labels[index] : "")
                        .font(.widget(12, index == today ? .bold : .semibold))
                        .ink(index == today ? SW.primary : SW.tertiary, mono: index == today ? 1 : 0.6)
                }
                .frame(maxWidth: .infinity)
            }
        }
    }
}

/// Жёлтая стрелка: виджет действует, а не только показывает. В режимах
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
