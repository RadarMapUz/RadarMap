//
//  SearchRankTests.swift
//  RadarMapTests
//
//  Один счёт поиска (план 03.12, 7.9) и склейка своих ответов с Apple (7.10).
//

import CoreLocation
import XCTest
@testable import RadarMap

final class SearchRankTests: XCTestCase {

    private func jw(_ a: String, _ b: String) -> Double { SearchRank.jaroWinkler(Array(a.utf8), Array(b.utf8)) }

    func testJaroWinkler() {
        XCTAssertEqual(jw("martha", "marhta"), 0.961, accuracy: 0.001)
        XCTAssertEqual(jw("dixon", "dicksonx"), 0.813, accuracy: 0.001)
        XCTAssertEqual(jw("hamza", "hamza"), 1)
        XCTAssertGreaterThanOrEqual(jw("chrsu", "charsu"), AppConfig.searchShortWordJaroWinkler, "«чрсу» — «Чорсу»")
        XCTAssertLessThan(jw("uch", "ukk"), AppConfig.searchShortWordJaroWinkler)
        XCTAssertEqual(jw("", "abc"), 0)
    }

    func testMatchOutweighsFieldAndFieldOutweighsDistance() {
        // Точное имя дальше — выше начала слова рядом; основное имя — выше другого.
        let exactFar = SearchRank.text(match: 1, field: .primary, extraWords: 0, optionalWords: 0)
            + SearchRank.place(distance: 20_000, urban: true, type: .street, own: 0, hinted: false)
        let prefixNear = SearchRank.text(match: 0.9, field: .primary, extraWords: 0, optionalWords: 0)
            + SearchRank.place(distance: 0, urban: true, type: .street, own: 0, hinted: false)
        XCTAssertGreaterThan(exactFar, prefixNear)
        XCTAssertGreaterThan(SearchRank.Field.primary.weight, SearchRank.Field.alias.weight)
        XCTAssertGreaterThan(SearchRank.Field.alias.weight, SearchRank.Field.brand.weight)
        XCTAssertGreaterThan(SearchRank.Field.brand.weight, SearchRank.Field.old.weight)
        XCTAssertGreaterThan(SearchRank.RowType.metro.weight, SearchRank.RowType.street.weight)
        XCTAssertGreaterThan(SearchRank.RowType.street.weight, SearchRank.RowType.house.weight)
        XCTAssertGreaterThan(SearchRank.RowType.house.weight, SearchRank.RowType.other.weight)
    }

    func testProximityAndDecay() {
        XCTAssertEqual(SearchRank.proximity(0, urban: true), 1)
        XCTAssertEqual(SearchRank.proximity(5_000, urban: true), exp(-1), accuracy: 1e-9)
        XCTAssertEqual(SearchRank.proximity(30_000, urban: false), exp(-1), accuracy: 1e-9)
        XCTAssertEqual(SearchRank.proximity(nil, urban: true), 0)
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        XCTAssertEqual(SearchRank.recentWeight(visitedAt: now, now: now), 1)
        XCTAssertEqual(SearchRank.recentWeight(visitedAt: now.addingTimeInterval(-30 * 86_400), now: now), 0.5, accuracy: 1e-9)
        XCTAssertEqual(SearchRank.recentWeight(visitedAt: nil, now: now), 0.5, accuracy: 1e-9)
    }

    func testOwnPlaceCountsOnlyNearby() {
        let home = CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28)
        let personal = [SearchRank.Personal(coordinate: home, weight: 1)]
        XCTAssertEqual(SearchRank.own(CLLocationCoordinate2D(latitude: 41.3105, longitude: 69.28), personal), 1)
        XCTAssertEqual(SearchRank.own(CLLocationCoordinate2D(latitude: 41.32, longitude: 69.28), personal), 0)
    }

    func testPersonalIsPinnedPlusDecayedRecents() {
        // Один сбор «своего» на телефон и машину: закреплённые — вес 1,
        // недавние — по давности.
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let home = CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28)
        let shop = CLLocationCoordinate2D(latitude: 41.33, longitude: 69.25)
        let monthAgo = now.addingTimeInterval(-AppConfig.searchOwnHalfLifeDays * 86_400)
        let personal = SearchRank.personal(pinned: [home], recents: [(shop, monthAgo)], now: now)
        XCTAssertEqual(personal.count, 2)
        XCTAssertEqual(personal[0], SearchRank.Personal(coordinate: home, weight: 1))
        XCTAssertEqual(personal[1].weight, 0.5, accuracy: 1e-9)
        XCTAssertTrue(SearchRank.personal(pinned: [], recents: [], now: now).isEmpty)
    }

    func testSamePlaceFromTwoSources() {
        let point = CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28)
        let near = CLLocationCoordinate2D(latitude: 41.3102, longitude: 69.28)
        let far = CLLocationCoordinate2D(latitude: 41.312, longitude: 69.28)
        XCTAssertTrue(SearchRank.isSamePlace(("Alisher Navoiy ko'chasi", point), ("улица Алишера Навои", near)))
        XCTAssertTrue(SearchRank.isSamePlace(("Mega Planet", point), ("Мега Планет", near)))
        XCTAssertFalse(SearchRank.isSamePlace(("Mega Planet", point), ("Мега Планет", far)), "дальше 50 м — разные")
        XCTAssertFalse(SearchRank.isSamePlace(("Mega Planet", point), ("Korzinka", near)), "рядом, но другое")
    }
}
