//
//  ChartStyle.swift
//  RadarMap
//
//  Один язык графиков на всё приложение: нейтральный столбик, синий — только
//  выбранный, красная точка — превышение у камеры, жёлтая — «на грани».
//

import SwiftUI

enum ChartStyle {
    /// Столбик с данными, когда ничего не выбрано.
    static let bar = Theme.adaptive(0xCFCCC5, 0x4A4A48)
    /// Столбик рядом с выбранным — уходит в фон.
    static let barMuted = Theme.adaptive(0xE4E2DD, 0x333332)
    static let selected = Theme.accent
    /// День без поездок и будущий день — заглушки.
    static let empty = Theme.stroke
    static let future = Theme.textTertiary.opacity(0.45)
    static let grid = Theme.stroke
    static let over = PassVerdict.over.mark
    static let edge = PassVerdict.edge.mark
    /// Вторая серия (сравнение, «обычно») — пунктиром.
    static let reference = Theme.textTertiary

    static let barRadius: CGFloat = 5
    static let axisFont = Font.rounded(12, .semibold)
    static let axisColor = Theme.textTertiary
    static let valueFont = Font.numeral(12, .semibold).monospacedDigit()
    static let markDiameter: CGFloat = 5
}
