//
//  IconMotionTests.swift
//  RadarMapTests
//

import XCTest
@testable import RadarMap

final class IconMotionTests: XCTestCase {
    func testShareFliesUpAndWaitsForTheFlight() {
        XCTAssertEqual(IconMotionKind.for(symbol: "square.and.arrow.up"), .flyUp)
        XCTAssertEqual(IconMotionKind.for(symbol: Icon.export), .flyUp)
        XCTAssertNotNil(IconMotionKind.flyUp.actionDelay)
    }

    func testOnlyTheFlightDelaysTheAction() {
        for kind in [IconMotionKind.none, .bounce, .drop, .pop, .nudge, .wiggle, .spin] {
            XCTAssertNil(kind.actionDelay, "\(kind)")
        }
    }

    func testCloseAndBackStayStill() {
        XCTAssertEqual(IconMotionKind.for(symbol: "xmark"), .none)
        XCTAssertEqual(IconMotionKind.for(symbol: "chevron.left"), .none)
    }

    func testMeaningfulMotions() {
        XCTAssertEqual(IconMotionKind.for(symbol: "star.fill"), .pop)
        XCTAssertEqual(IconMotionKind.for(symbol: "location.fill"), .nudge)
        XCTAssertEqual(IconMotionKind.for(symbol: "bell.fill"), .wiggle)
        XCTAssertEqual(IconMotionKind.for(symbol: "speaker.slash.fill"), .wiggle)
        XCTAssertEqual(IconMotionKind.for(symbol: "trash"), .drop)
        XCTAssertEqual(IconMotionKind.for(symbol: "arrow.clockwise"), .spin)
        XCTAssertEqual(IconMotionKind.for(symbol: "magnifyingglass"), .bounce)
    }
}
