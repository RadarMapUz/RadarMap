//
//  SignalAheadTests.swift
//  RadarMapTests
//

import CoreLocation
import XCTest
@testable import RadarMap

final class SignalAheadTests: XCTestCase {
    private let start = CLLocationCoordinate2D(latitude: 41.30, longitude: 69.24)
    private var route: [CLLocationCoordinate2D] {
        (0...10).map { GeoMath.destination(from: start, bearing: 0, distanceMeters: Double($0) * 100) }
    }
    private var cumulative: [Double] { (0...10).map { Double($0) * 100 } }

    private func beside(_ along: Double, offset: Double) -> CLLocationCoordinate2D {
        let onLine = GeoMath.destination(from: start, bearing: 0, distanceMeters: along)
        return GeoMath.destination(from: onLine, bearing: 90, distanceMeters: offset)
    }

    func testNearestSignalAheadOnTheRoute() {
        let signals = [beside(450, offset: 8), beside(300, offset: 12), beside(120, offset: 5)]
        let hit = SignalAhead.next(signals: signals, route: route, cumulative: cumulative, progress: 200)
        XCTAssertEqual(hit?.along ?? 0, 300, accuracy: 1)
    }

    func testSignalsOffTheRouteOrBehindAreIgnored() {
        let signals = [beside(300, offset: 80), beside(150, offset: 3)]
        XCTAssertNil(SignalAhead.next(signals: signals, route: route, cumulative: cumulative, progress: 200))
    }

    func testTooFarAheadIsSilent() {
        let signals = [beside(950, offset: 3)]
        XCTAssertNil(SignalAhead.next(signals: signals, route: route, cumulative: cumulative, progress: 0))
    }

    func testRounding() {
        XCTAssertEqual(SignalAhead.rounded(237), 250)
        XCTAssertEqual(SignalAhead.rounded(212), 200)
        XCTAssertEqual(SignalAhead.rounded(64), 60)
    }
}

final class RouteRailPlacementTests: XCTestCase {
    func testRailFitsBetweenPanels() {
        let rail = MapFrameState.rail(top: 300, bottom: 800)
        XCTAssertEqual(rail?.lowerBound, 300 + AppConfig.routeRailGap)
        XCTAssertEqual(rail?.upperBound, 800 - AppConfig.routeRailGap)
    }

    func testNoRailInANarrowGap() {
        XCTAssertNil(MapFrameState.rail(top: 300, bottom: 400))
    }

    /// У правого края плашка уходит налево от светофора — не под кнопки.
    func testPillMovesLeftNearTheRightEdge() {
        XCTAssertTrue(SignalAhead.pillOnLeft(screenX: 300, width: 400))
        XCTAssertFalse(SignalAhead.pillOnLeft(screenX: 150, width: 400))
        XCTAssertFalse(SignalAhead.pillOnLeft(screenX: 300, width: 0), "кадра ещё нет — как прежде, справа")
    }
}
