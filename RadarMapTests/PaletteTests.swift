//
//  PaletteTests.swift
//  RadarMapTests
//
//  Палитра под замером, а не под честное слово.
//
//  Тема объявляет два правила: цвет кодирует СОСТОЯНИЕ, а тип объекта —
//  глиф, и «приглушённое семейство типов не спорит с состояниями». Правила
//  верные, но до сих пор их соблюдение держалось на внимательности: цвет
//  поста ДПС и акцент разошлись до ΔE = 12 (то есть сошлись), и заметить это
//  глазом было нельзя — оба голубые, отличаются яркостью.
//
//  Здесь считается ΔE в CIELAB и контраст по WCAG. Числа приблизительные
//  (ΔE76, D65, sRGB), но для вопроса «эти два цвета различимы?» их хватает:
//  ошибка метрики — единицы, а ловим мы разрывы в десятки.
//
//  С 7 октября палитра адаптивная (светлая днём, графит ночью): каждое
//  правило проверяется в ОБЕИХ темах — цвет разрешается под стиль вручную.
//

import SwiftUI
import UIKit
import XCTest
@testable import RadarMap

final class PaletteTests: XCTestCase {

    // MARK: - Измерения

    /// Тема, в которой сейчас меряем (адаптивные токены разрешаются под неё).
    private var style: UIUserInterfaceStyle = .dark

    private func components(_ color: Color) -> (Double, Double, Double) {
        let ui = UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: style))
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        ui.getRed(&r, green: &g, blue: &b, alpha: &a)
        return (Double(r), Double(g), Double(b))
    }

    /// Прогнать проверку в обеих темах.
    private func inBothThemes(_ check: (String) -> Void) {
        for theme in [UIUserInterfaceStyle.light, .dark] {
            style = theme
            check(theme == .light ? "днём" : "ночью")
        }
    }

    private func linear(_ c: Double) -> Double {
        c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
    }

    private func luminance(_ color: Color) -> Double {
        let (r, g, b) = components(color)
        return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
    }

    private func contrast(_ a: Color, _ b: Color) -> Double {
        let la = luminance(a), lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private func lab(_ color: Color) -> (Double, Double, Double) {
        let (r0, g0, b0) = components(color)
        let r = linear(r0), g = linear(g0), b = linear(b0)
        let x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047
        let y = 0.2126 * r + 0.7152 * g + 0.0722 * b
        let z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883
        func f(_ t: Double) -> Double { t > 0.008856 ? pow(t, 1.0 / 3) : 7.787 * t + 16.0 / 116 }
        let fx = f(x), fy = f(y), fz = f(z)
        return (116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz))
    }

    private func deltaE(_ a: Color, _ b: Color) -> Double {
        let (l1, a1, b1) = lab(a), (l2, a2, b2) = lab(b)
        return ((l1 - l2) * (l1 - l2) + (a1 - a2) * (a1 - a2) + (b1 - b2) * (b1 - b2)).squareRoot()
    }

    /// ΔE при дейтеранопии (матрица Machado 2009, полная тяжесть).
    private func deltaEDeutan(_ a: Color, _ b: Color) -> Double {
        func simulated(_ color: Color) -> (Double, Double, Double) {
            let (r0, g0, b0) = components(color)
            let r = linear(r0), g = linear(g0), b = linear(b0)
            let m = [[0.367322, 0.860646, -0.227968],
                     [0.280085, 0.672501, 0.047413],
                     [-0.011820, 0.042940, 0.968881]]
            let out = m.map { min(1, max(0, $0[0] * r + $0[1] * g + $0[2] * b)) }
            let x = (0.4124 * out[0] + 0.3576 * out[1] + 0.1805 * out[2]) / 0.95047
            let y = 0.2126 * out[0] + 0.7152 * out[1] + 0.0722 * out[2]
            let z = (0.0193 * out[0] + 0.1192 * out[1] + 0.9505 * out[2]) / 1.08883
            func f(_ t: Double) -> Double { t > 0.008856 ? pow(t, 1.0 / 3) : 7.787 * t + 16.0 / 116 }
            return (116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z)))
        }
        let (l1, a1, b1) = simulated(a), (l2, a2, b2) = simulated(b)
        return ((l1 - l2) * (l1 - l2) + (a1 - a2) * (a1 - a2) + (b1 - b2) * (b1 - b2)).squareRoot()
    }

    // MARK: - Наборы

    private var states: [(String, Color)] {
        [("accent", Theme.accent), ("warning", Theme.warning),
         ("danger", Theme.danger), ("success", Theme.success)]
    }

    /// Заливки значков (29.C2): камера — одна на все типы камер; пост и ДТП;
    /// графит погасшей треноги и передвижного радара (09.12) и янтарь свежей.
    private var types: [(String, Color)] {
        [("camera", Theme.Types.camera), ("post", Theme.Types.post), ("accident", Theme.Types.accident),
         ("live", Theme.Types.live), ("liveActive", Theme.Types.liveActive)]
    }

    /// Тип камеры → его заливка и глиф на ней (как рисует маркер). С 29.C —
    /// и ДТП с «прочим»: у них тоже значок «Монета» с белым глифом.
    private var markers: [(String, Color, Color)] {
        [(CameraType.stationaryCamera, "camera"), (.stationaryRadar, "radar"),
         (.intelligentRadar, "intelligent"), (.mobileRadar, "mobile"), (.dpsPost, "post"),
         (.tripod, "tripod"), (.accident, "accident"), (.other(""), "other")]
            .map { ($0.1, $0.0.tint, $0.0.glyphTint) }
    }

    // MARK: - Правила

    /// Цвет состояния бывает ТЕКСТОМ — он читается и на фоне, и на карточке,
    /// в обеих темах. Порог WCAG AA — 4.5.
    func testStatesAreReadableEverywhere() {
        inBothThemes { theme in
            for (name, colour) in states {
                XCTAssertGreaterThanOrEqual(contrast(colour, Theme.surface), 4.5,
                                            "\(name) не читается на карточке \(theme)")
                XCTAssertGreaterThanOrEqual(contrast(colour, Theme.background), 4.5,
                                            "\(name) не читается на фоне \(theme)")
            }
            for (name, colour) in [("textPrimary", Theme.textPrimary), ("textSecondary", Theme.textSecondary),
                                   ("textTertiary", Theme.textTertiary)] {
                XCTAssertGreaterThanOrEqual(contrast(colour, Theme.surface), 4.5, "\(name) \(theme)")
                XCTAssertGreaterThanOrEqual(contrast(colour, Theme.background), 4.5, "\(name) \(theme)")
            }
        }
    }

    /// Главная кнопка («Кобальт», 18.12): белый на кобальте днём, тёмно-синий
    /// на светло-синем ночью — не ниже 7:1, в том числе в нажатом состоянии.
    func testActionButtonIsReadable() {
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(contrast(Theme.onAction, Theme.action), 7, theme)
            XCTAssertGreaterThanOrEqual(contrast(Theme.onAction, Theme.actionPressed), 7, "нажатая \(theme)")
        }
    }

    /// Синяя заливка (карточка манёвра, синие кнопки) несёт БЕЛЫЙ текст в
    /// обеих темах. Ради этого заливка — отдельный токен: ночной `accent`
    /// светлый, и белое на нём читалось бы 2,4:1.
    func testFilledAccentCarriesWhiteText() {
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(contrast(Theme.onAccentFill, Theme.accentFill), 4.5,
                                        "белый на синей заливке \(theme)")
            XCTAssertGreaterThanOrEqual(contrast(Theme.onAccentFillSecondary, Theme.accentFill), 4.5,
                                        "вторая строка на синей заливке \(theme)")
        }
    }

    /// Белый текст на красной и зелёной заливке («Стоп», «Завершить поездку»,
    /// «Да»/«Нет» на приборке) читается в обеих темах. Ночные `danger` и
    /// `success` светлые, белое на них было 2,2–2,6:1 — поэтому заливки свои.
    func testStateFillsCarryWhiteText() {
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(contrast(Color.white, Theme.dangerFill), 4.5,
                                        "белый на красной заливке \(theme)")
            XCTAssertGreaterThanOrEqual(contrast(Color.white, Theme.successFill), 4.5,
                                        "белый на зелёной заливке \(theme)")
        }
    }

    /// Цветные шапки листов (BandHeader): белый заголовок на каждой заливке
    /// раздела и подпись `Band.ink` (белый 88 %) — не ниже 4,5:1 в обеих темах.
    func testBandFillsCarryWhiteText() {
        let fills: [(String, Color)] = [
            ("Итоги", Theme.Band.itogi), ("Настройки", Theme.Band.settings),
            ("Штрафы", Theme.Band.fines), ("рейтинг 87", Theme.Band.score(87)),
            ("рейтинг 70", Theme.Band.score(70)), ("рейтинг 40", Theme.Band.score(40)),
        ]
        inBothThemes { theme in
            for (name, fill) in fills {
                XCTAssertGreaterThanOrEqual(contrast(Theme.onAccentFill, fill), 4.5,
                                            "белый на шапке «\(name)» \(theme)")
                let (r, g, b) = components(fill)
                let ink = Color(red: 0.88 + 0.12 * r, green: 0.88 + 0.12 * g, blue: 0.88 + 0.12 * b)
                XCTAssertGreaterThanOrEqual(contrast(ink, fill), 4.5,
                                            "подпись на шапке «\(name)» \(theme)")
            }
        }
    }

    /// Кольцо превышения у значка «я» — линия `danger` на фоне темы (не текст: порог 3:1).
    func testSpeedRingLineReadable() {
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(contrast(Theme.danger, Theme.background), 3, "кольцо превышения \(theme)")
        }
    }

    /// Превышение на приборе скорости — красная заливка панели с белой
    /// цифрой: отличается от обычной панели светлотой (≥ 3:1), а не только
    /// оттенком, — признак читается и при протанопии.
    func testOverspeedInstrumentDiffersByLightness() {
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(contrast(Theme.dangerFill, Theme.surface), 3,
                                        "заливка превышения против панели \(theme)")
            XCTAssertGreaterThanOrEqual(contrast(Theme.onAccentFill, Theme.dangerFill), 4.5,
                                        "белая цифра на заливке превышения \(theme)")
        }
    }

    /// Маршрут — не «в норме». Он был зелёным, и «твой путь» красился тем же
    /// цветом, что «в лимите»; теперь синий, и это держит тест.
    func testRouteIsNotTheSuccessColour() {
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(deltaE(Theme.route, Theme.success), 40,
                                        "маршрут сливается с «в норме» \(theme)")
        }
    }

    /// Маркер камеры на линии маршрута читается отдельно от неё.
    func testMarkersStandOutOnTheRoute() {
        inBothThemes { theme in
            for (name, type) in types {
                XCTAssertGreaterThanOrEqual(deltaE(type, Theme.route), 25,
                                            "маркер \(name) тонет в линии маршрута \(theme)")
            }
        }
    }

    /// Значок на маркере читается: белый на тёмных заливках, тёмный на радаре.
    func testMarkerGlyphsAreReadable() {
        inBothThemes { theme in
            for (name, fill, glyph) in markers {
                XCTAssertGreaterThanOrEqual(contrast(glyph, fill), 4.5, "значок на \(name) \(theme)")
            }
        }
    }

    /// Состояния различимы между собой — иначе цвет ничего не кодирует.
    func testStatesAreDistinguishableFromEachOther() {
        inBothThemes { theme in
            for i in states.indices {
                for j in states.indices where j > i {
                    XCTAssertGreaterThanOrEqual(deltaE(states[i].1, states[j].1), 40,
                        "\(states[i].0) и \(states[j].0) слишком близки \(theme)")
                }
            }
        }
    }

    /// «Внимание» формой (кольцо, полоса, точка): графике хватает 3:1 к фону и
    /// карточке, от нормы и штрафа оно отстоит не меньше, чем состояния между собой,
    /// а ночью это тот же `warning` — ночная тема не меняется.
    func testWarningMarkIsAShapeColour() {
        inBothThemes { theme in
            for (name, base) in [("background", Theme.background), ("surface", Theme.surface)] {
                XCTAssertGreaterThanOrEqual(contrast(Theme.warningMark, base), 3,
                    "warningMark на \(name) \(theme)")
            }
            XCTAssertGreaterThanOrEqual(deltaE(Theme.warningMark, Theme.success), 40, "к success \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(Theme.warningMark, Theme.danger), 40, "к danger \(theme)")
        }
        // Днём текстовый warning при дейтеранопии сливается с danger (ΔE 7,2);
        // форме, у которой нет подписи рядом, этого мало.
        style = .light
        XCTAssertGreaterThanOrEqual(deltaEDeutan(Theme.warningMark, Theme.danger), 15, "дейтеранопия днём")
        XCTAssertGreaterThan(deltaEDeutan(Theme.warningMark, Theme.danger),
                             deltaEDeutan(Theme.warning, Theme.danger), "дейтеранопия днём")
        style = .dark
        XCTAssertLessThan(deltaE(Theme.warningMark, Theme.warning), 0.5, "ночью warningMark = warning")
        style = .light
        XCTAssertGreaterThan(luminance(Theme.warningMark), luminance(Theme.warning),
                             "днём warningMark светлее текстового warning")
    }

    /// Маркер не должен читаться элементом интерфейса.
    ///
    /// Пост ДПС когда-то отстоял от `accent` на ΔE 12, а в первом наброске
    /// новой палитры так же сел «интеллектуальный» синий — маркер выглядел
    /// кнопкой. Красная «камера» намеренно близка к `danger` (язык Яндекс
    /// Навигатора: камера красная); тревогу несёт ореол и размер маркера,
    /// а не его заливка, поэтому с состояниями тип сверяется только по
    /// цвету интерфейса.
    func testTypesDoNotLookLikeInterface() {
        inBothThemes { theme in
            for (name, type) in types {
                XCTAssertGreaterThanOrEqual(deltaE(type, Theme.accent), 25,
                    "тип \(name) читается как элемент интерфейса \(theme)")
            }
        }
    }

    /// Типы различимы между собой — и при дейтеранопии (у ~6 % водителей).
    /// Их четыре: камера, пост ДПС, ДТП и отметка водителей (90). Камера и
    /// ДТП — оба красные намеренно (красный = опасность впереди) и
    /// различаются ФОРМОЙ (булавка и треугольник) и глифом; цветом от них
    /// отличаются пост и янтарь треноги. Форму держит
    /// testMapFiguresCarryTheKindNotOnlyTheColour.
    func testTypesAreDistinguishableFromEachOther() {
        inBothThemes { theme in
            for i in types.indices {
                for j in types.indices where j > i && !(types[i].0 == "camera" && types[j].0 == "accident") {
                    XCTAssertGreaterThanOrEqual(deltaE(types[i].1, types[j].1), 25,
                        "типы \(types[i].0) и \(types[j].0) слишком близки \(theme)")
                    XCTAssertGreaterThanOrEqual(deltaEDeutan(types[i].1, types[j].1), 15,
                        "типы \(types[i].0) и \(types[j].0) сливаются при дейтеранопии \(theme)")
                }
            }
        }
    }

    /// Красный и зелёный при дейтеранопии СЛИВАЮТСЯ, и это не лечится
    /// палитрой: уводя `success` к бирюзе, мы сажаем его на `accent`.
    ///
    /// Тест не требует невозможного — он фиксирует, что проблема существует,
    /// и тем самым объясняет, почему у состояния есть второй носитель
    /// (`Theme.symbol`). Если однажды палитру всё же разведут, тест упадёт и
    /// напомнит проверить, нужен ли ещё глиф.
    func testRedAndGreenNeedTheSecondCarrier() {
        XCTAssertLessThan(deltaE(Theme.danger, Theme.success), 200)
        // Второй носитель обязан существовать и различать состояния ФОРМОЙ.
        XCTAssertNotNil(Theme.symbol(.alarm))
        XCTAssertNotNil(Theme.symbol(.attention))
        XCTAssertNotEqual(Theme.symbol(.alarm), Theme.symbol(.attention))
        // У нормы значка нет: вечная галочка превращается в фон.
        XCTAssertNil(Theme.symbol(.normal))
        XCTAssertNil(Theme.symbol(.neutral))
    }

    /// Цвет и глиф говорят одно и то же — иначе второй носитель врёт.
    func testColourAndGlyphAgree() {
        // 66 при лимите 60 — штраф заработан.
        XCTAssertEqual(PassStyle.level(speed: 66, limit: 60), .alarm)
        XCTAssertEqual(PassStyle.symbol(speed: 66, limit: 60), Theme.symbol(.alarm))
        XCTAssertEqual(PassStyle.color(speed: 66, limit: 60), Theme.danger)
        // 58 при лимите 60 — чисто, значка нет.
        XCTAssertEqual(PassStyle.level(speed: 58, limit: 60), .normal)
        XCTAssertNil(PassStyle.symbol(speed: 58, limit: 60))
    }

    // MARK: - Знаки-иконки (IconBadge, 12.10)

    /// Глиф знака — не текст, но его ищут глазом: ≥ 3:1 и на карточке, и на
    /// собственной плашке (14 % того же цвета поверх карточки), в обеих темах.
    func testIconTintsAreReadable() {
        let tints: [(String, Color)] = [
            ("speed", Theme.Icon.speed),
            ("money", Theme.Icon.money), ("rating", Theme.Icon.rating), ("camera", Theme.Icon.camera),
            ("work", Theme.Icon.work), ("streak", Theme.Icon.streak),
        ]
        inBothThemes { theme in
            for (name, tint) in tints {
                XCTAssertGreaterThanOrEqual(contrast(tint, Theme.surface), 3, "\(name) на карточке, \(theme)")
            }
        }
    }
}

