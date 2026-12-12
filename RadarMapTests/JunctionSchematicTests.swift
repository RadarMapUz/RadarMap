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
    private let node = CLLocationCoordinate2D(latitude: 41.32, longitude: 69.24)

    func testPointsBehindTheCameraAreNotVisible() {
        let behindFar = GeoMath.destination(from: node, bearing: 180, distanceMeters: 60)
        let behindNear = GeoMath.destination(from: node, bearing: 180, distanceMeters: 20)
        let farAhead = GeoMath.destination(from: node, bearing: 0, distanceMeters: 300)
        XCTAssertFalse(JunctionSchematic.isVisible(behindFar, node: node, course: 0))
        XCTAssertTrue(JunctionSchematic.isVisible(behindNear, node: node, course: 0))
        XCTAssertFalse(JunctionSchematic.isVisible(farAhead, node: node, course: 0))
    }

    /// Длинный подъезд из двух вершин: линия начинается у нижней кромки, а не с узла.
    func testLongSegmentIsCutAtTheEdge() {
        let start = GeoMath.destination(from: node, bearing: 180, distanceMeters: 200)
        let end = GeoMath.destination(from: node, bearing: 0, distanceMeters: 100)
        let line = JunctionSchematic.clipped([start, end], node: node, course: 0)
        let first = try! XCTUnwrap(line.first)
        let behind = GeoMath.fastDistance(first.latitude, first.longitude, node.latitude, node.longitude)
        XCTAssertEqual(behind, JunctionSchematic.behindMeters, accuracy: JunctionSchematic.clipStepMeters + 0.5)
        XCTAssertGreaterThan(line.count, 10)
    }

    func testSchematicIsAlwaysNight() {
        XCTAssertFalse(JunctionSchematic.daylight(interface: true, schematic: true))
        XCTAssertTrue(JunctionSchematic.daylight(interface: true, schematic: false))
    }

    func testLargeJunctionsZoomOutMore() {
        XCTAssertLessThan(JunctionSchematic.minZoom(reason: .multiLevel), JunctionSchematic.minZoom(reason: .crossroads))
    }
}
