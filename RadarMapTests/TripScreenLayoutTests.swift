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

    /// Верх в навигации — только манёвр; скорость уходит вниз влево.
    func testSpeedPlacement() {
        XCTAssertEqual(MapMode.idle.speedPlacement, .top)
        XCTAssertEqual(MapMode.driving.speedPlacement, .top)
        XCTAssertEqual(MapMode.navigating.speedPlacement, .bottomLeading)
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

    /// В поездке компас — единственная необязательная кнопка.
    func testTripCompassNeedsItsOwnSlot() {
        let compass: [(TripScreenLayout.ColumnExtra, Int)] = [(.compass, 1)]
        XCTAssertEqual(TripScreenLayout.columnExtras(slots: TripScreenLayout.columnSlots(room: 220),
                                                     fixed: 3, candidates: compass), [.compass])
        XCTAssertTrue(TripScreenLayout.columnExtras(slots: TripScreenLayout.columnSlots(room: 200),
                                                    fixed: 3, candidates: compass).isEmpty)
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

    // MARK: - Чип камеры

    func testCameraChipOnlyOnApproach() {
        XCTAssertFalse(TripScreenLayout.showsCameraChip(distance: 2_400, isAlerting: false,
                                                        isSignalStale: false))
        XCTAssertTrue(TripScreenLayout.showsCameraChip(distance: 600, isAlerting: false,
                                                       isSignalStale: false))
        XCTAssertTrue(TripScreenLayout.showsCameraChip(distance: 240, isAlerting: false,
                                                       isSignalStale: false))
        XCTAssertFalse(TripScreenLayout.showsCameraChip(distance: nil, isAlerting: false,
                                                        isSignalStale: false))
    }

    /// Камера уже говорит (трасса: радиус шире 600 м) — чип обязан быть.
    func testAlertAndLostSignalAlwaysShowTheChip() {
        XCTAssertTrue(TripScreenLayout.showsCameraChip(distance: 800, isAlerting: true,
                                                       isSignalStale: false))
        XCTAssertTrue(TripScreenLayout.showsCameraChip(distance: nil, isAlerting: false,
                                                       isSignalStale: true))
    }

    /// Панель оповещения уже показывает дистанцию крупно — чип её не повторяет;
    /// закрыли панель или пропал сигнал — чип на месте.
    func testChipYieldsToTheAlertPanel() {
        XCTAssertTrue(TripScreenLayout.hidesCameraChipUnderAlert(isAlertPanelShown: true,
                                                                 isSignalStale: false))
        XCTAssertFalse(TripScreenLayout.hidesCameraChipUnderAlert(isAlertPanelShown: false,
                                                                  isSignalStale: false),
                       "панель закрыта «Скрыть» — оповещение идёт, чип виден")
        XCTAssertFalse(TripScreenLayout.hidesCameraChipUnderAlert(isAlertPanelShown: true,
                                                                  isSignalStale: true),
                       "«нет GPS» говорит только чип")
        XCTAssertFalse(TripScreenLayout.hidesCameraChipUnderAlert(isAlertPanelShown: false,
                                                                  isSignalStale: true))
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

    // MARK: - «Куда едем?» в поездке (09.12)

    /// Сели в машину, поездка началась сама — поиск и «Домой» в одно касание.
    func testTripWithoutRouteParkedOffersWhereTo() {
        XCTAssertTrue(TripScreenLayout.showsTripDestinations(mode: .driving, standing: true, promptShown: false))
    }

    /// На ходу панель не растёт (поиск — в «…»), с маршрутом цель уже есть,
    /// вне поездки — свой док, вопрос на ходу занимает панель целиком.
    func testWhereToStaysOutOfTheWayOtherwise() {
        XCTAssertFalse(TripScreenLayout.showsTripDestinations(mode: .driving, standing: false, promptShown: false))
        XCTAssertFalse(TripScreenLayout.showsTripDestinations(mode: .navigating, standing: true, promptShown: false))
        XCTAssertFalse(TripScreenLayout.showsTripDestinations(mode: .idle, standing: true, promptShown: false))
        XCTAssertFalse(TripScreenLayout.showsTripDestinations(mode: .driving, standing: true, promptShown: true))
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

    /// Кадр вычитает строку, только пока она видна, а кадр уже не заморожен.
    func testFrameClearsTheRowOnlyWhileMoving() {
        let base = 0.2, row = 60.0, height = 600.0
        XCTAssertEqual(TripScreenLayout.frameClearBottom(base: base, rowHeight: row, viewHeight: height,
                                                         rowShown: true, frameParked: true), base,
                       "замер — стрелка не прыгает на светофоре")
        XCTAssertEqual(TripScreenLayout.frameClearBottom(base: base, rowHeight: row, viewHeight: height,
                                                         rowShown: true, frameParked: false), 0.3, accuracy: 1e-9)
        XCTAssertEqual(TripScreenLayout.frameClearBottom(base: base, rowHeight: row, viewHeight: height,
                                                         rowShown: false, frameParked: false), base)
    }

    /// Строка на экране — плитка поиска в «…» становится «Настройками», и
    /// второй «Настройки» в нижнем ряду нет: одно действие — одно место.
    func testMenuDoesNotRepeatTheSearchRow() {
        let tiles = TripMenuSlots.tiles(.init(parked: true, searchOnScreen: true, placesOnScreen: true))
        XCTAssertFalse(tiles.contains { $0.action == .search })
        XCTAssertFalse(tiles.contains { $0.action == .myPlaces }, "«Мои места» уже в строке")
        XCTAssertEqual(tiles.filter { $0.action == .settings }.count, 1)
        XCTAssertEqual(tiles.filter { $0.action == .stats }.count, 1, "«Итоги» встали на её место, второй нет")
        XCTAssertEqual(tiles[2].action, .stats, "строки ниже не съезжают")
        // На ходу строки нет — поиск в «…» на своём месте.
        XCTAssertTrue(TripMenuSlots.tiles(.init()).contains { $0.action == .search })
    }

    /// SE, поездка без маршрута, карту повернули рукой: строка «Куда едем?»
    /// на экране — компас уходит, а не ложится на ★ строки; строки нет — встаёт.
    func testTripRowTakesTheColumnRoomOnSE() {
        let compass: [(TripScreenLayout.ColumnExtra, Int)] = [(.compass, 1)]
        // Верх под HUD и чипом камеры, низ — над панелью поездки (SE, 667 pt).
        let top: CGFloat = 230, bottom: CGFloat = 470, row: CGFloat = 52
        let withoutRow = TripScreenLayout.columnRoom(top: top, bottom: bottom, tripRow: 0)
        let withRow = TripScreenLayout.columnRoom(top: top, bottom: bottom, tripRow: row)
        XCTAssertEqual(withoutRow, 240)
        XCTAssertEqual(withRow, 188)
        XCTAssertEqual(TripScreenLayout.columnExtras(slots: TripScreenLayout.columnSlots(room: withoutRow),
                                                     fixed: 3, candidates: compass), [.compass])
        XCTAssertTrue(TripScreenLayout.columnExtras(slots: TripScreenLayout.columnSlots(room: withRow),
                                                    fixed: 3, candidates: compass).isEmpty)
    }

    func testColumnRoomUnmeasuredUntilBothEdges() {
        XCTAssertNil(TripScreenLayout.columnRoom(top: 0, bottom: 470, tripRow: 52))
        XCTAssertNil(TripScreenLayout.columnRoom(top: 230, bottom: 0, tripRow: 0))
    }
}