// MARK: - «Строгий навигатор» (31D, 27.10)

extension PaletteTests {

    /// Красный — только камера (и штраф). Ни выделение, ни заливка, ни один
    /// значок-смысл, кроме камеры, не читается её красным. Прежняя «серия»
    /// (#C2410C) стояла от камеры на ΔE 15 — значок серии выглядел камерой.
    func testOnlyTheCameraIsRed() {
        let others: [(String, Color)] = [
            ("accent", Theme.accent), ("accentFill", Theme.accentFill), ("action", Theme.action),
            ("speed", Theme.Icon.speed),
            ("money", Theme.Icon.money), ("rating", Theme.Icon.rating),
            ("work", Theme.Icon.work), ("streak", Theme.Icon.streak), ("route", Theme.route),
        ]
        inBothThemes { theme in
            for (name, colour) in others {
                XCTAssertGreaterThanOrEqual(deltaE(colour, Theme.Types.camera), 25,
                                            "\(name) читается красным камеры \(theme)")
            }
        }
    }

    /// Нейтральная плашка под значком и текстом: цвет смысла поверх неё
    /// читается так же, как на карточке (≥ 4,5:1, обе темы). Плашка — чернила
    /// с прозрачностью, поэтому меряем её смешанной с карточкой.
    func testQuietFillKeepsTextReadable() {
        inBothThemes { theme in
            let traits = UITraitCollection(userInterfaceStyle: style)
            let ink = UIColor(Theme.quietFill).resolvedColor(with: traits)
            let card = UIColor(Theme.surface).resolvedColor(with: traits)
            var ir: CGFloat = 0, ig: CGFloat = 0, ib: CGFloat = 0, ia: CGFloat = 0
            var cr: CGFloat = 0, cg: CGFloat = 0, cb: CGFloat = 0, ca: CGFloat = 0
            ink.getRed(&ir, green: &ig, blue: &ib, alpha: &ia)
            card.getRed(&cr, green: &cg, blue: &cb, alpha: &ca)
            let plate = Color(uiColor: UIColor(red: cr * (1 - ia) + ir * ia, green: cg * (1 - ia) + ig * ia,
                                               blue: cb * (1 - ia) + ib * ia, alpha: 1))
            for (name, colour) in [("textPrimary", Theme.textPrimary), ("textSecondary", Theme.textSecondary),
                                   ("textTertiary", Theme.textTertiary), ("accent", Theme.accent),
                                   ("danger", Theme.danger), ("warning", Theme.warning),
                                   ("success", Theme.success)] {
                XCTAssertGreaterThanOrEqual(contrast(colour, plate), 4.5, "\(name) на плашке \(theme)")
            }
        }
    }

