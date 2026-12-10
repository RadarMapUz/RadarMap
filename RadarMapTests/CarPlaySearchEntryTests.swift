//
//  CarPlaySearchEntryTests.swift
//  RadarMapTests
//
//  Вход в поиск адреса в машине: лупа есть везде, где можно выбрать цель, а
//  запрещённое на ходу отвечает причиной и альтернативой (владелец 09.11:
//  «поиска в карплейе нет, кнопки там нету»).
//

import CoreLocation
import XCTest
@testable import RadarMap

final class CarPlaySearchEntryTests: XCTestCase {

    private typealias E = CarPlaySearchEntry

    private func screens() -> [E.Screen] {
        [false, true].flatMap { trip in [false, true].flatMap { route in
            [false, true].flatMap { panning in [false, true].map { previewing in
                E.Screen(tripActive: trip, routeActive: route, panning: panning, previewing: previewing)
            } }
        } }
    }

    private func contains(_ bar: E.BarLayout, destinations route: Bool) -> Bool {
        (bar.leading + bar.trailing).contains(.destinations)
    }

    // MARK: - Лупа в любом состоянии

    func testSearchButtonIsInEveryState() {
        for screen in screens() {
            XCTAssertTrue(contains(E.bar(screen), destinations: screen.routeActive), "\(screen)")
        }
    }

    func testBarNeverExceedsTheTemplateLimit() {
        for screen in screens() {
            let bar = E.bar(screen)
            XCTAssertLessThanOrEqual(bar.leading.count, E.barSideLimit, "\(screen)")
            XCTAssertLessThanOrEqual(bar.trailing.count, E.barSideLimit, "\(screen)")
        }
    }

    func testParkedWithoutTripHasTheFullBar() {
        let bar = E.bar(.init(tripActive: false, routeActive: false, panning: false, previewing: false))
        XCTAssertEqual(bar.leading, [.trip(active: false), .sound])
        XCTAssertEqual(bar.trailing, [.destinations])
    }

    func testTripWithoutRouteKeepsSearch() {
        let bar = E.bar(.init(tripActive: true, routeActive: false, panning: false, previewing: false))
        XCTAssertEqual(bar.leading, [.trip(active: true), .sound])
        XCTAssertEqual(bar.trailing, [.destinations])
    }

    func testGuidingKeepsSearchAndStop() {
        let bar = E.bar(.init(tripActive: true, routeActive: true, panning: false, previewing: false))
        XCTAssertEqual(bar.leading, [.trip(active: true), .sound])
        XCTAssertEqual(bar.trailing, [.destinations])
    }

    func testEveryBarButtonStandsOnce() {
        // Одно действие — одно место: в баре нет двух одинаковых кнопок, а
        // «Отметить» — только кнопкой карты (CarPlayMapButtons).
        for screen in screens() {
            let all = E.bar(screen).leading + E.bar(screen).trailing
            XCTAssertEqual(Set(all).count, all.count, "\(screen)")
        }
    }

    // MARK: - Осмотр

    func testPanningKeepsDoneAndSearch() {
        let bar = E.bar(.init(tripActive: true, routeActive: false, panning: true, previewing: false))
        XCTAssertEqual(bar.trailing, [.panDone], "выход из осмотра — обязательно в баре")
        XCTAssertEqual(bar.leading, [.destinations])
    }

    func testOpeningFromPanningClosesItFirst() {
        XCTAssertEqual(E.open(panning: true), .afterClosingPanning)
        XCTAssertEqual(E.open(panning: false), .now)
    }

    func testLeavingPanningBringsTheFullBarBack() {
        let inPanning = E.bar(.init(tripActive: true, routeActive: true, panning: true, previewing: false))
        let after = E.bar(.init(tripActive: true, routeActive: true, panning: false, previewing: false))
        XCTAssertNotEqual(inPanning, after)
        XCTAssertEqual(after.leading.count + after.trailing.count, 3)
    }

    // MARK: - Выбор маршрута

    func testPreviewKeepsCancelAndSearch() {
        let bar = E.bar(.init(tripActive: false, routeActive: true, panning: false, previewing: true))
        XCTAssertEqual(bar.leading, [.cancelPreview])
        XCTAssertEqual(bar.trailing, [.destinations])
    }

    // MARK: - Кэш отправленного бара

