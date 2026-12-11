//
//  MapDetailPolicyTests.swift
//  RadarMapTests
//
//  «Только нужное сейчас» (29.H): что видно на ходу, стоя, у цели, на
//  трассе, без маршрута, на плитке и приборке; гистерезис подъезда к цели;
//  карта машины по Р5 (план 29.11, этап 6: подписи, зелень, номера домов,
//  ориентиры — по экранам, скорости и ступени плитки); и главное — камеры,
//  маршрут, события дороги и пробки решению недоступны.
//

import XCTest
@testable import RadarMap

final class MapDetailPolicyTests: XCTestCase {

    private typealias P = MapDetailPolicy

    private func car(standing: Bool = false, route: Bool = true, remaining: Double? = 5_000,
                     seconds: Double? = 600, routeMeters: Double = 8_000,
                     wasArriving: Bool = false) -> P.Context {
        P.Context(surface: .car, tripActive: true, standing: standing, hasRoute: route,
                  remainingMeters: route ? remaining : nil, remainingSeconds: route ? seconds : nil,
                  routeMeters: route ? routeMeters : 0, wasArriving: wasArriving)
    }

    private func tile(standing: Bool = false, slow: Bool = false, route: Bool = true,
                      level: Drive3D.TileLevel = .full) -> P.Context {
        var c = car(standing: standing, route: route)
        c.surface = .dashboard
        c.slow = slow
        c.tile = level
        return c
    }

    private func phone(_ c: P.Context) -> P.Context {
        var c = c
        c.surface = .phone
        return c
    }

    // MARK: - Режимы

    func testCarOnTheMoveShowsOnlyRoadAndFuelAhead() {
        let d = P.decide(car())
        XCTAssertEqual(d.mode, .moving)
        XCTAssertFalse(d.decor)
        XCTAssertEqual(d.places, .none, "на ходу без кафе и магазинов")
        XCTAssertFalse(d.houseNumbers)
        XCTAssertEqual(d.fuel, .ahead(AppConfig.mapDetailFuelAheadCar), "АЗС только по пути")
        XCTAssertEqual(d.parking, .hidden)
        XCTAssertEqual(d.destination, .flag)
        XCTAssertFalse(d.keepDestination)
    }

    func testStandingShowsNeighbourhood() {
        let d = P.decide(car(standing: true))
        XCTAssertEqual(d.mode, .standing)
        XCTAssertTrue(d.decor)
        XCTAssertEqual(d.places, .none, "в машине стоя — без кафе и магазинов")
        XCTAssertEqual(d.fuel, .nearby)
        XCTAssertEqual(d.parking, .hidden, "Р5: парковок рядом в машине нет")
        var hot = car(standing: true)
        hot.hot = true
        XCTAssertEqual(P.decide(hot).parking, .nearby, "горячий телефон — как было до Р5")
    }

    func testPhoneStandingShowsOnlyTheFirstRow() {
        // 29.D: со вторым рядом на остановке у развилки было десять подписей.
        XCTAssertEqual(P.decide(phone(car(standing: true))).places, .top)
        XCTAssertEqual(P.decide(phone(car(standing: false))).places, .none, "на ходу — только дорога")
        XCTAssertEqual(MapDetailLayers.tripPlaceRows(P.decide(phone(car(standing: true)))),
                       MapDetailLayers.orientation + ["poi-level-1"],
                       "вернувшийся ряд и ориентиры карта держит не под «я» (EngineStopDetail)")
        var hot = phone(car(standing: true))
        hot.hot = true
        XCTAssertEqual(P.decide(hot).places, .none, "горячий телефон — нет")
        var outside = phone(car(standing: true))
        outside.tripActive = false
        XCTAssertTrue(MapDetailLayers.tripPlaceRows(P.decide(outside)).isEmpty, "вне поездки — без круга у машины")
    }

