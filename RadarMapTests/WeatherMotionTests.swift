//
//  WeatherMotionTests.swift
//  RadarMapTests
//

import XCTest
@testable import RadarMap

final class WeatherMotionTests: XCTestCase {
    func testSnowAndRainFallUnderAPlainCloud() {
        XCTAssertEqual(WeatherMotion(symbol: "snow").falling, .snow)
        XCTAssertEqual(WeatherMotion(symbol: "snow").liveSymbol, "cloud")
        XCTAssertEqual(WeatherMotion(symbol: "rain").falling, .rain)
        XCTAssertEqual(WeatherMotion(symbol: "thunder").falling, .storm)
    }

    func testEveryHazardSymbolMoves() {
        for hazard in [WeatherToday.Hazard.ice, .snow, .fog, .storm, .dust, .wind, .rainHeavy, .frost, .heat] {
            XCTAssertTrue(WeatherMotion(symbol: WeatherToday.symbol(hazard)).isLive, "\(hazard)")
        }
    }

    func testCalmWeatherStaysStill() {
        XCTAssertFalse(WeatherMotion(symbol: "cloud").isLive)
        XCTAssertFalse(WeatherMotion(symbol: "moon").isLive)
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
