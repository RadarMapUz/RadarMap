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

    /// 11.12 в машине: светофор правее карточки манёвра, плашка справа от
    /// него помещается — встаёт справа; у самой карточки — переходит или снимается.
    func testPillStaysOutOfTheSystemCard() {
        let clear = CGRect(x: 300, y: 0, width: 700, height: 470)
        let pill = CGSize(width: 90, height: 30)
        XCTAssertEqual(SignalAhead.pillSide(at: CGPoint(x: 400, y: 200), pill: pill, offset: 12,
                                            viewWidth: 1000, clear: clear), false)
        XCTAssertEqual(SignalAhead.pillSide(at: CGPoint(x: 940, y: 200), pill: pill, offset: 12,
                                            viewWidth: 1000, clear: clear), true,
                       "у правого края — слева, как прежде")
        XCTAssertNil(SignalAhead.pillSide(at: CGPoint(x: 400, y: 5), pill: pill, offset: 12,
                                          viewWidth: 1000, clear: clear),
                     "у верхней кромки плашка не помещается — подписи нет")
        XCTAssertNil(SignalAhead.pillSide(at: CGPoint(x: 250, y: 200), pill: pill, offset: 12,
                                          viewWidth: 1000, clear: clear),
                     "светофор под карточкой: справа плашка заходит под неё")
    }

    /// Светофор у самого поворота — подписи нет: у перекрёстка своя выноска.
    func testNoLabelAtTheManeuverJunction() {
        XCTAssertTrue(SignalAhead.isAtManeuver(signalAlong: 1000, maneuverAlong: 1030))
        XCTAssertFalse(SignalAhead.isAtManeuver(signalAlong: 800, maneuverAlong: 1030))
        XCTAssertFalse(SignalAhead.isAtManeuver(signalAlong: 1000, maneuverAlong: nil))
    }
}
