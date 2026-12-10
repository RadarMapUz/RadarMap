//
//  IconTone.swift
//  RadarMap
//
//  Тон плитки значка (09.12, владелец: «красочность добавь»; 10.12 — стиль D
//  «Тонированные»): мягкая подложка цвета группы и насыщенный глиф того же
//  тона, семь тонов. Квадрат, а не круг: круг с глифом камеры — это камера на
//  карте, и значок типа камеры в строке остаётся значком CameraEmblem (круг или
//  ромб с кантом). Таблица цветов — docs/design_catalog.md, правило 1.4.
//

import SwiftUI

enum IconTone: String, CaseIterable, Sendable {
    /// Маршрут, места, связь: Дом, поиск, адрес, «Поделиться прибытием», помощь.
    case route
    /// Карта: слои, тема, офлайн-карты, пробки как слой.
    case map
    /// Поездка и её итоги: старт, история, «Итоги», машина, рейтинг.
    case trip
    /// Работа и деньги: Работа, штрафы, расходы, избранное.
    case money
    /// Голос, звук, уведомления.
    case sound
    /// Система и сведения: настройки, язык, разрешения, о приложении.
    case system
    /// Только камеры и опасное действие (удалить, скрыть).
    case camera

    /// Подложка плитки, «день / ночь»: мягкий тинт группы. С листом ей
    /// отличаться не обязательно — плитку держит глиф (PaletteTests).
    nonisolated var fillPair: WidgetPalette.Pair {
        switch self {
        case .route:  return .init(light: 0xDBECFF, dark: 0x183557)
        case .map:    return .init(light: 0xDDF5FF, dark: 0x184956)
        case .trip:   return .init(light: 0xDBFBE8, dark: 0x18502E)
        case .money:  return .init(light: 0xFFEDDC, dark: 0x573418)
        case .sound:  return .init(light: 0xFFDCEF, dark: 0x57183B)
        case .system: return .init(light: 0xEFEFF0, dark: 0x3B3B3C)
        case .camera: return .init(light: 0xFFDCDF, dark: 0x56181F)
        }
    }

    /// Глиф на своей подложке: ≥ 4,5:1 к ней в обеих темах, тона различимы
    /// между собой и с цветами камер на карте (ΔE ≥ 25, PaletteTests).
    nonisolated var glyphPair: WidgetPalette.Pair {
        switch self {
        case .route:  return .init(light: 0x0163D7, dark: 0x5C9EFF)
        case .map:    return .init(light: 0x0274A1, dark: 0x0FC0F3)
        case .trip:   return .init(light: 0x037F31, dark: 0x33D05F)
        case .money:  return .init(light: 0xAC5304, dark: 0xFF8745)
        case .sound:  return .init(light: 0xC6026D, dark: 0xFD60A1)
        case .system: return .init(light: 0x6A6B72, dark: 0xA5A6AE)
        case .camera: return .init(light: 0xCC0316, dark: 0xFE6358)
        }
    }

    /// Тот же тон без плитки — глиф на листе (чип дока, капсула): ≥ 4,5:1 к
    /// листу и тихой плашке. Это глиф плитки, кроме трёх ночных: зелёный и
    /// розовый без своей подложки приглушены до OKLCH 0,18 (тот же тон и
    /// светлота), красный камеры — `danger`: глиф плитки на тихой плашке 4,4:1.
    nonisolated var inkPair: WidgetPalette.Pair {
        switch self {
        case .trip:   return .init(light: glyphPair.light, dark: 0x4CCD69)
        case .sound:  return .init(light: glyphPair.light, dark: 0xF569A1)
        case .camera: return WidgetPalette.danger
        default:      return glyphPair
        }
    }

    var fill: Color { Self.fills[self] ?? Theme.quietFill }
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

    // MARK: - Тон по смыслу

    /// Тон по цвету смысла, который строка уже передаёт (`Theme.Icon`,
    /// состояния): время синее, деньги янтарные, норма зелёная, камера
    /// красная. nil — цвет ничего не значит (графит текста), решает символ.
    ///
    /// Красный состояния (просрочено, «могут прийти штрафы») — срочность, а
    /// не группа: тон остаётся тоном символа, срочность говорит текст. В
    /// красную плитку красный цвет переводит только камерный символ.
    static func of(tint: Color, symbol: String) -> IconTone? {
        if tint == Theme.accent { return .route }
        if tint == Theme.warning || tint == Theme.warningMark { return .money }
        if tint == Theme.success { return .trip }
        if tint == Theme.danger || tint == Theme.dangerFill { return of(symbol: symbol) }
        return nil
    }

    /// Тон по символу: точные имена, затем части имени; не узнан — система.
    nonisolated static func of(symbol: String) -> IconTone {
        if let exact = exact[symbol] { return exact }
        for (part, tone) in parts where symbol.contains(part) { return tone }
        return .system
    }

    private nonisolated static let exact: [String: IconTone] = [
        Icon.reportRadar: .camera, Icon.ownCamera: .camera, Icon.cameras: .camera, Icon.noCameras: .camera,
        "trash": .camera, "trash.fill": .camera,
        Icon.myPlaces: .money, "star": .money,
        Icon.layers: .map, Icon.trafficLayer: .map, Icon.placesLayer: .map, Icon.buildingsLayer: .map,
        Icon.sidewalksLayer: .map, "arrow.down.circle.fill": .map, "arrow.down.app.fill": .map,
        Icon.smoothness: .trip, Icon.vibration: .sound,
        "exclamationmark.bubble.fill": .route, "questionmark.circle": .route, "questionmark.circle.fill": .route,
        "checkmark.shield.fill": .system, "lock.shield.fill": .system, "location.north.line.fill": .map,
        "arrow.triangle.2.circlepath.icloud": .system,
    ]

