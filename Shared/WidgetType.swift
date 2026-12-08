//
//  WidgetType.swift
//  RadarMap
//
//  Мини-шкала кеглей виджетов, Live Activity и часов: 12/15/19/24/30/38.
//  Шкала приложения (Theme.rounded) там недоступна, а свои 9–34 pt разошлись
//  по файлам; DesignLintTests ловит кегль мимо шкалы и `.system(size:)` вне
//  этого файла.
//

import SwiftUI

extension Font {
    /// Ступени шкалы: всё, что между, прижимается к ближайшей.
    nonisolated static let widgetScale: [CGFloat] = [12, 15, 19, 24, 30, 38]

    nonisolated static func widgetStep(_ size: CGFloat) -> CGFloat {
        widgetScale.min { abs($0 - size) < abs($1 - size) } ?? size
    }

    /// Текст виджета.
    nonisolated static func widget(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        .system(size: widgetStep(size), weight: weight)
    }

    /// Цифра виджета — скруглённая, как числа приложения.
    nonisolated static func widgetNumeral(_ size: CGFloat, _ weight: Font.Weight = .heavy) -> Font {
        .system(size: widgetStep(size), weight: weight, design: .rounded)
    }

    /// Рисунок вне шкалы: цифра внутри знака лимита, глиф в диске — растут с
    /// размером фигуры, а не с текстом.
    nonisolated static func widgetFigure(_ size: CGFloat, _ weight: Font.Weight = .bold,
                                         rounded: Bool = false) -> Font {
        .system(size: size, weight: weight, design: rounded ? .rounded : .default)
    }
}
