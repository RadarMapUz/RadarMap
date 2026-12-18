//
//  TripScreenLayoutTests.swift
//  RadarMapTests
//
//  Экран поездки после реальной езды (docs/plan_drive_ux_2026-10-07.md, п. 4–6):
//  что видно в навигации, где прибытие и когда «Поездка сохранена» свежая.
//

import XCTest
@testable import RadarMap

final class TripScreenLayoutTests: XCTestCase {

    // MARK: - Кнопки и скорость

    func testMapToolsGoToTheMenuOnlyWhileDriving() {
        XCTAssertFalse(MapMode.idle.keepsMapToolsInMenu, "на стоянке колонка как была")
        XCTAssertTrue(MapMode.driving.keepsMapToolsInMenu)
        XCTAssertTrue(MapMode.navigating.keepsMapToolsInMenu)
    }

    /// В поездке скорость — в строке под манёвром (10.12): низ экрана —
    /// машине и дороге впереди. Вне поездки — прибор сверху.
    func testSpeedPlacement() {
        XCTAssertEqual(MapMode.idle.speedPlacement, .top)
        XCTAssertEqual(MapMode.driving.speedPlacement, .tripRow)
        XCTAssertEqual(MapMode.navigating.speedPlacement, .tripRow)
    }

    // MARK: - Колонка справа: сколько кнопок помещается

    /// Покой: слои, «к себе» и звук обязательны (3 места), остальное — по важности.
    private let idleCandidates: [(TripScreenLayout.ColumnExtra, Int)] =
        [(.overview, 1), (.compass, 1), (.zoom, 2)]

    private func idle(room: CGFloat?) -> Set<TripScreenLayout.ColumnExtra> {
        TripScreenLayout.columnExtras(slots: TripScreenLayout.columnSlots(room: room),
                                      fixed: 3, candidates: idleCandidates)
    }

    /// Место кнопки — 56 pt (44 + промежуток 12), последний промежуток не нужен.
    func testSlotsFromRoom() {
        XCTAssertNil(TripScreenLayout.columnSlots(room: nil))
        XCTAssertEqual(TripScreenLayout.columnSlots(room: 100), 2)
        XCTAssertEqual(TripScreenLayout.columnSlots(room: 99), 1)
    }

    /// Панели сошлись (просвет ≤ 0) — это НОЛЬ мест, а не «не измерено».
    /// Прежде 0 значил и то и другое, и колонка показывалась целиком ровно
    /// тогда, когда места не было совсем.
    func testOverlappingPanelsAreZeroSlotsNotUnmeasured() {
        XCTAssertEqual(TripScreenLayout.columnSlots(room: -40), 0)
        XCTAssertTrue(idle(room: -40).isEmpty)
    }

    /// Первый кадр, кромки ещё не измерены: показать всё, а не пустую колонку.
    func testUnmeasuredRoomShowsEverything() {
        XCTAssertEqual(idle(room: nil), [.overview, .compass, .zoom])
    }

    /// Большой экран: всё влезает.
    func testTallRoomShowsEverything() {
        XCTAssertEqual(idle(room: 600), [.overview, .compass, .zoom])
    }

    /// SE в покое с маршрутом: прежде зум и звук уходили под карточку
    /// маршрута. Теперь лишнее уходит по важности — зум первым (он и щипком).
    func testSmallRoomDropsTheLeastNeededFirst() {
        // 250 pt — четыре места: три обязательных и ещё одно.
        XCTAssertEqual(idle(room: 250), [.overview])
    }

    /// Обязательные не прячутся: места нет даже на них — нет только
    /// необязательных, сама колонка остаётся.
    func testNoRoomShowsOnlyTheRequired() {
        XCTAssertTrue(idle(room: 90).isEmpty)
    }

    /// Зуму нужно два места: при одном свободном он не встаёт, а кнопка в
    /// одно место после него — встаёт.
    func testTwoSlotButtonDoesNotBlockSmallerOnes() {
        let shown = TripScreenLayout.columnExtras(slots: 3, fixed: 2,
                                                  candidates: [(.zoom, 2), (.compass, 1)])
        XCTAssertEqual(shown, [.compass])
    }

    // MARK: - Прибытие

