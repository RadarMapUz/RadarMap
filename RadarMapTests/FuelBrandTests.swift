//
//  FuelBrandTests.swift
//  RadarMapTests
//
//  Одна сеть заправок — одно имя на экране, как бы её ни записали в OSM.
//

import XCTest
import CoreLocation
@testable import RadarMap

final class FuelBrandTests: XCTestCase {

    /// Шесть написаний из файла заведений Ташкента — одно имя.
    func testUzbekneftegazSpellingsBecomeOne() {
        let shown = String(localized: "Узбекнефтегаз")
        for name in ["UzbekNefteGaz", "UzbekNeftGaz", "УзбекНефтеГаз", "UZBEKNEFTEGAZ", "UzNefteGaz", "Uzbekneftgaz"] {
            XCTAssertEqual(FuelBrand.canonical(name), shown, name)
        }
    }

    func testOtherChainsAndCaseVariants() {
        XCTAssertEqual(FuelBrand.canonical("TATNEFT"), String(localized: "Татнефть"))
        XCTAssertEqual(FuelBrand.canonical("Мустанг"), "Mustang")
        XCTAssertEqual(FuelBrand.canonical("MUSTANG"), "Mustang")
        XCTAssertEqual(FuelBrand.canonical("Intran Servis"), "Intran Service")
        XCTAssertEqual(FuelBrand.canonical("METAN"), String(localized: "Метан"))
    }

    /// Незнакомое и составное имя («Uzgazoil Солнечный АЗС№20») — как записано.
    func testUnknownOrCompoundNamesStay() {
        XCTAssertNil(FuelBrand.canonical("Pegas petrol"))
        XCTAssertNil(FuelBrand.canonical("Uzgazoil Солнечный АЗС№20"))
    }

    /// Сводится только показ заправок: имя записи и другие виды не трогаем.
    func testOnlyFuelTitlesAreCanonical() {
        let point = CLLocationCoordinate2D(latitude: 41.3, longitude: 69.2)
        let fuel = Venue(kind: .fuel, name: "UZBEKNEFTEGAZ", point: point)
        XCTAssertEqual(fuel.title, String(localized: "Узбекнефтегаз"))
        XCTAssertEqual(fuel.name, "UZBEKNEFTEGAZ")
        let shop = Venue(kind: .supermarket, name: "METAN", point: point)
        XCTAssertEqual(shop.title, "METAN")
    }
}