    func testArrivalShowsDestinationParkingsAndHouseNumbers() {
        let d = P.decide(car(remaining: 900, seconds: 140))
        XCTAssertEqual(d.mode, .arrival)
        XCTAssertTrue(d.houseNumbers, "у цели — найти дом")
        XCTAssertEqual(d.parking, .destination(AppConfig.mapDetailArrivalParkingsCar))
        XCTAssertEqual(d.destination, .arrival)
        XCTAssertTrue(d.keepDestination)
        XCTAssertEqual(d.fuel, .hidden, "у цели заправки — лишнее")
        XCTAssertEqual(d.places, .none)
        XCTAssertFalse(d.decor)
        XCTAssertEqual(P.decide(phone(car(remaining: 900, seconds: 140))).parking,
                       .destination(AppConfig.mapDetailArrivalParkingsPhone), "телефон — плотнее")
    }

    func testArrivalStandingBringsNeighbourhoodBack() {
        let d = P.decide(car(standing: true, remaining: 300, seconds: 60))
        XCTAssertEqual(d.mode, .arrival, "стоя у цели — всё ещё прибытие")
        XCTAssertTrue(d.decor)
        XCTAssertEqual(d.places, .none, "в машине значков заведений нет и у цели")
        XCTAssertEqual(P.decide(phone(car(standing: true, remaining: 300, seconds: 60))).places, .top)
    }

    func testLongRouteShowsOnlyNearestAlongTheWay() {
        let moving = P.decide(car(remaining: 250_000, seconds: 10_000, routeMeters: 280_000))
        XCTAssertEqual(moving.mode, .longRoute)
        XCTAssertEqual(moving.corridor, AppConfig.mapDetailCorridorCar)
        XCTAssertFalse(moving.corridorFood, "на ходу — только топливо")
        XCTAssertEqual(moving.fuel, .hidden, "городских значков по линии на трассе нет")
        XCTAssertEqual(moving.places, .none)
        let standing = P.decide(car(standing: true, remaining: 250_000, seconds: 10_000, routeMeters: 280_000))
        XCTAssertEqual(standing.mode, .standing)
        XCTAssertTrue(standing.corridorFood, "стоя — и кафе с гостиницами")
        XCTAssertEqual(P.decide(phone(car(remaining: 250_000, seconds: 10_000, routeMeters: 280_000))).corridor,
                       AppConfig.mapDetailCorridorPhone)
    }

    func testWithoutRouteFuelNearbyNoNoise() {
        let d = P.decide(car(route: false))
        XCTAssertEqual(d.mode, .free)
        XCTAssertEqual(d.fuel, .nearby)
        XCTAssertEqual(d.places, .none)
        XCTAssertEqual(d.parking, .hidden)
        XCTAssertEqual(d.destination, .none)
    }

    func testDashboardAndClusterShowOnlyRouteAndCameras() {
        // Приборка — всегда; плитка — пока не на полной ступени (6.3).
        var contexts: [P.Context] = []
        for level in [Drive3D.TileLevel.lite, .flat] {
            var c = car(standing: true, remaining: 500, seconds: 60)
            c.surface = .dashboard
            c.tile = level
            contexts.append(c)
        }
        var hotTile = car(standing: true, remaining: 500, seconds: 60)
        hotTile.surface = .dashboard
        hotTile.hot = true
        var cluster = car(standing: true, remaining: 500, seconds: 60)
        cluster.surface = .cluster
        cluster.slow = true
        contexts += [hotTile, cluster]
        for c in contexts {
            let d = P.decide(c)
            XCTAssertEqual(d.mode, .glance)
            XCTAssertFalse(d.decor)
            XCTAssertEqual(d.places, .none)
            XCTAssertFalse(d.houseNumbers)
            XCTAssertEqual(d.fuel, .hidden)
            XCTAssertEqual(d.parking, .hidden)
            XCTAssertEqual(d.corridor, 0)
            XCTAssertEqual(d.destination, .flag, "флаг — конец маршрута, без ореола и парковок")
            XCTAssertTrue(MapDetailPlaces.marks(d, found: Self.found).isEmpty)
            XCTAssertFalse(d.flatTrees)
            XCTAssertEqual(d.landmarks, .none)
            XCTAssertFalse(d.denseLabels)
        }
    }

    func testPhoneOutsideTripIsUnchanged() {
        var c = phone(car(standing: false))
        c.tripActive = false
        XCTAssertEqual(P.decide(c), .browse)
        XCTAssertTrue(MapDetailLayers.hidden(.browse).isEmpty, "вне поездки ничего не прячем")
    }

    // MARK: - Ночь, жара, тревога, бак