    /// Карточка прибытия стоит ВМЕСТО панели поездки: одна кнопка «завершить».
    func testArrivalReplacesTheTripBar() {
        let shown = TripScreenLayout.showsArrival(hasArrival: true, isTripActive: true,
                                                  showsTripEnd: false)
        XCTAssertTrue(shown)
        XCTAssertFalse(TripScreenLayout.showsTripBar(mode: .driving, arrivalShown: shown))
        XCTAssertFalse(TripScreenLayout.showsControlColumn(arrivalShown: shown,
                                                           isAddingCamera: false))
    }

    func testWithoutArrivalTheTripBarIsBack() {
        let shown = TripScreenLayout.showsArrival(hasArrival: false, isTripActive: true,
                                                  showsTripEnd: false)
        XCTAssertFalse(shown)
        XCTAssertTrue(TripScreenLayout.showsTripBar(mode: .driving, arrivalShown: shown))
        XCTAssertTrue(TripScreenLayout.showsTripBar(mode: .navigating, arrivalShown: shown))
        XCTAssertFalse(TripScreenLayout.showsTripBar(mode: .idle, arrivalShown: shown))
        XCTAssertTrue(TripScreenLayout.showsControlColumn(arrivalShown: shown,
                                                          isAddingCamera: false))
    }

    /// Поездка уже сохранена — итог показывает «Поездка сохранена», а не
    /// прибытие с теми же цифрами.
    func testArrivalYieldsToTripEndAfterTheTrip() {
        XCTAssertFalse(TripScreenLayout.showsArrival(hasArrival: true, isTripActive: false,
                                                     showsTripEnd: true))
        XCTAssertTrue(TripScreenLayout.showsArrival(hasArrival: true, isTripActive: false,
                                                    showsTripEnd: false))
    }

    // MARK: - Верхняя карточка: камера и превышение (4.2)

    /// В навигации камера в строке карточки — как в машине, на любом
    /// расстоянии (18.12: машина «622 м», телефон — ничего).
    func testNavigationShowsTheCameraLikeTheCar() {
        func shows(_ distance: Double?) -> Bool {
            TripScreenLayout.showsTripCamera(mode: .navigating, distance: distance, isAlerting: false,
                                             isSignalStale: false)
        }
        XCTAssertTrue(shows(2_400))
        XCTAssertTrue(shows(622))
        XCTAssertTrue(shows(240))
        XCTAssertFalse(shows(nil))
    }

    /// Без маршрута — ближайшая камера всегда, как чип на стоянке.
    func testDrivingShowsTheNearestCameraAlways() {
        XCTAssertTrue(TripScreenLayout.showsTripCamera(mode: .driving, distance: 4_000, isAlerting: false,
                                                       isSignalStale: false))
        XCTAssertFalse(TripScreenLayout.showsTripCamera(mode: .driving, distance: nil, isAlerting: false,
                                                        isSignalStale: false))
    }

    /// Камера уже говорит (трасса: радиус шире порога) или пропал сигнал —
    /// строка обязана быть: «нет GPS» говорит только она.
    func testAlertAndLostSignalAlwaysShowTheCamera() {
        XCTAssertTrue(TripScreenLayout.showsTripCamera(mode: .navigating, distance: 800, isAlerting: true,
                                                       isSignalStale: false))
        XCTAssertTrue(TripScreenLayout.showsTripCamera(mode: .navigating, distance: nil, isAlerting: false,
                                                       isSignalStale: true))
    }

    /// Карточка камеры внизу показывает ту же дистанцию — сверху её нет;
    /// «нет GPS» остаётся (его говорит только верх), карточку закрыли — камера вернулась.
    func testCameraIsNotRepeatedOverTheAlertCard() {
        XCTAssertFalse(TripScreenLayout.showsTripCamera(mode: .navigating, distance: 200, isAlerting: true,
                                                        isSignalStale: false, alertCardShown: true))
        XCTAssertTrue(TripScreenLayout.showsTripCamera(mode: .navigating, distance: 200, isAlerting: true,
                                                       isSignalStale: true, alertCardShown: true))
        XCTAssertTrue(TripScreenLayout.showsTripCamera(mode: .navigating, distance: 200, isAlerting: true,
                                                       isSignalStale: false, alertCardShown: false))
    }

