//
//  IconTone.swift
//  RadarMap
//
//  Тон плитки значка (стиль D: мягкая подложка и глиф того же тона). Цветная
//  плитка — только у четырёх смысловых групп docs/design_language.md, раздел 3:
//  место по виду, топливо по виду, камера, «требует внимания»
//  (`Theme.attentionTone`). Всё остальное — `neutral`. Тон задаётся только
//  явно: выбора по имени символа или по цвету больше нет.
//

import SwiftUI

enum IconTone: String, CaseIterable, Sendable {
    /// Нейтральная плитка — по умолчанию: тихая подложка и глиф `textSecondary`.
    case neutral
    /// Дом, бензин, транспорт.
    case blue
    /// Метан.
    case teal
    /// Электричество, здоровье.
    case green
    /// Работа, пропан, еда и покупки; «требует внимания».
    case amber
    /// Камера, «Добавить камеру», просрочено.
    case red

    /// Подложка плитки, «день / ночь». У `neutral` — `quietFill` поверх листа.
    nonisolated var fillPair: WidgetPalette.Pair {
        switch self {
        case .neutral: return .init(light: 0xF2F2F2, dark: 0x313131)
        case .blue:    return .init(light: 0xDBECFF, dark: 0x183557)
        case .teal:    return .init(light: 0xDDF5FF, dark: 0x184956)
        case .green:   return .init(light: 0xDBFBE8, dark: 0x18502E)
        case .amber:   return .init(light: 0xFFEDDC, dark: 0x573418)
        case .red:     return .init(light: 0xFFDCDF, dark: 0x56181F)
        }
    }

    /// Глиф на своей подложке: ≥ 4,5:1 к ней в обеих темах, тона различимы
    /// между собой и с цветами камер на карте (ΔE ≥ 25, PaletteTests).
    nonisolated var glyphPair: WidgetPalette.Pair {
        switch self {
        case .neutral: return WidgetPalette.secondary
        case .blue:    return .init(light: 0x0163D7, dark: 0x5C9EFF)
        case .teal:    return .init(light: 0x0274A1, dark: 0x0FC0F3)
        case .green:   return .init(light: 0x037F31, dark: 0x33D05F)
        case .amber:   return .init(light: 0xAC5304, dark: 0xFF8745)
        case .red:     return .init(light: 0xCC0316, dark: 0xFE6358)
        }
    }

    /// Тот же тон без плитки — глиф на листе (чип дока): ≥ 4,5:1 к листу и
    /// тихой плашке. Ночной зелёный без своей подложки приглушён, красный —
    /// `danger`: глиф плитки на тихой плашке 4,4:1.
    nonisolated var inkPair: WidgetPalette.Pair {
        switch self {
        case .green: return .init(light: glyphPair.light, dark: 0x4CCD69)
        case .red:   return WidgetPalette.danger
        default:     return glyphPair
        }
    }

    var fill: Color { self == .neutral ? Theme.quietFill : Self.fills[self] ?? Theme.quietFill }
    var glyph: Color { Self.glyphs[self] ?? Theme.textSecondary }
    var ink: Color { Self.inks[self] ?? Theme.textSecondary }
    /// Дневной глиф в любой теме — на белой плитке выбранного чипа.
    var glyphOnWhite: Color { Self.glyphsOnWhite[self] ?? Theme.textSecondary }

    // Один Color на тон: адаптивный цвет собирается один раз, а не в каждом body.
    private static let fills: [IconTone: Color] =
        Dictionary(uniqueKeysWithValues: allCases.map { ($0, Theme.adaptive($0.fillPair)) })
    private static let glyphs: [IconTone: Color] =
        Dictionary(uniqueKeysWithValues: allCases.map { ($0, Theme.adaptive($0.glyphPair)) })
    private static let inks: [IconTone: Color] =
        Dictionary(uniqueKeysWithValues: allCases.map { ($0, Theme.adaptive($0.inkPair)) })
    private static let glyphsOnWhite: [IconTone: Color] =
        Dictionary(uniqueKeysWithValues: allCases.map { ($0, Color(uiColor: Theme.rgb($0.glyphPair.light))) })

    // MARK: - Облик значка

    enum Look: Equatable {
        /// Значок камеры CameraEmblem — как маркер на карте: круг цвета типа,
        /// у отметок водителей ромб; кант белый, у свежей янтарной — тёмный.
        case camera(CameraGlyph)
        case tile(IconTone)
        /// Неприменимое и не заданное: глиф третьей ступени на тихом круге.
        case quiet
        /// Прежний облик (`IconBadge.Style.glyph`): цветной глиф на тихом
        /// круге; глиф типа камеры — нашим рисунком камеры, а не SF Symbol.
        case glyph(CameraGlyph?)
    }

