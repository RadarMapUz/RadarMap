//
//  TripMenuSlotsTests.swift
//  RadarMapTests
//
//  Меню «…» плитками (этап 45): места постоянные, неприменимое бледнеет,
//  а не исчезает, третий ряд — только на стоянке.
//

import XCTest
@testable import RadarMap

final class TripMenuSlotsTests: XCTestCase {

    private typealias Slots = TripMenuSlots

    /// На ходу — шесть плиток в одном и том же порядке при любом состоянии.
    func testSixFixedSlotsOnTheMove() {
        let situations = [Slots.Situation(),
                          Slots.Situation(hasRoute: true, canShareArrival: true),
                          Slots.Situation(hasRoute: true, isSharingArrival: true),
                          Slots.Situation(offersGoingHome: true)]
        for situation in situations {
            XCTAssertEqual(Slots.tiles(situation).map(\.slot),
                           [.layers, .search, .myPlaces, .along, .cameras, .share], "\(situation)")
        }
    }

    /// Стоим — третий ряд снизу, первые два не сдвигаются.
    func testParkedAddsThirdRowBelow() {
        let moving = Slots.tiles(Slots.Situation(hasRoute: true))
        let parked = Slots.tiles(Slots.Situation(hasRoute: true, parked: true))
        XCTAssertEqual(parked.count, 9)
        XCTAssertEqual(Array(parked.prefix(6)), moving)
        XCTAssertEqual(parked.suffix(3).map(\.action), [.stats, .addCamera, .settings])
    }

    /// Поиск уже в доке — первая плитка «Настройки», и в третьем ряду их нет.
    func testSettingsReplaceSearchWhenDockIsOnScreen() {
        let idle = Slots.tiles(Slots.Situation(parked: true, searchOnScreen: true))
        XCTAssertEqual(idle.first?.action, .layers)
        XCTAssertEqual(idle[1].slot, .search)
        XCTAssertEqual(idle[1].action, .settings)
        XCTAssertEqual(idle.map(\.action).filter { $0 == .settings }.count, 1)
        XCTAssertEqual(idle.suffix(2).map(\.action), [.stats, .addCamera])
        XCTAssertFalse(idle.contains { $0.action == .search })

        let moving = Slots.tiles(Slots.Situation(searchOnScreen: true))
        XCTAssertEqual(moving.map(\.slot), [.layers, .search, .myPlaces, .along, .cameras, .share])
        XCTAssertEqual(moving[1].action, .settings)

        // В поездке дока нет — поиск остаётся на своём месте.
        XCTAssertEqual(Slots.tiles(Slots.Situation(hasRoute: true))[1].action, .search)
    }

    /// Третий ряд «…» уже есть (ниже 15 км/ч), а строки «Куда едем?» ещё
    /// нет — она ждёт «стоим» кадра: поиск и «Мои места» остаются плитками,
    /// «Итоги» — в третьем ряду.
    func testParkedMenuWithoutTheRowKeepsSearchAndPlaces() {
        let tiles = Slots.tiles(Slots.Situation(parked: true, searchOnScreen: false, placesOnScreen: false))
        XCTAssertEqual(tiles[1].action, .search)
        XCTAssertEqual(tiles[2].action, .myPlaces)
        XCTAssertEqual(tiles.suffix(3).map(\.action), [.stats, .addCamera, .settings])
    }

