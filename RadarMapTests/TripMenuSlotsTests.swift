//
//  TripMenuSlotsTests.swift
//  RadarMapTests
//
//  Меню «…» (docs/design_language.md, 4.4): в покое — только то, чего нет на
//  экране, неприменимое скрыто, а не бледное; в поездке третий ряд — стоя.
//

import XCTest
@testable import RadarMap

final class TripMenuSlotsTests: XCTestCase {

    private typealias Slots = TripMenuSlots

    // MARK: - Покой

    /// Покой при автостарте: Слои, Мои места, Добавить камеру, запасной
    /// старт с подписью, Настройки — и ничего из дока, поиска или карты.
    func testIdleShowsOnlyWhatIsNotOnScreen() {
        let tiles = Slots.tiles(.init(dock: .init(tripStartsItself: true), canStartTrip: true))
        XCTAssertEqual(tiles.map(\.action), [.layers, .myPlaces, .addCamera, .startTrip, .settings])
        XCTAssertEqual(tiles.first { $0.action == .myPlaces }?.note, .places)
        XCTAssertEqual(tiles.first { $0.action == .startTrip }?.note, .startsItself)
        XCTAssertTrue(tiles.allSatisfy(\.enabled), "в покое бледных строк нет")
        for gone: Slots.Action in [.stats, .search, .shareArrival, .alongRoute, .routeCameras] {
            XCTAssertFalse(tiles.contains { $0.action == gone }, "\(gone) — уже на экране или без смысла в покое")
        }
    }

    /// Ручной старт: «Начать поездку» — кнопкой дока, в «Ещё» второй нет (дубль 6).
    /// Кнопки в доке нет (карточка «Поездка сохранена») — строка возвращается.
    func testStartTripLivesInOnePlace() {
        let manual = Slots.tiles(.init(dock: .init(startButton: true), canStartTrip: true))
        XCTAssertFalse(manual.contains { $0.action == .startTrip })
        let noButton = Slots.tiles(.init(dock: .init(startButton: false, tripStartsItself: false), canStartTrip: true))
        let start = noButton.first { $0.action == .startTrip }
        XCTAssertNotNil(start)
        XCTAssertNil(start?.note, "ручной старт — без «обычно начинается сама»")
        XCTAssertFalse(Slots.tiles(.init(dock: .init(tripStartsItself: true), canStartTrip: false))
            .contains { $0.action == .startTrip }, "поездка уже идёт")
    }

    /// «Еду домой» в покое не действует (ждёт поездку) — строки нет, даже
    /// если флаг пришёл.
    func testIdleHasNoGoingHome() {
        let tiles = Slots.tiles(.init(dock: .init(startButton: true), offersGoingHome: true))
        XCTAssertEqual(tiles.map(\.action), [.layers, .myPlaces, .addCamera, .settings])
    }

    /// Подсказка «Похоже, вы едете» с кнопкой старта на экране — строки
    /// старта в «Ещё» нет: один вход в старт.
    func testDrivingHintTakesTheStart() {
        let hint = Slots.tiles(.init(dock: .init(tripStartsItself: true, drivingHint: true), canStartTrip: true))
        XCTAssertFalse(hint.contains { $0.action == .startTrip })
        let calm = Slots.tiles(.init(dock: .init(tripStartsItself: true, drivingHint: false), canStartTrip: true))
        XCTAssertTrue(calm.contains { $0.action == .startTrip })
    }

    /// Покою не важны скорость и третий ряд: строки те же на ходу пассажиром.
    func testIdleIgnoresParked() {
        let still = Slots.tiles(.init(dock: .init(), parked: true, canStartTrip: true))
        let moving = Slots.tiles(.init(dock: .init(), parked: false, canStartTrip: true))
        XCTAssertEqual(still, moving)
    }

    // MARK: - Поездка

