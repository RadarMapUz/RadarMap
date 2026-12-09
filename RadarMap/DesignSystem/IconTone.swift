//
//  IconTone.swift
//  RadarMap
//
//  Тон плитки значка (09.12, владелец: «красочность добавь»): белый глиф в
//  залитой скруглённой плитке, цвет — по смыслу, семь тонов. Квадрат, а не
//  круг: круг с глифом камеры — это камера на карте, и значок типа камеры в
//  строке остаётся значком CameraEmblem (круг или ромб с кантом). Макет и таблица цветов —
//  docs/design_catalog.md, правило 1.4.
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

    /// Заливка плитки, «день / ночь». Белый глиф на ней ≥ 4,5:1, ночью
    /// плитка ≥ 2,7:1 к листу; ни один тон, кроме камеры, не ближе ΔE 25 к
    /// красному камеры, посту ДПС и «прочему» (PaletteTests).
    nonisolated var fillPair: WidgetPalette.Pair {
        switch self {
        case .route:  return .init(light: 0x1F66D1, dark: 0x2F6FD6)
        case .map:    return .init(light: 0x0A6E9E, dark: 0x0E72A3)
        case .trip:   return .init(light: 0x1C7A43, dark: 0x23804A)
        case .money:  return .init(light: 0x9A5B00, dark: 0xA05F00)
        case .sound:  return .init(light: 0xB0306E, dark: 0xB33873)
        case .system: return .init(light: 0x6B6760, dark: 0x726E67)
        case .camera: return WidgetPalette.dangerFill
        }
    }

    /// Тот же тон без плитки — глиф на подложке (чип дока, капсула):
    /// ≥ 4,5:1 к поверхности и тихой плашке в обеих темах.
    nonisolated var inkPair: WidgetPalette.Pair {
        switch self {
        case .route:  return .init(light: 0x1F66D1, dark: 0x5FA2FF)
        case .map:    return .init(light: 0x0A6E9E, dark: 0x5CC0EA)
        case .trip:   return .init(light: 0x177A41, dark: 0x4CC27A)
        // Ночью не #E59A40: тот был в ΔE 23 от янтаря свежей треноги.
        case .money:  return .init(light: 0x9A5800, dark: 0xDA9240)
        case .sound:  return .init(light: 0xB0306E, dark: 0xF27BB0)
        case .system: return WidgetPalette.secondary
        case .camera: return WidgetPalette.danger
        }
    }

    var fill: Color { Self.fills[self] ?? Theme.quietFill }
    var ink: Color { Self.inks[self] ?? Theme.textSecondary }

    // Один Color на тон: адаптивный цвет собирается один раз, а не в каждом body.
    private static let fills: [IconTone: Color] =
        Dictionary(uniqueKeysWithValues: allCases.map { ($0, Theme.adaptive($0.fillPair)) })
    private static let inks: [IconTone: Color] =
        Dictionary(uniqueKeysWithValues: allCases.map { ($0, Theme.adaptive($0.inkPair)) })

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

/// Значок в плитке: белый глиф на заливке тона, радиус по размеру
/// (`Theme.cornerTile`). Без тени и материала — плитка стоит и над картой.
struct IconTile: View {
    let symbol: String
    let tone: IconTone
    var size: CGFloat = RowMetrics.badge
    /// Белая кайма — плитка на синей заливке выбранного чипа (иначе синяя
    /// плитка маршрута сливается с `accentFill`).
    var rim = false

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerTile(size), style: .continuous)
        Image(systemName: symbol)
            .font(.system(size: size * 0.5, weight: .semibold))
            .foregroundStyle(Theme.onAccentFill)
            .frame(width: size, height: size)
            .background(tone.fill, in: shape)
            .overlay { if rim { shape.strokeBorder(Theme.onAccentFill, lineWidth: 1.5) } }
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