    /// Меню открыто — плитки не переставляются: тронулись (третий ряд ушёл
    /// бы), строка «Куда едем?» пропала (поиск и места вернулись бы).
    func testOpenMenuKeepsItsTilesInPlace() {
        let atOpen = Slots.Situation(parked: true, searchOnScreen: true, placesOnScreen: true)
        let opened = Slots.Opened(parked: true, row: true)
        let moved = Slots.Situation(parked: false, searchOnScreen: false, placesOnScreen: false)
        XCTAssertNotEqual(Slots.tiles(moved), Slots.tiles(atOpen), "без снимка плитки переставились бы")
        XCTAssertEqual(Slots.tiles(Slots.situation(moved, dockSearch: false, opened: opened, speedKmh: 10)),
                       Slots.tiles(atOpen), "тронулись до 10 км/ч — плитки на местах")
        // Остальное — живое: маршрут построили при открытом меню.
        var routed = moved
        routed.hasRoute = true
        XCTAssertTrue(Slots.situation(routed, dockSearch: false, opened: opened, speedKmh: 10).hasRoute)
        XCTAssertEqual(Slots.situation(moved, dockSearch: false, opened: nil, speedKmh: 10), moved)
    }

    /// Поехали быстрее 20 км/ч при открытом меню — третий ряд гаснет
    /// («Итоги» и «Настройки» на ходу не показываем).
    func testOpenMenuDropsTheThirdRowOnTheMove() {
        let opened = Slots.Opened(parked: true, row: true)
        let live = Slots.Situation(parked: false)
        let fast = Slots.situation(live, dockSearch: false, opened: opened, speedKmh: AppConfig.speakSpeedThresholdKmh)
        XCTAssertFalse(fast.parked)
        XCTAssertFalse(Slots.tiles(fast).contains { $0.action == .addCamera })
        XCTAssertTrue(fast.placesOnScreen, "расстановка строки — по снимку")
    }

    /// Поиск в снимке — только от строки «Куда едем?»; док — живой.
    func testOpenMenuTakesSearchOnlyFromTheRow() {
        let noRow = Slots.Opened(parked: true, row: false)
        let live = Slots.Situation(parked: true, searchOnScreen: true)   // поиск — от дока
        XCTAssertTrue(Slots.situation(live, dockSearch: true, opened: noRow, speedKmh: 0).searchOnScreen)
        XCTAssertFalse(Slots.situation(live, dockSearch: false, opened: noRow, speedKmh: 0).searchOnScreen,
                       "док ушёл (построили маршрут) — поиск снова плиткой")
        XCTAssertFalse(Slots.situation(live, dockSearch: false, opened: noRow, speedKmh: 0).placesOnScreen)
    }

    /// Без маршрута «По пути» — заправки рядом, «Камеры впереди» — ближайшие.
    func testRouteDependentActions() {
        let route = Slots.tiles(Slots.Situation(hasRoute: true))
        XCTAssertEqual(route[3].action, .alongRoute)
        XCTAssertEqual(route[4].action, .routeCameras)
        let free = Slots.tiles(Slots.Situation())
        XCTAssertEqual(free[3].action, .nearbyStops)
        XCTAssertEqual(free[4].action, .nearbyCameras)
        XCTAssertTrue(free.allSatisfy { $0.slot == .share || $0.enabled })
    }

    /// «Поделиться»: прибытием с маршрутом, «Еду домой» без него, иначе
    /// бледная — но на своём месте.
    func testShareTileNeverDisappears() {
        let pale = Slots.tiles(Slots.Situation())[5]
        XCTAssertEqual(pale.slot, .share)
        XCTAssertFalse(pale.enabled)
        XCTAssertEqual(pale.hint, .needsRoute, "бледная — с причиной, а не молча")

        let home = Slots.tiles(Slots.Situation(offersGoingHome: true))[5]
        XCTAssertEqual(home.action, .goingHome)
        XCTAssertTrue(home.enabled)

        let arrival = Slots.tiles(Slots.Situation(hasRoute: true, canShareArrival: true))[5]
        XCTAssertEqual(arrival.action, .shareArrival)
        XCTAssertTrue(arrival.enabled)

        let noServer = Slots.tiles(Slots.Situation(hasRoute: true, canShareArrival: false))[5]
        XCTAssertEqual(noServer.action, .shareArrival)
        XCTAssertFalse(noServer.enabled)
        XCTAssertEqual(noServer.hint, .unavailable)
        XCTAssertNil(arrival.hint)

        let live = Slots.tiles(Slots.Situation(hasRoute: true, isSharingArrival: true))[5]
        XCTAssertEqual(live.action, .stopSharing)
        XCTAssertTrue(live.enabled)
    }