    /// Свой синий: линия маршрута того же рода, что интерфейс (31D). С
    /// «Кобальтом» (18.12) маршрут чуть светлее и звонче кнопки (#1866E3 к
    /// #1D5BD1), чтобы уйти от фиолетового «умного радара», — но не второй,
    /// чужой синий: ΔE к акценту не больше 8 днём и 15 ночью.
    func testRouteIsTheInterfaceBlueByDay() {
        style = .light
        XCTAssertLessThan(deltaE(Theme.route, Theme.accent), 8)
        style = .dark
        XCTAssertLessThan(deltaE(Theme.route, Theme.accent), 15)
    }
}

// MARK: - Линия маршрута «богаче» (25.D, 21.10)

extension PaletteTests {

    /// Полотно дороги новой карты — server/omt/make_style.py PALETTES
    /// (road, road_trunk, road_secondary, road_tertiary, minor, затем то же
    /// полотно вблизи near_primary, near_trunk, near_secondary,
    /// near_tertiary, near_minor) и фон, по темам; test_palette_check
    /// сверяет копию с генератором. С 28.A («Чистый»): днём улицы и
    /// проспекты белые, тёплая только магистраль, ночью нейтральный графит,
    /// светлее с каждым классом. С 28.L днём вблизи (с z15–16) размеченное
    /// полотно — светло-серый асфальт под белой краской, магистраль темнее.
    private func asphalt(_ theme: String) -> [Color] {
        let hex: [UInt32] = theme == "днём"
            ? [0xFFFFFF, 0xFFE2A8, 0xFFFFFF, 0xFFFFFF, 0xFFFFFF,
               0xD2D6DD, 0xECD096, 0xD2D6DD, 0xD2D6DD, 0xFFFFFF, 0xF2F3F5]
            : [0x40454F, 0x626874, 0x383C45, 0x33373F, 0x30343C,
               0x40454F, 0x626874, 0x383C45, 0x33373F, 0x30343C, 0x16181C]
        return hex.map { Color(uiColor: Theme.rgb($0)) }
    }

    /// Линия отделяется от полотна телом или каймой — не ниже 3:1 (линия —
    /// графический объект, WCAG 1.4.11). Белая кайма днём держала 1,4–2,1:1
    /// и линия на светлом проспекте читалась «синей ниткой».
    func testRouteStandsOutOnTheAsphalt() {
        inBothThemes { theme in
            for road in asphalt(theme) {
                let best = max(contrast(Theme.route, road), contrast(Theme.routeCasing, road))
                XCTAssertGreaterThanOrEqual(best, 3, "линия маршрута на полотне \(theme)")
            }
        }
    }

    /// Асфальт машины, стиль A (map_car_light / map_car_dark, z15+): днём
    /// тёмный асфальт у магистрали, проспекта и улицы, двор светлый; ночью — графит;
    /// плюс магистраль поездки телефона #4B4F5A. Линия там — ночным набором
    /// и днём (CarMapStyle.routeDaylight, DriveAsphalt.routeDaylight).
    private var carAsphaltDark: [UInt32] { [0x4B4F5A, 0x3F4859, 0x434C5E, 0x504B43, 0x2C3139, 0x373C45, 0x3A3F48, 0x3D424C] }
    private var carAsphaltLight: [UInt32] { [0xFAFBFC, 0xFFFFFF, 0x636975, 0x6B717D, 0x464B55] }

    /// 09.12: на тёмном асфальте машины тело линии держит ≥ 3:1 само — тёмная
    /// кайма там не помогает; на светлом дворе и светлом графите линию держит
    /// кайма. Пробки на линии (живые «медленно» и «стоим») там же читаются
    /// ≥ 3:1 к асфальту или к кайме, внутри которой лежат.
    func testRouteStandsOutOnTheCarAsphalt() {
        XCTAssertFalse(CarMapStyle.a.routeDaylight(daylight: true, active: true))
        style = .dark
        for hex in carAsphaltDark {
            let road = Color(uiColor: Theme.rgb(hex))
            XCTAssertGreaterThanOrEqual(contrast(Theme.route, road), 3, "тело на #\(String(hex, radix: 16))")
            for (name, line) in [("медленно", Theme.routeSlow), ("стоим", Theme.routeJam)] {
                let best = max(contrast(line, road), contrast(line, Theme.routeCasing))
                XCTAssertGreaterThanOrEqual(best, 3, "\(name) на #\(String(hex, radix: 16))")
            }
        }
        for hex in carAsphaltLight {
            let road = Color(uiColor: Theme.rgb(hex))
            let best = max(contrast(Theme.route, road), contrast(Theme.routeCasing, road))
            XCTAssertGreaterThanOrEqual(best, 3, "линия на #\(String(hex, radix: 16))")
        }
    }

    /// «Стоим» на линии маршрута — не красный камеры и не жила её зоны, и
    /// при дейтеранопии тоже: красная лента зоны читалась пробкой (09.12).
    func testRouteJamIsNotTheCameraRed() {
        inBothThemes { theme in
            let zone = Color(uiColor: Theme.rgb(CameraZone.Colors.pick(daylight: theme == "днём").hex))
            for (name, red) in [("камера", Theme.Types.camera), ("зона камеры", zone)] {
                XCTAssertGreaterThanOrEqual(deltaE(Theme.routeJam, red), 25, "стоим ≈ \(name) \(theme)")
                XCTAssertGreaterThanOrEqual(deltaEDeutan(Theme.routeJam, red), 25,
                                            "стоим ≈ \(name), дейтеранопия \(theme)")
            }
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeSlow, Theme.route), 40, "медленно ≠ маршрут \(theme)")
            XCTAssertGreaterThanOrEqual(deltaEDeutan(Theme.routeJam, Theme.route), 25,
                                        "стоим ≠ маршрут, дейтеранопия \(theme)")
            XCTAssertGreaterThanOrEqual(deltaEDeutan(Theme.routeSlow, Theme.route), 25,
                                        "медленно ≠ маршрут, дейтеранопия \(theme)")
        }
    }

    /// Другой вариант маршрута при выборе (27.D): бледнее выбранного, но на
    /// полотне любого класса читается (≥ 3:1 телом или каймой), отличим от
    /// выбранного и при дейтеранопии и не похож ни на пробку, ни на пройденное.
    func testAlternativeRouteIsPaleButReadable() {
        inBothThemes { theme in
            for road in asphalt(theme) {
                let best = max(contrast(Theme.routeAlternative, road), contrast(Theme.routeAlternativeCasing, road))
                XCTAssertGreaterThanOrEqual(best, 3, "другой вариант на полотне \(theme)")
            }
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeAlternative, Theme.route), 25, "вариант ≠ выбранный \(theme)")
            XCTAssertGreaterThanOrEqual(deltaEDeutan(Theme.routeAlternative, Theme.route), 25,
                                        "вариант ≠ выбранный, дейтеранопия \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeAlternative, Theme.routeJam), 40, "вариант ≠ пробка \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeAlternative, Theme.routeSlow), 40, "вариант ≠ медленно \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeAlternative, Theme.routeTraveled), 15,
                                        "вариант ≠ пройденное \(theme)")
        }
    }

    /// Пройденное — бледнее и заметно другим цветом: не путается с «впереди».
    func testTraveledIsPalerThanTheRouteAhead() {
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeTraveled, Theme.route), 25, "пройденное \(theme)")
        }
    }

    /// Пробка и «медленно» на линии — не синий маршрут и не одно и то же;
    /// и отличимы от каймы линии, внутри которой лежат.
    func testTrafficOnTheRouteIsItsOwnColour() {
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeJam, Theme.route), 40, "пробка ≠ маршрут \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeSlow, Theme.route), 40, "медленно ≠ маршрут \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeSlow, Theme.routeJam), 25, "медленно ≠ пробка \(theme)")
            // Внутри каймы цвет пробки читается оттенком, а не яркостью.
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeJam, Theme.routeCasing), 40, "пробка на кайме \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(Theme.routeSlow, Theme.routeCasing), 40, "медленно на кайме \(theme)")
        }
    }

    /// Стрелка направления — белый шеврон с каймой линии: держится на любом
    /// цвете под ним, потому что контраст несёт её собственный край.
    func testRouteArrowCarriesItsOwnEdge() {
        let arrow = Color(uiColor: Theme.rgb(RouteColors.arrow))
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(contrast(arrow, Theme.routeCasing), 4.5, "стрелка на своей кайме \(theme)")
        }
    }

    /// Стиль движка берёт те же числа, что токены, — второго списка цветов нет.
    func testEngineHexMatchesTheTokens() {
        XCTAssertEqual(RouteColors.hex(0x0B62D0), "#0b62d0")
        inBothThemes { theme in
            let day = theme == "днём"
            let (r, g, b) = components(Theme.route)
            let value = RouteColors.hex(day ? RouteColors.body.day : RouteColors.body.night)
            let expected = String(format: "#%02x%02x%02x", Int((r * 255).rounded()),
                                  Int((g * 255).rounded()), Int((b * 255).rounded()))
            XCTAssertEqual(value, expected, "маршрут \(theme)")
        }
    }
}