    func testUnchangedStateIsNotResentAndClearedCacheIs() {
        let screen = E.Screen(tripActive: true, routeActive: false, panning: false, previewing: false)
        var sent: E.BarLayout?
        XCTAssertNotEqual(E.bar(screen), sent, "первая отправка")
        sent = E.bar(screen)
        XCTAssertEqual(E.bar(screen), sent, "то же состояние не шлём: каждая отправка съедает тап")
        sent = nil   // resendButtons: возврат из другого приложения, показ корня
        XCTAssertNotEqual(E.bar(screen), sent, "после сброса — снова")
    }

    func testSoundIsNotPartOfTheLayoutKey() {
        // Значок звука сравнивается отдельно (sentSound); раскладка от него не зависит.
        let screen = E.Screen(tripActive: false, routeActive: false, panning: false, previewing: false)
        XCTAssertEqual(E.bar(screen).leading.filter { $0 == .sound }.count, 1)
    }

    // MARK: - Сетка «Куда»

    func testHomeAndWorkKeepTheirPlacesInEveryCase() {
        // Касание «по памяти»: Дом — первая плитка, Работа — вторая, с маршрутом
        // и без, сколько бы ни было недавних (каркас C6).
        for route in [false, true] {
            for panel in [false, true] {
                for stop in [false, true] {
                    for stops in 0...2 {
                        for recents in 0...8 {
                            let tiles = E.grid(routeActive: route, routeMenuInPanel: panel, stopEndsRoute: stop,
                                               slots: 2, stops: stops, recents: recents, limit: 8)
                            XCTAssertEqual(Array(tiles.prefix(2)), [.slot(0), .slot(1)])
                            XCTAssertEqual(tiles[2 + stops], .search, "поиск — сразу за топливом")
                            XCTAssertLessThanOrEqual(tiles.count, 8)
                            XCTAssertEqual(Set(tiles).count, tiles.count)
                        }
                    }
                }
            }
        }
    }

    func testGuidingGridKeepsHomeWorkAndCancelOnHybrid() {
        // Плитки маршрута — последними, место у них берут недавние.
        let tiles = E.grid(routeActive: true, slots: 2, stops: 2, recents: 8, limit: 8)
        XCTAssertEqual(tiles, [.slot(0), .slot(1), .stop(0), .stop(1), .search, .overview, .cameras, .cancelRoute])
    }

    func testRouteTilesNeverPushOutRecentsBeforeTheyFit() {
        let tiles = E.grid(routeActive: true, slots: 2, stops: 1, recents: 8, limit: 8)
        XCTAssertEqual(tiles, [.slot(0), .slot(1), .stop(0), .search, .recent(0), .overview, .cameras, .cancelRoute])
    }

    func testRouteMenuInPanelIsNotRepeatedInTheGrid() {
        // Панель «…» уже держит «Завершить маршрут» и камеры впереди —
        // освободившиеся места уходят недавним.
        let tiles = E.grid(routeActive: true, routeMenuInPanel: true, slots: 2, stops: 2, recents: 8, limit: 8)
        XCTAssertEqual(tiles, [.slot(0), .slot(1), .stop(0), .stop(1), .search, .recent(0), .recent(1), .recent(2)])
        XCTAssertFalse(tiles.contains(.overview), "«Весь маршрут» — в панели «…»")
        XCTAssertFalse(tiles.contains(.cancelRoute))
        XCTAssertFalse(tiles.contains(.cameras))
    }

    func testTheGridIsAlwaysCalledWhereTo() {
        XCTAssertEqual(E.destinationsTitle(routeActive: true, routeMenuInPanel: false), String(localized: "Куда"))
        XCTAssertEqual(E.destinationsTitle(routeActive: true, routeMenuInPanel: true), String(localized: "Куда"))
        XCTAssertEqual(E.destinationsTitle(routeActive: false, routeMenuInPanel: false), String(localized: "Куда"))
    }

    func testPanelChangeDoesNotResendTheBar() {
        // Подпись лупы всегда «Куда»: панель «…» на экране бара ничего не меняет,
        // а лишняя переотправка кнопок теряет касание на головном устройстве.
        let without = E.bar(.init(tripActive: true, routeActive: true, panning: false, previewing: false))
        let with = E.bar(.init(tripActive: true, routeActive: true, panning: false, previewing: false,
                               routeMenuInPanel: true))
        XCTAssertEqual(without, with)
    }