    /// С маршрутом и уместным «Еду домой» — выбор из двух: прежнее меню
    /// давало оба пункта, и ни один не теряется.
    func testShareChoiceKeepsGoingHomeWithRoute() {
        let both = Slots.tiles(Slots.Situation(hasRoute: true, canShareArrival: true, offersGoingHome: true))[5]
        XCTAssertEqual(both.action, .shareChoice(arrivalEnabled: true, sharing: false))
        XCTAssertTrue(both.enabled)
        let noServer = Slots.tiles(Slots.Situation(hasRoute: true, offersGoingHome: true))[5]
        XCTAssertEqual(noServer.action, .shareChoice(arrivalEnabled: false, sharing: false))
        let live = Slots.tiles(Slots.Situation(hasRoute: true, isSharingArrival: true, offersGoingHome: true))[5]
        XCTAssertEqual(live.action, .shareChoice(arrivalEnabled: true, sharing: true))
    }

    /// Капсулы «Видят: Мама» с паузой над панелью нет (10.12): пауза — строкой
    /// «Поделиться». Видят — пауза вместо «Еду домой»; с маршрутом — в выборе.
    func testFamilyPauseLivesInTheShareRow() {
        let alone = Slots.tiles(Slots.Situation(offersGoingHome: true, familyWatching: true))[5]
        XCTAssertEqual(alone.action, .pauseFamily)
        XCTAssertTrue(alone.enabled)
        let noHome = Slots.tiles(Slots.Situation(familyWatching: true))[5]
        XCTAssertEqual(noHome.action, .pauseFamily, "видят по «каждой поездке» — пауза и без «Еду домой»")
        let route = Slots.tiles(Slots.Situation(hasRoute: true, canShareArrival: true, familyWatching: true))[5]
        XCTAssertEqual(route.action, .shareChoice(arrivalEnabled: true, sharing: false, watching: true))
        XCTAssertEqual(Slots.tiles(Slots.Situation(hasRoute: true, canShareArrival: true))[5].action, .shareArrival,
                       "никто не видит — как было")
    }

    /// Третий ряд не мигает у 20 км/ч: встаёт ниже 15, уходит от 20.
    func testParkedRowHysteresis() {
        XCTAssertFalse(Slots.parked(speedKmh: 17, wasParked: false, enter: 15, leave: 20))
        XCTAssertTrue(Slots.parked(speedKmh: 14, wasParked: false, enter: 15, leave: 20))
        XCTAssertTrue(Slots.parked(speedKmh: 19, wasParked: true, enter: 15, leave: 20))
        XCTAssertFalse(Slots.parked(speedKmh: 21, wasParked: true, enter: 15, leave: 20))
    }

    /// Запасной старт: строка «Начать поездку» в покое (любой режим старта),
    /// в поездке её нет; первые шесть строк не сдвигаются.
    func testStartTripRowOnlyWithoutTrip() {
        let idle = Slots.tiles(Slots.Situation(parked: true, searchOnScreen: true, canStartTrip: true))
        XCTAssertEqual(idle.filter { $0.action == .startTrip }.count, 1)
        XCTAssertEqual(idle[6].action, .startTrip)
        XCTAssertEqual(Array(idle.prefix(6)), Array(Slots.tiles(Slots.Situation(parked: true, searchOnScreen: true)).prefix(6)))
        let trip = Slots.tiles(Slots.Situation(hasRoute: true, parked: true, canStartTrip: false))
        XCTAssertFalse(trip.contains { $0.action == .startTrip })
        let movingIdle = Slots.tiles(Slots.Situation(canStartTrip: true))
        XCTAssertFalse(movingIdle.contains { $0.action == .startTrip }, "на ходу — «Похоже, вы едете»")
    }
}
