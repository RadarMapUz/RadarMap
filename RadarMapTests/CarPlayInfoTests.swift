//
//  CarPlayInfoTests.swift
//  RadarMapTests
//
//  Справка на ходу — баннером с голосом, стоя — окном (аудит 08.12).
//

import XCTest
@testable import RadarMap

final class CarPlayInfoTests: XCTestCase {

    func testMovingGetsABannerParkedGetsAWindow() {
        XCTAssertEqual(CarPlayInfo.channel(speedKmh: 40, threshold: 10), .banner)
        XCTAssertEqual(CarPlayInfo.channel(speedKmh: 10, threshold: 10), .banner)
        XCTAssertEqual(CarPlayInfo.channel(speedKmh: 3, threshold: 10), .window)
        XCTAssertEqual(CarPlayInfo.channel(speedKmh: 0), .window)
    }

    func testBannerFallsBackToTheTitle() {
        XCTAssertEqual(CarPlayInfo.bannerVariants(title: "Дом не задан", message: "Задайте на стоянке"),
                       ["Дом не задан. Задайте на стоянке", "Дом не задан"])
        XCTAssertEqual(CarPlayInfo.bannerVariants(title: "Дом не задан", message: ""), ["Дом не задан"])
    }
}
