//
//  NearestCameraReadoutTests.swift
//  RadarMapTests
//
//  «До камеры» — один облик на стоянке, в поездке и в навигации (33H3).
//  Красный — тот же факт, что окно тревоги и тактильный сигнал
//  (isApproachingCamera), в радиусе и с негрубой позицией.
//

import XCTest
@testable import RadarMap

final class NearestCameraReadoutTests: XCTestCase {

    func testRedOnlyInsideTheAlertRadius() {
        XCTAssertTrue(NearestCameraReadout.isAlerting(distance: 250, radius: 400, positionCoarse: false, approaching: true))
        XCTAssertTrue(NearestCameraReadout.isAlerting(distance: 400, radius: 400, positionCoarse: false, approaching: true),
                      "на самой границе радиуса оповещение уже идёт")
        XCTAssertFalse(NearestCameraReadout.isAlerting(distance: 401, radius: 400, positionCoarse: false, approaching: true))
        XCTAssertFalse(NearestCameraReadout.isAlerting(distance: 3000, radius: 400, positionCoarse: false, approaching: true))
    }

    /// Цифра от грубого фикса (кэш при запуске, Wi-Fi в помещении) на
    /// красный права не имеет — даже «внутри» радиуса.
    func testCoarsePositionNeverPaintsRed() {
        XCTAssertFalse(NearestCameraReadout.isAlerting(distance: 100, radius: 400, positionCoarse: true, approaching: true))
    }

    /// Стоим у камеры (тревоги нет) — спокойно, даже у самой камеры
    /// (снимок 08.12: красные «63 м» рядом с «без голоса» у дома).
    func testParkedNoAlarmStaysCalm() {
        XCTAssertFalse(NearestCameraReadout.isAlerting(distance: 63, radius: 400, positionCoarse: false,
                                                       approaching: false))
    }

    /// 10–19 км/ч без поездки: гейты уже тревожат (от directionalMinSpeedKmh,
    /// поездка не нужна) — окно на экране, значит, и чип красный.
    func testSlowDrivingWithoutTripIsRedWhenGatesAlarm() {
        XCTAssertLessThan(AppConfig.directionalMinSpeedKmh, 20, "тревога начинается раньше «похоже, едем»")
        XCTAssertTrue(NearestCameraReadout.isAlerting(distance: 200, radius: 400, positionCoarse: false,
                                                      approaching: true))
    }

    /// Своя камера: окно и тактильный сигнал при ней есть (молчит только
    /// голос) — красное тоже; правило не делает для неё исключения.
    func testFamiliarFollowsTheAlarmWindow() {
        XCTAssertTrue(NearestCameraReadout.isAlerting(distance: 120, radius: 400, positionCoarse: false,
                                                      approaching: true))
    }
}
