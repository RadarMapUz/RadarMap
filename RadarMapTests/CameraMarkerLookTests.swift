//
//  CameraMarkerLookTests.swift
//  RadarMapTests
//
//  «Яркие камеры» (владелец, 09.12): камеры из базы — всегда в цвете типа
//  (диск вне пути, булавка на пути, красная булавка в тревоге), тренога и
//  передвижной радар — ромб: янтарный свежей отметки, графитовый погасшей,
//  в тревоге красный; иерархия — размером, ни одна камера не пропадает,
//  тревога сверху.
//

import XCTest
@testable import RadarMap

final class CameraMarkerLookTests: XCTestCase {

    private typealias Look = CameraMarkerLook

    func testPathMeansAheadOnOurRoute() {
        let path = Look.pathIDs(route: [(id: 1, along: 100), (id: 2, along: 900), (id: 3, along: 2_500)],
                                progress: 1_000, passedTolerance: 30, nearest: nil)
        XCTAssertEqual(path, [3], "позади по маршруту — уже не на пути")
        XCTAssertEqual(Look.tier(id: 3, alert: nil, path: path), .path)
        XCTAssertEqual(Look.tier(id: 1, alert: nil, path: path), .calm)
        XCTAssertEqual(Look.tier(id: 9, alert: nil, path: path), .calm, "соседний квартал — спокойная")
    }

    func testJustPassedCameraStillCountsWithinGPSNoise() {
        let path = Look.pathIDs(route: [(id: 1, along: 990)], progress: 1_000, passedTolerance: 30, nearest: nil)
        XCTAssertEqual(path, [1])
    }

    func testWithoutRouteTheHUDCameraIsOnThePath() {
        // Без маршрута — та же камера, что в HUD «136 м до камеры».
        let path = Look.pathIDs(route: [], progress: nil, passedTolerance: 30, nearest: 7)
        XCTAssertEqual(path, [7])
        XCTAssertEqual(Look.pathIDs(route: [(id: 1, along: 500)], progress: nil, passedTolerance: 30,
                                    nearest: nil), [], "маршрута нет — его камеры не наши")
    }

    /// Порядок поверх: тревога > тренога > на пути > спокойная.
    func testAlertThenTripodThenPathThenCalm() {
        XCTAssertEqual(Look.tier(id: 4, alert: 4, path: []), .alert)
        XCTAssertEqual(Look.tier(id: 4, alert: 4, path: [4]), .alert)
        let alert = Look.sortKey(.alert, figure: .pin)
        let tripod = Look.sortKey(.calm, figure: .diamond)
        XCTAssertEqual(tripod, Look.sortKey(.path, figure: .diamond), "тренога всегда в полный рост")
        XCTAssertGreaterThan(alert, tripod)
        XCTAssertGreaterThan(tripod, Look.sortKey(.path, figure: .pin))
        XCTAssertGreaterThan(Look.sortKey(.path, figure: .pin), Look.sortKey(.calm, figure: .pin))
    }

    // MARK: - Формы

    /// Владелец: «все радары одинаковые, только треногу по-другому нужно
    /// отмечать». Стационарные — одна форма и одна картинка; тренога и
    /// передвижной радар — другая ФОРМА (ромб), а не оттенок.
    func testStationaryAreOneMarkTripodIsAnotherShape() {
        let stationary: [CameraType] = [.stationaryCamera, .stationaryRadar, .intelligentRadar]
        for kind in stationary {
            XCTAssertEqual(kind.glyph, .camera, kind.symbolName)
            XCTAssertEqual(Look.figure(kind.glyph), .pin)
            for tier in [Look.Tier.calm, .path, .alert] {
                XCTAssertEqual(Look.icon(glyph: kind.glyph, tier: tier, daylight: true),
                               Look.icon(glyph: .camera, tier: tier, daylight: true))
            }
        }
        for kind in [CameraType.tripod, .mobileRadar] {
            XCTAssertEqual(Look.figure(kind.glyph), .diamond, kind.symbolName)
        }
        XCTAssertNotEqual(CameraType.tripod.glyph, CameraType.mobileRadar.glyph, "глиф говорит, что это")
        XCTAssertEqual(Look.figure(CameraType.accident.glyph), .triangle)
        XCTAssertEqual(Look.figure(CameraType.dpsPost.glyph), .pin)
        // Ромб ни в одном облике не совпадает формой с точкой или булавкой.
        let pinShapes = Set(Look.rasters(.camera).map(\.shape))
        let liveShapes = Set(Look.rasters(.tripod).map(\.shape))
        XCTAssertTrue(pinShapes.isDisjoint(with: liveShapes))
    }

