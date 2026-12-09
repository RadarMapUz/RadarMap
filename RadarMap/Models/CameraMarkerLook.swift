//
//  CameraMarkerLook.swift
//  RadarMap
//
//  Облик камеры на карте — вариант D «Яркие камеры» (владелец, 09.12: «Серыми
//  делаю треноги, а все камеры из базы — яркими»). До 09.12 спокойная камера
//  была графитовой точкой, и на снимках CarPlay камеры выглядели неактивными.
//    * камеры из базы (камера, радар, интеллектуальная, пост, «прочее») — всегда
//      в цвете своего типа: ниже шва — цветная точка, с шва — диск 20 pt с
//      глифом, на пути — булавка 28, тревога — булавка 36 с ореолом;
//    * тренога и передвижной радар (отметки водителей) — ромб: свежая
//      (TripodFreshness.isActive, владелец 09.12: «если кто-то указал —
//      активная, цветная; потом становится серой, гаснет, но остаётся») —
//      янтарный с тёмным глифом, погасшая — графитовый (днём тёмный, ночью
//      светлый); неподтверждённая — ещё пунктир и «?» в обоих состояниях
//      (это доверие, а не свежесть); в тревоге — красный ромб, опасность
//      впереди не бывает серой;
//    * ДТП — красный треугольник;
//    * своя камера — тот же яркий облик и галочка рядом, в тревоге тоже.
//  Иерархия — размером: тревога > на пути > спокойная.
//
//  Ни одна камера не пропадает: значок виден на любом полотне в обе темы
//  (заливка или кант ≥ 3:1, тест), рисуется поверх подписей. Понижение — по
//  пути и расстоянию, никогда по направлению.
//
//  Булавка стоит остриём на точке камеры (`anchor` = bottom): ореол
//  тревоги и пометки сдвинуты к её голове.
//
//  Чистая логика; CameraMarkerLookTests.
//

import Foundation

