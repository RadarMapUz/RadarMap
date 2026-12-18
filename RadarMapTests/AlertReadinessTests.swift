//
//  AlertReadinessTests.swift
//  RadarMapTests
//
//  «Оповещения включены» — только когда это правда; без доступа и без базы
//  строки нет (их объясняет плашка сверху).
//

import XCTest
@testable import RadarMap

final class AlertReadinessTests: XCTestCase {

    private func resolve(authorized: Bool = true, always: Bool = true, hasLocation: Bool = true,
                         muted: Bool = false, camerasLoaded: Bool = true,
                         idleNotifications: Bool = true) -> AlertReadiness? {
        AlertReadiness.resolve(authorized: authorized, always: always, hasLocation: hasLocation,
                               muted: muted, camerasLoaded: camerasLoaded, idleNotifications: idleNotifications)
    }

    func testReadyOnlyWhenEverythingWorks() {
        XCTAssertEqual(resolve(), .ready)
    }

    func testNoAccessOrNoDatabaseLeavesItToTheBanner() {
        XCTAssertNil(resolve(authorized: false))
        XCTAssertNil(resolve(camerasLoaded: false))
        XCTAssertNil(resolve(authorized: false, hasLocation: false, muted: true))
    }

    func testWithoutPositionWeAreLocatingWhateverElse() {
        XCTAssertEqual(resolve(hasLocation: false), .locating)
        XCTAssertEqual(resolve(always: false, hasLocation: false, muted: true), .locating)
    }

    func testMutedBeatsScreenOnly() {
        XCTAssertEqual(resolve(muted: true), .muted)
        XCTAssertEqual(resolve(always: false, muted: true), .muted)
    }

    /// Уведомления вне поездки выключены или запрещены — «включены» не говорим.
    func testNoIdleNotificationsIsTripOnly() {
        XCTAssertEqual(resolve(idleNotifications: false), .tripOnly)
        XCTAssertEqual(resolve(muted: true, idleNotifications: false), .muted)
        XCTAssertEqual(resolve(always: false, idleNotifications: false), .screenOnly)
    }

    func testWhenInUseIsScreenOnlyNeverReady() {
        XCTAssertEqual(resolve(always: false), .screenOnly)
    }
}
