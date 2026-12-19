//
//  TripMapFrameTests.swift
//  RadarMapTests
//
//  Рамка снимка карты для карточки: трек целиком внутри, пропорция кадра
//  точная, трек по центру полосы, которую не срежет ни один формат.
//

import MapKit
import XCTest
@testable import RadarMap

final class TripMapFrameTests: XCTestCase {

    private let points = [MKMapPoint(x: 1_000, y: 1_000), MKMapPoint(x: 5_000, y: 1_200)]

    func testKeepsTheTrackInsideAndTheAspect() {
        let rect = TripMapFrame.rect(points: points, aspect: 1.35)
        XCTAssertEqual(rect.size.width / rect.size.height, 1.35, accuracy: 1e-6)
        for point in points { XCTAssertTrue(rect.contains(point)) }
    }

    func testTrackIsCentredWithPadding() {
        let rect = TripMapFrame.rect(points: points, aspect: 1.35)
        XCTAssertEqual(rect.midY, 1_100, accuracy: 1e-6)
        XCTAssertEqual(rect.midX, 3_000, accuracy: 1e-6)
        XCTAssertGreaterThan(points.map(\.y).min()! - rect.minY, rect.size.height * 0.1)
    }

    /// Высокий снимок, рамка ленты срезает верх и низ: трек остаётся в полосе.
    func testTrackFitsTheWidestBand() {
        let tall = [MKMapPoint(x: 1_000, y: 1_000), MKMapPoint(x: 1_400, y: 9_000)]
        for track in [points, tall] {
            let rect = TripMapFrame.rect(points: track, aspect: 0.85, trackAspect: 1.7)
            XCTAssertEqual(rect.size.width / rect.size.height, 0.85, accuracy: 1e-6)
            let bandHeight = rect.size.width / 1.7
            let bandTop = rect.midY - bandHeight / 2
            for point in track {
                XCTAssertGreaterThanOrEqual(point.y, bandTop - 1e-6)
                XCTAssertLessThanOrEqual(point.y, bandTop + bandHeight + 1e-6)
            }
        }
    }

    func testSinglePlaceStillGetsAVisibleArea() {
        let rect = TripMapFrame.rect(points: [MKMapPoint(x: 10, y: 10)], aspect: 1.35)
        XCTAssertGreaterThan(rect.size.height, 0)
        XCTAssertGreaterThan(rect.size.width, 0)
    }
}
