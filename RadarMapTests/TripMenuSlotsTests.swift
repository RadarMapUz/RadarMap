//
//  TripMenuSlotsTests.swift
//  RadarMapTests
//
//  Меню «…» (docs/design_language.md, 4.4): в покое — только то, чего нет на
//  экране, неприменимое скрыто, а не бледное; в поездке — свой набор, строка
//  не меняет смысл по ситуации.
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
        XCTAssertEqual(tiles.map(\.action), [.layers, .myPlaces, .addCamera, .startTrip, .soundToggles, .settings])
        XCTAssertEqual(tiles.first { $0.action == .myPlaces }?.note, .places)
        XCTAssertEqual(tiles.first { $0.action == .startTrip }?.note, .startsItself)
        XCTAssertTrue(tiles.allSatisfy(\.enabled), "в покое бледных строк нет")
        for gone: Slots.Action in [.shareArrival, .alongRoute, .routeOverview, .passenger] {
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
        XCTAssertEqual(tiles.map(\.action), [.layers, .myPlaces, .addCamera, .soundToggles, .settings])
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

    /// Поездка без маршрута — звук и «Я пассажир»; без «По пути», «Весь
    /// маршрут» и мёртвого «Поделиться» (дубли 5, 7, 8). Ни поиска, ни мест.
    func testTripWithoutRouteHidesRouteRows() {
        XCTAssertEqual(Slots.tiles(.init()).map(\.action), [.soundToggles, .passenger])
        XCTAssertEqual(Slots.tiles(.init(offersGoingHome: true)).map(\.action),
                       [.goingHome, .soundToggles, .passenger])
        let parked = Slots.tiles(.init(parked: true))
        XCTAssertEqual(parked.map(\.action), [.soundToggles, .settings, .passenger])
        XCTAssertEqual(parked.last?.note, .notSaved)
    }

    /// С маршрутом — По пути, Поделиться прибытием, Весь маршрут, Звук и
    /// сигнал, Я пассажир (4.4).
    func testTripWithRouteRows() {
        let tiles = Slots.tiles(.init(hasRoute: true, canShareArrival: true))
        XCTAssertEqual(tiles.map(\.action), [.alongRoute, .shareArrival, .routeOverview, .soundToggles, .passenger])
    }

    /// «Я пассажир» — всегда последней строкой: единственный вход пассажира в
    /// едущей машине. На ходу — двумя касаниями, стоя — одним; «Настройки» —
    /// только стоя, над ним.
    func testPassengerIsLastAndTwoStepOnTheMove() {
        let moving = Slots.tiles(.init(hasRoute: true))
        let parked = Slots.tiles(.init(hasRoute: true, parked: true))
        XCTAssertEqual(moving.last?.action, .passenger)
        XCTAssertEqual(moving.last?.twoStep, true)
        XCTAssertFalse(moving.contains { $0.action == .settings })
        XCTAssertEqual(parked.suffix(2).map(\.action), [.settings, .passenger])
        XCTAssertEqual(parked.last?.twoStep, false)
        XCTAssertEqual(Array(parked.prefix(moving.count - 1)), Array(moving.dropLast()), "верхние строки на местах")
    }

    /// Двухшаговое «Я пассажир»: первое касание спрашивает, второе в течение
    /// 3 с выполняет, опоздавшее — снова спрашивает; стоя — сразу.
    func testPassengerTapNeedsASecondTouchWithinTheWindow() {
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        XCTAssertEqual(PassengerTap.decide(twoStep: false, armedAt: nil, now: t0, window: 3), .confirm)
        XCTAssertEqual(PassengerTap.decide(twoStep: true, armedAt: nil, now: t0, window: 3), .arm)
        XCTAssertEqual(PassengerTap.decide(twoStep: true, armedAt: t0, now: t0.addingTimeInterval(2.9), window: 3),
                       .confirm)
        XCTAssertEqual(PassengerTap.decide(twoStep: true, armedAt: t0, now: t0.addingTimeInterval(3.5), window: 3),
                       .arm, "опоздал — снова вопрос")
        XCTAssertEqual(PassengerTap.decide(twoStep: true, armedAt: t0, now: t0.addingTimeInterval(-1), window: 3),
                       .arm, "часы назад — не подтверждение")
    }

    /// Строки не меняют смысл по ситуации: у каждого места одно действие
    /// (кроме «Поделиться», где выбор — одна строка).
    func testEverySlotKeepsItsMeaning() {
        let situations: [Slots.Situation] = [
            .init(), .init(hasRoute: true, canShareArrival: true), .init(parked: true),
            .init(hasRoute: true, parked: true), .init(isTripActive: false, hasRoute: true, parked: true),
        ]
        var meaning: [Slots.Slot: Slots.Action] = [:]
        for situation in situations {
            for tile in Slots.tiles(situation) where tile.slot != .share {
                if let known = meaning[tile.slot] { XCTAssertEqual(known, tile.action, "\(tile.slot)") }
                meaning[tile.slot] = tile.action
            }
        }
    }

    /// Меню открыто стоя — «Настройки» на месте, пока не поехали быстрее
    /// порога; маршрут — живой.
    func testOpenMenuKeepsItsTilesInPlace() {
        let opened = Slots.Opened(parked: true)
        let moved = Slots.Situation(parked: false)
        XCTAssertEqual(Slots.tiles(Slots.situation(moved, opened: opened, speedKmh: 10)),
                       Slots.tiles(.init(parked: true)), "тронулись до 10 км/ч — строки на местах")
        var routed = moved
        routed.hasRoute = true
        XCTAssertTrue(Slots.situation(routed, opened: opened, speedKmh: 10).hasRoute)
        XCTAssertEqual(Slots.situation(moved, opened: nil, speedKmh: 10), moved)
    }

    /// Поехали быстрее 20 км/ч при открытом меню — «Настройки» гаснут.
    func testOpenMenuDropsSettingsOnTheMove() {
        let fast = Slots.situation(.init(parked: false), opened: .init(parked: true),
                                   speedKmh: AppConfig.speakSpeedThresholdKmh)
        XCTAssertFalse(fast.parked)
        XCTAssertFalse(Slots.tiles(fast).contains { $0.action == .settings })
    }

    /// Док — живой: построили маршрут при открытом меню, дока нет — меню выбора.
    func testDockIsLive() {
        let opened = Slots.Opened(parked: true)
        let idle = Slots.situation(.init(dock: .init()), opened: opened, speedKmh: 0)
        XCTAssertNotNil(idle.dock)
        let routed = Slots.situation(.init(isTripActive: false, hasRoute: true), opened: opened, speedKmh: 0)
        XCTAssertTrue(Slots.tiles(routed).contains { $0.action == .alongRoute })
    }

    /// «Поделиться» с маршрутом: прибытием; без сервера — бледная с причиной.
    func testShareWithRoute() {
        func share(_ s: Slots.Situation) -> Slots.Tile? { Slots.tiles(s).first { $0.slot == .share } }
        let arrival = share(.init(hasRoute: true, canShareArrival: true))
        XCTAssertEqual(arrival?.action, .shareArrival)
        XCTAssertNil(arrival?.note)

        let noServer = share(.init(hasRoute: true, canShareArrival: false))
        XCTAssertEqual(noServer?.action, .shareArrival)
        XCTAssertEqual(noServer?.enabled, false)
        XCTAssertEqual(noServer?.note, .unavailable)

        XCTAssertEqual(share(.init(hasRoute: true, isSharingArrival: true))?.action, .stopSharing)
    }

    /// С маршрутом и уместным «Еду домой» — выбор из двух, ни один не теряется.
    func testShareChoiceKeepsGoingHomeWithRoute() {
        func share(_ s: Slots.Situation) -> Slots.Action? { Slots.tiles(s).first { $0.slot == .share }?.action }
        XCTAssertEqual(share(.init(hasRoute: true, canShareArrival: true, offersGoingHome: true)),
                       .shareChoice(arrivalEnabled: true, sharing: false))
        XCTAssertEqual(share(.init(hasRoute: true, offersGoingHome: true)),
                       .shareChoice(arrivalEnabled: false, sharing: false))
        XCTAssertEqual(share(.init(hasRoute: true, isSharingArrival: true, offersGoingHome: true)),
                       .shareChoice(arrivalEnabled: true, sharing: true))
    }

    /// Видят близкие — пауза вместо «Еду домой»; с маршрутом — в выборе.
    func testFamilyPauseLivesInTheShareRow() {
        func share(_ s: Slots.Situation) -> Slots.Action? { Slots.tiles(s).first { $0.slot == .share }?.action }
        XCTAssertEqual(share(.init(offersGoingHome: true, familyWatching: true)), .pauseFamily)
        XCTAssertEqual(share(.init(familyWatching: true)), .pauseFamily,
                       "видят по «каждой поездке» — пауза и без «Еду домой»")
        XCTAssertEqual(share(.init(hasRoute: true, canShareArrival: true, familyWatching: true)),
                       .shareChoice(arrivalEnabled: true, sharing: false, watching: true))
    }

    /// «Стоим» не мигает у 20 км/ч: встаёт ниже 15, уходит от 20.
    func testParkedRowHysteresis() {
        XCTAssertFalse(Slots.parked(speedKmh: 17, wasParked: false, enter: 15, leave: 20))
        XCTAssertTrue(Slots.parked(speedKmh: 14, wasParked: false, enter: 15, leave: 20))
        XCTAssertTrue(Slots.parked(speedKmh: 19, wasParked: true, enter: 15, leave: 20))
        XCTAssertFalse(Slots.parked(speedKmh: 21, wasParked: true, enter: 15, leave: 20))
    }

    /// Выбор маршрута (поездки нет, дока нет): у панели свой «Поехали» —
    /// строки старта нет; точка на карте без маршрута — есть. В поездке старта нет.
    func testChoosingAndStartTrip() {
        let choosing = Slots.tiles(.init(isTripActive: false, hasRoute: true, canShareArrival: true,
                                         canStartTrip: true))
        XCTAssertEqual(choosing.map(\.action),
                       [.layers, .alongRoute, .shareArrival, .myPlaces, .addCamera, .soundToggles, .settings])
        let point = Slots.tiles(.init(isTripActive: false, canStartTrip: true))
        XCTAssertEqual(point.filter { $0.action == .startTrip }.count, 1)
        XCTAssertFalse(Slots.tiles(.init(parked: true)).contains { $0.action == .startTrip })
    }
}