    /// Красная заливка прибора — превышение при показанном знаке и живом
    /// сигнале; одно правило на телефоне, в машине и на плитке.
    func testSpeedFillsRedOnlyOnShownOverspeed() {
        func over(_ speed: Double, over: Bool, limit: Int? = 60, stale: Bool = false, was: Bool = false) -> Bool {
            TripScreenLayout.speedIsOver(speedKmh: speed, line: 60, limitShown: limit, isOverspeeding: over,
                                         wasOver: was, isSignalStale: stale, release: 2)
        }
        XCTAssertTrue(over(61, over: true))
        XCTAssertFalse(over(59, over: false))
        XCTAssertFalse(over(70, over: true, limit: nil), "без знака сравнивать не с чем")
        XCTAssertFalse(over(70, over: true, stale: true, was: true), "старая цифра не краснеет")
    }

    /// GPS шумит 60↔61 у порога 60: заливка не мигает — гаснет ниже 58.
    func testSpeedFillDoesNotBlinkAtTheLine() {
        var was = false
        var history: [Bool] = []
        for speed in [61.0, 60, 61, 60, 59, 61, 58, 57.9, 59, 60] {
            was = TripScreenLayout.speedIsOver(speedKmh: speed, line: 60, limitShown: 60,
                                               isOverspeeding: speed > 60, wasOver: was, isSignalStale: false,
                                               release: 2)
            history.append(was)
        }
        XCTAssertEqual(history, [true, true, true, true, true, true, true, false, false, false])
    }

    /// Долгий тап на ходу выключен: в поездке на скорости и при «похоже,
    /// едем» без поездки; стоя и медленно — работает.
    func testMapLongPressOnlyStandingOrSlow() {
        let fast = AppConfig.speakSpeedThresholdKmh + 10
        XCTAssertTrue(TripScreenLayout.allowsMapLongPress(isTripActive: false, speedKmh: 0, isProbablyDriving: false))
        XCTAssertTrue(TripScreenLayout.allowsMapLongPress(isTripActive: true, speedKmh: 2, isProbablyDriving: false),
                      "в пробке на месте точку поставить можно")
        XCTAssertFalse(TripScreenLayout.allowsMapLongPress(isTripActive: true, speedKmh: fast, isProbablyDriving: false))
        XCTAssertFalse(TripScreenLayout.allowsMapLongPress(isTripActive: false, speedKmh: fast, isProbablyDriving: true))
    }

    /// Настройки и «Итоги» в поездке — стоя: на заправке до них не только
    /// через «Стоп».
    func testParkedItemsInTheTripMenuOnlyStanding() {
        XCTAssertTrue(TripScreenLayout.tripMenuShowsParkedItems(speedKmh: 0))
        XCTAssertFalse(TripScreenLayout.tripMenuShowsParkedItems(speedKmh: AppConfig.speakSpeedThresholdKmh + 5))
    }

    // MARK: - «Поездка сохранена»

    /// Характеризация бага: «после „Завершить“ поездка куда-то делась».
    /// Свежесть считалась по `endedAt` записи — это время последнего фикса, а
    /// на стоянке фиксы не приходят. Минута у подъезда — и карточка итога не
    /// показывалась, хотя поездка только что легла в историю.
    func testTripEndIsFreshBySaveTimeNotByLastFix() {
        let now = Date()
        let lastFix = now.addingTimeInterval(-180)   // три минуты стоим у подъезда
        XCTAssertFalse(now.timeIntervalSince(lastFix) < AppConfig.tripEndCardFreshSeconds,
                       "старое правило по endedAt молчало бы")
        XCTAssertTrue(TripScreenLayout.isTripEndFresh(savedAt: now.addingTimeInterval(-1),
                                                      now: now))
    }

    func testOldOrMissingSaveIsNotFresh() {
        let now = Date()
        XCTAssertFalse(TripScreenLayout.isTripEndFresh(savedAt: nil, now: now),
                       "короткая поездка не сохранилась — карточки нет")
        XCTAssertFalse(TripScreenLayout.isTripEndFresh(savedAt: now.addingTimeInterval(-120),
                                                       now: now))
        XCTAssertFalse(TripScreenLayout.isTripEndFresh(savedAt: now.addingTimeInterval(60),
                                                       now: now), "время из будущего не верим")
    }

