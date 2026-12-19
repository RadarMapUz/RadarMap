//
//  SpeedBandsTests.swift
//  RadarMapTests
//
//  «Скорость в пути»: доли по метрам, проценты складываются в 100, куски
//  трека не рвут линию.
//

import XCTest
@testable import RadarMap

final class SpeedBandsTests: XCTestCase {

    private func point(_ lon: Double, _ kmh: Double) -> TrackPoint {
        TrackPoint(lat: 41.3, lon: lon, speedKmh: kmh)
    }

    func testBandEdgesBelongToTheUpperBand() {
        XCTAssertEqual(SpeedBands.band(39.9), .slow)
        XCTAssertEqual(SpeedBands.band(40), .city)
        XCTAssertEqual(SpeedBands.band(89), .fast)
        XCTAssertEqual(SpeedBands.band(90), .highway)
        XCTAssertEqual(SpeedBands.band(180), .highway)
    }

    func testSplitIsByDistanceNotByPoints() {
        // Десять точек стоянки на месте и один длинный отрезок по трассе.
        var track = (0..<10).map { _ in point(69.20, 0) }
        track.append(point(69.30, 100))
        track.append(point(69.40, 100))
        let split = SpeedBands.split([track])
        XCTAssertEqual(split.share(.slow), 0)
        XCTAssertEqual(split.share(.highway), 0.5, accuracy: 0.01)
    }

    func testPercentsAddUpToHundred() {
        let thirds = SpeedBands.Split(meters: [.slow: 1, .city: 1, .fast: 1])
        XCTAssertEqual(thirds.percents.values.reduce(0, +), 100)
        let skewed = SpeedBands.Split(meters: [.slow: 11.4, .city: 13.4, .fast: 25.6, .highway: 49.6])
        XCTAssertEqual(skewed.percents.values.reduce(0, +), 100)
        XCTAssertEqual(skewed.percents[.highway], 50)
        XCTAssertTrue(SpeedBands.Split().percents.isEmpty)
    }

    func testRunsShareTheirJoints() {
        let track = [point(69.20, 20), point(69.21, 20), point(69.22, 70), point(69.23, 70), point(69.24, 20)]
        let runs = SpeedBands.runs(track)
        XCTAssertEqual(runs.first?.range.lowerBound, 0)
        XCTAssertEqual(runs.last?.range.upperBound, track.count - 1)
        for (a, b) in zip(runs, runs.dropFirst()) {
            XCTAssertEqual(a.range.upperBound, b.range.lowerBound)
            XCTAssertNotEqual(a.band, b.band)
        }
        XCTAssertTrue(SpeedBands.runs([point(69.2, 10)]).isEmpty)
    }

    func testRangeLabels() {
        XCTAssertNil(SpeedBands.range(.slow).low)
        XCTAssertEqual(SpeedBands.range(.slow).high, 40)
        XCTAssertEqual(SpeedBands.range(.fast).low, 60)
        XCTAssertNil(SpeedBands.range(.highway).high)
    }
}
