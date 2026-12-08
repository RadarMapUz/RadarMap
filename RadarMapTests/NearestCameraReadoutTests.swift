//
//  NearestCameraReadoutTests.swift
//  RadarMapTests
//
//  «До камеры» — один облик на стоянке, в поездке и в навигации (33H3).
//  Красный — только когда камера звучит или прозвучит: в радиусе, позиция
//  не грубая, едем (поездка или «похоже, едем»), камера не своя.
//

import XCTest
@testable import RadarMap

final class NearestCameraReadoutTests: XCTestCase {

    func testRedOnlyInsideTheAlertRadius() {
        XCTAssertTrue(NearestCameraReadout.isAlerting(distance: 250, radius: 400, positionCoarse: false, mayAlarm: true))
        XCTAssertTrue(NearestCameraReadout.isAlerting(distance: 400, radius: 400, positionCoarse: false, mayAlarm: true),
                      "на самой границе радиуса оповещение уже идёт")
        XCTAssertFalse(NearestCameraReadout.isAlerting(distance: 401, radius: 400, positionCoarse: false, mayAlarm: true))
        XCTAssertFalse(NearestCameraReadout.isAlerting(distance: 3000, radius: 400, positionCoarse: false, mayAlarm: true))
    }

    /// Цифра от грубого фикса (кэш при запуске, Wi-Fi в помещении) на
    /// красный права не имеет — даже «внутри» радиуса.
    func testCoarsePositionNeverPaintsRed() {
        XCTAssertFalse(NearestCameraReadout.isAlerting(distance: 100, radius: 400, positionCoarse: true, mayAlarm: true))
    }

    /// Стоя без поездки голоса нет — и красного нет, даже у самой камеры
    /// (снимок 08.12: красные «63 м» рядом с «без голоса» у дома).
    func testParkedWithoutTripStaysCalm() {
        XCTAssertFalse(NearestCameraReadout.mayAlarm(tripActive: false, probablyDriving: false, familiar: false))
        XCTAssertFalse(NearestCameraReadout.isAlerting(distance: 63, radius: 400, positionCoarse: false,
                                                       mayAlarm: false))
    }

    /// Едем без поездки («похоже, едем») — красный остаётся.
    func testProbablyDrivingKeepsRed() {
        XCTAssertTrue(NearestCameraReadout.mayAlarm(tripActive: false, probablyDriving: true, familiar: false))
        XCTAssertTrue(NearestCameraReadout.mayAlarm(tripActive: true, probablyDriving: false, familiar: false))
    }

    /// Своя камера — без голоса, значит и без красного, даже в поездке.
    func testFamiliarCameraNeverRed() {
        XCTAssertFalse(NearestCameraReadout.mayAlarm(tripActive: true, probablyDriving: true, familiar: true))
    }
}