    /// «Приехали» уходит сама, когда поехали дальше, — и только в поездке.
    func testArrivalCollapsesWhenDrivingOn() {
        XCTAssertFalse(TripScreenLayout.collapsesArrival(isTripActive: true, speedKmh: 5, metersFromTarget: 40))
        XCTAssertTrue(TripScreenLayout.collapsesArrival(isTripActive: true, speedKmh: 25, metersFromTarget: 40))
        XCTAssertTrue(TripScreenLayout.collapsesArrival(isTripActive: true, speedKmh: 5, metersFromTarget: 450))
        XCTAssertFalse(TripScreenLayout.collapsesArrival(isTripActive: true, speedKmh: 5, metersFromTarget: nil))
        XCTAssertFalse(TripScreenLayout.collapsesArrival(isTripActive: false, speedKmh: 60, metersFromTarget: 900),
                       "без поездки карточку гасит её таймер")
    }

    // MARK: - «Куда едем?» в поездке (4.2, дубль 19)

    /// Сели в машину, поездка началась сама — «Куда едем?» строкой очереди.
    /// На ходу, с маршрутом и вне поездки — нет.
    func testWhereToOnlyDrivingAndStanding() {
        XCTAssertTrue(TripScreenLayout.showsWhereTo(mode: .driving, standing: true))
        XCTAssertFalse(TripScreenLayout.showsWhereTo(mode: .driving, standing: false))
        XCTAssertFalse(TripScreenLayout.showsWhereTo(mode: .navigating, standing: true))
        XCTAssertFalse(TripScreenLayout.showsWhereTo(mode: .idle, standing: true))
    }

    /// Пробка 0→10→0: кадр трогается и встаёт (DriveCamera.Parking, 5/12),
    /// а строка «Куда едем?» не мигает — появилась, когда кадр замер, уходит
    /// только от 20 км/ч.
    func testWhereToDoesNotBlinkInAJam() {
        var parking = DriveCamera.Parking()
        var shown = false
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        func tick(_ kmh: Double, _ second: Double) {
            parking.update(speedKmh: kmh, course: 90, at: t0.addingTimeInterval(second))
            shown = TripScreenLayout.whereToRow(wasShown: shown, frameParked: parking.parked, speedKmh: kmh)
        }
        tick(14, 0)
        XCTAssertFalse(shown, "едем — кадр ведёт, строки нет")
        tick(0, 1)
        XCTAssertFalse(shown, "кадр ещё не замер")
        tick(0, 1 + AppConfig.driveParkEnterSeconds)
        XCTAssertTrue(shown, "кадр замер — строка")
        var history: [Bool] = []
        var frameMoved = false
        for (i, kmh) in [10.0, 10, 10, 10, 0, 0, 0, 10, 10, 0, 0].enumerated() {
            tick(kmh, 3 + Double(i))
            history.append(shown)
            frameMoved = frameMoved || !parking.parked
        }
        XCTAssertTrue(frameMoved, "кадр в пробке трогался")
        XCTAssertEqual(history, Array(repeating: true, count: history.count), "в пробке строка не мигает")
        tick(AppConfig.speakSpeedThresholdKmh, 20)
        XCTAssertFalse(shown, "поехали — строка ушла")
        // Кадр ещё стоит, а скорость уже 20+ — строка не появляется.
        XCTAssertFalse(TripScreenLayout.whereToRow(wasShown: false, frameParked: true,
                                                   speedKmh: AppConfig.speakSpeedThresholdKmh))
    }

    /// Старт поездки стоя или без фиксов (скорость 0): «стоим» сразу, строка
    /// есть без второго события.
    func testTripStartWithoutFixesShowsWhereToAtOnce() {
        var director = DriveCamera.Director()
        _ = director.observe(speedKmh: 0, course: -1, at: Date(), standsAtStart: true)
        XCTAssertTrue(director.standing)
        XCTAssertFalse(director.parked, "кадр не морозится до фикса — первый может принести камеру")
        XCTAssertTrue(TripScreenLayout.whereToRow(wasShown: false, frameParked: director.standing, speedKmh: 0))
        // На ходу старт — как раньше: кадр ведёт.
        var moving = DriveCamera.Director()
        _ = moving.observe(speedKmh: 40, course: 90, at: Date(), standsAtStart: true)
        XCTAssertFalse(moving.standing)
        // Без флага (машина) — прежнее правило: секунда медленнее порога.
        var car = DriveCamera.Director()
        _ = car.observe(speedKmh: 0, course: -1, at: Date())
        XCTAssertFalse(car.standing)
    }