    func testWithoutPanelTheGridKeepsTheOnlyWayToCancel() {
        // До iOS 27 и без сессии панели нет: отмена маршрута — только здесь.
        let tiles = E.grid(routeActive: true, routeMenuInPanel: false, slots: 2, stops: 0, recents: 0, limit: 8)
        XCTAssertTrue(tiles.contains(.cancelRoute))
        XCTAssertTrue(tiles.contains(.cameras))
    }

    func testGridHasNoCancelWhileStopEndsTheRoute() {
        // Идёт поездка — маршрут снимает ■ в баре, обзор и камеры остаются здесь.
        let tiles = E.grid(routeActive: true, routeMenuInPanel: false, stopEndsRoute: true,
                           slots: 2, stops: 0, recents: 0, limit: 8)
        XCTAssertEqual(tiles, [.slot(0), .slot(1), .search, .overview, .cameras])
    }

    func testPanelFlagWithoutRouteChangesNothing() {
        XCTAssertEqual(E.grid(routeActive: false, routeMenuInPanel: true, slots: 2, stops: 1, recents: 8, limit: 8),
                       E.grid(routeActive: false, routeMenuInPanel: false, slots: 2, stops: 1, recents: 8, limit: 8))
    }

    func testGridWithoutRouteHasRecentsInTheFreePlaces() {
        let tiles = E.grid(routeActive: false, slots: 2, stops: 1, recents: 8, limit: 8)
        XCTAssertEqual(tiles, [.slot(0), .slot(1), .stop(0), .search, .recent(0), .recent(1), .recent(2), .recent(3)])
    }

    // MARK: - Стоянка и ход

    func testParkedOpensTheKeyboard() {
        XCTAssertEqual(E.searchTap(keyboardLimited: false), .keyboard)
    }

    func testMovingGivesAlternativesInsteadOfADeadTile() {
        XCTAssertEqual(E.searchTap(keyboardLimited: true), .alternatives)
    }

    func testMovingListAddsOnlyWhatTheGridLacksAndTheHintLast() {
        let rows = E.movingRows(keyboardLimited: true, categories: 4, limit: 12)
        XCTAssertEqual(rows, [.category(0), .category(1), .category(2), .category(3), .voice])
    }

    func testStoppingAddsTheKeyboardRowFirst() {
        let rows = E.movingRows(keyboardLimited: false, categories: 1, limit: 12)
        XCTAssertEqual(rows, [.typeAddress, .category(0), .voice])
    }

    func testShortCarListKeepsTheHint() {
        XCTAssertEqual(E.movingRows(keyboardLimited: true, categories: 6, limit: 3), [.category(0), .category(1), .voice])
        XCTAssertEqual(E.movingRows(keyboardLimited: true, categories: 0, limit: 12), [.voice], "путь «скажите Siri» есть всегда")
        XCTAssertTrue(E.movingRows(keyboardLimited: true, categories: 3, limit: 0).isEmpty)
    }

    func testMovingKindsSkipTheGridStops() {
        // АЗС уже плиткой в сетке — в списке её нет; повторы списка — тоже.
        XCTAssertEqual(E.movingCategories(gridStops: [.fuel, .pharmacy], extra: [.pharmacy, .atm, .parking, .atm]),
                       [.atm, .parking])
        XCTAssertEqual(E.movingCategories(gridStops: [], extra: [.pharmacy, .atm]), [.pharmacy, .atm])
    }

    func testOwnAnswerGoesFirstWhenItIsSure() {
        XCTAssertTrue(E.replyBeforeApple(ownStrong: true, ownCount: 3, online: true))
        XCTAssertFalse(E.replyBeforeApple(ownStrong: false, ownCount: 3, online: true), "догадка ждёт Apple")
        XCTAssertFalse(E.replyBeforeApple(ownStrong: true, ownCount: 0, online: true))
        XCTAssertTrue(E.replyBeforeApple(ownStrong: false, ownCount: 0, online: false), "без сети ждать нечего")
    }

    // MARK: - Дом/Работа

    func testUnsetSlotAssignsParkedAndExplainsMoving() {
        XCTAssertEqual(E.slotTap(hasPlace: false, keyboardLimited: false), .assign)
        XCTAssertEqual(E.slotTap(hasPlace: false, keyboardLimited: true), .explain)
    }

    func testSetSlotRoutesEvenWithoutKeyboard() {
        XCTAssertEqual(E.slotTap(hasPlace: true, keyboardLimited: true), .route)
    }

    // MARK: - Выбор результата

    func testNoRouteGoesStraightToChoice() {
        XCTAssertEqual(E.pick(routeActive: false, previewing: false), .route)
    }

