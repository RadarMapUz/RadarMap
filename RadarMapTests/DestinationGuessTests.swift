//
//  DestinationGuessTests.swift
//  RadarMapTests
//
//  «Куда едем?»: ручной адрес старше выученного, «обычно» — из своих
//  поездок, стоя в месте его не предлагаем, без истории и адресов — молчим.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class DestinationGuessTests: XCTestCase {

    private var calendar: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Asia/Tashkent")!
        return c
    }()

    /// Понедельник, 12.10.2026, в `hour` по Ташкенту.
    private func monday(_ hour: Int) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: 10, day: 12, hour: hour, minute: 10))!
    }

    private let home = FrequentPlaces.Place(kind: .home, lat: 41.300, lon: 69.240, days: 20)
    private let work = FrequentPlaces.Place(kind: .work, lat: 41.340, lon: 69.290, days: 15)
    private let atHome = CLLocationCoordinate2D(latitude: 41.3001, longitude: 69.2401)

    func testMorningAtHomeGoesToWorkWithUsualTime() throws {
        let guess = try XCTUnwrap(DestinationGuess.make(
            learned: [home, work], manual: { _ in nil },
            usual: { $0 == .toWork ? 39 * 60 : nil },
            from: atHome, now: monday(8), calendar: calendar))
        XCTAssertEqual(guess.kind, .work)
        XCTAssertEqual(guess.usual, 39 * 60)
        XCTAssertNil(guess.placeTitle, "у выученного места адреса нет")
        XCTAssertTrue(guess.subtitle.contains(Formatting.unbreakable(Formatting.duration(39 * 60))), guess.subtitle)
    }

    /// Своих поездок меньше трёх — «обычно ~35 мин (по водителям)» (8.8.16);
    /// своё «обычно» появилось — чужое уходит.
    func testCrowdUsualOnlyUntilOwnUsualExists() throws {
        let cold = try XCTUnwrap(DestinationGuess.make(
            learned: [home, work], manual: { _ in nil }, usual: { _ in nil },
            crowd: { $0 == .toWork ? 35 * 60 : nil },
            from: atHome, now: monday(8), calendar: calendar))
        XCTAssertEqual(cold.crowdUsual, 35 * 60)
        XCTAssertTrue(cold.subtitle.contains(DestinationGuess.crowdText(35 * 60).dropFirst()), cold.subtitle)
        let own = try XCTUnwrap(DestinationGuess.make(
            learned: [home, work], manual: { _ in nil }, usual: { _ in 39 * 60 },
            crowd: { _ in 35 * 60 },
            from: atHome, now: monday(8), calendar: calendar))
        XCTAssertNil(own.crowdUsual, "своё «обычно» старше чужого")
        XCTAssertFalse(own.subtitle.contains(Formatting.unbreakable(Formatting.duration(35 * 60))), own.subtitle)
    }

    /// Есть профиль на этот час — «сейчас ~44 мин» вместо месячной медианы;
    /// пробки — словом, только от 3 минут.
    func testEstimateForNowOutranksTheMonthlyMedian() throws {
        func subtitle(_ seconds: Double, jam: Double) throws -> String {
            try XCTUnwrap(DestinationGuess.make(
                learned: [home, work], manual: { _ in nil }, usual: { _ in 39 * 60 },
                estimate: { $0 == .toWork ? .init(seconds: seconds, jamSeconds: jam) : nil },
                from: atHome, now: monday(8), calendar: calendar)).subtitle
        }
        let calm = try subtitle(44 * 60, jam: 60)
        XCTAssertTrue(calm.contains(Formatting.unbreakable(Formatting.duration(44 * 60))), calm)
        XCTAssertFalse(calm.contains(Formatting.unbreakable(Formatting.duration(39 * 60))), calm)
        XCTAssertFalse(calm.contains("+"), "минута пробок — шум: \(calm)")
        let jammed = try subtitle(52 * 60, jam: 8 * 60)
        XCTAssertTrue(jammed.contains("+8"), jammed)
    }

    /// Не у начала дороги (у работы вечером — да; в ресторане за 15 км — нет)
    /// «сейчас» не показывается: профиль «работа → дом» про ресторан не знает.
    func testEstimateOnlyAtTheStartOfThatRoad() throws {
        let restaurant = CLLocationCoordinate2D(latitude: 41.25, longitude: 69.15)
        let atWork = CLLocationCoordinate2D(latitude: 41.3401, longitude: 69.2901)
        func guess(from: CLLocationCoordinate2D) -> DestinationGuess? {
            DestinationGuess.make(learned: [home, work], manual: { _ in nil }, usual: { _ in 39 * 60 },
                                  estimate: { _ in .init(seconds: 52 * 60, jamSeconds: 8 * 60) },
                                  from: from, now: monday(19), calendar: calendar)
        }
        let far = try XCTUnwrap(guess(from: restaurant))
        XCTAssertEqual(far.kind, .home)
        XCTAssertNil(far.estimate)
        XCTAssertTrue(far.subtitle.contains(Formatting.unbreakable(Formatting.duration(39 * 60))), far.subtitle)
        XCTAssertNotNil(try XCTUnwrap(guess(from: atWork)).estimate)
    }

    /// Время — первым: на узком экране обрезается адрес, а не «пробки +8».
    func testTimeComesBeforeTheAddress() throws {
        let office = SavedPlace(title: "Офис, Мустакиллик 5", lat: 41.350, lon: 69.300)
        let g = try XCTUnwrap(DestinationGuess.make(
            learned: [home, work], manual: { $0 == .work ? office : nil }, usual: { _ in 39 * 60 },
            from: atHome, now: monday(8), calendar: calendar))
        XCTAssertTrue(g.subtitle.hasSuffix(office.title), g.subtitle)
    }

    func testManualAddressOutranksLearned() throws {
        let office = SavedPlace(title: "Офис, Мустакиллик 5", lat: 41.350, lon: 69.300)
        let guess = try XCTUnwrap(DestinationGuess.make(
            learned: [home, work], manual: { $0 == .work ? office : nil },
            usual: { _ in nil }, from: atHome, now: monday(8), calendar: calendar))
        XCTAssertEqual(guess.coordinate.latitude, office.lat)
        XCTAssertEqual(guess.placeTitle, office.title)
        XCTAssertEqual(guess.subtitle, office.title)
    }

    func testManualHomeMakesTheFirstDayWork() {
        // Истории нет совсем, но дом задан — вечером из города «Домой».
        let flat = SavedPlace(title: "Дом", lat: 41.300, lon: 69.240)
        let downtown = CLLocationCoordinate2D(latitude: 41.311, longitude: 69.279)
        let guess = DestinationGuess.make(learned: [], manual: { $0 == .home ? flat : nil },
                                          usual: { _ in nil }, from: downtown,
                                          now: monday(19), calendar: calendar)
        XCTAssertEqual(guess?.kind, .home)
        XCTAssertEqual(guess?.subtitle, "Дом")
    }

    func testNothingWithoutPlacesOrPosition() {
        XCTAssertNil(DestinationGuess.make(learned: [], manual: { _ in nil }, usual: { _ in nil },
                                           from: atHome, now: monday(8), calendar: calendar))
        XCTAssertNil(DestinationGuess.make(learned: [home, work], manual: { _ in nil }, usual: { _ in nil },
                                           from: nil, now: monday(8), calendar: calendar))
    }

    func testNeverSuggestsWhereWeStand() {
        // Вечером дома — не «Домой».
        XCTAssertNil(DestinationGuess.make(learned: [home, work], manual: { _ in nil }, usual: { _ in nil },
                                           from: atHome, now: monday(20), calendar: calendar))
    }

    func testSubtitleWithoutAnythingIsHonest() {
        let guess = DestinationGuess(kind: .home, coordinate: atHome, placeTitle: nil, usual: nil)
        XCTAssertEqual(guess.subtitle, String(localized: "Ваш обычный маршрут"))
    }

    // MARK: - В поездке и в машине (09.12)

    private let nearHome = CLLocationCoordinate2D(latitude: 41.3036, longitude: 69.2401)   // ~400 м от дома
    private let shop = CLLocationCoordinate2D(latitude: 41.3200, longitude: 69.2700)       // ~3 км от дома

    private func guess(from origin: CLLocationCoordinate2D?, at hour: Int) -> DestinationGuess? {
        DestinationGuess.make(learned: [home, work], manual: { _ in nil }, usual: { _ in 39 * 60 },
                              from: origin, now: monday(hour), calendar: calendar)
    }

    /// Автостарт поймал движение в 400 м от дома вечером: «Домой · 3 мин» на
    /// первом светофоре — ошибка. Гадаем от конца прошлой поездки (машина
    /// стояла у дома), а не от первой точки трека.
    func testAutostartNearHomeInTheEveningOffersNothing() {
        let from = DestinationGuess.origin(.init(isTripActive: true, tripStart: nearHome, tripStartedAt: monday(20),
                                                 previousEnd: atHome, current: nearHome))
        XCTAssertEqual(from?.latitude, atHome.latitude)
        XCTAssertNil(guess(from: from, at: 20))
        // От первой точки трека сказали бы «Домой» — ровно то, что чиним.
        XCTAssertEqual(guess(from: nearHome, at: 20)?.kind, .home)
    }

    /// Заехали в магазин, поездки склеились: гадаем от магазина — «Домой».
    func testMergedTripGuessesFromTheLastStop() {
        let from = DestinationGuess.origin(.init(isTripActive: true, tripStart: atHome, tripStartedAt: monday(19),
                                                 lastStop: shop, previousEnd: atHome, current: shop))
        XCTAssertEqual(from?.latitude, shop.latitude)
        XCTAssertEqual(guess(from: from, at: 20)?.kind, .home)
    }

    /// Машина подключилась у дома до старта поездки: её точка точнее первой
    /// точки трека — вечером «Домой?» на ходу не будет.
    func testCarConnectedBeforeTheTripUsesItsSeat() {
        let t0 = monday(20)
        let from = DestinationGuess.origin(.init(isTripActive: true, tripStart: nearHome,
                                                 tripStartedAt: t0.addingTimeInterval(60),
                                                 seatedAt: atHome, connectedAt: t0, current: nearHome))
        XCTAssertEqual(from?.latitude, atHome.latitude)
        XCTAssertNil(guess(from: from, at: 20))
    }

    /// Подключились уже в пути — точка подключения не «где сели».
    func testCarConnectedMidTripKeepsTheTripStart() throws {
        let t0 = monday(8)
        let from = DestinationGuess.origin(.init(isTripActive: true, tripStart: atHome, tripStartedAt: t0,
                                                 seatedAt: shop, connectedAt: t0.addingTimeInterval(600),
                                                 current: shop))
        XCTAssertEqual(from?.latitude, atHome.latitude)
        let found = try XCTUnwrap(guess(from: from, at: 8))
        XCTAssertEqual(found.kind, .work)
        XCTAssertEqual(found.minutes, 39)
    }

    /// Прошлая поездка кончилась далеко от старта (машину перегнали) — не она.
    func testFarPreviousEndIsIgnored() {
        let from = DestinationGuess.origin(.init(isTripActive: true, tripStart: shop, tripStartedAt: monday(20),
                                                 previousEnd: atHome, current: shop))
        XCTAssertEqual(from?.latitude, shop.latitude)
    }

    func testOriginOutsideATrip() {
        // Телефон в покое — нынешняя точка; машина без поездки — точка подключения.
        XCTAssertEqual(DestinationGuess.origin(.init(tripStart: atHome, previousEnd: atHome,
                                                     current: nearHome))?.latitude, nearHome.latitude)
        XCTAssertEqual(DestinationGuess.origin(.init(seatedAt: atHome, connectedAt: monday(20),
                                                     current: nearHome))?.latitude, atHome.latitude)
        // Начала поездки ещё нет — нынешняя точка.
        XCTAssertEqual(DestinationGuess.origin(.init(isTripActive: true, current: shop))?.latitude, shop.latitude)
    }

    /// Точка подключения — только с точного фикса после подключения.
    func testSeatNeedsAPreciseFixAfterConnecting() {
        let t0 = monday(20)
        XCTAssertTrue(DestinationGuess.seatFixUsable(isCoarse: false, lastAcceptedAt: t0.addingTimeInterval(3),
                                                     connectedAt: t0))
        XCTAssertFalse(DestinationGuess.seatFixUsable(isCoarse: true, lastAcceptedAt: t0.addingTimeInterval(3),
                                                      connectedAt: t0), "грубая точка")
        XCTAssertFalse(DestinationGuess.seatFixUsable(isCoarse: false, lastAcceptedAt: t0.addingTimeInterval(-60),
                                                      connectedAt: t0), "фикс до подключения")
        XCTAssertFalse(DestinationGuess.seatFixUsable(isCoarse: false, lastAcceptedAt: nil, connectedAt: t0))
    }

    /// Доехали, поездка ещё идёт — «Домой» у дома не предлагаем.
    func testReachedPlaceIsNotSuggested() {
        let guess = DestinationGuess(kind: .home, coordinate: atHome, placeTitle: nil, usual: nil)
        XCTAssertTrue(guess.isReached(from: CLLocationCoordinate2D(latitude: 41.3005, longitude: 69.2405)))
        XCTAssertFalse(guess.isReached(from: nearHome))
        XCTAssertFalse(guess.isReached(from: nil), "без позиции — не «на месте»")
    }

    func testChipMinutesPreferNowThenOwnThenCrowd() {
        var guess = DestinationGuess(kind: .work, coordinate: atHome, placeTitle: nil, usual: 39 * 60, crowdUsual: 50 * 60)
        XCTAssertEqual(guess.minutes, 39)
        guess = DestinationGuess(kind: .work, coordinate: atHome, placeTitle: nil, usual: nil, crowdUsual: 50 * 60)
        XCTAssertEqual(guess.minutes, 50)
        guess = DestinationGuess(kind: .work, coordinate: atHome, placeTitle: nil, usual: nil)
        XCTAssertNil(guess.minutes)
        guess = DestinationGuess(kind: .work, coordinate: atHome, placeTitle: nil, usual: 10)
        XCTAssertEqual(guess.minutes, 1, "меньше минуты — «1 мин», не ноль")
    }

    /// Док — одна цифра из Commute (дубль 16): оценка «сейчас» её не меняет.
    func testDockTimeIsTheCommuteMedian() {
        var guess = DestinationGuess(kind: .work, coordinate: atHome, placeTitle: nil, usual: 53 * 60, crowdUsual: 60 * 60)
        guess.estimate = CommuteEstimate.Estimate(seconds: 54 * 60, jamSeconds: 60)
        XCTAssertEqual(guess.commuteSeconds, 53 * 60)
        XCTAssertEqual(guess.spokenCommuteText,
                       String(format: String(localized: "обычно %@"), SpokenUnits.duration(53 * 60)))
        guess = DestinationGuess(kind: .work, coordinate: atHome, placeTitle: nil, usual: nil, crowdUsual: 60 * 60)
        XCTAssertEqual(guess.commuteSeconds, 60 * 60)
        XCTAssertNil(DestinationGuess(kind: .work, coordinate: atHome, placeTitle: nil, usual: nil).commuteSeconds)
    }
}