    func testNightAndHotThinOut() {
        var c = phone(car(standing: true))
        c.night = true
        XCTAssertEqual(P.decide(c).places, .none, "ночью стоя — на ряд меньше: без значков")
        var a = phone(car(remaining: 500, seconds: 60))
        a.night = true
        XCTAssertEqual(P.decide(a).parking, .destination(AppConfig.mapDetailArrivalParkingsPhone - 1))
        a.night = false
        a.hot = true
        let hot = P.decide(a)
        XCTAssertEqual(hot.parking, .destination(AppConfig.mapDetailHotLimit))
        XCTAssertEqual(hot.places, .none)
        var m = car()
        m.hot = true
        XCTAssertLessThanOrEqual(P.decide(m).fuel.aheadLimit, AppConfig.mapDetailHotLimit)
    }

    func testCameraAlertCoverHidesPlaces() {
        var c = phone(car(standing: true))
        c.covered = true
        XCTAssertEqual(P.decide(c).places, .none)
    }

    func testLowFuelIsNeverInvented() {
        let unknown = P.decide(car(remaining: 250_000, seconds: 10_000, routeMeters: 280_000))
        XCTAssertEqual(unknown.fuel, .hidden, "нет данных о баке — не выдумываем")
        var low = car(remaining: 250_000, seconds: 10_000, routeMeters: 280_000)
        low.fuelLow = true
        XCTAssertGreaterThan(P.decide(low).fuel.aheadLimit, 0, "бак на исходе — заправки по пути и на трассе")
    }

    // MARK: - Подъезд к цели: гистерезис

    func testArrivalEntersByDistanceOrByTimeOnlyNearby() {
        XCTAssertTrue(P.isArriving(car(remaining: 1_500, seconds: 400)))
        XCTAssertFalse(P.isArriving(car(remaining: 1_600, seconds: 400)))
        XCTAssertTrue(P.isArriving(car(remaining: 2_200, seconds: 170)), "пробка у цели — по времени")
        XCTAssertFalse(P.isArriving(car(remaining: 4_500, seconds: 170)), "три минуты трассы — ещё рано")
    }

    func testArrivalDoesNotFlickerAtTheEdge() {
        XCTAssertTrue(P.isArriving(car(remaining: 1_700, seconds: 300, wasArriving: true)),
                      "между порогами — держим")
        XCTAssertFalse(P.isArriving(car(remaining: 1_900, seconds: 300, wasArriving: true)))
        XCTAssertTrue(P.isArriving(car(remaining: 1_900, seconds: 200, wasArriving: true)),
                      "далеко, но минуты — ещё прибытие")
    }

    func testNoArrivalWithoutRoute() {
        XCTAssertFalse(P.isArriving(car(route: false)))
        XCTAssertFalse(P.isArriving(car(route: false, wasArriving: true)), "цель есть только с маршрутом")
    }

    func testRerouteAtDestinationKeepsArrival() {
        // Перестроение у цели: остаток застыл или маршрута на миг нет —
        // решение не отскакивает в «на ходу» ни на одно перестроение.
        var rerouting = car(remaining: 0, seconds: 0, wasArriving: true)
        rerouting.routePending = true
        XCTAssertEqual(P.decide(rerouting).mode, .arrival)
        var rebuilding = car(route: false, wasArriving: true)
        rebuilding.routePending = true
        XCTAssertEqual(P.decide(rebuilding).mode, .arrival)
        // Не было прибытия — перестроение его не включает.
        var fresh = car(remaining: 9_000, seconds: 900)
        fresh.routePending = true
        XCTAssertNotEqual(P.decide(fresh).mode, .arrival)
    }

    func testArrivalSequenceAlongTheDrive() {
        var arriving = false
        var modes: [P.Mode] = []
        for (meters, seconds) in [(3_000.0, 360.0), (1_600, 200), (1_400, 170), (1_700, 210), (900, 120),
                                  (200, 40)] {
            let d = P.decide(car(remaining: meters, seconds: seconds, wasArriving: arriving))
            arriving = d.isArrival
            modes.append(d.mode)
        }
        XCTAssertEqual(modes, [.moving, .moving, .arrival, .arrival, .arrival, .arrival])
    }

    // MARK: - Слои

