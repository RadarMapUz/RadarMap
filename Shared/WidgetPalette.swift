//
//  WidgetPalette.swift
//  RadarMap
//
//  Общая палитра числами — источник Theme (приложение), виджетов и часов:
//  токены состояний, текста и подложек живут здесь один раз, а проверяет их
//  тест приложения (WidgetPaletteTests, PaletteTests).
//
//  До 19.10 у виджета была своя неоновая палитра «радар-детектора» — циан
//  и малиновый, от которых само приложение отказалось 7 октября. Виджет на
//  домашнем экране выглядел другим приложением, а балл 67 на нём был другого
//  жёлтого, чем в «Итогах». Теперь те же значения, что у Theme, день и ночь:
//  с 27.10 — «Строгий навигатор» (31D): тёплые нейтральные, свой синий,
//  ровная подложка без градиента.
//

import SwiftUI

nonisolated enum WidgetPalette {
    /// Пара «день / ночь» в 0xRRGGBB.
    struct Pair: Equatable, Sendable {
        let light: UInt32
        let dark: UInt32
    }

    /// Theme.accent — текст и обводки (синий читается на белом, жёлтый нет).
    static let accent = Pair(light: 0x0B62D0, dark: 0x5FA2FF)
    /// Theme.danger / success / warning — цвета состояний и балла.
    static let danger = Pair(light: 0xC62828, dark: 0xFF7A70)
    static let success = Pair(light: 0x177A41, dark: 0x4CC27A)
    static let warning = Pair(light: 0x9A5800, dark: 0xFFB020)
    /// Theme.warningMark — «внимание» формой (кольцо, полоса, точка, столбик): дневной
    /// `warning` подобран под текст и заливкой выглядит коричневым. Ночью тот же.
    static let warningMark = Pair(light: 0xB97A00, dark: 0xFFB020)
    /// Theme.weatherCold — погода-холод (гололёд, снег, мороз): не синий
    /// интерфейса и не красный камеры.
    static let weatherCold = Pair(light: 0x0B7285, dark: 0x5ED1EA)

    /// Заливки под белым значком (Theme.accentFill / dangerFill / successFill):
    /// ночные accent/danger светлые — белый на них 2,5:1 (ревью 19.10).
    static let accentFill = Pair(light: 0x0B62D0, dark: 0x1E5DC4)
    static let dangerFill = Pair(light: 0xC62828, dark: 0xD0362C)
    static let successFill = Pair(light: 0x177A41, dark: 0x1A7F45)
    /// Theme.action / onAction — жёлтое главное действие («Радар!») и текст
    /// на нём; одно значение в обеих темах, как в приложении.
    static let action: UInt32 = 0xFFD43B
    static let onAction: UInt32 = 0x1C1C1E
    /// Подложка плашки поездки — графит экрана тревоги (Theme.alertSurface):
    /// Live Activity и Dynamic Island всегда тёмные.
    static let alertSurface: UInt32 = 0x14181D

    /// Подложка виджета — Theme.surface, ровная: градиент «свет сверху»
    /// ушёл из приложения вместе с остальными (31D).
    static let surface = Pair(light: 0xFFFFFF, dark: 0x1F1F1F)
    /// Спокойная зона виджета «Дорога» — вторая карточка рядом с синей.
    static let quiet = Pair(light: 0xF2F1EE, dark: 0x2A2A29)
    /// Кант знака ограничения скорости (Theme.signRed).
    static let signRed: UInt32 = 0xD90D1A

    /// Пробки на полосе маршрута плашки (этап Д, 16.12) — ночные тона
    /// TrafficPalette.active (плашка всегда тёмная); «нет данных» — ночной
    /// Theme.trafficUnknown, серый, а не зелёный. Сверяет LiveActivityGuidanceTests.
    static let trafficFree: UInt32 = 0x8ED3A0
    static let trafficSlow: UInt32 = 0xFCBE62
    static let trafficJam: UInt32 = 0xD86691
    static let trafficUnknown: UInt32 = 0x4A4A4A

    /// Theme.textPrimary / textSecondary / textTertiary.
    static let primary = Pair(light: 0x1D1D1B, dark: 0xF2F1EE)
    static let secondary = Pair(light: 0x5C5B57, dark: 0xAAA9A4)
    static let tertiary = Pair(light: 0x6A6964, dark: 0x9A9993)

    /// Цвет значка камеры вне тревоги (CameraEmblem) по SF Symbol, который
    /// телефон шлёт часам (CameraType.symbolName): компликация часов красит
    /// диск камеры тем же цветом, что значок в приложении (CameraType.tint;
    /// тест сверяет). Камера из базы — цвет типа, тренога и радар — янтарь
    /// свежей отметки (`active`) и графит погасшей; неизвестный тип —
    /// бирюзовый «прочего», не синий интерфейса.
    static func cameraFill(symbol: String?, active: Bool = false) -> UInt32 {
        CameraEmblem.fill(CameraGlyph(symbol: symbol) ?? .other, alert: false, active: active)
    }

    /// Глиф без основы на чёрном (угловая компликация часов): цвет типа или
    /// его светлая пара, ≥ 3:1 (CameraEmblem.bareInk).
    static func cameraBare(symbol: String?, active: Bool = false) -> UInt32 {
        CameraEmblem.bareInk(CameraGlyph(symbol: symbol) ?? .other, alert: false, active: active)
    }

    /// Значок на заливке типа — белый, на янтаре свежей отметки — тёмный.
    static func cameraGlyph(symbol: String?, active: Bool = false) -> UInt32 {
        CameraEmblem.ink(CameraGlyph(symbol: symbol) ?? .other, alert: false, active: active)
    }

    /// Цвет из числа — для виджетов и часов, где нет Theme.
    static func color(_ hex: UInt32) -> Color {
        Color(red: Double((hex >> 16) & 0xFF) / 255,
              green: Double((hex >> 8) & 0xFF) / 255,
              blue: Double(hex & 0xFF) / 255)
    }
}
