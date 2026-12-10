//
//  RecentPlaceLookTests.swift
//  RadarMapTests
//
//  Недавние цели: какие показывать в поиске и вид заведения по слову
//  названия (плитка в Избранном).
//

import XCTest
@testable import RadarMap

final class RecentPlaceLookTests: XCTestCase {

    private let home = (lat: 41.3110, lon: 69.2790)
    private let work = (lat: 41.3400, lon: 69.3300)

    private func kind(_ title: String) -> Venue.Kind? {
        RecentPlaceLook.venueKind(in: title)
    }

    func testVenueByKindWord() {
        XCTAssertEqual(kind("АГНКС Сергели"), .cng)
        XCTAssertEqual(kind("Пропан АГЗС 12"), .lpg)
        XCTAssertEqual(kind("Аптека 999"), .pharmacy)
        XCTAssertEqual(kind("Автосервис на Кольцевой"), .carRepair)
        XCTAssertEqual(kind("Zaryadka Tok"), .charging)
        XCTAssertEqual(kind("Заправка метан"), .cng, "метан раньше бензина")
        XCTAssertEqual(kind("Пропан заправка"), .lpg)
    }

    func testAddressesAreNotVenues() {
        XCTAssertNil(kind("улица Муминов, 7"))
        XCTAssertNil(kind("Юнусабадский район, 4-й квартал"), "местность не угадывается")
        XCTAssertNil(kind("ст. м. Чиланзар"), "метро не угадывается по «м»")
        XCTAssertNil(kind("ул. Вокзальная, 5"), "вокзал — только целым словом")
        XCTAssertNil(kind(""))
    }

    func testSavedPlacesAndHereAreNotRecents() {
        let favorite = (lat: 41.2500, lon: 69.2100)
        func shown(_ lat: Double, _ lon: Double, here: (lat: Double, lon: Double)? = nil) -> Bool {
            RecentPlaceLook.isShown(lat: lat, lon: lon, home: home, work: work, saved: [favorite], here: here)
        }
        XCTAssertFalse(shown(home.lat + 0.0005, home.lon))
        XCTAssertFalse(shown(work.lat, work.lon))
        XCTAssertFalse(shown(favorite.lat, favorite.lon + 0.0005))
        XCTAssertFalse(shown(41.2000, 69.2000, here: (41.2003, 69.2000)))
        XCTAssertTrue(shown(41.2000, 69.2000, here: (41.2100, 69.2000)))
        XCTAssertTrue(shown(41.3200, 69.2790), "1 км от дома — не дом")
        XCTAssertTrue(RecentPlaceLook.isShown(lat: 41.2, lon: 69.2, home: nil, work: nil, saved: [], here: nil))
    }
}