    func testCamerasRouteAndRoadEventsAreNeverManaged() {
        let untouchable = ["camera-halo", "camera-dot", "camera-icons", "camera-badges", "camera-label",
                           "route", "route-case", "route-traveled", "route-maneuver",
                           "route-arrows", "route-traffic", "traffic", "road-events", "marks",
                           "radar-camera-zone", "user-location", "traffic-signals",
                           EngineModernStyleIDs.trafficLight]
        for id in untouchable {
            XCTAssertFalse(MapDetailLayers.managed.contains(id), "\(id) решению недоступен")
        }
    }

    /// Ориентиры (11.12) — вместе с заведениями: вне поездки видны, на ходу
    /// нет, стоя на телефоне возвращаются раньше ларьков первого ряда; в машине
    /// их нет — там свои ориентиры (`landmarkRow`).
    func testOrientationFollowsPlaces() {
        let orientation = Set(MapDetailLayers.orientation)
        XCTAssertTrue(orientation.isSubset(of: MapDetailLayers.managed))
        XCTAssertTrue(orientation.isDisjoint(with: MapDetailLayers.hidden(.browse)), "вне поездки — видны")
        XCTAssertTrue(orientation.isSubset(of: MapDetailLayers.hidden(P.decide(phone(car())))), "на ходу — нет")
        XCTAssertTrue(orientation.isSubset(of: MapDetailLayers.shown(P.decide(phone(car(standing: true))))),
                      "стоя — вместе с первым рядом")
        var hot = phone(car(standing: true))
        hot.hot = true
        XCTAssertTrue(orientation.isSubset(of: MapDetailLayers.hidden(P.decide(hot))), "горячий телефон — нет")
        for d in [P.decide(car()), P.decide(car(standing: true))] {
            XCTAssertTrue(orientation.isSubset(of: MapDetailLayers.hidden(d)), "машина — без ориентиров телефона")
        }
        for id in MapDetailLayers.orientation {
            XCTAssertTrue(EngineModernStyle.hiddenWhileDriving(id), "\(id) на ходу")
            XCTAssertFalse(MapDetailLayers.placeRows.contains(id), "\(id) не ряд «Мест»: тумблер его не убирает")
        }
    }

    func testLayersFollowDecision() {
        let moving = P.decide(phone(car()))
        let hidden = MapDetailLayers.hidden(moving)
        XCTAssertTrue(hidden.contains("poi-level-1"))
        XCTAssertTrue(hidden.contains("radar-poi-fuel"), "по пути — наши значки, слой тайлов прячется")
        XCTAssertTrue(hidden.contains("trees"))
        let arrival = P.decide(car(remaining: 500, seconds: 60))
        let shown = MapDetailLayers.shown(arrival)
        XCTAssertTrue(shown.contains("housenumber"))
        XCTAssertTrue(shown.contains("radar-parking"), "контуры стоянок у цели")
        XCTAssertFalse(shown.contains("radar-poi-parking"), "значки — наши, ближайшая крупнее")
        XCTAssertTrue(MapDetailLayers.shown(arrival, destinationParkingsKnown: false).contains("radar-poi-parking"),
                      "своих данных нет — значки тайлов, а не пустота")
    }

    func testCarHidesPathsAlwaysAndOnewayOnTheMove() {
        // 40J (D11–D12): переходы и дорожки в машине не мигают на светофорах,
        // стрелки одностороннего — только стоя.
        let moving = MapDetailLayers.carHidden(P.decide(car()))
        let standing = MapDetailLayers.carHidden(P.decide(car(standing: true, route: false)))
        XCTAssertTrue(moving.contains("radar-oneway"))
        XCTAssertFalse(standing.contains("radar-oneway"))
        for id in ["tunnel-path", "highway-path", "bridge-path"] {
            XCTAssertTrue(moving.contains(id), id)
            XCTAssertTrue(standing.contains(id), id)
        }
        XCTAssertTrue(Set(MapDetailLayers.carPaths).isSubset(of: Set(MapDetailLayers.decor)))
        // Автомобильный тоннель — дорога, а не украшение: в поездке и в
        // «Вождении 3D» виден (владелец, 14.11); пешеходный переход — нет.
        for id in ["radar-tunnel", "radar-tunnel-case"] {
            XCTAssertFalse(MapDetailLayers.decor.contains(id), id)
            XCTAssertFalse(Drive3D.hiddenLayers.contains(id), id)
            XCTAssertFalse(moving.contains(id), id)
        }
        let untouchable = ["camera-icons", "camera-label", "route", "traffic", "road-events", "radar-camera-zone"]
        for id in untouchable {
            XCTAssertFalse(moving.contains(id), id)
            XCTAssertFalse(MapDetailLayers.carManaged.contains(id), id)
        }
    }

