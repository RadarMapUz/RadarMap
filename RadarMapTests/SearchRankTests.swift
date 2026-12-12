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

    /// «beruni» у Навои: город и вокзал Беруни за 700 км (Каракалпакстан) —
    /// ниже одноимённых метро, массива и улицы в Ташкенте. «Самарканд» —
    /// одноимённого места рядом нет, город по-прежнему первым.
    func testFarPlaceDoesNotOutrankNearPlaceOfSameName() {
        let near = CLLocationCoordinate2D(latitude: 41.3223, longitude: 69.2400)
        let streets = #"""
        {"version":1,"streets":[\#
        {"n":"Beruniy shoh ko'chasi","h":[\#((1...111).map { "\"\($0)\"" }.joined(separator: ","))],\#
        "p":[\#((0..<111).map { $0 == 0 ? "4132185,6923049" : "1,0" }.joined(separator: ","))]},\#
        {"n":"Samarqand Darvoza koʻchasi","h":[\#((1...200).map { "\"\($0)\"" }.joined(separator: ","))],\#
        "p":[\#((0..<200).map { $0 == 0 ? "4132000,6923500" : "1,0" }.joined(separator: ","))]}]}
        """#
        let cell = VenueBook(venues: [Venue(kind: .metro, name: "Беруни", point: .init(latitude: 41.34462, longitude: 69.20620)),
                                      Venue(kind: .place, name: "Беруни-1", point: .init(latitude: 41.33252, longitude: 69.22233)),
                                      Venue(kind: .mall, name: "Самарканд Дарваза", point: .init(latitude: 41.3160, longitude: 69.2310))])
        let country = VenueBook(venues: [Venue(kind: .place, name: "Беруни", point: .init(latitude: 41.69449, longitude: 60.74966)),
                                         Venue(kind: .place, name: "Самарканд", point: .init(latitude: 39.65, longitude: 66.96)),
                                         Venue(kind: .station, name: "Беруни", point: .init(latitude: 41.68448, longitude: 60.73668))]
                                + (0..<40).map { Venue(kind: .place, name: "Кишлак \($0)", point: .init(latitude: 40, longitude: 65)) })
        let index = SearchIndex(book: AddressBook.decode(Data(streets.utf8)),
                                venues: cell.adding(country: country, cell: "262_498_v"))
        func title(_ row: SearchIndex.Row) -> String {
            switch row {
            case .address(let address): return address.title
            case .venue(let venue): return "\(venue.name) \(venue.kind)"
            }
        }
        for query in ["beruni", "Беруни"] {
            let rows = index.search(query, near: near).rows.map(title)
            let farCity = rows.firstIndex(of: "Беруни place"), farStation = rows.firstIndex(of: "Беруни station")
            for local in ["Беруни metro", "Беруни-1 place", "Beruniy shoh ko'chasi"] {
                guard let position = rows.firstIndex(of: local) else { return XCTFail("«\(query)»: нет \(local) в \(rows)") }
                if let farCity { XCTAssertLessThan(position, farCity, "«\(query)»: \(local) ниже города за 700 км: \(rows)") }
                if let farStation { XCTAssertLessThan(position, farStation, "«\(query)»: \(local) ниже вокзала за 700 км: \(rows)") }
            }
        }
        XCTAssertEqual(index.search("Самарканд", near: near).rows.first.map(title), "Самарканд place",
                       "рядом одноимённого места нет — город первым")
    }

    func testOtherRegionNeedsANearPlaceAtLeastAsStrong() {
        let far = AppConfig.searchOtherRegionMeters + 1
        let full = AppConfig.searchWeightImportance + AppConfig.searchWeightOtherRegion
        XCTAssertEqual(SearchRank.otherRegion(distance: far, text: 12, nearPlaceText: 12, importance: 1), full, accuracy: 1e-9)
        XCTAssertEqual(SearchRank.otherRegion(distance: far, text: 12, nearPlaceText: 11.4, importance: 1), 0,
                       "рядом только с лишним словом — дальнее не трогаем")
        XCTAssertEqual(SearchRank.otherRegion(distance: far, text: 12, nearPlaceText: nil, importance: 1), 0)
        XCTAssertEqual(SearchRank.otherRegion(distance: 100_000, text: 12, nearPlaceText: 12, importance: 1), 0,
                       "соседняя область — не чужой регион")
        XCTAssertEqual(SearchRank.otherRegion(distance: nil, text: 12, nearPlaceText: 12, importance: 1), 0)
        let near = SearchRank.nearPlaceText([(text: 12, distance: 3_800, type: .metro),
                                             (text: 13, distance: 3_000, type: .other),
                                             (text: 12.5, distance: 20_000, type: .landmark),
                                             (text: 11.4, distance: 1_900, type: .landmark)])
        XCTAssertEqual(near, 12, "заведение и место дальше 10 км не в счёт")
        XCTAssertNil(SearchRank.nearPlaceText([(text: 12, distance: nil, type: .metro)]))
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
