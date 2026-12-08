//
//  ChartStyle.swift
//  RadarMap
//
//  Один язык графиков на всё приложение: нейтральный столбик, синий — только
//  выбранный, красная точка — превышение у камеры, жёлтая — «на грани».
//

import SwiftUI
import Charts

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

    /// Линия данных и площадь под ней (площадь — только у профилей).
    static let line = Theme.accent
    static let lineWidth: CGFloat = 2
    static let area = Theme.accent.opacity(0.12)
    /// Опорная линия («обычно», «норма»): тонкий пунктир.
    static let referenceStroke: CGFloat = 1
    static let referenceDash: [CGFloat] = [4, 4]
    /// Полоса диапазона и окно-совет.
    static let band = Theme.quietFill
    static let goodBand = Theme.success.opacity(0.14)
    /// Точка данных на линии и событие на ней (проезд камеры).
    static let pointDiameter: CGFloat = 8
    static let eventDiameter: CGFloat = 10
    /// Невыбранные и прошлые точки.
    static let faded = 0.35
    static let gridStroke: CGFloat = 0.5

    enum Height {
        case compact, regular, tall

        var value: CGFloat {
            switch self {
            case .compact: return 120
            case .regular: return 160
            case .tall:    return 200
            }
        }
    }

    /// Горизонтальная сетка: одна толщина и один цвет на всё приложение.
    static func gridLine() -> some AxisMark {
        AxisGridLine(stroke: StrokeStyle(lineWidth: gridStroke))
            .foregroundStyle(grid)
    }

    /// Подпись оси готовым текстом (единица уже внутри: «5 км»).
    static func axisLabel(_ text: String) -> some AxisMark {
        AxisValueLabel {
            Text(text).font(axisFont).foregroundStyle(axisColor)
        }
    }

    /// Подпись оси времени по формату даты.
    static func axisLabel(format: Date.FormatStyle) -> some AxisMark {
        AxisValueLabel(format: format)
            .font(axisFont)
            .foregroundStyle(axisColor)
    }
}

extension View {
    /// Высота графика по шкале `ChartStyle.Height`.
    func chartHeight(_ height: ChartStyle.Height) -> some View {
        frame(height: height.value)
    }
}