    /// На ходу без маршрута — ни «По пути», ни камер, ни мёртвого «Поделиться»:
    /// неприменимое скрыто (дубли 5, 7, 8).
    func testTripWithoutRouteHidesRouteRows() {
        let tiles = Slots.tiles(.init())
        XCTAssertEqual(tiles.map(\.slot), [.layers, .search, .myPlaces])
        XCTAssertEqual(Slots.tiles(.init(offersGoingHome: true)).last?.action, .goingHome)
    }

    /// С маршрутом — «По пути», «Камеры на маршруте», «Поделиться прибытием».
    func testTripWithRouteRows() {
        let tiles = Slots.tiles(.init(hasRoute: true, canShareArrival: true))
        XCTAssertEqual(tiles.map(\.action), [.layers, .search, .myPlaces, .alongRoute, .routeCameras, .shareArrival])
    }

    /// Стоим — третий ряд снизу, верхние строки не сдвигаются.
    func testParkedAddsThirdRowBelow() {
        let moving = Slots.tiles(.init(hasRoute: true))
        let parked = Slots.tiles(.init(hasRoute: true, parked: true))
        XCTAssertEqual(Array(parked.prefix(moving.count)), moving)
        XCTAssertEqual(parked.suffix(3).map(\.action), [.stats, .addCamera, .settings])
    }

    /// Строка «Куда едем?» панели поездки на экране — поиск уступает место
    /// «Настройкам», «Мои места» — «Итогам»; второго входа нет.
    func testTripRowMovesSearchAndPlaces() {
        let tiles = Slots.tiles(.init(parked: true, searchOnScreen: true, placesOnScreen: true))
        XCTAssertEqual(tiles[1].action, .settings)
        XCTAssertEqual(tiles[2].action, .stats)
        XCTAssertEqual(tiles.filter { $0.action == .settings }.count, 1)
        XCTAssertEqual(tiles.filter { $0.action == .stats }.count, 1)
    }

    /// Меню открыто — строки не переставляются: тронулись (третий ряд ушёл
    /// бы), строка «Куда едем?» пропала (поиск и места вернулись бы).
    func testOpenMenuKeepsItsTilesInPlace() {
        let atOpen = Slots.Situation(parked: true, searchOnScreen: true, placesOnScreen: true)
        let opened = Slots.Opened(parked: true, row: true)
        let moved = Slots.Situation(parked: false, searchOnScreen: false, placesOnScreen: false)
        XCTAssertNotEqual(Slots.tiles(moved), Slots.tiles(atOpen), "без снимка строки переставились бы")
        XCTAssertEqual(Slots.tiles(Slots.situation(moved, opened: opened, speedKmh: 10)),
                       Slots.tiles(atOpen), "тронулись до 10 км/ч — строки на местах")
        // Остальное — живое: маршрут построили при открытом меню.
        var routed = moved
        routed.hasRoute = true
        XCTAssertTrue(Slots.situation(routed, opened: opened, speedKmh: 10).hasRoute)
        XCTAssertEqual(Slots.situation(moved, opened: nil, speedKmh: 10), moved)
    }

    /// Поехали быстрее 20 км/ч при открытом меню — третий ряд гаснет.
    func testOpenMenuDropsTheThirdRowOnTheMove() {
        let opened = Slots.Opened(parked: true, row: true)
        let fast = Slots.situation(.init(parked: false), opened: opened, speedKmh: AppConfig.speakSpeedThresholdKmh)
        XCTAssertFalse(fast.parked)
        XCTAssertFalse(Slots.tiles(fast).contains { $0.action == .addCamera })
        XCTAssertTrue(fast.placesOnScreen, "расстановка строки — по снимку")
    }