    /// Глифы типов камер — монета своего типа (группа «камера»). «mappin» сюда
    /// не входит: в строках им обозначен адрес, а не «прочая» камера.
    private nonisolated static let cameraDiscSymbols: Set<String> = [
        "camera.fill", "sensor.tag.radiowaves.forward.fill", "light.beacon.max.fill",
        "dot.radiowaves.left.and.right", "shield.lefthalf.filled",
    ]

    /// Облик значка. Без явного тона — нейтральная плитка; цвет `tint` тона
    /// не выбирает. Явный `.red` у глифа типа камеры — монета этого типа.
    static func look(symbol: String, tint: Color, tone: IconTone?, glyphStyle: Bool = false) -> Look {
        if glyphStyle { return .glyph(CameraGlyph(symbol: symbol)) }
        if let tone { return tone == .red ? cameraLook(symbol, anyType: true) ?? .tile(.red) : .tile(tone) }
        if tint == Theme.textTertiary { return .quiet }
        return cameraLook(symbol, anyType: false) ?? .tile(.neutral)
    }

    private static func cameraLook(_ symbol: String, anyType: Bool) -> Look? {
        guard anyType || cameraDiscSymbols.contains(symbol), let glyph = CameraGlyph(symbol: symbol) else { return nil }
        return .camera(glyph)
    }
}

extension Theme {
    /// Тон «требует внимания» — один на приложение: штраф к оплате, не дано
    /// разрешение «Всегда», опасная погода (docs/design_language.md, раздел 3).
    static let attentionTone: IconTone = .amber
}

// MARK: - Виды мест

extension Venue.Kind {
    /// Топливо различается между собой (бензин синий, метан бирюзово-голубой,
    /// пропан янтарный, ток зелёный); остальные — по группе: транспорт синий,
    /// еда и покупки янтарные, здоровье зелёное, авто-услуги и прочее — графит.
    var tone: IconTone {
        switch self {
        case .fuel, .parking, .metro, .station, .airport, .hotel: return .blue
        case .cng: return .teal
        case .lpg, .food, .market, .atm, .supermarket, .mall: return .amber
        case .charging, .pharmacy, .hospital: return .green
        case .carWash, .carRepair, .tyres, .place, .university, .government: return .neutral
        }
    }
}

extension VehicleEnergy {
    /// Тон машины — тон её первого вида топлива: чип «Рядом», плитка меню,
    /// строка списка и карточка машины одного вида красятся одинаково.
    var tone: IconTone { (stops.first ?? .fuel).tone }
}

extension PlaceSlot {
    /// Дом — синий, Работа — янтарь (те же смыслы, что `Theme.Icon.home/work`).
    var tone: IconTone { self == .home ? .blue : .amber }
}

extension FrequentPlaces.Kind {
    /// Догадка «Домой» / «На работу» — тоном своего места (чип дока и строки поездки).
    var tone: IconTone { self == .home ? PlaceSlot.home.tone : PlaceSlot.work.tone }
}

// MARK: - Плитка

/// Значок в плитке: глиф тона на его мягкой подложке. Радиус — мелочь
/// (`cornerSmall`), у плитки от 44 — вложенный (`cornerInner`).
struct IconTile: View {
    let symbol: String
    let tone: IconTone
    var size: CGFloat = RowMetrics.badge
    /// Плитка на синей заливке выбранного чипа: белая подложка и дневной
    /// глиф тона в обеих темах — ночной тёмный тинт на `accentFill` теряется.
    var onAccent = false

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: size * 0.5, weight: .semibold))
            .foregroundStyle(onAccent ? tone.glyphOnWhite : tone.glyph)
            .frame(width: size, height: size)
            .background(onAccent ? Theme.onAccentFill : tone.fill,
                        in: RoundedRectangle(cornerRadius: size >= 44 ? Theme.cornerInner : Theme.cornerSmall,
                                           style: .continuous))
            .accessibilityHidden(true)
    }
}

extension RecentPlaceLook {
    var tone: IconTone {
        switch self {
        case .home: return PlaceSlot.home.tone
        case .work: return PlaceSlot.work.tone
        case .venue(let kind): return kind.tone
        case .point, .address: return .neutral
        }
    }
}