    // MARK: - Карта машины по Р5 (план 29.11, этап 6)

    func testCarTableStandingAndSlow() {
        // Стоя и до 10 км/ч: подписи, зелень, номера домов, все ориентиры,
        // заправки; остальных заведений и парковок нет.
        for c in [car(standing: true), { var c = car(); c.slow = true; return c }(),
                  { var c = car(route: false); c.slow = true; return c }()] {
            let d = P.decide(c)
            XCTAssertTrue(d.denseLabels)
            XCTAssertTrue(d.flatTrees)
            XCTAssertTrue(d.houseNumbers)
            XCTAssertEqual(d.landmarks, .all)
            XCTAssertNotEqual(d.fuel, .hidden, "заправки — всегда")
            XCTAssertEqual(d.places, .none, "кафе и банков нет")
            XCTAssertEqual(d.parking, .hidden)
        }
    }

    func testCarTableOnTheMove() {
        for c in [car(), car(route: false)] {
            let d = P.decide(c)
            XCTAssertTrue(d.denseLabels, "подписи улиц — и на ходу")
            XCTAssertTrue(d.flatTrees, "зелень — и на ходу")
            XCTAssertFalse(d.houseNumbers, "номеров домов на ходу нет")
            XCTAssertEqual(d.landmarks, .far, "ориентиры — с z16")
            XCTAssertNotEqual(d.fuel, .hidden)
            XCTAssertEqual(d.places, .none)
            XCTAssertEqual(d.parking, .hidden)
        }
    }

    func testCarArrivalKeepsItsOwnParkingsAndNumbers() {
        let d = P.decide(car(remaining: 900, seconds: 140))
        XCTAssertEqual(d.mode, .arrival)
        XCTAssertTrue(d.houseNumbers, "у цели — найти дом, и на ходу")
        XCTAssertEqual(d.parking, .destination(AppConfig.mapDetailArrivalParkingsCar), "парковки у цели — режим цели")
        XCTAssertTrue(d.flatTrees)
        XCTAssertEqual(d.landmarks, .far)
    }

    func testTileTableByLevelAndSpeed() {
        let moving = P.decide(tile())
        XCTAssertEqual(moving.mode, .glance, "плитка — по-прежнему взгляд")
        XCTAssertTrue(moving.denseLabels)
        XCTAssertTrue(moving.flatTrees)
        XCTAssertFalse(moving.houseNumbers)
        XCTAssertEqual(moving.landmarks, .far)
        XCTAssertEqual(moving.fuel, .ahead(AppConfig.mapDetailFuelAheadCar), "заправки и с маршрутом — по пути")
        XCTAssertFalse(moving.decor, "декор плитке не нужен")
        XCTAssertFalse(moving.keepDestination, "кадр плитки цель не держит")
        for slow in [P.decide(tile(standing: true)), P.decide(tile(slow: true))] {
            XCTAssertTrue(slow.houseNumbers)
            XCTAssertEqual(slow.landmarks, .all)
            XCTAssertEqual(slow.fuel, .nearby)
            XCTAssertEqual(slow.parking, .hidden)
            XCTAssertEqual(slow.places, .none)
        }
        XCTAssertEqual(P.decide(tile(route: false)).fuel, .nearby)
        for level in [Drive3D.TileLevel.lite, .flat] {
            let d = P.decide(tile(slow: true, level: level))
            XCTAssertFalse(d.denseLabels, "\(level): как раньше")
            XCTAssertFalse(d.flatTrees)
            XCTAssertFalse(d.houseNumbers)
            XCTAssertEqual(d.landmarks, .none)
            XCTAssertEqual(d.fuel, .hidden)
        }
    }