// MARK: - Пробки на улицах (33H)

extension PaletteTests {

    private func rgb(_ value: UInt32) -> Color { Color(uiColor: Theme.rgb(value)) }

    /// Палитра «Сигнал» (выбор владельца 28.10), обе темы: (тема,
    /// уровни 1…4, маршрут, фон и тёмные полотна темы).
    private func trafficCases() -> [(String, [UInt32], UInt32, [UInt32])] {
        let c = TrafficPalette.active
        return [
            ("днём", [c.free.day, c.slow.day, c.jam.day, c.stand.day], RouteColors.body.day, [0xF2F3F5, 0xFFFFFF]),
            ("ночью", [c.free.night, c.slow.night, c.jam.night, c.stand.night], RouteColors.body.night,
             [0x16181C, 0x30343C, 0x33373F]),
        ]
    }

    /// Красный на карте — только камера: пробка и «стоят» не читаются её
    /// красным (ΔE ≥ 20 — спецификация 33H) ни днём, ни ночью — ни живые, ни
    /// «обычно». До 33H пробка днём была побайтово красным камеры.
    func testTrafficJamIsNotTheCameraRed() {
        let camera = Theme.Types.camera
        for (name, levels, _, _) in trafficCases() {
            for (index, level) in levels.enumerated() where index >= 2 {
                XCTAssertGreaterThanOrEqual(deltaE(rgb(level), camera), 20, "\(name): уровень \(index + 1) ≈ камера")
            }
        }
        for level in 3...4 {
            let usual = TrafficPalette.usual(TrafficPalette.level(level))
            XCTAssertGreaterThanOrEqual(deltaE(rgb(usual.day), camera), 20, "«обычно» \(level) днём ≈ камера")
            XCTAssertGreaterThanOrEqual(deltaE(rgb(usual.night), camera), 20, "«обычно» \(level) ночью ≈ камера")
        }
        XCTAssertGreaterThanOrEqual(deltaEDeutan(Theme.trafficJam, camera), 20, "пробка ≈ камера при дейтеранопии")
    }

    /// Четыре уровня различимы между собой и при дейтеранопии (там — ниже
    /// порог: второй носитель — яркость и наконечник направления).
    func testTrafficLevelsAreDistinguishable() {
        for (name, levels, _, _) in trafficCases() {
            for i in 0..<levels.count {
                for j in (i + 1)..<levels.count {
                    XCTAssertGreaterThanOrEqual(deltaE(rgb(levels[i]), rgb(levels[j])), 20,
                                                "\(name): уровни \(i + 1) и \(j + 1)")
                    XCTAssertGreaterThanOrEqual(deltaEDeutan(rgb(levels[i]), rgb(levels[j])), 12,
                                                "\(name): уровни \(i + 1) и \(j + 1), дейтеранопия")
                }
            }
            // Главная пара для дейтеранопа — «свободно» и «пробка».
            XCTAssertGreaterThanOrEqual(deltaEDeutan(rgb(levels[0]), rgb(levels[2])), 20, "\(name): зелёный ↔ пробка")
        }
    }

    /// Пробки — не маршрут: линия маршрута над ними должна оставаться
    /// главным предметом карты.
    func testTrafficIsNotTheRoute() {
        for (name, levels, route, _) in trafficCases() {
            for (index, level) in levels.enumerated() {
                XCTAssertGreaterThanOrEqual(deltaE(rgb(level), rgb(route)), 25, "\(name): уровень \(index + 1) ≈ маршрут")
            }
        }
    }

    /// Ночью линия видна на графите сама: свободно, медленно, пробка и
    /// «стоят» — ≥ 3:1 (WCAG 1.4.11 для графики). Днём линию держит кайма.
    func testTrafficLinesStandOutAtNight() {
        let (_, levels, _, grounds) = trafficCases()[1]
        for ground in grounds {
            for (index, level) in levels.enumerated() {
                XCTAssertGreaterThanOrEqual(contrast(rgb(level), rgb(ground)), 3,
                                            "ночью: уровень \(index + 1) на #\(String(ground, radix: 16))")
            }
        }
    }

    /// Днём линия на белой улице держится каймой: кайма + линия ≥ 3:1.
    func testTrafficCasingCarriesTheDayLine() {
        let c = TrafficPalette.active
        for level in [c.free.day, c.slow.day, c.jam.day, c.stand.day] {
            let best = max(contrast(rgb(level), rgb(0xFFFFFF)), contrast(rgb(TrafficPalette.casing.day), rgb(0xFFFFFF)))
            XCTAssertGreaterThanOrEqual(best, 3, "линия или кайма на белой улице")
        }
    }

    /// «Обычно» — тот же цвет, но заметно светлее/глуше живого.
    func testUsualIsPalerThanLive() {
        for level in 1...4 {
            let live = TrafficPalette.level(level)
            let usual = TrafficPalette.usual(live)
            XCTAssertGreaterThanOrEqual(deltaE(rgb(live.day), rgb(usual.day)), 10, "\(level) днём")
            XCTAssertGreaterThanOrEqual(deltaE(rgb(live.night), rgb(usual.night)), 10, "\(level) ночью")
        }
    }

    /// Наконечник направления отличается от своей линии — иначе знака нет.
    func testTrafficArrowStandsOnItsLine() {
        for level in 1...4 {
            let pair = TrafficPalette.level(level)
            for (line, day) in [(pair.day, true), (pair.night, false)] {
                let arrow = TrafficPalette.arrow(on: line, daylight: day)
                XCTAssertGreaterThanOrEqual(deltaE(rgb(arrow.fill), rgb(line)), 15, "\(level) \(day ? "днём" : "ночью")")
            }
        }
    }

    /// Пробка на линии маршрута — цвет палитры пробок (один язык с улицами).
    func testRouteJamIsTheTrafficJam() {
        XCTAssertEqual(RouteColors.jam.day, TrafficPalette.active.jam.day)
        XCTAssertEqual(RouteColors.slow.night, TrafficPalette.active.slow.night)
    }

    /// Подпись у пробки (JamEndLabel): плашка цвета куска линии под ней в
    /// теме линии, текст ≥ 4,5:1 к ней; белая кайма отделяет плашку от линии
    /// того же цвета (≥ 1,5:1 — край, а не текст).
    func testJamLabelIsReadable() {
        for daylight in [true, false] {
            for level in [2, 3] {
                let fill = JamEndLabel.Look.fill(level: level, daylight: daylight)
                let ink = JamEndLabel.Look.ink(on: fill)
                let name = "уровень \(level) \(daylight ? "днём" : "ночью")"
                XCTAssertGreaterThanOrEqual(contrast(rgb(ink), rgb(fill)), 4.5, "текст на плашке: \(name)")
                XCTAssertGreaterThanOrEqual(contrast(rgb(JamEndLabel.Look.rim), rgb(fill)), 1.5, "кайма: \(name)")
            }
        }
    }
}

// MARK: - Палитра пробок «Сигнал» (33H3)

extension PaletteTests {

    /// Тона нашей карты, с которыми пробки не должны путаться
    /// (server/omt/make_style.py PALETTES): парки и кроны деревьев; тёплая
    /// магистраль, её кромка и ночное свечение; кайма линии пробок ночью.
    private var mapParks: (day: [UInt32], night: [UInt32]) {
        ([0xCDEAC0, 0xC1E3B0, 0xB3DB9C, 0x93C77C], [0x16271E, 0x14241B, 0x1D3628, 0x2A4A37])
    }
    private var mapTrunk: (day: [UInt32], night: [UInt32]) {
        ([0xFFE2A8, 0xEEB65E, 0xE9AB55, 0xECD096, 0xFFD896, 0xF0C46E], [0x9A8352, 0xA88C55])
    }

    private func chroma(_ color: Color) -> Double {
        let (_, a, b) = lab(color)
        return (a * a + b * b).squareRoot()
    }

