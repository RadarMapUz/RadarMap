//
//  SearchPlacesTests.swift
//  RadarMapTests
//
//  Имя сохраняемой точки никогда не бывает координатами; ряд «Рядом»
//  показывает все виды, первыми — топливо своей машины.
//

import XCTest
@testable import RadarMap

final class SearchPlacesTests: XCTestCase {

    func testOwnAddressOutranksGeocoder() {
        XCTAssertEqual(PlaceName.choose(own: "ул. Нурафшон, 12", geocoded: "Nurafshon ko'chasi"),
                       "ул. Нурафшон, 12")
    }

    func testGeocoderWhenNoOwnAddress() {
        XCTAssertEqual(PlaceName.choose(own: nil, geocoded: "Ташкент-Сити"), "Ташкент-Сити")
        XCTAssertEqual(PlaceName.choose(own: "  ", geocoded: "Ташкент-Сити"), "Ташкент-Сити")
    }

    func testNothingUsableMeansNoName() {
        XCTAssertNil(PlaceName.choose(own: nil, geocoded: nil))
        XCTAssertNil(PlaceName.choose(own: "", geocoded: "41.31123, 69.27954"))
    }

    func testCoordinatesAreNeverAName() {
        XCTAssertTrue(PlaceName.looksLikeCoordinates("41.31123, 69.27954"))
        XCTAssertTrue(PlaceName.looksLikeCoordinates("-33.8,151.2"))
        XCTAssertTrue(PlaceName.looksLikeCoordinates("41,31123; 69,27954"))
        XCTAssertFalse(PlaceName.looksLikeCoordinates("ул. Навои, 12"))
        XCTAssertFalse(PlaceName.looksLikeCoordinates("Дом 7, 2"))
        XCTAssertEqual(PlaceName.shown("41.31123, 69.27954"), PlaceName.placeholder)
        XCTAssertEqual(PlaceName.shown("Дача"), "Дача")
    }

    func testGeocodedNameFallsBackToStreetAndHouse() {
        XCTAssertEqual(PlaceName.geocoded(name: "Чорсу базар", street: "Навои", house: "1"), "Чорсу базар")
        XCTAssertEqual(PlaceName.geocoded(name: nil, street: "Навои", house: "1"), "Навои, 1")
        XCTAssertEqual(PlaceName.geocoded(name: "41.3, 69.2", street: "Навои", house: nil), "Навои")
        XCTAssertNil(PlaceName.geocoded(name: nil, street: nil, house: " "))
    }

    /// Заглушка хранится пустым именем — не зависит от языка; показ — на текущем.
    func testPlaceholderIsStoredLanguageIndependent() {
        XCTAssertEqual(PlaceName.stored(nil), "")
        XCTAssertEqual(PlaceName.stored("41.31123, 69.27954"), "")
        XCTAssertEqual(PlaceName.stored(" ул. Мукими, 7 "), "ул. Мукими, 7")
        XCTAssertEqual(PlaceName.shown(""), PlaceName.placeholder)
        XCTAssertTrue(PlaceName.isPlaceholder(""))
    }

    func testPlaceholderIsRecognisedForLateFill() {
        XCTAssertTrue(PlaceName.isPlaceholder(PlaceName.placeholder))
        XCTAssertTrue(PlaceName.isPlaceholder("41.31123, 69.27954"))
        XCTAssertFalse(PlaceName.isPlaceholder("ул. Мукими, 7"))
    }

    func testChipsShowEveryKindOnce() {
        let kinds = VenueChips.kinds(first: [.charging])
        XCTAssertEqual(kinds.count, Venue.Kind.quick.count)
        XCTAssertEqual(Set(kinds.map(\.rawValue)).count, kinds.count)
    }

    func testChipsLeadWithOwnFuel() {
        XCTAssertEqual(VenueChips.kinds(first: [.charging]).first, .charging)
        XCTAssertEqual(Array(VenueChips.kinds(first: [.cng, .fuel]).prefix(2)), [.cng, .fuel])
        XCTAssertEqual(VenueChips.kinds(first: [.fuel]), Venue.Kind.quick)
    }

    func testChipsIgnoreKindsOutsideTheRow() {
        XCTAssertEqual(VenueChips.kinds(first: [.hotel, .lpg]).first, .lpg)
        XCTAssertFalse(VenueChips.kinds(first: [.hotel]).contains(.hotel))
    }
}
