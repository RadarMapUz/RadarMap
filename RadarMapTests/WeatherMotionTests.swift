//
//  WeatherMotionTests.swift
//  RadarMapTests
//

import XCTest
@testable import RadarMap

final class WeatherMotionTests: XCTestCase {
    func testSnowAndRainFallUnderAPlainCloud() {
        XCTAssertEqual(WeatherMotion(symbol: "cloud.snow.fill").falling, .snow)
        XCTAssertEqual(WeatherMotion(symbol: "cloud.snow.fill").liveSymbol, "cloud.fill")
        XCTAssertEqual(WeatherMotion(symbol: "cloud.heavyrain.fill").falling, .rain)
        XCTAssertEqual(WeatherMotion(symbol: "cloud.bolt.rain.fill").falling, .storm)
    }

    func testEveryHazardSymbolMoves() {
        for hazard in [WeatherToday.Hazard.ice, .snow, .fog, .storm, .dust, .wind, .rainHeavy, .frost, .heat] {
            XCTAssertTrue(WeatherMotion(symbol: WeatherToday.symbol(hazard)).isLive, "\(hazard)")
        }
    }

    func testCalmWeatherStaysStill() {
        XCTAssertFalse(WeatherMotion(symbol: "cloud.fill").isLive)
        XCTAssertFalse(WeatherMotion(symbol: "moon.stars.fill").isLive)
    }

    func testDropsStayInsideTheTile() {
        for falling in [WeatherMotion.Falling.snow, .rain, .storm] {
            for drop in WeatherMotion.drops(for: falling) {
                XCTAssertTrue((0.15...0.85).contains(drop.x))
                XCTAssertTrue((0..<1).contains(drop.phase))
                XCTAssertGreaterThan(drop.speed, 0)
            }
        }
    }

    func testLightningIsRare() {
        let flashes = stride(from: 0.0, to: 17, by: 0.01).filter(WeatherMotion.isFlash).count
        XCTAssertLessThan(Double(flashes) / 1700, 0.06)
    }
}