    /// Все условия 33H3 для одной палитры в обеих темах.
    private func checkPalette(_ name: String, _ c: TrafficPalette.Colors) {
        let camera = Theme.Types.camera
        let levels: [TrafficPalette.Pair] = [c.free, c.slow, c.jam, c.stand]
        for day in [true, false] {
            let theme = "\(name) \(day ? "днём" : "ночью")"
            style = day ? .light : .dark
            let live = levels.map { rgb(day ? $0.day : $0.night) }
            let usual = levels.map { pair -> Color in
                let u = TrafficPalette.usual(pair)
                return rgb(day ? u.day : u.night)
            }
            // Уровни различимы между собой, и при дейтеранопии.
            for i in 0..<4 {
                for j in (i + 1)..<4 {
                    XCTAssertGreaterThanOrEqual(deltaE(live[i], live[j]), 20, "\(theme): \(i + 1)/\(j + 1)")
                    XCTAssertGreaterThanOrEqual(deltaEDeutan(live[i], live[j]), 12, "\(theme): \(i + 1)/\(j + 1) дейт.")
                    XCTAssertGreaterThanOrEqual(deltaE(usual[i], usual[j]), 12, "\(theme): «обычно» \(i + 1)/\(j + 1)")
                }
            }
            XCTAssertGreaterThanOrEqual(deltaEDeutan(live[0], live[2]), 20, "\(theme): свободно ↔ пробка, дейт.")
            XCTAssertGreaterThanOrEqual(deltaE(live[1], live[2]), 25, "\(theme): медленно ↔ пробка")
            // Красный — только камера (и штраф): ни пробка, ни «стоят», ни их «обычно».
            let danger = rgb(day ? 0xC62828 : 0xFF7A70)
            for index in 2...3 {
                XCTAssertGreaterThanOrEqual(deltaE(live[index], camera), 20, "\(theme): \(index + 1) ≈ камера")
                XCTAssertGreaterThanOrEqual(deltaE(usual[index], camera), 20, "\(theme): «обычно» \(index + 1) ≈ камера")
                XCTAssertGreaterThanOrEqual(deltaE(live[index], danger), 20, "\(theme): \(index + 1) ≈ штраф")
            }
            XCTAssertGreaterThanOrEqual(deltaEDeutan(live[2], camera), 20, "\(theme): пробка ≈ камера, дейт.")
            // Лестница: днём тяжелее — темнее; ночью «свободно» — самое тихое.
            if day {
                for i in 0..<3 {
                    XCTAssertGreaterThanOrEqual(lab(live[i]).0 - lab(live[i + 1]).0, 4,
                                                "\(theme): уровень \(i + 2) не темнее \(i + 1)")
                }
            } else {
                for i in 1..<4 {
                    XCTAssertLessThan(chroma(live[0]), chroma(live[i]), "\(theme): свободно насыщеннее \(i + 1)")
                }
                for ground: UInt32 in [0x16181C, 0x30343C, 0x33373F, TrafficPalette.casing.night] {
                    for (index, line) in live.enumerated() {
                        XCTAssertGreaterThanOrEqual(contrast(line, rgb(ground)), 3,
                                                    "\(theme): \(index + 1) на #\(String(ground, radix: 16))")
                    }
                }
            }
            // Без неона: насыщенность не выше тонов состояний Theme.
            for (index, line) in live.enumerated() {
                XCTAssertLessThanOrEqual(chroma(line), 60, "\(theme): \(index + 1) — неон")
            }
            // Зелёный — не парк; медленно — не магистраль и не главное действие.
            for park in day ? mapParks.day : mapParks.night {
                XCTAssertGreaterThanOrEqual(deltaE(live[0], rgb(park)), 20, "\(theme): свободно ≈ парк")
                XCTAssertGreaterThanOrEqual(deltaE(usual[0], rgb(park)), 12, "\(theme): «обычно» свободно ≈ парк")
            }
            for trunk in (day ? mapTrunk.day : mapTrunk.night) + [0xFFD43B] {
                XCTAssertGreaterThanOrEqual(deltaE(live[1], rgb(trunk)), 20,
                                            "\(theme): медленно ≈ #\(String(trunk, radix: 16))")
            }
            // Ничто не синий маршрута / интерфейса / другого варианта.
            let route = rgb(day ? RouteColors.body.day : RouteColors.body.night)
            let alternative = rgb(day ? RouteColors.alternative.day : RouteColors.alternative.night)
            let casing = rgb(day ? RouteColors.casing.day : RouteColors.casing.night)
            for index in 0..<4 {
                for (ref, refName) in [(route, "маршрут"), (Theme.accent, "accent"), (alternative, "вариант")] {
                    XCTAssertGreaterThanOrEqual(deltaE(live[index], ref), 25, "\(theme): \(index + 1) ≈ \(refName)")
                    XCTAssertGreaterThanOrEqual(deltaE(usual[index], ref), 20, "\(theme): «обычно» \(index + 1) ≈ \(refName)")
                }
                XCTAssertGreaterThanOrEqual(deltaEDeutan(live[index], route), 15, "\(theme): \(index + 1) ≈ маршрут, дейт.")
                // «Обычно» отличимо от живого — и своего уровня, и чужого.
                XCTAssertGreaterThanOrEqual(deltaE(live[index], usual[index]), 10, "\(theme): «обычно» \(index + 1)")
                for other in 0..<4 where other != index {
                    XCTAssertGreaterThanOrEqual(deltaE(usual[index], live[other]), 12,
                                                "\(theme): «обычно» \(index + 1) ≈ живое \(other + 1)")
                }
                let line = day ? levels[index].day : levels[index].night
                XCTAssertGreaterThanOrEqual(deltaE(rgb(TrafficPalette.arrow(on: line, daylight: day).fill), live[index]),
                                            15, "\(theme): наконечник \(index + 1)")
            }
            // На линии маршрута: медленно и пробка — свой цвет внутри синей каймы.
            for index in 1...2 {
                XCTAssertGreaterThanOrEqual(deltaE(live[index], route), 40, "\(theme): \(index + 1) на маршруте")
                XCTAssertGreaterThanOrEqual(deltaE(live[index], casing), 40, "\(theme): \(index + 1) на кайме")
                XCTAssertGreaterThanOrEqual(deltaE(live[index], alternative), 40, "\(theme): \(index + 1) ≈ вариант")
            }
        }
    }

    /// «Сигнал» (выбор владельца 28.10) держит каждое правило 33H3.
    func testTrafficPaletteHoldsEveryRule() {
        checkPalette("«Сигнал»", TrafficPalette.active)
    }

    /// Асфальт поездки (make_style.py PALETTES drive_trunk / drive_primary /
    /// drive_tertiary — тёмный и днём). Слой пробок там красится ночным
    /// набором, как линия маршрута (DriveAsphalt.routeDaylight): каждый
    /// уровень — и «стоят» прежде всего — держит ≥ 3:1 к асфальту или к своей
    /// кайме (кайма — с её прозрачностью, поверх того же асфальта). Дневной
    /// баклажан здесь давал 1,3–1,5:1 — линия «стоят» пропадала.
    func testTrafficStandsOutOnTheDriveAsphalt() {
        XCTAssertFalse(DriveAsphalt.routeDaylight(daylight: true, active: true),
                       "в поездке слой пробок и маршрут — ночным набором")
        let c = TrafficPalette.active
        style = .dark
        for asphalt: UInt32 in [0x4B4F5A, 0x3F4859, 0x434C5E] {
            let casing = TrafficPalette.mix(TrafficPalette.casing.night, asphalt,
                                            1 - TrafficPalette.casingOpacity.night)
            for (name, line) in [("свободно", c.free.night), ("медленно", c.slow.night),
                                 ("пробка", c.jam.night), ("стоят", c.stand.night)] {
                let best = max(contrast(rgb(line), rgb(asphalt)), contrast(rgb(line), rgb(casing)))
                XCTAssertGreaterThanOrEqual(best, 3, "\(name) на асфальте #\(String(asphalt, radix: 16))")
            }
        }
    }
}

// MARK: - Вождение 3D (43)

extension PaletteTests {

    /// Асфальт классов (магистраль, проспект) и разметка «Вождения 3D» —
    /// копия make_style D3_* (test_palette_check сверяет её с генератором).
    private func drive3DSurface(daylight: Bool) -> (asphalt: [UInt32], paint: UInt32) {
        daylight ? ([0x7E8895, 0x848E9B], 0xFFFFFF) : ([0x454B55, 0x3F4754], 0xB4BBC5)
    }

    /// Разметка лежит поверх ленты и читается на ней ≥ 3:1 — и ночью (в 42
    /// было 2,99); лента отличается от асфальта оттенком (ΔE при дейтеранопии
    /// ≥ 30, контраст ≥ 1,3), не красная; кант днём виден, ночью еле заметен.
    func testDrive3DRibbonHoldsEveryRule() {
        for daylight in [true, false] {
            let theme = daylight ? "днём" : "ночью"
            let surface = drive3DSurface(daylight: daylight)
            let ribbon = Drive3D.ribbon(daylight: daylight)
            let fill = rgb(ribbon.fill), paint = rgb(surface.paint)
            XCTAssertGreaterThanOrEqual(contrast(paint, fill), 3, "разметка на ленте \(theme)")
            for hex in surface.asphalt {
                let road = rgb(hex)
                XCTAssertGreaterThanOrEqual(contrast(paint, road), 3, "разметка на асфальте \(theme)")
                XCTAssertGreaterThanOrEqual(contrast(fill, road), 1.3, "лента на асфальте \(theme)")
                XCTAssertGreaterThanOrEqual(deltaEDeutan(fill, road), 30, "лента ≠ асфальт, дейтеранопия \(theme)")
            }
            XCTAssertGreaterThanOrEqual(deltaE(fill, Theme.Types.camera), 40, "лента ≠ камера \(theme)")
            let edge = blend(ribbon.edge, over: ribbon.fill, alpha: ribbon.edgeOpacity)
            if daylight {
                XCTAssertGreaterThanOrEqual(contrast(rgb(edge), fill), 1.5, "кант днём")
            } else {
                XCTAssertLessThanOrEqual(contrast(rgb(edge), fill), 1.6, "кант ночью без засветки")
            }
        }
    }

    private func blend(_ top: UInt32, over under: UInt32, alpha: Double) -> UInt32 {
        func channel(_ shift: UInt32) -> UInt32 {
            let a = Double((top >> shift) & 0xFF), b = Double((under >> shift) & 0xFF)
            return UInt32((a * alpha + b * (1 - alpha)).rounded()) << shift
        }
        return channel(16) | channel(8) | channel(0)
    }
}

