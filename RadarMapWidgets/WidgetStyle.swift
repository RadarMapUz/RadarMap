//
//  WidgetStyle.swift
//  RadarMapWidgets
//
//  Общее для виджетов: цвет с учётом режима системы, столбики дней, полоса
//  к обычной неделе. В тонированном и «Прозрачном» режимах и в ночном
//  StandBy система отбрасывает цвет и оставляет альфу, поэтому заливка под
//  белым значком становится сплошным пятном, а все цвета текста — одним:
//  иерархию там несёт только альфа.
//
//  Радиусы — две ступени (`cornerTile`, `cornerBar`), кегли — мини-шкала
//  `Font.widget` (Shared/WidgetType): DesignLintTests проверяет и виджеты.
//

import SwiftUI
import WidgetKit

extension SW {
    /// Плитка внутри виджета и полоса «работа и дом».
    static let cornerTile: CGFloat = 12
    static let cornerBar: CGFloat = 3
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

/// Семь дней столбиками по километрам — как в «Итогах». День без поездок не
/// исчезает (тонкая полоска): иначе неделя выглядит короче. Сегодня ярче,
/// день с превышением у камеры — красный, но только когда есть с чем
/// сравнить (WidgetWeek.marksOverspeedDays). Жёлтого здесь нет: жёлтый —
/// только главное действие.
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
        HStack(alignment: .bottom, spacing: 0) {
            ForEach(0..<7, id: \.self) { index in
                VStack(spacing: 3) {
                    Capsule()
                        .ink(color(index, fine: marks && fines[index], driven: heights[index] > 0),
                             mono: index == today ? 1 : 0.55, accent: marks && fines[index])
                        .frame(width: 8, height: max(3, height * heights[index]))
                        .frame(height: height, alignment: .bottom)
                    Text(index < labels.count ? labels[index] : "")
                        .font(.widget(12, index == today ? .heavy : .medium))
                        .ink(index == today ? SW.primary : SW.tertiary, mono: index == today ? 1 : 0.6)
                }
                .frame(maxWidth: .infinity)
            }
        }
    }

    private func color(_ index: Int, fine: Bool, driven: Bool) -> Color {
        if fine { return SW.camera }
        guard driven else { return SW.ink.opacity(0.12) }
        return index == today ? SW.primary : SW.secondary.opacity(0.6)
    }
}

/// Полоса к обычной неделе — нейтральная: синий на виджете значит «нажми».
/// Перепробег не переполняет её, «больше обычного» говорят словами.
struct WidgetUsualBar: View {
    let progress: Double

    var body: some View {
        GeometryReader { geometry in
            ZStack(alignment: .leading) {
                Capsule().ink(SW.ink.opacity(0.12), mono: 0.22)
                Capsule().ink(SW.primary.opacity(0.7), mono: 0.9)
                    .frame(width: max(4, geometry.size.width * min(1, max(0, progress))))
            }
        }
        .frame(height: 5)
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
                .font(.widgetFigure(size * 0.46, .heavy))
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