nonisolated enum CameraMarkerLook {

    enum Tier: String, Equatable, Sendable {
        case calm, path, alert
    }

    /// Форма значка на карте.
    enum Figure: String, Equatable, Sendable {
        /// Камера из базы: диск вне пути, булавка на пути и в тревоге.
        case pin
        /// Тренога и передвижной радар.
        case diamond
        /// ДТП.
        case triangle
    }

    static func figure(_ glyph: CameraGlyph) -> Figure {
        switch glyph {
        case .tripod, .mobileRadar: return .diamond
        case .accident:             return .triangle
        case .camera, .post, .other: return .pin
        }
    }

    // MARK: - Цвета

    static let whiteRGB: UInt32 = 0xFFFFFF
    /// Тревога — красный камеры.
    static let alertRGB: UInt32 = CameraEmblem.alertRGB
    /// Тёмный глиф на светлой ночной заливке.
    static let nightInkRGB: UInt32 = WidgetPalette.alertSurface
    /// Отметка водителей — графит: днём тёмный (цвет типа), ночью светлый.
    static let liveDayRGB: UInt32 = CameraGlyph.tripod.fillRGB
    static let liveNightRGB: UInt32 = CameraEmblem.graphiteBare
    /// Пунктир неподтверждённой днём — тёмный: белый на светлой карте не виден.
    static let liveRimDayRGB: UInt32 = 0x1C1C1E
    /// Свежая отметка водителей — янтарь с тёмным глифом (CameraEmblem). Кант
    /// днём тёмный: янтарь на светлой карте 2:1, белый кант там не виден
    /// (так же было у треноги до 09.12); ночью — белый.
    static let liveActiveRGB: UInt32 = CameraEmblem.liveActiveRGB
    static let liveActiveInkRGB: UInt32 = CameraEmblem.liveActiveInk

    /// Заливка камеры из базы — цвет типа (CameraGlyph.fillRGB: камера
    /// красная, пост фиолетовый, «прочее» бирюзовое), одна на обе темы: белый
    /// глиф, белый кант отделяет её от любого полотна.
    static func pinFill(_ glyph: CameraGlyph) -> UInt32 { glyph.fillRGB }

    static func liveFill(daylight: Bool, active: Bool = false) -> UInt32 {
        active ? liveActiveRGB : daylight ? liveDayRGB : liveNightRGB
    }
    static func liveInk(daylight: Bool, active: Bool = false) -> UInt32 {
        active ? liveActiveInkRGB : daylight ? whiteRGB : nightInkRGB
    }
    /// Сплошной кант ромба: белый, у свежей днём — тёмный.
    static func liveRim(daylight: Bool, active: Bool) -> UInt32 {
        active && daylight ? liveRimDayRGB : whiteRGB
    }
    /// Пунктир неподтверждённой — двухцветный, тёмный с белым, в обе темы:
    /// одноцветный тёмный терялся на тёмном асфальте поездки днём (телефон и
    /// машина, стиль A), белый — на светлой карте.
    static let liveDashRGB: (UInt32, UInt32) = (liveRimDayRGB, whiteRGB)

    // MARK: - Растры

    /// Облик значка: рисует CameraIconArt.marker (CameraMarkerArt).
    struct Raster: Equatable, Sendable {
        /// `disc` — диск с глифом (камера вне пути).
        enum Shape: Equatable, Sendable { case disc, pin, diamond, triangle }
        let suffix: String
        let shape: Shape
        /// Сторона (pt): диаметр диска, головы булавки, ромба, треугольника.
        let side: Double
        let fill: UInt32
        let ink: UInt32
        let rim: UInt32
        /// Пунктирный кант — неподтверждённая отметка водителей.
        var dashed = false
        /// Второй цвет пунктира: штрихи `rim` чередуются со штрихами этого
        /// цвета, и пунктир виден и на светлой карте, и на тёмном асфальте.
        var rimAlt: UInt32?
        /// Без глифа — точка-ромб места треноги на обзоре.
        var plain = false
        /// Своя толщина канта (pt); nil — по форме.
        var rimPoints: Double?
        /// Только контур, без заливки — место треноги.
        var hollow = false
    }

    /// Кант диска, pt (CameraMarkerArt).
    static let discRimPoints: Double = 1.6
    /// Диск камеры вне пути — по нижнему пределу глифа.
    static let discSide: Double = AppConfig.carMarkerGlyphMinPoints
    static let pinSide: Double = 28
    static let pinAlertSide: Double = 36
    static let diamondSide: Double = 30
    static let diamondAlertSide: Double = 38
    static let triangleSide: Double = 28
    static let triangleCalmSide: Double = 24
    static let triangleAlertSide: Double = 36

    /// Голова булавки над остриём: остриё — на 0.32 стороны ниже головы.
    static let pinTipShare: Double = 0.32

    /// Радиус ореола тревоги на телефоне, pt.
    static let haloRadius: Double = 26
    /// Непрозрачность ореола тревоги: тревога отличается от камеры на пути не
    /// только размером (обе красные) — ещё ореолом и толстым белым кольцом.
    static let haloOpacity: Double = 0.3
    /// Толстое белое кольцо тревоги — доля стороны (у пути кант ≈ 0,08).
    static let alertRimShare: Double = 0.14
    /// Непрозрачность неподтверждённой отметки водителей: пунктир и «?»
    /// говорят «слух», а заливка остаётся плотной — призрак не путается с
    /// пустым ромбом места треноги.
    static let ghostOpacity: Double = 0.85

    // MARK: - Размер по экрану (Р7, план 29.11)

    /// Сторона растра облика (pt): диск вне пути, голова булавки, ромб, треугольник.
    static func side(_ figure: Figure, tier: Tier) -> Double {
        switch (figure, tier) {
        case (.pin, .calm):      return discSide
        case (.pin, .path):      return pinSide
        case (.pin, .alert):     return pinAlertSide
        case (.diamond, .alert): return diamondAlertSide
        case (.diamond, _):      return diamondSide
        case (.triangle, .calm): return triangleCalmSide
        case (.triangle, .path): return triangleSide
        case (.triangle, .alert): return triangleAlertSide
        }
    }

    /// Множитель значка на экране с множителем `markers` (CarMapStyle.Scale):
    /// мельче телефона, но значок с глифом не мельче carMarkerGlyphMinPoints, и
    /// крупнее телефона предел значок не делает. Порядок «тревога > на пути >
    /// спокойная» сохраняется (CameraMarkerLookTests).
    static func iconScale(_ figure: Figure, tier: Tier, markers: Double) -> Double {
        guard markers < 1 else { return markers }
        return min(1, max(markers, minSide(figure, tier: tier, markers: markers) / side(figure, tier: tier)))
    }

    /// Нижний предел стороны значка в машине, pt. Булавка на пути — ещё и на
    /// carMarkerTierGapPoints крупнее диска спокойной камеры: на плитке оба
    /// упирались бы в предел глифа и сливались.
    static func minSide(_ figure: Figure, tier: Tier, markers: Double) -> Double {
        switch (figure, tier) {
        case (.pin, .path):
            return max(AppConfig.carMarkerGlyphMinPoints,
                       shownSide(.pin, tier: .calm, markers: markers) + AppConfig.carMarkerTierGapPoints)
        default: return AppConfig.carMarkerGlyphMinPoints
        }
    }

    /// Сторона значка на экране, pt.
    static func shownSide(_ figure: Figure, tier: Tier, markers: Double) -> Double {
        side(figure, tier: tier) * iconScale(figure, tier: tier, markers: markers)
    }

    /// Ореол тревоги на экране: радиус и подъём к голове булавки, pt.
    static func halo(_ figure: Figure, markers: Double) -> (radius: Double, lift: Double) {
        let scale = iconScale(figure, tier: .alert, markers: markers)
        let lift = figure == .pin ? pinHeadLift(side: pinAlertSide) * scale : 0
        return (haloRadius * scale, lift)
    }

    /// Центр головы булавки над точкой камеры (pt).
    static func pinHeadLift(side: Double) -> Double { side * (0.5 + pinTipShare) }

    /// Все облики значка глифа на карте (имя картинки = основа + suffix).
    static func rasters(_ glyph: CameraGlyph) -> [Raster] {
        switch figure(glyph) {
        case .pin:
            let theme: [(String, Bool)] = [("-d", true), ("-n", false)]
            return theme.map { suffix, _ in
                Raster(suffix: "-calm" + suffix, shape: .disc, side: discSide, fill: pinFill(glyph), ink: whiteRGB,
                       rim: whiteRGB)
            } + theme.map { suffix, _ in
                Raster(suffix: suffix, shape: .pin, side: pinSide, fill: pinFill(glyph), ink: whiteRGB, rim: whiteRGB)
            } + [Raster(suffix: "-alert", shape: .pin, side: pinAlertSide, fill: alertRGB, ink: whiteRGB, rim: whiteRGB,
                        rimPoints: pinAlertSide * alertRimShare)]
        case .diamond:
            // Погасшая и свежая × подтверждённая и нет × день и ночь, плюс тревога.
            let looks = [false, true].flatMap { active in
                [false, true].flatMap { ghost in
                    [true, false].map { daylight in
                        Raster(suffix: suffix(.diamond, tier: .calm, daylight: daylight, ghost: ghost, active: active),
                               shape: .diamond, side: diamondSide,
                               fill: liveFill(daylight: daylight, active: active),
                               ink: liveInk(daylight: daylight, active: active),
                               rim: ghost ? liveDashRGB.0 : liveRim(daylight: daylight, active: active),
                               dashed: ghost, rimAlt: ghost ? liveDashRGB.1 : nil)
                    }
                }
            }
            return looks + [Raster(suffix: "-alert", shape: .diamond, side: diamondAlertSide, fill: alertRGB,
                                   ink: whiteRGB, rim: whiteRGB, rimPoints: diamondAlertSide * alertRimShare)]
        case .triangle:
            let fill = glyph.fillRGB, ink = glyph.inkRGB
            return [
                Raster(suffix: "-calm", shape: .triangle, side: triangleCalmSide, fill: fill, ink: ink, rim: whiteRGB),
                Raster(suffix: "", shape: .triangle, side: triangleSide, fill: fill, ink: ink, rim: whiteRGB),
                Raster(suffix: "-alert", shape: .triangle, side: triangleAlertSide, fill: fill, ink: ink, rim: whiteRGB,
                       rimPoints: triangleAlertSide * alertRimShare),
            ]
        }
    }

    // MARK: - Место треноги (план 03.12, этап 4)

    /// «Здесь часто ставят треногу»: только тонкий серый контур ромба с глифом,
    /// без заливки. Ромб — тренога, диск —
    /// камера; залитый (янтарь свежей, графит погасшей) — стоит сейчас
    /// (призрак тоже залит, плотность ghostOpacity), пустой контур — ставят часто.
    static let placeSide: Double = 24
    static let placeDotSide: Double = 11
    /// Серый канта и глифа днём — ≥ 3:1 к любому полотну дневной карты.
    static let placeDayRGB: UInt32 = 0x5F6874
    /// Ночью светлее — ≥ 3:1 к ночной магистрали.
    static let placeNightRGB: UInt32 = 0xC3CAD3
    /// Контур места тоньше канта живой треноги (pt). Прозрачности у места нет:
    /// контур 1,4 pt и так тих, а при α < 1 он терял 3:1 к полотну.
    static let placeRimPoints: Double = 1.4

    /// Облики места: значок и точка, день и ночь (имя = основа + suffix).
    static var placeRasters: [Raster] {
        [
            Raster(suffix: "-d", shape: .diamond, side: placeSide, fill: placeDayRGB, ink: placeDayRGB,
                   rim: placeDayRGB, rimPoints: placeRimPoints, hollow: true),
            Raster(suffix: "-n", shape: .diamond, side: placeSide, fill: placeNightRGB, ink: placeNightRGB,
                   rim: placeNightRGB, rimPoints: placeRimPoints, hollow: true),
            Raster(suffix: "-dot-d", shape: .diamond, side: placeDotSide, fill: placeDayRGB, ink: placeDayRGB,
                   rim: placeDayRGB, plain: true, rimPoints: placeRimPoints, hollow: true),
            Raster(suffix: "-dot-n", shape: .diamond, side: placeDotSide, fill: placeNightRGB, ink: placeNightRGB,
                   rim: placeNightRGB, plain: true, rimPoints: placeRimPoints, hollow: true),
        ]
    }

    static let placeImageBase = "radar-tripod-place"

    static func placeIcon(daylight: Bool) -> String { placeImageBase + (daylight ? "-d" : "-n") }
    static func placeDot(daylight: Bool) -> String { placeImageBase + (daylight ? "-dot-d" : "-dot-n") }

    static let ghostBadge = "radar-badge-ghost"
    static let ownBadge = "radar-badge-own"

    /// Слой пометок: нижний (под значками) — только галочка своей камеры вне
    /// пути, чтобы не ложиться на булавку тревоги соседней; верхний — всё
    /// остальное, в том числе «?» треноги вне пути (под своим ромбом она
    /// терялась).
    static func badgeLayer(tier: Tier) -> String { tier == .calm ? "camera-badges-calm" : "camera-badges" }
    static var badgeLayers: [String] { [badgeLayer(tier: .calm), badgeLayer(tier: .path)] }

    /// Камеры на нашем пути. По маршруту — впереди по линии (проехавшие
    /// позади больше не наши); без маршрута или сверх него — ближайшая на
    /// нашей дороге.
    /// - Parameters:
    ///   - route: камеры маршрута и метры от старта по линии.
    ///   - progress: где мы на линии; nil — маршрута нет.
    ///   - passedTolerance: сколько метров позади камера ещё «наша» (GPS).
    static func pathIDs(route: [(id: Int, along: Double)], progress: Double?,
                        passedTolerance: Double, nearest: Int?) -> Set<Int> {
        var ids = Set<Int>()
        if let progress {
            for camera in route where camera.along >= progress - passedTolerance {
                ids.insert(camera.id)
            }
        }
        if let nearest { ids.insert(nearest) }
        return ids
    }

    static func tier(id: Int, alert: Int?, path: Set<Int>) -> Tier {
        if id == alert { return .alert }
        return path.contains(id) ? .path : .calm
    }

    /// Основа имени картинки в стиле: одна на глиф.
    static func imageBase(_ glyph: CameraGlyph) -> String {
        "radar-camera-" + glyph.rawValue
    }

    /// Имя картинки в стиле: основа + облик из `rasters`.
    /// - Parameters:
    ///   - ghost: неподтверждённая отметка водителей — пунктир у ромба.
    ///   - active: свежая отметка водителей — янтарный ромб (иначе графит).
    static func icon(glyph: CameraGlyph, tier: Tier, daylight: Bool, ghost: Bool = false,
                     active: Bool = false) -> String {
        imageBase(glyph) + suffix(figure(glyph), tier: tier, daylight: daylight, ghost: ghost, active: active)
    }

    static func suffix(_ figure: Figure, tier: Tier, daylight: Bool, ghost: Bool, active: Bool = false) -> String {
        let theme = daylight ? "-d" : "-n"
        switch (figure, tier) {
        case (_, .alert):         return "-alert"
        case (.pin, .calm):       return "-calm" + theme
        case (.pin, .path):       return theme
        case (.diamond, _):       return (active ? "-on" : "") + (ghost ? "-ghost" : "") + theme
        case (.triangle, .calm):  return "-calm"
        case (.triangle, .path):  return ""
        }
    }

    /// Якорь значка: булавка стоит остриём на точке камеры, диск и остальное — центром.
    static func anchor(_ figure: Figure, tier: Tier) -> String {
        figure == .pin && tier != .calm ? "bottom" : "center"
    }

    /// Рисовать ли отметку водителей «призраком» (полупрозрачной, с «?»).
    /// Своя свежая — нет (02.11): водитель только что видел треногу сам, а
    /// карта рисовала её сомнением, как чужой слух. Голос и запись проездов
    /// это не трогает — только картинка.
    static func isGhost(unconfirmed: Bool, own: Bool) -> Bool {
        unconfirmed && !own
    }

    /// Пометка поверх значка или пусто: «?» у неподтверждённой отметки
    /// водителей, галочка у своей камеры — и в тревоге (09.12): значок тревоги
    /// яркий, как у всех, а галочка говорит, почему голос молчит.
    static func badge(unconfirmed: Bool, familiar: Bool) -> String {
        if unconfirmed { return ghostBadge }
        if familiar { return ownBadge }
        return ""
    }

    /// Где пометка: правый верхний край головы булавки или фигуры (pt от точки).
    static func badgeOffset(_ figure: Figure, tier: Tier) -> (x: Double, y: Double) {
        switch figure {
        case .pin:
            if tier == .calm { return (discSide * 0.55, -discSide * 0.55) }
            let side = tier == .alert ? pinAlertSide : pinSide
            return (side * 0.42, -(pinHeadLift(side: side) + side * 0.42))
        case .diamond:
            let side = tier == .alert ? diamondAlertSide : diamondSide
            return (side * 0.42, -side * 0.42)
        case .triangle:
            let side = tier == .alert ? triangleAlertSide : tier == .calm ? triangleCalmSide : triangleSide
            return (side * 0.42, -side * 0.42)
        }
    }

    /// Ключ места пометки в стиле (`camera-badges`, `icon-offset` по match).
    static func badgePlace(_ figure: Figure, tier: Tier) -> String {
        figure.rawValue + "-" + tier.rawValue
    }

    static var badgePlaces: [(key: String, offset: (x: Double, y: Double))] {
        [Figure.pin, .diamond, .triangle].flatMap { figure in
            [Tier.calm, .path, .alert].map { (badgePlace(figure, tier: $0), badgeOffset(figure, tier: $0)) }
        }
    }

    /// Цвет точки мелкого масштаба — тот же язык, что значок: камера из базы
    /// в цвете типа, отметка водителей — янтарь свежей и графит погасшей,
    /// тревога — красный.
    static func dotColor(glyph: CameraGlyph, tier: Tier, daylight: Bool, active: Bool = false) -> String {
        if tier == .alert { return hex(alertRGB) }
        switch figure(glyph) {
        case .pin:      return hex(pinFill(glyph))
        case .diamond:  return hex(liveFill(daylight: daylight, active: active))
        case .triangle: return hex(glyph.fillRGB)
        }
    }

    static func hex(_ rgb: UInt32) -> String { String(format: "#%06X", rgb) }

    /// Порядок рисования: тревога поверх всего, отметки водителей — поверх
    /// камер на пути, те — поверх спокойных (symbol-sort-key при
    /// allow-overlap: больший ключ лежит сверху).
    static func sortKey(_ tier: Tier, figure: Figure = .pin) -> Int {
        switch tier {
        case .alert: return 3
        case .path:  return figure == .diamond ? 2 : 1
        case .calm:  return figure == .diamond ? 2 : 0
        }
    }
}