// MARK: - Значки камер на карте, вариант C (90, 13.11)

extension PaletteTests {

    /// Тренога и передвижной радар отличаются от стационарной камеры ФОРМОЙ
    /// (ромб против точки и булавки), а не только цветом: при дейтеранопии
    /// и боковым зрением на ходу красный и янтарь сближаются, форма — нет.
    func testMapFiguresCarryTheKindNotOnlyTheColour() {
        let camera = CameraMarkerLook.figure(CameraType.stationaryCamera.glyph)
        for kind in [CameraType.tripod, .mobileRadar] {
            XCTAssertNotEqual(CameraMarkerLook.figure(kind.glyph), camera, kind.symbolName)
            XCTAssertNotEqual(CameraMarkerLook.figure(kind.glyph), CameraMarkerLook.figure(CameraType.accident.glyph))
        }
        // И цвет держит отличие даже при дейтеранопии.
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(deltaEDeutan(Theme.Types.live, Theme.Types.camera), 25, theme)
            XCTAssertGreaterThanOrEqual(deltaEDeutan(Theme.Types.live, Theme.Types.accident), 25, theme)
        }
    }

    /// Отметка водителей — графит (09.12, «серые — треноги»): белый глиф
    /// читается (≥ 4,5:1), цвет без оттенка и далеко от красного камеры.
    func testLiveMarkIsGraphiteAndReadable() {
        let ink = Color(uiColor: Theme.rgb(MapIconColors.liveInk))
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(contrast(ink, Theme.Types.live), 4.5, "глиф на графите \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(Theme.Types.live, Theme.Types.camera), 25, "графит ≈ камера \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(Theme.Types.live, Theme.Types.post), 25, "графит ≈ пост \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(Theme.Types.live, Theme.Types.other), 25, "графит ≈ «прочее» \(theme)")
        }
        let rgb = MapIconColors.live
        let r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF
        XCTAssertLessThanOrEqual(max(r, g, b) - min(r, g, b), 0x20, "графит без оттенка")
        XCTAssertEqual(MapIconColors.live, CameraGlyph.tripod.fillRGB)
        XCTAssertEqual(MapIconColors.live, CameraGlyph.mobileRadar.fillRGB)
    }

    /// Ночные полотна карты (make_style: телефон, машина N1, «Вождение 3D»).
    private var nightGrounds: [(String, UInt32)] {
        [("земля", 0x16181C), ("дорога", 0x40454F), ("магистраль", 0x626874), ("машина: земля", 0x0F1215),
         ("машина: асфальт", 0x3D424C), ("машина: магистраль", 0x504B43), ("3D асфальт", 0x3F4754)]
    }

    /// Камера на пути ночью — красная булавка с белым кантом: кант ≥ 3:1 к
    /// любому ночному полотну, белый глиф на красном ≥ 4,5:1.
    func testPathPinStandsOutAtNight() throws {
        let pin = try XCTUnwrap(CameraMarkerLook.rasters(.camera).first { $0.suffix == "-n" })
        XCTAssertEqual(pin.fill, CameraGlyph.camera.fillRGB, "камера из базы — в цвете типа и ночью")
        XCTAssertEqual(pin.rim, 0xFFFFFF)
        for (name, ground) in nightGrounds {
            XCTAssertGreaterThanOrEqual(max(contrast(rgb(pin.fill), rgb(ground)), contrast(rgb(pin.rim), rgb(ground))),
                                        3, "булавка на «\(name)»")
        }
        XCTAssertGreaterThanOrEqual(contrast(rgb(pin.ink), rgb(pin.fill)), 4.5, "глиф на булавке")
    }

    /// «Яркие камеры» (09.12): «серые — треноги, остальные — яркими». Заливки
    /// значков на карте — камера, пост, «прочее», графит треноги днём и ночью —
    /// различимы между собой (в том числе при дейтеранопии), и ни одна не
    /// читается синим интерфейса и маршрута, цветом пробок или зелёным «своей».
    func testMapMarkerFillsAreDistinctAndNotTheRouteBlue() {
        typealias Look = CameraMarkerLook
        let base: [(String, UInt32)] = [("камера", Look.pinFill(.camera)), ("пост", Look.pinFill(.post)),
                                        ("прочее", Look.pinFill(.other))]
        for (i, a) in base.enumerated() {
            for b in base.dropFirst(i + 1) {
                XCTAssertGreaterThanOrEqual(deltaE(rgb(a.1), rgb(b.1)), 25, "\(a.0) ≈ \(b.0)")
                XCTAssertGreaterThanOrEqual(deltaEDeutan(rgb(a.1), rgb(b.1)), 25, "\(a.0) ≈ \(b.0) при дейтеранопии")
            }
            XCTAssertGreaterThanOrEqual(contrast(rgb(0xFFFFFF), rgb(a.1)), 4.5, "белый глиф на «\(a.0)»")
        }
        // Чужие цвета: синий интерфейса и маршрута, пробки, зелёный «нормы» и своей галочки, ДТП.
        let foreign: [(String, UInt32)] = [
            ("маршрут днём", 0x1866E3), ("маршрут ночью", 0x70A8FF), ("accentFill ночью", WidgetPalette.accentFill.dark),
            ("пробка медленно", 0xFCBE62), ("медленно ночью", 0xBB731E), ("стоим", 0xD86691), ("стоим ночью", 0x993357),
            ("норма", WidgetPalette.success.light), ("норма ночью", WidgetPalette.success.dark),
            ("галочка", WidgetPalette.successFill.light), ("ДТП", CameraGlyph.accident.fillRGB),
        ]
        for (name, fill) in base where name != "камера" {
            for (other, colour) in foreign {
                XCTAssertGreaterThanOrEqual(deltaE(rgb(fill), rgb(colour)), 25, "\(name) ≈ \(other)")
            }
            XCTAssertGreaterThanOrEqual(deltaEDeutan(rgb(fill), rgb(CameraGlyph.camera.fillRGB)), 25,
                                        "\(name) ≈ камера при дейтеранопии")
        }
        // Свежая отметка водителей — янтарь (09.12): не «медленно» пробок (обе
        // темы), не тип камеры из базы и не красный камеры при дейтеранопии.
        let amber = Look.liveActiveRGB
        for (name, fill) in base {
            XCTAssertGreaterThanOrEqual(deltaE(rgb(fill), rgb(amber)), 25, "\(name) ≈ свежая тренога")
        }
        for (other, colour) in foreign {
            XCTAssertGreaterThanOrEqual(deltaE(rgb(amber), rgb(colour)), 25, "свежая тренога ≈ \(other)")
        }
        XCTAssertGreaterThanOrEqual(deltaEDeutan(rgb(amber), rgb(CameraGlyph.camera.fillRGB)), 25,
                                    "свежая тренога ≈ камера при дейтеранопии")
        for slow in [0xFCBE62, 0xBB731E] as [UInt32] {
            XCTAssertGreaterThanOrEqual(deltaEDeutan(rgb(amber), rgb(slow)), 15, "свежая тренога ≈ «медленно» при дейтеранопии")
        }
        for route in [0x1866E3, 0x70A8FF] as [UInt32] {
            XCTAssertGreaterThanOrEqual(deltaE(rgb(amber), rgb(route)), 25, "свежая тренога ≈ синий")
        }
        for daylight in [true, false] {
            let theme = daylight ? "день" : "ночь"
            XCTAssertGreaterThanOrEqual(deltaE(rgb(amber), rgb(Look.liveFill(daylight: daylight))), 25,
                                        "свежая ≈ погасшая \(theme)")
            let live = Look.liveFill(daylight: daylight)
            for (name, fill) in base {
                XCTAssertGreaterThanOrEqual(deltaE(rgb(fill), rgb(live)), 25, "\(name) ≈ тренога \(theme)")
            }
            XCTAssertGreaterThanOrEqual(deltaEDeutan(rgb(Look.pinFill(.camera)), rgb(live)), 25,
                                        "камера ≈ тренога при дейтеранопии \(theme)")
            for fill in base.map(\.1) + [live, Look.alertRGB] {
                for route in [0x1866E3, 0x70A8FF] as [UInt32] {
                    XCTAssertGreaterThanOrEqual(deltaE(rgb(fill), rgb(route)), 25,
                                                "\(Look.hex(fill)) ≈ синий \(Look.hex(route))")
                }
            }
        }
    }

    /// Светофор (владелец, 09.12): тёмный корпус с красным, жёлтым и зелёным
    /// огнями. Огни ≥ 3:1 к корпусу в обе темы и различимы между собой;
    /// козырёк — деталь корпуса, не огонь; днём корпус ≥ 3:1 к светлой карте,
    /// ночью его отделяет светлая кромка (≥ 3:1 к любому ночному полотну).
    func testTrafficLightIsVisibleInBothThemes() {
        let night = MapIconColors.signal(daylight: false), day = MapIconColors.signal(daylight: true)
        for look in [day, night] {
            let lamps = [("красный", look.stop), ("жёлтый", look.caution), ("зелёный", look.go)]
            for (name, lamp) in lamps {
                XCTAssertGreaterThanOrEqual(contrast(rgb(lamp), rgb(look.body)), 3, "\(name) огонь")
                XCTAssertGreaterThanOrEqual(contrast(rgb(lamp), rgb(look.visor)), 3, "\(name) огонь у козырька")
            }
            for i in lamps.indices {
                for j in lamps.indices where j > i {
                    XCTAssertGreaterThanOrEqual(deltaE(rgb(lamps[i].1), rgb(lamps[j].1)), 25,
                                                "\(lamps[i].0) и \(lamps[j].0) различимы")
                }
            }
            XCTAssertLessThan(contrast(rgb(look.visor), rgb(look.body)), 2, "козырёк читается огнём")
        }
        for (name, ground) in nightGrounds {
            XCTAssertGreaterThanOrEqual(max(contrast(rgb(night.body), rgb(ground)), contrast(rgb(night.rim), rgb(ground))),
                                        3, "светофор на «\(name)»")
        }
        for (name, ground) in [("земля", 0xF2F3F5), ("дорога", 0xFFFFFF), ("асфальт", 0xD2D6DD),
                               ("магистраль", 0xFFE2A8)] as [(String, UInt32)] {
            XCTAssertGreaterThanOrEqual(contrast(rgb(day.body), rgb(ground)), 3, "светофор днём на «\(name)»")
        }
        XCTAssertNotEqual(EngineModernStyle.trafficLightImage, EngineModernStyle.trafficLightNightImage)
    }
}