    func testReplacingTheGoalAsksStopOrNew() {
        XCTAssertEqual(E.pick(routeActive: true, previewing: false), .askStopOrReplace)
    }

    func testPhoneRouteDuringSearchIsReplacedWithoutAQuestion() {
        // Телефон построил маршрут, в машине открылся выбор, цель ещё не утверждена.
        XCTAssertEqual(E.pick(routeActive: true, previewing: true), .route)
    }

    // MARK: - Пределы списков

    func testListLimitFollowsTheTemplate() {
        XCTAssertEqual(E.listLimit(own: 10, maximumItemCount: 24), 10)
        XCTAssertEqual(E.listLimit(own: 10, maximumItemCount: 6), 6, "на ходу предел шаблона меньше")
    }

    func testMovingListNeverExceedsTheTemplate() {
        for limit in [0, 1, 3, 6, 12] {
            let rows = E.movingRows(keyboardLimited: false, categories: 6, limit: limit)
            XCTAssertLessThanOrEqual(rows.count, limit)
        }
    }

    func testMovingListKeepsTheHintUnderTheSmallestLimit() {
        XCTAssertEqual(E.movingRows(keyboardLimited: true, categories: 6, limit: 1), [.voice])
    }

    // MARK: - Источники

    private struct P: Equatable { let id: Int }

    private func merge(own: [Int], apple: [Int], limit: Int = 10) -> [Int] {
        E.merged(own: own.map(P.init), apple: apple.map(P.init), limit: limit, appleSlots: 3,
                 isSame: { $0 == $1 }).map(\.id)
    }

    func testOfflineIsOwnOnly() {
        XCTAssertEqual(merge(own: [1, 2, 3], apple: []), [1, 2, 3])
    }

    func testOwnBeforeApple() {
        XCTAssertEqual(merge(own: [1, 2], apple: [3, 4]), [1, 2, 3, 4])
    }

    func testAppleKeepsItsPlacesWhenOwnFillsTheList() {
        XCTAssertEqual(merge(own: Array(1...10), apple: [11, 12, 13, 14]),
                       [1, 2, 3, 4, 5, 6, 7, 11, 12, 13])
    }

    func testOwnFillsWhatAppleDidNotUse() {
        XCTAssertEqual(merge(own: Array(1...10), apple: [11]), [1, 2, 3, 4, 5, 6, 7, 8, 9, 11])
    }

    func testSamePlaceFromAppleIsDropped() {
        XCTAssertEqual(merge(own: [1, 2], apple: [2, 3]), [1, 2, 3])
    }

    func testMergeRespectsAnyLimit() {
        for limit in 0...12 {
            XCTAssertLessThanOrEqual(merge(own: Array(1...10), apple: Array(11...20), limit: limit).count, limit)
        }
    }

    func testEmptyAnswerNamesTheReason() {
        XCTAssertEqual(E.empty(online: true), .retry)
        XCTAssertEqual(E.empty(online: false), .offline)
    }

    func testFindWhileSearchingWaitsInsteadOfSayingNothing() {
        XCTAssertEqual(E.listRequest(searching: true), .whenReady)
        XCTAssertEqual(E.listRequest(searching: false), .now)
    }

    // MARK: - Запрос

    func testQueryIsTrimmedAndCapped() {
        XCTAssertEqual(E.normalized("  Навои 12\n", maxLength: 120), "Навои 12")
        XCTAssertEqual(E.normalized(String(repeating: "ў", count: 500), maxLength: 120).count, 120)
    }

    func testVeryShortQueryIsNotSearched() {
        XCTAssertFalse(E.isSearchable(""))
        XCTAssertFalse(E.isSearchable("н"))
        XCTAssertTrue(E.isSearchable("юн"))
    }

    // MARK: - Ответ шаблону и двойные нажатия

    func testReplyIsDeliveredExactlyOnce() {
        var calls = 0
        let reply = CarPlaySearchReply<Int> { _ in calls += 1 }
        reply([])
        reply([1])
        XCTAssertEqual(calls, 1, "машина отключилась, потом пришёл запоздавший ответ — один вызов")
    }

