//
//  AccuracyHaloTests.swift
//  RadarMapTests
//
//  Ореол точности GPS у значка «я»: когда он есть и какого размера.
//

import XCTest
@testable import RadarMap

final class AccuracyHaloTests: XCTestCase {

    private func meters(allowed: Bool = true, fix: Double = 5, coarse: Bool = false, coarseAccuracy: Double = -1,
                        stale: Bool = false) -> Double? {
        AccuracyHalo.meters(allowed: allowed, fixAccuracy: fix, isCoarse: coarse, coarseAccuracy: coarseAccuracy,
                            isStale: stale)
    }

    func testGoodOrUnknownAccuracyHasNoHalo() {
        for accuracy in [-1.0, 0, 5, AppConfig.accuracyHaloThresholdMeters] {
            XCTAssertNil(meters(fix: accuracy), "\(accuracy)")
        }
    }

    func testPoorFixShowsItsAccuracyCapped() {
        XCTAssertEqual(meters(fix: 40), 40)
        XCTAssertEqual(meters(fix: 5_000), AppConfig.accuracyHaloMaxMeters)
    }

    func testCoarsePositionUsesTheRejectedFixAccuracy() {
        XCTAssertEqual(meters(fix: 5, coarse: true, coarseAccuracy: 120), 120)
        XCTAssertEqual(meters(fix: 5, coarse: true, coarseAccuracy: 900), AppConfig.accuracyHaloMaxMeters)
        XCTAssertNil(meters(fix: 80, coarse: true, coarseAccuracy: -1), "точность отброшенного неизвестна")
    }

    func testStaleSignalIsAtTheCeiling() {
        XCTAssertEqual(meters(fix: 5, stale: true), AppConfig.accuracyHaloMaxMeters)
    }

    func testTileAndClusterNeverShowIt() {
        XCTAssertNil(meters(allowed: false, fix: 80))
        XCTAssertNil(meters(allowed: false, fix: 5, stale: true))
    }

    func testScaleKeepsTheLongestAxisInBounds() {
        XCTAssertEqual(AccuracyHalo.scale(longestPoints: 400) * 400, AppConfig.accuracyHaloMaxPoints, accuracy: 1e-6)
        XCTAssertEqual(AccuracyHalo.scale(longestPoints: 4) * 4, AppConfig.accuracyHaloMinPoints, accuracy: 1e-6)
        XCTAssertEqual(AccuracyHalo.scale(longestPoints: 50), 1)
        XCTAssertEqual(AccuracyHalo.scale(longestPoints: 0), 1)
    }
}