// MARK: - Плитки значков (IconTone; с 10.12 — смысловые группы + нейтральная)

extension PaletteTests {

    private var tileTones: [IconTone] { IconTone.allCases }

    /// Подложка плитки как её видит глаз: нейтральная — `quietFill` поверх
    /// листа (сама она полупрозрачная), цветные — свой тинт.
    private func plate(_ tone: IconTone) -> Color { tone == .neutral ? quietOnSurface : tone.fill }

    /// Стиль D: глиф тона на своей подложке ≥ 4,5:1 в обеих темах, и на листе
    /// тоже. Нейтральная плитка — `quietFill` и глиф `textSecondary`.
    func testTileGlyphIsReadableOnItsTint() {
        inBothThemes { theme in
            for tone in tileTones {
                XCTAssertGreaterThanOrEqual(contrast(tone.glyph, plate(tone)), 4.5, "глиф на \(tone) \(theme)")
                XCTAssertGreaterThanOrEqual(contrast(tone.glyph, Theme.surface), 4.5, "глиф \(tone) на листе \(theme)")
            }
        }
    }

    /// Нейтральная плитка — ровно тихая плашка и вторичный текст (раздел 3),
    /// а её числа для CarPlay — та же плашка поверх листа.
    func testNeutralTileIsQuietFillAndSecondaryText() {
        XCTAssertEqual(IconTone.neutral.fill, Theme.quietFill)
        XCTAssertEqual(IconTone.neutral.glyphPair, WidgetPalette.secondary)
        inBothThemes { theme in
            XCTAssertEqual(contrast(IconTone.neutral.glyph, Theme.textSecondary), 1, accuracy: 0.01, "глиф \(theme)")
            XCTAssertLessThan(deltaE(Theme.adaptive(IconTone.neutral.fillPair), quietOnSurface), 2,
                              "числа нейтральной подложки \(theme)")
        }
    }

    /// Выбранный чип: белая плитка на `accentFill` видна, дневной глиф тона
    /// на ней ≥ 4,5:1 — в обеих темах (чип синий и ночью).
    func testTileOnSelectedChipIsReadable() {
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(contrast(Theme.onAccentFill, Theme.accentFill), 4.5, "белая плитка на чипе \(theme)")
            for tone in tileTones {
                XCTAssertGreaterThanOrEqual(contrast(tone.glyphOnWhite, Theme.onAccentFill), 4.5,
                                            "глиф \(tone) на белой плитке \(theme)")
            }
        }
    }

    /// Глиф тона без плитки (чип дока) читается как текст: ≥ 4,5:1 к листу,
    /// фону и тихой плашке на листе; где можно — это глиф плитки.
    func testToneInkIsReadable() {
        inBothThemes { theme in
            for tone in tileTones {
                XCTAssertGreaterThanOrEqual(contrast(tone.ink, Theme.surface), 4.5, "чернила \(tone) на листе \(theme)")
                XCTAssertGreaterThanOrEqual(contrast(tone.ink, Theme.background), 4.5, "чернила \(tone) на фоне \(theme)")
                XCTAssertGreaterThanOrEqual(contrast(tone.ink, quietOnSurface), 4.5, "чернила \(tone) на тихой плашке \(theme)")
            }
        }
        for tone in [IconTone.neutral, .blue, .teal, .amber] {
            XCTAssertEqual(tone.inkPair, tone.glyphPair, "чернила \(tone) — глиф плитки")
        }
    }

    /// `quietFill` поверх листа — плашка, на которой лежат чипы.
    private var quietOnSurface: Color {
        let (qr, qg, qb) = components(Theme.quietFill)
        let (sr, sg, sb) = components(Theme.surface)
        var alpha: CGFloat = 0
        UIColor(Theme.quietFill).resolvedColor(with: UITraitCollection(userInterfaceStyle: style))
            .getRed(nil, green: nil, blue: nil, alpha: &alpha)
        let a = Double(alpha)
        return Color(red: qr * a + sr * (1 - a), green: qg * a + sg * (1 - a), blue: qb * a + sb * (1 - a))
    }

    /// Ни один глиф тона, кроме красного, не читается красным камеры, ДТП,
    /// постом ДПС (фиолетового среди тонов нет), «прочим», янтарём свежей
    /// треноги (ΔE ≥ 25); цветные — и графитом погасшей
    /// треноги. Нейтральный глиф — `textSecondary` (раздел 3), он графит по
    /// определению, как и тренога: от неё — не меньше ΔE 8, а различает их
    /// прежде всего форма (ромб монеты против квадрата плитки). С 18.12
    /// («Кобальт») главное действие — синий интерфейса, а не жёлтый: кнопку от
    /// плитки отличает форма (залитая кнопка во всю ширину), не тон.
    func testTilesAreNotCamerasOrTheAction() {
        let types: [(String, Color)] = [("camera", Theme.Types.camera), ("accident", Theme.Types.accident),
                                        ("post", Theme.Types.post), ("other", Theme.Types.other),
                                        ("liveActive", Theme.Types.liveActive)]
        inBothThemes { theme in
            for tone in tileTones where tone != .red {
                for colour in [tone.glyph, tone.ink] {
                    for (name, type) in types {
                        XCTAssertGreaterThanOrEqual(deltaE(colour, type), 25, "\(tone) ≈ \(name) \(theme)")
                    }
                    // Нейтральный — графит, как и тренога: держит хотя бы ΔE 8, остальное — форма.
                    XCTAssertGreaterThanOrEqual(deltaE(colour, Theme.Types.live), tone == .neutral ? 8 : 25,
                                                "\(tone) ≈ тренога \(theme)")
                }
            }
        }
    }

    /// Тона различимы между собой по глифу (ΔE ≥ 25), в обеих темах; красный —
    /// тоже среди них, так что камера не путается ни с одной группой.
    func testTilesAreDistinguishable() {
        inBothThemes { theme in
            for (i, a) in tileTones.enumerated() {
                for b in tileTones.dropFirst(i + 1) {
                    XCTAssertGreaterThanOrEqual(deltaE(a.glyph, b.glyph), 25, "\(a) ≈ \(b) \(theme)")
                }
            }
        }
    }

    /// Тон задаётся только явно: ни символ, ни цвет смысла его не выбирают.
    /// Без тона — нейтральная плитка; глиф типа камеры — монета своего типа.
    func testToneIsExplicitOnly() {
        XCTAssertEqual(IconTone.look(symbol: "house.fill", tint: Theme.accent, tone: nil), .tile(.neutral))
        XCTAssertEqual(IconTone.look(symbol: "clock.fill", tint: Theme.accent, tone: nil), .tile(.neutral))
        XCTAssertEqual(IconTone.look(symbol: Icon.fines, tint: Theme.Icon.money, tone: nil), .tile(.neutral))
        XCTAssertEqual(IconTone.look(symbol: "trash", tint: Theme.danger, tone: nil), .tile(.neutral),
                       "«Удалить» красной плиткой — нет (2.4)")
        XCTAssertEqual(IconTone.look(symbol: "speaker.wave.2.fill", tint: Theme.textSecondary, tone: nil),
                       .tile(.neutral))
        XCTAssertEqual(IconTone.look(symbol: "mappin", tint: Theme.textSecondary, tone: nil), .tile(.neutral),
                       "адрес — не «прочая» камера")
        XCTAssertEqual(IconTone.look(symbol: "camera.fill", tint: Theme.textSecondary, tone: nil), .camera(.camera))
        XCTAssertEqual(IconTone.look(symbol: "house.fill", tint: Theme.textTertiary, tone: nil), .quiet)
        XCTAssertEqual(IconTone.look(symbol: "house.fill", tint: Theme.textSecondary, tone: PlaceSlot.home.tone),
                       .tile(.blue))
        XCTAssertEqual(IconTone.look(symbol: Icon.ownCamera, tint: Theme.textSecondary, tone: .red), .tile(.red))
    }

    /// Цвет у плитки — только у четырёх групп со смыслом (раздел 3): место,
    /// топливо, камера, «требует внимания». Каждый цветной тон кому-то из них
    /// нужен, и тон «требует внимания» один — янтарь.
    func testColouredTonesBelongToMeaningGroups() {
        XCTAssertEqual(Theme.attentionTone, .amber)
        XCTAssertEqual(PlaceSlot.home.tone, .blue, "Дом — синий")
        XCTAssertEqual(PlaceSlot.work.tone, .amber, "Работа — янтарь")
        XCTAssertEqual(Venue.Kind.fuel.tone, .blue, "бензин синий")
        XCTAssertEqual(Venue.Kind.cng.tone, .teal, "метан бирюзовый")
        XCTAssertEqual(Venue.Kind.lpg.tone, .amber, "пропан янтарь")
        XCTAssertEqual(Venue.Kind.charging.tone, .green, "ток зелёный")
        let used = Set(Venue.Kind.allCases.map(\.tone) + [PlaceSlot.home.tone, PlaceSlot.work.tone,
                                                           Theme.attentionTone, .red, .neutral])
        XCTAssertEqual(used, Set(IconTone.allCases), "цвет без группы — украшение")
    }

    /// Прежний облик вопроса на карте: глиф типа камеры — нашим рисунком
    /// («Новые камеры на ваших дорогах»), прочее — SF Symbol.
    func testGlyphStyleKeepsTheCameraArt() {
        XCTAssertEqual(IconTone.look(symbol: "camera.fill", tint: Theme.accent, tone: nil, glyphStyle: true),
                       .glyph(.camera))
        XCTAssertEqual(IconTone.look(symbol: "bell.fill", tint: Theme.accent, tone: nil, glyphStyle: true), .glyph(nil))
    }

    /// Один вид — один тон везде: чип «Рядом» и строка списка (`Venue.Kind.tone`),
    /// карточка машины (`VehicleEnergy.tone`). В «Ещё» плиток нет вовсе (4.4).
    func testOneKindOneToneEverywhere() {
        let pairs: [(VehicleEnergy, Venue.Kind)] = [(.fuel, .fuel), (.cng, .cng), (.lpg, .lpg), (.electric, .charging)]
        for (energy, kind) in pairs {
            XCTAssertEqual(energy.tone, kind.tone, "машина \(energy) ≠ вид \(kind)")
        }
        XCTAssertEqual(AlongRouteText.tone(.electric), Venue.Kind.charging.tone)
        XCTAssertEqual(AlongRouteText.tone(.cng), Venue.Kind.fuel.tone, "«По пути» с колонкой — тон бензина")
        XCTAssertEqual(Set(pairs.map(\.1.tone)).count, 4)
    }

    /// Топливо различается между собой: четыре вида — четыре тона.
    func testFuelKindsHaveTheirOwnTones() {
        let fuel: [Venue.Kind] = [.fuel, .cng, .lpg, .charging]
        XCTAssertEqual(Set(fuel.map(\.tone)).count, fuel.count)
        XCTAssertFalse(Venue.Kind.allCases.contains { $0.tone == .red }, "место не красится камерой")
    }
}