    /// Док — живой: построили маршрут при открытом меню, дока нет — меню поездки.
    func testDockIsLive() {
        let opened = Slots.Opened(parked: true, row: false)
        let idle = Slots.situation(.init(dock: .init()), opened: opened, speedKmh: 0)
        XCTAssertNotNil(idle.dock)
        XCTAssertFalse(idle.searchOnScreen, "поиск в доке — не повод менять строки поездки")
        let routed = Slots.situation(.init(hasRoute: true), opened: opened, speedKmh: 0)
        XCTAssertTrue(Slots.tiles(routed).contains { $0.action == .search })
    }

    /// «Поделиться» с маршрутом: прибытием; без сервера — бледная с причиной.
    func testShareWithRoute() {
        let arrival = Slots.tiles(.init(hasRoute: true, canShareArrival: true)).last
        XCTAssertEqual(arrival?.action, .shareArrival)
        XCTAssertNil(arrival?.note)

        let noServer = Slots.tiles(.init(hasRoute: true, canShareArrival: false)).last
        XCTAssertEqual(noServer?.action, .shareArrival)
        XCTAssertEqual(noServer?.enabled, false)
        XCTAssertEqual(noServer?.note, .unavailable)

        let live = Slots.tiles(.init(hasRoute: true, isSharingArrival: true)).last
        XCTAssertEqual(live?.action, .stopSharing)
    }

    /// С маршрутом и уместным «Еду домой» — выбор из двух, ни один не теряется.
    func testShareChoiceKeepsGoingHomeWithRoute() {
        let both = Slots.tiles(.init(hasRoute: true, canShareArrival: true, offersGoingHome: true)).last
        XCTAssertEqual(both?.action, .shareChoice(arrivalEnabled: true, sharing: false))
        let noServer = Slots.tiles(.init(hasRoute: true, offersGoingHome: true)).last
        XCTAssertEqual(noServer?.action, .shareChoice(arrivalEnabled: false, sharing: false))
        let live = Slots.tiles(.init(hasRoute: true, isSharingArrival: true, offersGoingHome: true)).last
        XCTAssertEqual(live?.action, .shareChoice(arrivalEnabled: true, sharing: true))
    }

    /// Видят близкие — пауза вместо «Еду домой»; с маршрутом — в выборе.
    func testFamilyPauseLivesInTheShareRow() {
        XCTAssertEqual(Slots.tiles(.init(offersGoingHome: true, familyWatching: true)).last?.action, .pauseFamily)
        XCTAssertEqual(Slots.tiles(.init(familyWatching: true)).last?.action, .pauseFamily,
                       "видят по «каждой поездке» — пауза и без «Еду домой»")
        XCTAssertEqual(Slots.tiles(.init(hasRoute: true, canShareArrival: true, familyWatching: true)).last?.action,
                       .shareChoice(arrivalEnabled: true, sharing: false, watching: true))
    }

    /// Третий ряд не мигает у 20 км/ч: встаёт ниже 15, уходит от 20.
    func testParkedRowHysteresis() {
        XCTAssertFalse(Slots.parked(speedKmh: 17, wasParked: false, enter: 15, leave: 20))
        XCTAssertTrue(Slots.parked(speedKmh: 14, wasParked: false, enter: 15, leave: 20))
        XCTAssertTrue(Slots.parked(speedKmh: 19, wasParked: true, enter: 15, leave: 20))
        XCTAssertFalse(Slots.parked(speedKmh: 21, wasParked: true, enter: 15, leave: 20))
    }

    /// Вне покоя без поездки (выбран маршрут) старт — стоя, в третьем ряду;
    /// в поездке его нет.
    func testStartTripOutsideIdle() {
        let choosing = Slots.tiles(.init(hasRoute: true, parked: true, canStartTrip: true))
        XCTAssertEqual(choosing.filter { $0.action == .startTrip }.count, 1)
        XCTAssertFalse(Slots.tiles(.init(hasRoute: true, parked: true)).contains { $0.action == .startTrip })
        XCTAssertFalse(Slots.tiles(.init(canStartTrip: true)).contains { $0.action == .startTrip },
                       "на ходу — «Похоже, вы едете»")
    }
}