    func testHotPhoneTakesTheCarBackToBefore() {
        var hot = car(standing: true)
        hot.hot = true
        hot.slow = true
        let d = P.decide(hot)
        XCTAssertFalse(d.denseLabels)
        XCTAssertFalse(d.flatTrees)
        XCTAssertFalse(d.houseNumbers)
        XCTAssertEqual(d.landmarks, .none)
    }

    func testPhoneIgnoresTheCarTable() {
        var c = phone(car(standing: true))
        c.slow = true
        let d = P.decide(c)
        XCTAssertFalse(d.denseLabels, "телефон не трогаем")
        XCTAssertFalse(d.flatTrees)
        XCTAssertEqual(d.landmarks, .none)
        XCTAssertFalse(d.houseNumbers)
    }

    func testCameraAlertCoverHidesLandmarks() {
        var c = car(standing: true)
        c.covered = true
        XCTAssertEqual(P.decide(c).landmarks, .none)
        var t = tile(slow: true)
        t.covered = true
        XCTAssertEqual(P.decide(t).landmarks, .none)
    }

    func testSlowHysteresis() {
        var slow = P.Slow()
        let t0 = Date(timeIntervalSince1970: 1_000)
        XCTAssertFalse(slow.update(speedKmh: 40, standing: false, at: t0))
        XCTAssertFalse(slow.update(speedKmh: 8, standing: false, at: t0.addingTimeInterval(1)),
                       "проезд светофора на 8 км/ч — ещё не «ползём»")
        XCTAssertFalse(slow.update(speedKmh: 9, standing: false, at: t0.addingTimeInterval(3)))
        XCTAssertTrue(slow.update(speedKmh: 7, standing: false,
                                  at: t0.addingTimeInterval(1 + AppConfig.carDetailSlowEnterSeconds)))
        XCTAssertTrue(slow.update(speedKmh: 14, standing: false, at: t0.addingTimeInterval(6)),
                      "между порогами — держим: пробка рывками не мигает номерами")
        XCTAssertFalse(slow.update(speedKmh: AppConfig.carDetailSlowExitKmh, standing: false,
                                   at: t0.addingTimeInterval(7)), "разгон — сразу")
        XCTAssertFalse(slow.update(speedKmh: 14, standing: false, at: t0.addingTimeInterval(8)),
                       "между порогами снизу — ещё на ходу")
        XCTAssertTrue(slow.update(speedKmh: 30, standing: true, at: t0.addingTimeInterval(9)),
                      "стоим по StopView — сразу")
        XCTAssertTrue(slow.update(speedKmh: nil, standing: false, at: t0.addingTimeInterval(10)),
                      "скорость неизвестна — прежнее")
        XCTAssertTrue(slow.update(speedKmh: -1, standing: false, at: t0.addingTimeInterval(11)))
    }

    func testSlowEntryNeedsUnbrokenSeconds() {
        var slow = P.Slow()
        let t0 = Date(timeIntervalSince1970: 1_000)
        slow.update(speedKmh: 5, standing: false, at: t0)
        slow.update(speedKmh: 12, standing: false, at: t0.addingTimeInterval(2))
        XCTAssertFalse(slow.update(speedKmh: 5, standing: false, at: t0.addingTimeInterval(3)),
                       "отсчёт начался заново")
        XCTAssertFalse(slow.update(speedKmh: 5, standing: false, at: t0.addingTimeInterval(1)),
                       "время назад — отсчёт заново")
        XCTAssertTrue(slow.update(speedKmh: 5, standing: false,
                                  at: t0.addingTimeInterval(1 + AppConfig.carDetailSlowEnterSeconds)))
    }

