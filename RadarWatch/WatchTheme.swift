//
//  WatchTheme.swift
//  RadarWatch
//
//  Палитра приложения на запястье (9.3; с 27.10 — «Строгий навигатор», 31D) — ночные значения, как у
//  плашки поездки и окна тревоги: циферблат чёрный, а до 20.10 здесь жили
//  циан и жёлто-оранжевая лестница «радар-детектора», от которых приложение
//  отказалось 7 октября. Числа — из общего WidgetPalette (их сверяет тест
//  приложения с Theme).
//

import SwiftUI

enum WatchTheme {
    static let accent = color(WidgetPalette.accent.dark)
    static let danger = color(WidgetPalette.danger.dark)
    static let warning = color(WidgetPalette.warning.dark)
    static let success = color(WidgetPalette.success.dark)
    static let dangerFill = color(WidgetPalette.dangerFill.dark)
    static let successFill = color(WidgetPalette.successFill.dark)
    static let primary = color(WidgetPalette.primary.dark)
    static let secondary = color(WidgetPalette.secondary.dark)
    static let action = color(WidgetPalette.action.dark)
    static let onAction = color(WidgetPalette.onAction.dark)
    static let signRed = color(WidgetPalette.signRed)
    /// Циферблат чёрный — фон HUD сливается с рамкой часов.
    static let background = color(0x000000)
    /// Белый значок на заливке и поле знака лимита; цифра знака — графит.
    static let onFill = color(0xFFFFFF)
    static let signFill = color(0xFFFFFF)
    static let signInk = color(0x1C1C1E)

    /// Дистанция по уровню тревоги — та же лестница, что у Live Activity
    /// (AlertLadder): далеко — белый, ближе — янтарь, у камеры — красный.
    /// Цвет не единственный носитель: уровень 3 — это и тук по запястью.
    static func level(_ level: Int) -> Color {
        color(AlertLadder.darkHex(AlertLadder.tone(level: level)))
    }

    private static func color(_ hex: UInt32) -> Color { WidgetPalette.color(hex) }
}

/// Токены сетки и радиусов приложения на запястье: сам `Theme` (DesignSystem)
/// в цель часов не входит, а значения обязаны совпадать
/// (docs/design_language.md, 2.1–2.2).
enum Theme {
    static let cornerInner: CGFloat = 12
    static let cornerSmall: CGFloat = 8

    enum Space {
        static let tight: CGFloat = 4
        static let gap: CGFloat = 8
        static let inset: CGFloat = 12
    }
}