    /// Порядок важен: «waveform.path.ecg» — плавность, а не звук, поэтому
    /// точные имена идут раньше частей.
    private nonisolated static let parts: [(String, IconTone)] = [
        ("camera", .camera), ("viewfinder", .camera),
        ("speaker", .sound), ("bell", .sound), ("megaphone", .sound), ("waveform", .sound),
        ("mic", .sound), ("music", .sound),
        // Адресные раньше карты: «mappin» содержит «map».
        ("house", .route), ("mappin", .route), ("location", .route), ("arrow.triangle", .route),
        ("arrow.up.forward", .route), ("point.", .route), ("magnifyingglass", .route), ("safari", .route),
        ("link", .route), ("envelope", .route), ("person", .route), ("square.and.arrow.up", .route),
        ("flag", .route), ("scope", .route), ("sun", .route), ("snowflake", .route), ("thermometer", .route),
        ("cloud.", .route), ("tram", .route), ("train", .route), ("airplane", .route), ("parkingsign", .route),
        ("map", .map), ("layers", .map), ("road.lanes", .map), ("moon", .map), ("rectangle.bottomhalf", .map),
        // «creditcard» и «cart» содержат «car» — деньги раньше поездки.
        ("doc.text", .money), ("banknote", .money), ("creditcard", .money), ("briefcase", .money),
        ("wrench", .money), ("scalemass", .money), ("lightbulb", .money), ("cart", .money), ("bag", .money),
        ("basket", .money), ("fork.knife", .money),
        ("car", .trip), ("play", .trip), ("steeringwheel", .trip), ("bolt", .trip), ("powerplug", .trip),
        ("fuelpump", .trip), ("leaf", .trip), ("gauge", .trip), ("speedometer", .trip), ("clock", .trip),
        ("calendar", .trip), ("hourglass", .trip), ("chart", .trip), ("trophy", .trip), ("seal", .trip),
        ("sparkles", .trip), ("flame", .trip), ("record.circle", .trip), ("target", .trip),
        ("infinity", .trip), ("list.bullet", .trip), ("cross", .trip),
    ]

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

    /// Глифы типов камер, которые рисуются диском (не «mappin»: им в
    /// строках обозначен адрес, не «прочая» камера).
    private nonisolated static let cameraDiscSymbols: Set<String> = [
        "camera.fill", "sensor.tag.radiowaves.forward.fill", "light.beacon.max.fill",
        "dot.radiowaves.left.and.right", "shield.lefthalf.filled",
    ]

    /// Явный `.camera` — строка о камере: любой глиф типа (и «speedometer»
    /// радара, и «mappin» прочего) рисуется диском своего типа.
    static func look(symbol: String, tint: Color, tone: IconTone?, glyphStyle: Bool = false) -> Look {
        if glyphStyle { return .glyph(CameraGlyph(symbol: symbol)) }
        if let tone { return tone == .camera ? cameraLook(symbol, anyType: true) ?? .tile(.camera) : .tile(tone) }
        if tint == Theme.textTertiary { return .quiet }
        if let camera = cameraLook(symbol, anyType: false) { return camera }
        return .tile(of(tint: tint, symbol: symbol) ?? of(symbol: symbol))
    }

    private static func cameraLook(_ symbol: String, anyType: Bool) -> Look? {
        guard anyType || cameraDiscSymbols.contains(symbol), let glyph = CameraGlyph(symbol: symbol) else { return nil }
        return .camera(glyph)
    }
}

// MARK: - Виды мест

extension Venue.Kind {
    /// Топливо различается между собой (бензин синий, метан бирюзово-голубой,
    /// пропан янтарный, ток зелёный); остальные — по группе: транспорт синий,
    /// еда и покупки янтарные, здоровье зелёное, авто-услуги и прочее — графит.
    var tone: IconTone {
        switch self {
        case .fuel, .parking, .metro, .station, .airport, .hotel: return .route
        case .cng: return .map
        case .lpg, .food, .market, .atm, .supermarket, .mall: return .money
        case .charging, .pharmacy, .hospital: return .trip
        case .carWash, .carRepair, .tyres, .place, .university, .government: return .system
        }
    }
}

extension VehicleEnergy {
    /// Тон машины — тон её первого вида топлива: чип «Рядом», плитка меню,
    /// строка списка и карточка машины одного вида красятся одинаково.
    var tone: IconTone { (stops.first ?? .fuel).tone }
}

extension PlaceSlot {
    /// Дом — синий маршрута, Работа — янтарь (те же смыслы, что `Theme.Icon.home/work`).
    var tone: IconTone { self == .home ? .route : .money }
}

extension FrequentPlaces.Kind {
    /// Догадка «Домой» / «На работу» — тоном своего места (чип дока и строки поездки).
    var tone: IconTone { self == .home ? PlaceSlot.home.tone : PlaceSlot.work.tone }
}

// MARK: - Плитка

/// Значок в плитке: глиф тона на его мягкой подложке, радиус по размеру
/// (`Theme.cornerTile`). Без тени и материала — плитка стоит и над картой.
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
                        in: RoundedRectangle(cornerRadius: Theme.cornerTile(size), style: .continuous))
            .accessibilityHidden(true)
    }
}

extension RecentPlaceLook {
    var tone: IconTone {
        switch self {
        case .home: return PlaceSlot.home.tone
        case .work: return PlaceSlot.work.tone
        case .venue(let kind): return kind.tone
        case .point: return .system
        case .address: return .route
        }
    }
}