    /// Тренога — всегда в полный размер: она возникла только что, её надо
    /// видеть и не на пути. Камера вне пути — диск с глифом, не точка (09.12:
    /// камера в центре перекрёстка читалась точкой).
    func testTripodNeverShrinksToADot() throws {
        for tier in [Look.Tier.calm, .path] {
            let suffix = Look.suffix(.diamond, tier: tier, daylight: true, ghost: false)
            let raster = try XCTUnwrap(Look.rasters(.tripod).first { $0.suffix == suffix })
            XCTAssertEqual(raster.shape, .diamond)
            XCTAssertGreaterThanOrEqual(raster.side, Look.pinSide)
        }
        for glyph in [CameraGlyph.camera, .post, .other] {
            for daylight in [true, false] {
                let suffix = Look.suffix(.pin, tier: .calm, daylight: daylight, ghost: false)
                let calm = try XCTUnwrap(Look.rasters(glyph).first { $0.suffix == suffix })
                XCTAssertEqual(calm.shape, .disc, "\(glyph)\(suffix)")
                XCTAssertFalse(calm.plain)
            }
        }
    }

    /// Владелец, 09.12: «все камеры из базы — яркими». Камера, радар,
    /// интеллектуальная, пост и «прочее» в каждом облике — в цвете своего
    /// типа (днём и ночью), без графитовых «спокойных» точек; тревога — красная.
    func testDatabaseCamerasAreAlwaysInTheirTypeColour() {
        for glyph in [CameraGlyph.camera, .post, .other] {
            for raster in Look.rasters(glyph) where raster.suffix != "-alert" {
                let daylight = raster.suffix.hasSuffix("-d")
                XCTAssertEqual(raster.fill, Look.pinFill(glyph), "\(glyph)\(raster.suffix)")
                XCTAssertNotEqual(raster.fill, Look.liveDayRGB, "\(glyph)\(raster.suffix): графит — только у треноги")
                XCTAssertNotEqual(raster.fill, Look.liveNightRGB, "\(glyph)\(raster.suffix): графит — только у треноги")
            }
            for daylight in [true, false] {
                for tier in [Look.Tier.calm, .path] {
                    XCTAssertEqual(Look.dotColor(glyph: glyph, tier: tier, daylight: daylight),
                                   Look.hex(Look.pinFill(glyph)))
                }
            }
        }
        // Камера — красная всегда; пост и «прочее» — свои яркие цвета, а не графит треноги.
        XCTAssertEqual(Look.pinFill(.camera), CameraGlyph.camera.fillRGB)
        for glyph in [CameraGlyph.post, .other] {
            let r = (Look.pinFill(glyph) >> 16) & 0xFF, g = (Look.pinFill(glyph) >> 8) & 0xFF, b = Look.pinFill(glyph) & 0xFF
            XCTAssertGreaterThanOrEqual(max(r, g, b) - min(r, g, b), 0x60, "\(glyph): яркий цвет, не графит треноги")
            XCTAssertGreaterThanOrEqual(contrast(Look.pinFill(glyph), 0xFFFFFF), 4.5, "\(glyph): белый глиф")
        }
        for glyph in CameraGlyph.allCases {
            let alert = Look.rasters(glyph).first { $0.suffix == "-alert" }
            XCTAssertEqual(alert?.fill, glyph == .accident ? glyph.fillRGB : Look.alertRGB, "\(glyph): тревога — красная")
            for daylight in [true, false] {
                XCTAssertEqual(Look.dotColor(glyph: glyph, tier: .alert, daylight: daylight), Look.hex(Look.alertRGB))
            }
        }
    }