    func testColumnRoomUnmeasuredUntilBothEdges() {
        XCTAssertNil(TripScreenLayout.columnRoom(top: 0, bottom: 470))
        XCTAssertNil(TripScreenLayout.columnRoom(top: 230, bottom: 0))
        XCTAssertEqual(TripScreenLayout.columnRoom(top: 230, bottom: 470), 240)
    }

    // MARK: - Машина внизу (10.12): SE, Pro Max, крупный шрифт

    /// Модель экрана поездки: высоты панелей при обычном и крупном шрифте
    /// (кегль панелей на карте растёт не больше ×1,3 — Theme.typeFactor).
    private struct Screen {
        let name: String
        let height: Double, safeTop: Double, safeBottom: Double
    }
    /// Вёрстка 4.2: верхняя карточка — синяя часть манёвра и строка
    /// скорости ~70; под ней строка очереди ~60; нижняя панель — прибытие
    /// (или улица без маршрута) со «Стоп» и «Радар!», улица не отдельной строкой.
    private struct Panels {
        var maneuver = 96.0, row = 70.0, queue = 60.0, bar = 76.0
        static let regular = Panels()
        static let large = Panels(maneuver: 124, row: 88, queue: 76, bar: 92)
    }
    private let screens = [Screen(name: "SE", height: 667, safeTop: 20, safeBottom: 0),
                           Screen(name: "Pro Max", height: 956, safeTop: 62, safeBottom: 34)]
    private let cursorHalf = CursorStyle.largestHalfHeight

    /// Кромки в точках окна, как их мерит экран: верхняя стопка + 8, верх
    /// панели поездки − 8 (applyBottomEdge). Манёвр и строка скорости — одна
    /// карточка без зазора; строка очереди — через 8.
    private func edges(_ screen: Screen, _ p: Panels, maneuver: Bool = true,
                       queue: Bool = false) -> (top: Double, bottom: Double) {
        let top = screen.safeTop + 4 + (maneuver ? p.maneuver : 0) + p.row + (queue ? 8 + p.queue : 0) + 8
        let barTop = screen.height - screen.safeBottom - 8 - p.bar
        return (top, barTop - 8)
    }

    private func carY(_ screen: Screen, top: Double, bottom: Double) -> Double {
        let clearBottom = (screen.height - bottom) / screen.height
        return TripScreenLayout.phoneMeY(viewHeight: screen.height, clearTop: top / screen.height,
                                         clearBottom: clearBottom, cursorHalf: cursorHalf) * screen.height
    }

    /// Машина прямо над панелью поездки и ни на одной панели: с маршрутом и
    /// без, со строкой очереди и без, обычным и крупным шрифтом, на SE и Pro
    /// Max; колонке хватает места на все обязательные кнопки.
    func testCarSitsRightAboveTheTripBarAndNothingOverlaps() {
        for screen in screens {
            for (panels, label) in [(Panels.regular, "обычный"), (Panels.large, "крупный")] {
                for (maneuver, queue) in [(true, false), (false, false), (true, true), (false, true)] {
                    let e = edges(screen, panels, maneuver: maneuver, queue: queue)
                    let y = carY(screen, top: e.top, bottom: e.bottom)
                    let tag = "\(screen.name), \(label), манёвр \(maneuver), очередь \(queue)"
                    XCTAssertEqual(y + cursorHalf + AppConfig.phoneCarGapPoints, e.bottom, accuracy: 0.5,
                                   "\(tag): низ значка — над панелью поездки")
                    XCTAssertGreaterThanOrEqual(y - cursorHalf, e.top, "\(tag): машина не под верхними панелями")
                    XCTAssertGreaterThan(y / screen.height, 0.7, "\(tag): машина внизу")
                    let slots = TripScreenLayout.columnSlots(room: TripScreenLayout.columnRoom(
                        top: CGFloat(e.top), bottom: CGFloat(e.bottom))) ?? 0
                    XCTAssertGreaterThanOrEqual(slots, AppConfig.mapColumnFixedButtons, tag)
                }
            }
        }
    }

