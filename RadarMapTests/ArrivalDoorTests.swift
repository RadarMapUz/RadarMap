//
//  ArrivalDoorTests.swift
//  RadarMapTests
//
//  Хвост до двери (план 03.12, 2.5): флаг после прибытия, сторона цели.
//

import XCTest
import CoreLocation
@testable import RadarMap

final class ArrivalDoorTests: XCTestCase {

    private let here = CLLocationCoordinate2D(latitude: 41.3000, longitude: 69.2800)

    func testSideByCrossProduct() {
        let east = CLLocationCoordinate2D(latitude: 41.3000, longitude: 69.2810)
        let west = CLLocationCoordinate2D(latitude: 41.3000, longitude: 69.2790)
        let north = CLLocationCoordinate2D(latitude: 41.3010, longitude: 69.2800)
        XCTAssertEqual(ArrivalDoor.side(from: here, course: 0, to: east), .right)
        XCTAssertEqual(ArrivalDoor.side(from: here, course: 0, to: west), .left)
        XCTAssertEqual(ArrivalDoor.side(from: here, course: 180, to: east), .left)
        XCTAssertNil(ArrivalDoor.side(from: here, course: 0, to: north))
        XCTAssertNil(ArrivalDoor.side(from: here, course: -1, to: east))
    }

    func testDoorOnlyWhenTheLineStopsShort() {
        let near = CLLocationCoordinate2D(latitude: 41.3003, longitude: 69.2800)   // ~33 м
        let far = CLLocationCoordinate2D(latitude: 41.3000, longitude: 69.2812)    // ~100 м к востоку
        XCTAssertNil(ArrivalDoor.make(routeEnd: here, destination: near, here: here, course: 0))
        let door = ArrivalDoor.make(routeEnd: here, destination: far, here: here, course: 0)
        XCTAssertNotNil(door)
        XCTAssertEqual(door?.side, .right)
    }

    func testFlagStaysUntilStoppedAtTheTargetOrGone() throws {
        let target = CLLocationCoordinate2D(latitude: 41.3000, longitude: 69.2812)
        let door = try XCTUnwrap(ArrivalDoor.make(routeEnd: here, destination: target, here: here, course: 0))
        // Едем к двери — держим; стоим у конца линии в 100 м — держим.
        XCTAssertTrue(door.keeps(here: here, speedKmh: 12))
        XCTAssertTrue(door.keeps(here: here, speedKmh: 0))
        // Встали у цели — флаг снят.
        let atTarget = CLLocationCoordinate2D(latitude: 41.30005, longitude: 69.2811)
        XCTAssertFalse(door.keeps(here: atTarget, speedKmh: 0))
        XCTAssertTrue(door.keeps(here: atTarget, speedKmh: 15))
        // Уехали на 300 м — тоже.
        let gone = CLLocationCoordinate2D(latitude: 41.3030, longitude: 69.2812)
        XCTAssertFalse(door.keeps(here: gone, speedKmh: 40))
    }

    func testPhraseNamesTheSide() {
        XCTAssertNotEqual(ArrivalDoor.phrase(.right), ArrivalDoor.phrase(.left))
        XCTAssertEqual(ArrivalDoor.phrase(nil), String(localized: "Вы прибыли"))
    }
}
