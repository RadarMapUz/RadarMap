//
//  JunctionSchematicTests.swift
//  RadarMapTests
//

import CoreLocation
import XCTest
@testable import RadarMap

final class JunctionSchematicTests: XCTestCase {
    func testRoadSurfaceAndMarkingsStay() {
        XCTAssertTrue(JunctionSchematic.keeps(id: "radar-roads", type: "line", sourceLayer: "roads"))
        XCTAssertTrue(JunctionSchematic.keeps(id: "radar-junction", type: "fill", sourceLayer: "surface"))
        XCTAssertTrue(JunctionSchematic.keeps(id: "radar-stop-line", type: "line", sourceLayer: "paint"))
        XCTAssertTrue(JunctionSchematic.keeps(id: "radar-arrows", type: "symbol", sourceLayer: "arrows"))
        XCTAssertTrue(JunctionSchematic.keeps(id: "radar-signal-icon", type: "symbol", sourceLayer: "surface"))
        XCTAssertTrue(JunctionSchematic.keeps(id: "background", type: "background", sourceLayer: nil))
    }

    func testCityDetailGoes() {
        XCTAssertFalse(JunctionSchematic.keeps(id: "building-3d", type: "fill-extrusion", sourceLayer: "building"))
        XCTAssertFalse(JunctionSchematic.keeps(id: "poi-icons", type: "symbol", sourceLayer: "poi"))
        XCTAssertFalse(JunctionSchematic.keeps(id: "road-name", type: "symbol", sourceLayer: "transportation_name"))
        XCTAssertFalse(JunctionSchematic.keeps(id: "landuse-residential", type: "fill", sourceLayer: "landuse"))
        XCTAssertFalse(JunctionSchematic.keeps(id: "radar-oneway", type: "symbol", sourceLayer: "roads"))
        XCTAssertFalse(JunctionSchematic.keeps(id: "radar-asphalt-grain", type: "fill", sourceLayer: "surface"))
    }
}

final class JunctionSchematicVisibleTests: XCTestCase {
    func testPointsBehindTheCameraAreCut() {
        let node = CLLocationCoordinate2D(latitude: 41.32, longitude: 69.24)
        let behindFar = GeoMath.destination(from: node, bearing: 180, distanceMeters: 60)
        let behindNear = GeoMath.destination(from: node, bearing: 180, distanceMeters: 20)
        let ahead = GeoMath.destination(from: node, bearing: 30, distanceMeters: 70)
        let farAhead = GeoMath.destination(from: node, bearing: 0, distanceMeters: 300)
        let kept = JunctionSchematic.visible([behindFar, behindNear, node, ahead, farAhead], node: node, course: 0)
        XCTAssertEqual(kept.count, 3)
    }
}