    /// Ревью 10.12: карточка камеры над панелью в навигации поднимает нижнюю
    /// кромку выше 0,35 высоты (SE). Кромка для машины — необрезанная доля
    /// (`MapViewport.Insets.bottom`): машина над карточкой, а не под ней; в
    /// тесном кадре — середина просвета, но не на карточке.
    func testCameraCardAboveTheBarKeepsTheCarAboveTheCard() {
        let card = 200.0
        for screen in [screens[0], Screen(name: "6,1", height: 844, safeTop: 47, safeBottom: 34)] {
            for panels in [Panels.regular, Panels.large] {
                let e = edges(screen, panels)
                let cardTop = e.bottom - card - 10
                let insets = MapViewport.Insets(top: e.top / screen.height,
                                                bottom: (screen.height - cardTop) / screen.height)
                let y = TripScreenLayout.phoneMeY(viewHeight: screen.height, clearTop: insets.top,
                                                  clearBottom: insets.bottom, cursorHalf: cursorHalf) * screen.height
                XCTAssertLessThanOrEqual(y + cursorHalf, cardTop + 0.5, "\(screen.name): машина не под карточкой")
                XCTAssertGreaterThanOrEqual(y, e.top, "\(screen.name): и не под верхними панелями")
                let capped = TripScreenLayout.phoneMeY(viewHeight: screen.height, clearTop: insets.top,
                                                       clearBottom: insets.safeBottom, cursorHalf: cursorHalf)
                if insets.bottom > insets.safeBottom {
                    XCTAssertGreaterThan(capped * screen.height + cursorHalf, cardTop, "обрезанная кромка — под карточкой")
                }
            }
        }
    }

    /// Панели сошлись (вопрос на ходу, крупный шрифт, SE) — машина не уходит
    /// под верхнюю стопку: середина просвета.
    func testCrowdedScreenKeepsTheCarBetweenThePanels() {
        let y = TripScreenLayout.phoneMeY(viewHeight: 600, clearTop: 0.45, clearBottom: 0.45, cursorHalf: 30)
        XCTAssertEqual(y, 0.5, accuracy: 1e-9)
        XCTAssertEqual(TripScreenLayout.phoneMeY(viewHeight: 0, clearTop: 0, clearBottom: 0, cursorHalf: 30),
                       AppConfig.mapMeY)
    }

    /// До/после 10.12 — метры дороги впереди на одной ступени (город z17 в
    /// 3D и плоский z16,5): до — «я» на 0,78 видимой части между верхней
    /// стопкой и стопкой «скорость, Видят, панель»; после — над панелью.
    func testLowCarSeesMoreRoadAhead() {
        for screen in screens {
            let p = Panels.regular
            // До: сверху манёвр (+ чип камеры на подходе), снизу «Видят» и панель без улицы.
            let oldTop = screen.safeTop + 6 + p.maneuver + 10 + 42 + 8
            let oldBottom = screen.height - screen.safeBottom - 8 - p.bar - 10 - 44 - 8
            let oldInsets = MapViewport.Insets(top: oldTop / screen.height,
                                               bottom: (screen.height - oldBottom) / screen.height)
            let e = edges(screen, p)
            let newY = carY(screen, top: e.top, bottom: e.bottom) / screen.height
            for (zoom, pitch) in [(17.0, AppConfig.driveFollowPitchDegrees), (16.5, 0.0)] {
                let before = DriveCamera.visibleAhead(zoom: zoom, pitchDegrees: pitch, viewHeight: screen.height,
                                                      carY: oldInsets.meY, latitude: 41.31, clearTop: oldInsets.safeTop)
                let after = DriveCamera.visibleAhead(zoom: zoom, pitchDegrees: pitch, viewHeight: screen.height,
                                                     carY: newY, latitude: 41.31, clearTop: e.top / screen.height)
                print("ДО/ПОСЛЕ \(screen.name) z\(zoom) \(Int(pitch))°: машина \(Int((oldInsets.meY * 100).rounded()))% → \(Int((newY * 100).rounded()))%, впереди \(Int(before)) → \(Int(after)) м")
                XCTAssertGreaterThan(after, before, "\(screen.name) z\(zoom)")
            }
        }
    }
}