    /// Тренога и передвижной радар — графит (днём тёмный, ночью светлый, с
    /// белым кантом); в тревоге — красный ромб: опасность впереди не серая.
    func testLiveMarksAreGraphiteUntilTheAlert() {
        for glyph in [CameraGlyph.tripod, .mobileRadar] {
            for daylight in [true, false] {
                let theme = daylight ? "-d" : "-n"
                for suffix in [theme, "-ghost" + theme] {
                    let raster = Look.rasters(glyph).first { $0.suffix == suffix }
                    XCTAssertEqual(raster?.fill, Look.liveFill(daylight: daylight), "\(glyph)\(suffix)")
                    XCTAssertEqual(raster?.shape, .diamond)
                }
                XCTAssertEqual(Look.rasters(glyph).first { $0.suffix == theme }?.rim, 0xFFFFFF, "кант белый")
                XCTAssertTrue(Look.rasters(glyph).first { $0.suffix == "-ghost" + theme }?.dashed ?? false,
                              "неподтверждённая — пунктир")
                XCTAssertEqual(Look.dotColor(glyph: glyph, tier: .calm, daylight: daylight),
                               Look.hex(Look.liveFill(daylight: daylight)))
            }
            XCTAssertEqual(Look.rasters(glyph).first { $0.suffix == "-alert" }?.fill, Look.alertRGB)
        }
        for rgb in [Look.liveDayRGB, Look.liveNightRGB] {
            let r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF
            XCTAssertLessThanOrEqual(max(r, g, b) - min(r, g, b), 0x20, "графит без оттенка")
        }
        XCTAssertGreaterThanOrEqual(contrast(Look.liveDayRGB, Look.liveNightRGB), 3, "день тёмный, ночь светлая")
    }

    /// Владелец, 09.12: «если кто-то указал — активная, цветная; потом
    /// становится серой, гаснет, но остаётся». Свежая — янтарный ромб с
    /// тёмным глифом (кант днём тёмный, ночью белый), погасшая — графит;
    /// неподтверждённая — пунктир в обоих состояниях (доверие ≠ свежесть);
    /// тревога — красная при любой свежести.
    func testFreshMarkIsAmberAndFadesToGraphite() throws {
        for glyph in [CameraGlyph.tripod, .mobileRadar] {
            for daylight in [true, false] {
                func raster(ghost: Bool, active: Bool) throws -> Look.Raster {
                    let suffix = Look.suffix(.diamond, tier: .calm, daylight: daylight, ghost: ghost, active: active)
                    return try XCTUnwrap(Look.rasters(glyph).first { $0.suffix == suffix }, suffix)
                }
                let on = try raster(ghost: false, active: true)
                XCTAssertEqual(on.fill, Look.liveActiveRGB, "свежая — янтарь")
                XCTAssertEqual(on.ink, Look.liveActiveInkRGB, "тёмный глиф")
                XCTAssertEqual(on.rim, daylight ? Look.liveRimDayRGB : 0xFFFFFF)
                XCTAssertFalse(on.dashed)
                let off = try raster(ghost: false, active: false)
                XCTAssertEqual(off.fill, Look.liveFill(daylight: daylight), "погасшая — графит")
                for active in [true, false] {
                    let ghost = try raster(ghost: true, active: active)
                    XCTAssertTrue(ghost.dashed, "неподтверждённая — пунктир, свежая или нет")
                    XCTAssertEqual(ghost.rim, Look.liveRimDayRGB, "пунктир двухцветный: тёмные штрихи…")
                    XCTAssertEqual(ghost.rimAlt, 0xFFFFFF, "…чередуются с белыми — виден на светлой карте и на асфальте")
                    XCTAssertEqual(ghost.fill, Look.liveFill(daylight: daylight, active: active),
                                   "пунктир не меняет цвет свежести")
                }
                XCTAssertEqual(Look.dotColor(glyph: glyph, tier: .calm, daylight: daylight, active: true),
                               Look.hex(Look.liveActiveRGB))
                XCTAssertEqual(Look.icon(glyph: glyph, tier: .alert, daylight: daylight, active: true),
                               Look.icon(glyph: glyph, tier: .alert, daylight: daylight), "тревога — красная всегда")
                XCTAssertEqual(Look.dotColor(glyph: glyph, tier: .alert, daylight: daylight, active: true),
                               Look.hex(Look.alertRGB))
            }
        }
        for glyph in [CameraGlyph.camera, .post, .other, .accident] {
            XCTAssertEqual(Look.icon(glyph: glyph, tier: .calm, daylight: true, active: true),
                           Look.icon(glyph: glyph, tier: .calm, daylight: true), "свежесть — только у отметок водителей")
        }
        XCTAssertEqual(Look.liveActiveRGB, CameraEmblem.liveActiveRGB, "на карте и вне карты — один янтарь")
    }