// MARK: - Кромка над картой (10.12)

extension PaletteTests {

    /// Полупрозрачный `top` поверх непрозрачного `base` — как его видит глаз.
    private func composite(_ top: Color, over base: Color) -> Color {
        let (tr, tg, tb) = components(top)
        let (br, bg, bb) = components(base)
        var alpha: CGFloat = 0
        UIColor(top).resolvedColor(with: UITraitCollection(userInterfaceStyle: style))
            .getRed(nil, green: nil, blue: nil, alpha: &alpha)
        let a = Double(alpha)
        return Color(red: tr * a + br * (1 - a), green: tg * a + bg * (1 - a), blue: tb * a + bb * (1 - a))
    }

    /// Панель и круг над картой отделяются от земли: заливка или кромка
    /// `edgeOverMap` (пиксель кромки — она поверх заливки) ≥ 1,3:1 к земле
    /// карты в обеих темах. Белая панель на светлой земле — 1,1:1, и кромка
    /// 8–10 % её не спасала.
    func testSurfaceOverMapIsSeparatedFromTheGround() {
        let wasDaylight = MapPalette.daylight
        defer { MapPalette.daylight = wasDaylight }
        inBothThemes { theme in
            MapPalette.daylight = theme == "днём"
            var grounds: [(String, Color)] = [("MapPalette.ground", MapPalette.ground)]
            if theme == "днём" { grounds.append(("земля карты выпуска", Color(uiColor: Theme.rgb(0xF2F3F5)))) }
            let edge = composite(Theme.edgeOverMap, over: Theme.surface)
            for (name, ground) in grounds {
                let best = max(contrast(Theme.surface, ground), contrast(edge, ground))
                XCTAssertGreaterThanOrEqual(best, 1.3, "панель на «\(name)» \(theme)")
            }
        }
    }
}

// MARK: - Зона «остановка запрещена» (этап 3 плана панели)

extension PaletteTests {

    /// Линия зоны у бордюра — жёлтое тело с тёмной каймой на карте любого
    /// полотна: тело или кайма ≥ 3:1 к асфальту (графический объект, 1.4.11),
    /// а тело отличается от маршрута (синий) и камеры (красный).
    func testCurbZoneLineStandsOutOnTheAsphalt() {
        let body = Color(uiColor: Theme.rgb(RouteColors.curb))
        let casing = Color(uiColor: Theme.rgb(RouteColors.curbCasing))
        let daytime: [UInt32] = [0xFFFFFF, 0xFFE2A8, 0xD2D6DD, 0xECD096, 0xF2F3F5]
        let night: [UInt32] = [0x40454F, 0x626874, 0x383C45, 0x33373F, 0x30343C, 0x16181C]
        for hex in daytime + night {
            let road = Color(uiColor: Theme.rgb(hex))
            XCTAssertGreaterThanOrEqual(max(curbContrast(body, road), curbContrast(casing, road)), 3,
                                        "зона на #\(String(hex, radix: 16))")
        }
        XCTAssertGreaterThanOrEqual(curbContrast(body, casing), 4.5, "жёлтое читается на своей кайме")
        for route in [Theme.route, Theme.Types.camera] {
            style = .light
            XCTAssertGreaterThanOrEqual(curbDelta(body, route), 25, "зона не сливается с маршрутом и камерой")
            style = .dark
            XCTAssertGreaterThanOrEqual(curbDelta(body, route), 25)
        }
    }

    private func curbContrast(_ a: Color, _ b: Color) -> Double {
        func lum(_ color: Color) -> Double {
            var r: CGFloat = 0, g: CGFloat = 0, bl: CGFloat = 0, al: CGFloat = 0
            UIColor(color).getRed(&r, green: &g, blue: &bl, alpha: &al)
            func lin(_ c: CGFloat) -> Double { let v = Double(c); return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
            return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(bl)
        }
        let la = lum(a), lb = lum(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private func curbDelta(_ a: Color, _ b: Color) -> Double {
        func lab(_ color: Color) -> (Double, Double, Double) {
            let ui = UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: style))
            var r: CGFloat = 0, g: CGFloat = 0, bl: CGFloat = 0, al: CGFloat = 0
            ui.getRed(&r, green: &g, blue: &bl, alpha: &al)
            func lin(_ c: CGFloat) -> Double { let v = Double(c); return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
            let rr = lin(r), gg = lin(g), bb = lin(bl)
            let x = (0.4124 * rr + 0.3576 * gg + 0.1805 * bb) / 0.95047
            let y = 0.2126 * rr + 0.7152 * gg + 0.0722 * bb
            let z = (0.0193 * rr + 0.1192 * gg + 0.9505 * bb) / 1.08883
            func f(_ t: Double) -> Double { t > 0.008856 ? pow(t, 1.0 / 3) : 7.787 * t + 16.0 / 116 }
            return (116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z)))
        }
        let (l1, a1, b1) = lab(a), (l2, a2, b2) = lab(b)
        return ((l1 - l2) * (l1 - l2) + (a1 - a2) * (a1 - a2) + (b1 - b2) * (b1 - b2)).squareRoot()
    }
}

// MARK: - «Кобальт»: новые роли (18.12)

extension PaletteTests {

    /// Превышение на синей шапке «Итогов» — жёлтое, читается на ней как текст.
    func testOverOnTheItogiBandIsReadable() {
        inBothThemes { theme in
            XCTAssertGreaterThanOrEqual(contrast(Theme.Band.over, Theme.Band.itogi), 4.5, "превышение на шапке \(theme)")
        }
    }

    /// Выбранная строка: свой текст ≥ 4,5:1, обычный основной и вторичный
    /// текст на ней тоже читаются; галочка `onSelected` — тем более.
    func testSelectedSurfaceCarriesText() {
        inBothThemes { theme in
            for (name, ink) in [("onSelected", Theme.onSelected), ("textPrimary", Theme.textPrimary),
                                ("textSecondary", Theme.textSecondary), ("accent", Theme.accent)] {
                XCTAssertGreaterThanOrEqual(contrast(ink, Theme.selectedSurface), 4.5, "\(name) на выбранной \(theme)")
            }
            XCTAssertGreaterThanOrEqual(deltaE(Theme.selectedSurface, Theme.surface), 4,
                                        "выбранная отличается от карточки \(theme)")
        }
    }

    /// Значимый контур поля или кнопки — 3:1 к фону, карточке и её верхней грани.
    func testOutlineIsVisible() {
        inBothThemes { theme in
            for (name, base) in [("background", Theme.background), ("surface", Theme.surface),
                                 ("surfaceTop", Theme.surfaceTop)] {
                XCTAssertGreaterThanOrEqual(contrast(Theme.outline, base), 3, "outline на \(name) \(theme)")
            }
        }
    }

    /// Текст и состояния на верхней грани карточки читаются, как на самой карточке.
    func testSurfaceTopCarriesText() {
        inBothThemes { theme in
            for (name, ink) in [("textPrimary", Theme.textPrimary), ("textSecondary", Theme.textSecondary),
                                ("textTertiary", Theme.textTertiary), ("accent", Theme.accent),
                                ("danger", Theme.danger), ("warning", Theme.warning), ("success", Theme.success)] {
                XCTAssertGreaterThanOrEqual(contrast(ink, Theme.surfaceTop), 4.5, "\(name) на surfaceTop \(theme)")
            }
        }
    }
}
