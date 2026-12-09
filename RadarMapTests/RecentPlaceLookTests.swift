//
//  RecentPlaceLookTests.swift
//  RadarMapTests
//
//  Значок недавней цели по типу места: дом и работа по точке, заведение по
//  слову вида, точка без имени — булавка, остальное — адрес.
//

import XCTest
@testable import RadarMap

final class RecentPlaceLookTests: XCTestCase {

    private let home = (lat: 41.3110, lon: 69.2790)
    private let work = (lat: 41.3400, lon: 69.3300)

    private func look(_ title: String, _ lat: Double = 41.2000, _ lon: Double = 69.2000) -> RecentPlaceLook {
        RecentPlaceLook.classify(title: title, lat: lat, lon: lon, home: home, work: work)
    }

    func testHomeAndWorkByPointNotByName() {
        XCTAssertEqual(look("улица Беруни, 30а", 41.3112, 69.2791), .home)
        XCTAssertEqual(look("АЗС Мустанг", 41.3401, 69.3302), .work, "у работы заправка — всё равно работа")
        XCTAssertEqual(look("улица Беруни, 30а", 41.3200, 69.2790), .address, "1 км от дома — не дом")
    }

    func testVenueByKindWord() {
        XCTAssertEqual(look("АГНКС Сергели"), .venue(.cng))
        XCTAssertEqual(look("Пропан АГЗС 12"), .venue(.lpg))
        XCTAssertEqual(look("Аптека 999"), .venue(.pharmacy))
        XCTAssertEqual(look("Автосервис на Кольцевой"), .venue(.carRepair))
        XCTAssertEqual(look("Zaryadka Tok"), .venue(.charging))
        XCTAssertEqual(look("Заправка метан"), .venue(.cng), "метан раньше бензина")
        XCTAssertEqual(look("Пропан заправка"), .venue(.lpg))
    }

    func testAddressesStayAddresses() {
        XCTAssertEqual(look("улица Муминов, 7"), .address)
        XCTAssertEqual(look("Юнусабадский район, 4-й квартал"), .address, "местность не угадывается")
        XCTAssertEqual(look("ст. м. Чиланзар"), .address, "метро не угадывается по «м»")
        XCTAssertEqual(look("ул. Вокзальная, 5"), .address, "вокзал — только целым словом")
    }

    func testPlaceholderIsAPoint() {
        XCTAssertEqual(look(""), .point)
        XCTAssertEqual(look("41.31123, 69.27954"), .point)
    }

    func testNoSlotsMeansNoHome() {
        XCTAssertEqual(RecentPlaceLook.classify(title: "улица Иззат", lat: 41.3110, lon: 69.2790,
                                                home: nil, work: nil), .address)
    }
}
