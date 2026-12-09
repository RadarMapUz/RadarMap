//
//  AccuracyHaloTests.swift
//  RadarMapTests
//
//  Ореол точности GPS у значка «я»: только при плохом фиксе, радиус по метрам с потолками.
//

import XCTest
@testable import RadarMap

final class AccuracyHaloTests: XCTestCase {

    func testNoHaloWhenAccuracyIsGoodOrUnknown() {
        for accuracy in [-1.0, 0, 5, 24.9, AppConfig.accuracyHaloThresholdMeters] {
            XCTAssertNil(AccuracyHalo.radiusPoints(accuracyMeters: accuracy, metersPerPoint: 1), "\(accuracy)")
        }
    }

    func testRadiusFollowsMetersOnTheGround() throws {
        let near = try XCTUnwrap(AccuracyHalo.radiusPoints(accuracyMeters: 40, metersPerPoint: 1))
        XCTAssertEqual(Double(near), 40, accuracy: 1e-9)
        let zoomedOut = try XCTUnwrap(AccuracyHalo.radiusPoints(accuracyMeters: 80, metersPerPoint: 2))
        XCTAssertEqual(Double(zoomedOut), 40, accuracy: 1e-9)
    }

    func testRadiusIsCapped() throws {
        let huge = try XCTUnwrap(AccuracyHalo.radiusPoints(accuracyMeters: 5_000, metersPerPoint: 0.1))
        XCTAssertEqual(huge, AppConfig.accuracyHaloMaxPoints)
        let tiny = try XCTUnwrap(AccuracyHalo.radiusPoints(accuracyMeters: 30, metersPerPoint: 100))
        XCTAssertEqual(tiny, AppConfig.accuracyHaloMinPoints)
    }

    func testBadScaleGivesNoHalo() {
        XCTAssertNil(AccuracyHalo.radiusPoints(accuracyMeters: 60, metersPerPoint: 0))
    }
}