    /// Сценарий одной треноги: сообщили → через tripodStaleMinutes погасла →
    /// «Стоит» от другого водителя — снова янтарь → «Уже нет» — графит.
    /// Неподтверждённая свежая — янтарь с пунктиром и «?».
    func testOneTripodThroughItsLife() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let stale = TimeInterval(AppConfig.tripodStaleMinutes) * 60
        func tripod(_ fresh: TripodFreshness.Info) -> Camera {
            Camera(id: 900_001, region: "", city: "", location: "", lat: 41.3, lon: 69.2,
                   type: CameraType.tripod.sourceString, violations: [], needsReview: nil,
                   mobileConfirmed: fresh.confirmed, mobileFresh: fresh)
        }
        func look(_ camera: Camera, at moment: Date) -> String {
            let ghost = Look.isGhost(unconfirmed: camera.isUnconfirmedLiveMark, own: false)
            return Look.icon(glyph: .tripod, tier: .calm, daylight: true, ghost: ghost,
                             active: camera.isActiveLiveMark(now: moment))
        }
        let created = now.addingTimeInterval(-60)
        let reported = tripod(TripodFreshness.Info(created: created, trust: 0, confirmed: false))
        XCTAssertEqual(look(reported, at: now), "radar-camera-tripod-on-ghost-d", "сообщили — янтарь, пунктир, «?»")
        XCTAssertEqual(Look.badge(unconfirmed: reported.isUnconfirmedLiveMark, familiar: false), Look.ghostBadge)
        XCTAssertEqual(look(reported, at: created.addingTimeInterval(stale)), "radar-camera-tripod-ghost-d",
                       "через tripodStaleMinutes без «Стоит» — графит, но остаётся")
        let later = created.addingTimeInterval(stale + 600)
        let confirmed = tripod(TripodFreshness.Info(created: created, lastConfirmed: later.addingTimeInterval(-60),
                                                    trust: 1, confirmed: true))
        XCTAssertEqual(look(confirmed, at: later), "radar-camera-tripod-on-d", "«Стоит» от другого — снова цветная")
        // Сервер после «Уже нет» сам опускает trust на ступень (1 → 0), а флаг
        // подтверждения оставляет: доверие — по флагу, пунктира нет.
        let doubted = tripod(TripodFreshness.Info(created: created, lastConfirmed: later.addingTimeInterval(-60),
                                                  trust: 0, doubted: 1, confirmed: true))
        XCTAssertEqual(look(doubted, at: later), "radar-camera-tripod-d", "«Уже нет» — графит, без пунктира")
    }

    // MARK: - Имена и растры

    /// Каждое имя, которое называет `icon`, есть среди растров движка — иначе
    /// камера этого облика не рисуется вовсе.
    func testEveryIconSuffixHasARaster() {
        for glyph in CameraGlyph.allCases {
            let suffixes = Set(Look.rasters(glyph).map(\.suffix))
            XCTAssertEqual(suffixes.count, Look.rasters(glyph).count, "\(glyph): облики не повторяются")
            for tier in [Look.Tier.calm, .path, .alert] {
                for daylight in [true, false] {
                    for ghost in [true, false] {
                        for active in [true, false] {
                            let name = Look.icon(glyph: glyph, tier: tier, daylight: daylight, ghost: ghost,
                                                 active: active)
                            let suffix = String(name.dropFirst(Look.imageBase(glyph).count))
                            XCTAssertTrue(suffixes.contains(suffix), name)
                        }
                    }
                }
            }
        }
    }

    func testDayAndNightDiffer() {
        XCTAssertNotEqual(Look.icon(glyph: .camera, tier: .calm, daylight: true),
                          Look.icon(glyph: .camera, tier: .calm, daylight: false), "растры дня и ночи свои")
        XCTAssertNotEqual(Look.icon(glyph: .camera, tier: .path, daylight: true),
                          Look.icon(glyph: .camera, tier: .path, daylight: false))
        XCTAssertEqual(Look.icon(glyph: .camera, tier: .alert, daylight: true), "radar-camera-camera-alert")
    }

    /// Булавка стоит остриём на точке камеры; диск, ромб и треугольник — центром.
    func testPinStandsOnItsTip() {
        XCTAssertEqual(Look.anchor(.pin, tier: .path), "bottom")
        XCTAssertEqual(Look.anchor(.pin, tier: .alert), "bottom")
        XCTAssertEqual(Look.anchor(.pin, tier: .calm), "center", "диск — центром")
        XCTAssertEqual(Look.anchor(.diamond, tier: .alert), "center")
        XCTAssertEqual(Look.anchor(.triangle, tier: .path), "center")
        XCTAssertGreaterThan(Look.pinHeadLift(side: Look.pinAlertSide), Look.pinAlertSide / 2)
    }

    /// Тревога крупнее «на пути», та — крупнее диска.
    func testSizesRankByTier() {
        XCTAssertGreaterThan(Look.pinAlertSide, Look.pinSide)
        XCTAssertGreaterThan(Look.pinSide, Look.discSide)
        XCTAssertGreaterThan(Look.diamondAlertSide, Look.diamondSide)
        XCTAssertGreaterThan(Look.triangleAlertSide, Look.triangleSide)
    }

    // MARK: - Размер по экрану (Р7, план 29.11)

    private let figures: [Look.Figure] = [.pin, .diamond, .triangle]
    private let screens: [(name: String, markers: Double)] = [
        ("экран машины", AppConfig.carPlayMarkerScale), ("плитка", AppConfig.carPlayDashboardMarkerScale),
    ]

    /// Телефон — как был: множитель 1 у каждого облика.
    func testPhoneSizesUnchanged() {
        for figure in figures {
            for tier in [Look.Tier.calm, .path, .alert] {
                XCTAssertEqual(Look.iconScale(figure, tier: tier, markers: 1), 1)
                XCTAssertEqual(Look.shownSide(figure, tier: tier, markers: 1), Look.side(figure, tier: tier))
            }
        }
        XCTAssertEqual(Look.halo(.pin, markers: 1).radius, Look.haloRadius)
        XCTAssertEqual(Look.halo(.pin, markers: 1).lift, Look.pinHeadLift(side: Look.pinAlertSide))
    }

    /// Р7: тревожная булавка на плитке не шире 26 pt, на экране машины ≈ 30;
    /// ореол на плитке ≈ 18.
    func testCarSizesFollowTheOwnersChoice() {
        XCTAssertLessThanOrEqual(Look.shownSide(.pin, tier: .alert, markers: AppConfig.carPlayDashboardMarkerScale), 26)
        XCTAssertEqual(Look.shownSide(.pin, tier: .alert, markers: AppConfig.carPlayMarkerScale), 30.6, accuracy: 0.1)
        XCTAssertEqual(Look.halo(.pin, markers: AppConfig.carPlayDashboardMarkerScale).radius, 18.7, accuracy: 0.1)
        XCTAssertEqual(Look.shownSide(.pin, tier: .calm, markers: AppConfig.carPlayDashboardMarkerScale),
                       AppConfig.carMarkerGlyphMinPoints, accuracy: 1e-9, "диск — по нижнему пределу глифа")
    }

    /// Нижние пределы: глиф читается на каждом облике; мельче телефона —
    /// да, крупнее — никогда.
    func testFloorsHoldOnEveryScreen() {
        for screen in screens {
            for figure in figures {
                for tier in [Look.Tier.calm, .path, .alert] {
                    let side = Look.shownSide(figure, tier: tier, markers: screen.markers)
                    XCTAssertGreaterThanOrEqual(side, AppConfig.carMarkerGlyphMinPoints - 1e-9,
                                                "\(screen.name) \(figure) \(tier)")
                    XCTAssertLessThanOrEqual(side, Look.side(figure, tier: tier) + 1e-9, "\(screen.name) \(figure) \(tier)")
                    XCTAssertLessThanOrEqual(Look.iconScale(figure, tier: tier, markers: screen.markers), 1)
                }
            }
        }
    }

    /// Ярусы на любом экране: тревога крупнее «на пути», та — не мельче
    /// спокойной (у булавки — строго крупнее диска).
    func testTiersKeepTheirOrderOnEveryScreen() {
        for screen in screens {
            for figure in figures {
                let alert = Look.shownSide(figure, tier: .alert, markers: screen.markers)
                let path = Look.shownSide(figure, tier: .path, markers: screen.markers)
                let calm = Look.shownSide(figure, tier: .calm, markers: screen.markers)
                XCTAssertGreaterThan(alert, path, "\(screen.name) \(figure)")
                XCTAssertGreaterThanOrEqual(path, calm, "\(screen.name) \(figure)")
            }
            XCTAssertGreaterThan(Look.shownSide(.pin, tier: .path, markers: screen.markers),
                                 Look.shownSide(.pin, tier: .calm, markers: screen.markers), screen.name)
        }
    }

    // MARK: - Пометки

    func testBadges() {
        XCTAssertEqual(Look.badge(unconfirmed: true, familiar: false), Look.ghostBadge,
                       "слух остаётся слухом и в тревоге")
        XCTAssertEqual(Look.badge(unconfirmed: false, familiar: true), Look.ownBadge,
                       "своя — галочка на любом уровне, и в тревоге (09.12)")
        XCTAssertEqual(Look.badge(unconfirmed: false, familiar: false), "")
    }

    /// Своя камера — тот же яркий значок, что у всех: её видно галочкой, а не
    /// другим цветом (до 09.12 своя в 19 м была графитовой, а док — красным).
    func testOwnCameraIsBrightWithACheckBeside() {
        XCTAssertEqual(Look.icon(glyph: .camera, tier: .calm, daylight: true), "radar-camera-camera-calm-d")
        XCTAssertFalse(Look.rasters(.camera).contains { $0.suffix.contains("own") }, "отдельного «своего» облика нет")
        let tier = Look.tier(id: 5, alert: CarPlayCameraCue.decide(cameraID: 5, approaching: true, familiar: true).mapAlertID,
                             path: [5])
        XCTAssertEqual(tier, .alert, "своя в тревоге — значок тревоги, как у всех")
        XCTAssertEqual(Look.badge(unconfirmed: false, familiar: true), Look.ownBadge)
        let calm = Look.badgeOffset(.pin, tier: .calm)
        XCTAssertGreaterThanOrEqual(calm.x, Look.discSide / 2 - 1e-9, "галочка рядом с диском, а не на нём")
    }

    /// Пометка у правого верха головы булавки, а не у острия: для каждого
    /// места в стиле есть сдвиг, у булавки он выше головы.
    func testBadgeSitsOnTheHead() {
        let places = Dictionary(uniqueKeysWithValues: Look.badgePlaces.map { ($0.key, $0.offset) })
        XCTAssertEqual(places.count, 9)
        let pin = Look.badgeOffset(.pin, tier: .path)
        XCTAssertLessThan(pin.y, -Look.pinHeadLift(side: Look.pinSide), "пометка — у головы")
        XCTAssertGreaterThan(pin.x, 0)
        let diamond = Look.badgeOffset(.diamond, tier: .path)
        XCTAssertLessThan(diamond.y, 0)
        XCTAssertGreaterThan(diamond.y, -Look.diamondSide)
    }

    // MARK: - Видимость

    /// «Камера не исчезает»: каждый облик камеры и треноги виден на любом
    /// полотне карты в обе темы — заливка или кант ≥ 3:1 к фону (порог
    /// нетекстового элемента WCAG). Полотна — из server/omt/make_style.py,
    /// плюс тёмный асфальт машины днём (стиль A).
    func testEveryMarkIsVisibleOnEveryGround() throws {
        let grounds: [(daylight: Bool, name: String, rgb: UInt32)] = [
            (true, "земля", 0xF2F3F5), (true, "дорога", 0xFFFFFF), (true, "магистраль", 0xFFE2A8),
            (true, "парк", 0xCDEAC0), (true, "вода", 0xA9D5F7), (true, "дом", 0xE4E6EA),
            (false, "земля", 0x16181C), (false, "дорога", 0x40454F), (false, "магистраль", 0x626874),
            (false, "парк", 0x16271E), (false, "вода", 0x172A40), (false, "дом", 0x24272E),
            (false, "машина", 0x0F1215),
            // «Вождение 3D» (план 29.11): тёплая земля, дома и парк; ночь.
            (true, "3D земля", 0xEFEDE8), (true, "3D дом", 0xE6E0D7), (true, "3D парк", 0xCCE3BC),
            (false, "3D земля", 0x0F1215), (false, "3D дом", 0x1A1D23), (false, "3D асфальт", 0x3F4754),
            (true, "машина: асфальт днём", 0x3F4859), (true, "машина: асфальт 2", 0x434C5E),
            (true, "машина: магистраль", 0x504B43),
        ]
        for glyph in [CameraGlyph.camera, .post, .other, .tripod, .mobileRadar] {
            for (daylight, name, ground) in grounds {
                for tier in [Look.Tier.calm, .path] {
                    for (ghost, active) in [(false, false), (false, true), (true, false), (true, true)] {
                        let suffix = Look.suffix(Look.figure(glyph), tier: tier, daylight: daylight, ghost: ghost,
                                                 active: active)
                        let look = try XCTUnwrap(Look.rasters(glyph).first { $0.suffix == suffix })
                        // Двухцветный пунктир: виден тот штрих, что контрастнее.
                        let best = max(contrast(look.fill, ground), contrast(look.rim, ground),
                                       contrast(look.rimAlt ?? look.rim, ground))
                        XCTAssertGreaterThanOrEqual(best, 3, "\(glyph)\(suffix) на «\(name)»")
                    }
                }
            }
        }
    }

    /// Глиф читается на своей фигуре (≥ 4,5:1): белый на графите и красном,
    /// тёмный на янтаре.
    func testGlyphIsReadableOnEveryFigure() {
        for glyph in CameraGlyph.allCases {
            for raster in Look.rasters(glyph) {
                XCTAssertGreaterThanOrEqual(contrast(raster.fill, raster.ink), 4.5, "\(glyph)\(raster.suffix)")
            }
        }
    }

    // MARK: - Диск камеры вне пути в машине

    /// В машине диск камеры не мельче предела глифа и мельче булавки «на
    /// пути» — ярусы не сливаются.
    func testCalmDiscInTheCarKeepsItsGlyph() {
        for markers in [AppConfig.carPlayMarkerScale, AppConfig.carPlayDashboardMarkerScale] {
            let side = Look.shownSide(.pin, tier: .calm, markers: markers)
            XCTAssertGreaterThanOrEqual(side, AppConfig.carMarkerGlyphMinPoints - 1e-9)
            XCTAssertLessThan(side, Look.shownSide(.pin, tier: .path, markers: markers))
        }
    }

    // MARK: - Место треноги (план 03.12, этап 4)

    /// Место треноги отличимо от камеры ФОРМОЙ (ромб против диска), от живой
    /// треноги и её призрака — заливкой: место — только тонкий контур (внутри
    /// видно полотно), живая и призрак залиты графитом; призрак полупрозрачен
    /// не меньше чем на ghostOpacity, и его заливка поверх полотна отличается
    /// от пустого места на любом полотне (ревью 09.12: ночью призрак α 0,55
    /// почти сливался с местом).
    func testPlaceDiamondDiffersFromCalmCameraAndLiveTripod() throws {
        XCTAssertGreaterThanOrEqual(Look.ghostOpacity, 0.8)
        XCTAssertEqual(CameraMarkerZoom.ghostOpacity, Look.ghostOpacity)
        for daylight in [true, false] {
            let theme = daylight ? "-d" : "-n"
            let place = try XCTUnwrap(Look.placeRasters.first { $0.suffix == theme })
            let dot = try XCTUnwrap(Look.placeRasters.first { $0.suffix == "-dot" + theme })
            let calm = try XCTUnwrap(Look.rasters(.camera).first { $0.suffix == "-calm" + theme })
            let live = try XCTUnwrap(Look.rasters(.tripod).first { $0.suffix == theme })
            let ghost = try XCTUnwrap(Look.rasters(.tripod).first { $0.suffix == "-ghost" + theme })
            XCTAssertEqual(place.shape, .diamond)
            XCTAssertEqual(dot.shape, .diamond, "и на обзоре ромб, не точка")
            XCTAssertNotEqual(place.shape, calm.shape)
            XCTAssertTrue(place.hollow && dot.hollow, "место — только контур")
            XCTAssertFalse(live.hollow || ghost.hollow, "живая и призрак — залиты")
            XCTAssertLessThan(try XCTUnwrap(place.rimPoints), Double(CameraMarkerArt.rimWidth(live)), "контур тоньше канта")
            for rgb in [place.rim, place.ink] {
                XCTAssertLessThanOrEqual(chroma(rgb), 0x18, "серый без оттенка \(theme)")
            }
            for ground in grounds where ground.daylight == daylight {
                let filled = mix(ghost.fill, over: ground.rgb, alpha: Look.ghostOpacity)
                XCTAssertGreaterThanOrEqual(contrast(filled, ground.rgb), 2,
                                            "призрак ≈ пустое место на «\(ground.name)» \(theme)")
            }
            XCTAssertNotEqual(Look.placeIcon(daylight: daylight), Look.icon(glyph: .tripod, tier: .calm, daylight: daylight))
        }
    }

    private let grounds: [(daylight: Bool, name: String, rgb: UInt32)] = [
        (true, "земля", 0xF2F3F5), (true, "дорога", 0xFFFFFF), (true, "магистраль", 0xFFE2A8),
        (true, "парк", 0xCDEAC0), (true, "вода", 0xA9D5F7), (true, "дом", 0xE4E6EA),
        (true, "3D земля", 0xEFEDE8), (true, "3D дом", 0xE6E0D7), (true, "3D парк", 0xCCE3BC),
        (false, "земля", 0x16181C), (false, "дорога", 0x40454F), (false, "магистраль", 0x626874),
        (false, "парк", 0x16271E), (false, "вода", 0x172A40), (false, "дом", 0x24272E),
        (false, "машина", 0x0F1215), (false, "3D дом", 0x1A1D23), (false, "3D асфальт", 0x3F4754),
    ]

    private func mix(_ top: UInt32, over bottom: UInt32, alpha: Double) -> UInt32 {
        [16, 8, 0].reduce(UInt32(0)) { out, shift in
            let a = Double((top >> UInt32(shift)) & 0xFF), b = Double((bottom >> UInt32(shift)) & 0xFF)
            return out | UInt32((a * alpha + b * (1 - alpha)).rounded()) << UInt32(shift)
        }
    }

    /// Тревога отличается от камеры на пути не только размером (обе красные):
    /// ещё толстым белым кольцом и заметным ореолом — минимум два признака.
    func testAlertDiffersFromPathByMoreThanSize() throws {
        for glyph in CameraGlyph.allCases {
            let figure = Look.figure(glyph)
            let pathSuffix = Look.suffix(figure, tier: .path, daylight: true, ghost: false)
            let path = try XCTUnwrap(Look.rasters(glyph).first { $0.suffix == pathSuffix })
            let alert = try XCTUnwrap(Look.rasters(glyph).first { $0.suffix == "-alert" })
            var signs = 0
            if alert.side > path.side { signs += 1 }
            if CameraMarkerArt.rimWidth(alert) >= CameraMarkerArt.rimWidth(path) * 1.5 { signs += 1 }
            if Look.haloOpacity >= 0.25 { signs += 1 }
            XCTAssertGreaterThanOrEqual(signs, 3, "\(glyph): размер, кольцо и ореол")
            XCTAssertEqual(alert.rim, 0xFFFFFF, "\(glyph): кольцо белое")
        }
    }

    /// Контур и глиф места ≥ 3:1 к любому полотну своей темы.
    func testPlaceDiamondIsVisibleOnEveryGround() throws {
        // Место — контур без заливки: и кант, и глиф лежат прямо на полотне.
        for raster in Look.placeRasters {
            let daylight = raster.suffix.hasSuffix("-d")
            for (day, name, ground) in grounds where day == daylight {
                XCTAssertGreaterThanOrEqual(contrast(raster.rim, ground), 3, "\(raster.suffix) на «\(name)»")
                if !raster.plain {
                    XCTAssertGreaterThanOrEqual(contrast(raster.ink, ground), 3, "глиф \(raster.suffix) на «\(name)»")
                }
            }
        }
    }

    func testPlaceImagesAreInTheStyleNames() {
        let names = Set(Look.placeRasters.map { Look.placeImageBase + $0.suffix })
        for daylight in [true, false] {
            XCTAssertTrue(names.contains(Look.placeIcon(daylight: daylight)))
            XCTAssertTrue(names.contains(Look.placeDot(daylight: daylight)))
        }
    }

    private func chroma(_ rgb: UInt32) -> UInt32 {
        let r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF
        return max(r, g, b) - min(r, g, b)
    }

    private func contrast(_ a: UInt32, _ b: UInt32) -> Double {
        func lum(_ hex: UInt32) -> Double {
            func c(_ v: UInt32) -> Double {
                let x = Double(v) / 255
                return x <= 0.03928 ? x / 12.92 : pow((x + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * c((hex >> 16) & 0xFF) + 0.7152 * c((hex >> 8) & 0xFF) + 0.0722 * c(hex & 0xFF)
        }
        let la = lum(a), lb = lum(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
}