    func testDoubleTapIsSwallowedWhileThePushIsFlying() {
        let start = Date(timeIntervalSince1970: 1_000)
        XCTAssertTrue(E.pushAllowed(startedAt: nil, now: start, guardSeconds: 1.5))
        XCTAssertFalse(E.pushAllowed(startedAt: start, now: start.addingTimeInterval(0.4), guardSeconds: 1.5))
        XCTAssertTrue(E.pushAllowed(startedAt: start, now: start.addingTimeInterval(1.5), guardSeconds: 1.5),
                      "ответа системы может и не быть — замок отпускает время")
    }

    func testDoubleTapOnAResultBuildsOneRoute() {
        var taps = CarPlayTapGuard()
        let place = SavedPlace(title: "Навои, 12", lat: 41.3, lon: 69.2)
        XCTAssertTrue(taps.begin(CarPlayTapGuard.routeKey(place)))
        XCTAssertFalse(taps.begin(CarPlayTapGuard.routeKey(place)))
    }

    /// Плитка «Поиска на ходу»: тема машины главнее, неизвестная — по дню
    /// карты; ночью никогда не светлый тинт.
    func testMovingTileFollowsTheCarTheme() {
        let tone = IconTone.route
        let day = (tone.fillPair.light, tone.glyphPair.light), night = (tone.fillPair.dark, tone.glyphPair.dark)
        func tile(_ car: Bool?, _ daylight: Bool) -> (UInt32, UInt32) {
            let t = E.movingTile(tone, carIsDark: car, isDaylight: daylight)
            return (t.plate, t.glyph)
        }
        XCTAssertTrue(tile(true, true) == night, "тёмная машина днём — ночная плитка")
        XCTAssertTrue(tile(false, false) == day, "светлая машина ночью — дневная плитка")
        XCTAssertTrue(tile(nil, false) == night, "тема машины неизвестна, ночь — ночная плитка")
        XCTAssertTrue(tile(nil, true) == day, "тема машины неизвестна, день — дневная плитка")
    }
}

/// Свой индекс на запросах из машины: письменности, длина, язык.
final class CarPlaySearchQueryTests: XCTestCase {

    private let near = CLLocationCoordinate2D(latitude: 41.3111, longitude: 69.2797)

    private let addresses = #"""
    {"version":1,"streets":[\#
    {"n":"Amir Temur shoh ko'chasi","h":["5","51"],"p":[4131000,6928000,100,0],"a":["Амира Темура проспект"]},\#
    {"n":"Mirzo Ulug'bek shoh ko'chasi","h":["2"],"p":[4132000,6933000]},\#
    {"n":"O'zbekiston ovozi ko'chasi","h":["14"],"p":[4131500,6927000]}]}
    """#

    private func index() throws -> SearchIndex {
        SearchIndex(book: try XCTUnwrap(AddressBook.decode(Data(addresses.utf8))), venues: nil)
    }

    private func found(_ query: String, line: UInt = #line) throws -> [String] {
        let normal = CarPlaySearchEntry.normalized(query, maxLength: AppConfig.carPlaySearchMaxQueryLength)
        return try index().search(normal, near: near, streetLimit: 5, venueLimit: 5).addresses.map(\.street)
    }

    func testRussianCyrillic() throws {
        XCTAssertEqual(try found("Амира Темура").first, "Amir Temur shoh ko'chasi")
    }

    func testUzbekLatinWithApostrophe() throws {
        XCTAssertEqual(try found("Mirzo Ulug'bek").first, "Mirzo Ulug'bek shoh ko'chasi")
    }

    func testUzbekLatinWithoutApostrophe() throws {
        XCTAssertEqual(try found("Mirzo Ulugbek").first, "Mirzo Ulug'bek shoh ko'chasi")
    }

    func testUzbekCyrillic() throws {
        XCTAssertEqual(try found("Мирзо Улуғбек").first, "Mirzo Ulug'bek shoh ko'chasi")
    }

    func testLongFullUzbekNameAndHouse() throws {
        XCTAssertEqual(try found("O‘zbekiston ovozi ko‘chasi 14").first, "O'zbekiston ovozi ko'chasi")
    }

    func testLongRussianPhrase() throws {
        XCTAssertEqual(try found("город Ташкент проспект Амира Темура 51").first, "Amir Temur shoh ko'chasi")
    }

    func testOverlongQueryIsAnsweredAndDoesNotCrash() throws {
        let long = String(repeating: "Mirzo Ulug'bek shoh ko'chasi ", count: 30)
        XCTAssertNoThrow(try found(long))
    }

    func testUnknownAddressFindsNothing() throws {
        XCTAssertEqual(try found("Қўқонбой гузари"), [])
    }
}