    func testCarLayersForTheTable() {
        let moving = P.decide(car())
        let shown = MapDetailLayers.shown(moving)
        XCTAssertTrue(Set(MapDetailLayers.flatTrees).isSubset(of: shown), "плоские кроны на ходу")
        XCTAssertTrue(shown.contains(MapDetailLayers.landmarkRow))
        XCTAssertFalse(shown.contains("housenumber"))
        XCTAssertFalse(shown.contains("poi-level-2"))
        XCTAssertFalse(shown.contains("radar-poi-parking"))
        XCTAssertTrue(MapDetailLayers.shown(P.decide(car(standing: true))).contains("housenumber"))
        // Объёмных деревьев и тени крон в машине нет никогда; «тихий мир» 3D
        // плоские кроны не гасит.
        for d in [moving, P.decide(car(standing: true))] {
            let hidden = MapDetailLayers.carHidden(d)
            for id in MapDetailLayers.carTrees3D { XCTAssertTrue(hidden.contains(id), id) }
            let kept = MapDetailLayers.carShown(d)
            XCTAssertEqual(kept, Set(MapDetailLayers.flatTrees))
            XCTAssertTrue(kept.isSubset(of: Set(Drive3D.hiddenLayers)), "их и возвращаем поверх 3D")
            XCTAssertTrue(kept.isDisjoint(with: MapDetailLayers.carTrees3D))
        }
        XCTAssertTrue(MapDetailLayers.carShown(P.decide(phone(car()))).isEmpty)
        // Ориентиры — не через круг у машины (EngineStopDetail): его фильтр
        // переписывался бы каждые 5 м на ходу.
        XCTAssertTrue(MapDetailLayers.tripPlaceRows(moving).isEmpty)
    }

    func testLabelsNeverTouchCamerasOrRoute() {
        // Подписи плотнее, но камера и маршрут им недоступны: решение их не
        // знает, а значок камеры раскладывается поверх всего (allow-overlap).
        let d = P.decide(car(standing: true))
        let touched = MapDetailLayers.shown(d).union(MapDetailLayers.carHidden(d)).union(MapDetailLayers.carShown(d))
        for id in ["camera-icons", "camera-dot", "camera-halo", "camera-badges", "camera-label",
                   "route", "route-case", "route-traffic", "route-arrows", "radar-camera-zone"] {
            XCTAssertFalse(touched.contains(id), id)
            XCTAssertFalse(MapDetailLayers.managed.contains(id), id)
        }
        let text = EngineMapStyle.json(daylight: true, base: AppConfig.syncBaseURL)
        let style = (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any]
        let cameras = (style?["layers"] as? [[String: Any]])?.first { $0["id"] as? String == "camera-icons" }
        XCTAssertEqual((cameras?["layout"] as? [String: Any])?["icon-allow-overlap"] as? Bool, true)
    }

    func testCarDetailTouchesOnlyLabelsLandmarksAndCrowns() {
        // EngineCarScale.Detail меняет свойства этих слоёв на смене решения:
        // камер, маршрута, событий дороги и пробок среди них нет.
        XCTAssertEqual(Set(MapDetailLayers.carDetailLayers),
                       ["highway-name-major", "highway-name-minor", "poi-level-1", "radar-tree", "radar-tree-light"])
        for id in MapDetailLayers.carDetailLayers {
            XCTAssertFalse(id.hasPrefix("camera") || id.hasPrefix("route") || id.hasPrefix("traffic"), id)
            XCTAssertFalse(["road-events", "marks", "radar-camera-zone", "user-location"].contains(id), id)
        }
        XCTAssertTrue(Set(MapDetailLayers.carCrowns).isSubset(of: Set(MapDetailLayers.flatTrees)))
        XCTAssertTrue(Set(MapDetailLayers.carCrowns).isDisjoint(with: MapDetailLayers.carTrees3D))
    }

    func testLandmarkLayerFilterAndPadding() {
        let legacy: [String: Any] = ["id": "poi-level-1", "minzoom": 14,
                                     "filter": ["all", ["==", "$type", "Point"], ["<=", "rank", 14]],
                                     "layout": ["text-padding": 2, "visibility": "visible"]]
        let own = MapDetailLayers.landmarkLayer(legacy)
        let filter = own["filter"] as? [Any]
        XCTAssertEqual(filter?.first as? String, "all")
        XCTAssertFalse(MapDetailLayers.isExpressionFilter(own["filter"] as Any), "старая запись — целиком старая")
        let layout = own["layout"] as? [String: Any]
        XCTAssertEqual(layout?["visibility"] as? String, "none", "видимость — решение, не шаблон")
        XCTAssertEqual(layout?["text-padding"] as? Double, AppConfig.carLandmarkPadding)
        XCTAssertEqual(own["minzoom"] as? Double, AppConfig.carLandmarksSlowMinZoom)
        let modern: [String: Any] = ["id": "poi-level-1", "filter": ["==", ["get", "rank"], 1]]
        let ownModern = MapDetailLayers.landmarkLayer(modern)
        XCTAssertTrue(MapDetailLayers.isExpressionFilter(ownModern["filter"] as Any), "выражение — целиком выражение")
    }

