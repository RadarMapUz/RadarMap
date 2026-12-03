//
//  DepartureTimeTests.swift
//  RadarMapTests
//
//  «Выехать в…» (М5): время варианта при выезде позже — тот же проход по
//  рёбрам с другим t₀; без данных о пробках от t₀ ничего не зависит.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class DepartureTimeTests: XCTestCase {

    func testShownTimeMatchesTheVariantFormula() {
        // Граф 1000 с, пробки +200, темп 1,1 на 80 % графа.
        XCTAssertEqual(DepartureTime.shown(travelTime: 1000, delay: 200, paceShare: 0.8, paceFactor: 1.1),
                       1000 + 200 + 1000 * 0.8 * 0.1, accuracy: 1e-9)
        XCTAssertEqual(DepartureTime.shown(travelTime: 1000, delay: nil, paceShare: 1, paceFactor: 1), 1000)
    }

    func testDeparturesFollowTheMenu() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let departures = DepartureTime.departures(now: now, offsets: [15, 30, 60])
        XCTAssertEqual(departures.map { $0.timeIntervalSince(now) }, [900, 1800, 3600])
    }

    func testWithoutTrafficDataDepartureChangesNothing() {
        let points = (0...20).map { CLLocationCoordinate2D(latitude: 41.3 + Double($0) * 0.0009, longitude: 69.28) }
        let lengths = (0..<20).map { i in
            GeoMath.fastDistance(points[i].latitude, points[i].longitude, points[i + 1].latitude, points[i + 1].longitude)
        }
        let edges = EdgeSpeedModel.Route(points: points, distances: lengths, durations: lengths.map { $0 / 12 },
                                         duration: lengths.reduce(0, +) / 12 + 30)!
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        for minutes in [0.0, 15, 30, 60] {
            let time = RouteService.variantTime(points: points, travelTime: edges.totalGraph + 30, edges: edges,
                                                now: now, departure: now.addingTimeInterval(minutes * 60),
                                                live: nil, profile: nil, typical: [:])
            XCTAssertNil(time.delay)
            XCTAssertEqual(time.paceShare, 1)
        }
    }

    func testTextNamesTheClockAndTheDuration() {
        let departure = TypicalTraffic.tashkent.date(from: DateComponents(year: 2026, month: 12, day: 2, hour: 18))!
        let text = DepartureTime.text(departure: departure, seconds: 42 * 60)
        XCTAssertTrue(text.contains(Formatting.clock(departure)), text)
        XCTAssertTrue(text.contains("42"), text)
    }
}