    func testExpressionFilterDetection() {
        XCTAssertFalse(MapDetailLayers.isExpressionFilter(["==", "$type", "Point"]))
        XCTAssertFalse(MapDetailLayers.isExpressionFilter(["!in", "class", "fuel"]))
        XCTAssertFalse(MapDetailLayers.isExpressionFilter(["in", "class", "a", "b"]))
        XCTAssertTrue(MapDetailLayers.isExpressionFilter(["in", ["get", "class"], ["literal", ["a"]]]))
        XCTAssertTrue(MapDetailLayers.isExpressionFilter(["==", ["get", "rank"], 1]))
        XCTAssertTrue(MapDetailLayers.isExpressionFilter(["all", ["has", "name"], ["==", ["geometry-type"], "Point"]]))
        XCTAssertFalse(MapDetailLayers.isExpressionFilter(["all", ["has", "name"], ["==", "$type", "Point"]]))
    }

    func testFlatCrownStaysPastTheVolumeZoom() {
        let fade: [Any] = ["interpolate", ["linear"], ["zoom"], 15.5, 0, 16.2, 1, 16.8, 1, 17.1, 0]
        let kept = MapDetailLayers.withoutFadeOut(fade) as? [Any]
        XCTAssertEqual(kept?.count, 9)
        XCTAssertEqual((kept?.last as? NSNumber)?.doubleValue, 1)
        let rise: [Any] = ["interpolate", ["linear"], ["zoom"], 16.5, 0, 17.2, 0.8]
        XCTAssertEqual((MapDetailLayers.withoutFadeOut(rise) as? [Any])?.count, rise.count, "без затухания — как было")
        XCTAssertEqual(MapDetailLayers.withoutFadeOut(0.7) as? Double, 0.7)
    }

    func testManeuverStreetSortsFirst() {
        let key = MapDetailLayers.streetSortKey("Amir Temur shoh ko'chasi")
        XCTAssertEqual(key.first as? String, "case")
        XCTAssertEqual(key.count, 4)
        XCTAssertEqual(key[2] as? Int, 0, "улица манёвра — первой")
        XCTAssertEqual(key[3] as? Int, 1)
        XCTAssertTrue(String(describing: key[1]).contains("name:ru"))
    }

    // MARK: - Значки

    private static let found = MapDetailPlaces.Found(
        fuelAhead: (0..<4).map { Venue(kind: .fuel, name: "F\($0)", point: .init(latitude: 41.3 + Double($0) * 0.01, longitude: 69.2)) },
        parkings: (0..<6).map { Venue(kind: .parking, name: "P\($0)", point: .init(latitude: 41.32, longitude: 69.2 + Double($0) * 0.001)) },
        corridor: [Venue(kind: .food, name: "Kafe", point: .init(latitude: 41.0, longitude: 68.0)),
                   Venue(kind: .fuel, name: "AZS", point: .init(latitude: 40.9, longitude: 67.9)),
                   Venue(kind: .hotel, name: "Hotel", point: .init(latitude: 40.8, longitude: 67.8))])

    func testMarksRespectLimitsAndRank() {
        let arrival = MapDetailPlaces.marks(P.decide(car(remaining: 500, seconds: 60)), found: Self.found)
        XCTAssertEqual(arrival.count, AppConfig.mapDetailArrivalParkingsCar)
        XCTAssertEqual(arrival.map(\.rank), [0, 1, 2], "ближайшая к цели — главная")
        XCTAssertTrue(arrival.allSatisfy { $0.kind == .parking })
        let moving = MapDetailPlaces.marks(P.decide(car()), found: Self.found)
        XCTAssertEqual(moving.count, AppConfig.mapDetailFuelAheadCar)
        let long = MapDetailPlaces.marks(P.decide(car(remaining: 250_000, seconds: 10_000, routeMeters: 280_000)),
                                         found: Self.found)
        XCTAssertEqual(long.map(\.kind), [.fuel], "на ходу по трассе — только топливо из «По пути»")
    }
}

/// Имя светофора приложения — то же, что ставит стиль.
private enum EngineModernStyleIDs {
    static let trafficLight = "radar-traffic-light"
}
