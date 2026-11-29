//
//  StyleReloadPolicyTests.swift
//  RadarMapTests
//
//  Смена офлайн ↔ онлайн при маршруте ждёт остановки или настоящей пропажи
//  тайлов (план 29.11, 2.2); день ↔ ночь, дома и «Места» — сразу.
//

import XCTest
@testable import RadarMap

final class StyleReloadPolicyTests: XCTestCase {

    private typealias Policy = StyleReloadPolicy

    func testOfflineSwitchWaitsWhileDrivingARoute() {
        XCTAssertFalse(Policy.reloadsNow(.offline, routeActive: true, speedKmh: 60, incompleteFor: nil))
        XCTAssertFalse(Policy.reloadsNow(.offline, routeActive: true, speedKmh: 60, incompleteFor: 3),
                       "пара недорисованных кадров — ещё не пропажа")
    }

    func testOfflineSwitchHappensOnAStop() {
        XCTAssertTrue(Policy.reloadsNow(.offline, routeActive: true, speedKmh: 0, incompleteFor: nil))
        XCTAssertTrue(Policy.reloadsNow(.offline, routeActive: true,
                                        speedKmh: AppConfig.styleReloadStopKmh - 0.1, incompleteFor: nil))
        XCTAssertFalse(Policy.reloadsNow(.offline, routeActive: true,
                                         speedKmh: AppConfig.styleReloadStopKmh, incompleteFor: nil))
        XCTAssertTrue(Policy.reloadsNow(.offline, routeActive: true, speedKmh: .nan, incompleteFor: nil),
                      "скорость неизвестна — как стоим")
    }

    func testOfflineSwitchHappensWhenTilesStoppedComing() {
        XCTAssertTrue(Policy.reloadsNow(.offline, routeActive: true, speedKmh: 90,
                                        incompleteFor: AppConfig.styleReloadTileStallSeconds))
    }

    /// Потолок отсрочки: ошибочный тайл движок считает дорисованным, и карта
    /// могла бы остаться серой на ходу до самой остановки.
    func testDeferralHasAHardCapWhateverTheFramesSay() {
        XCTAssertFalse(Policy.reloadsNow(.offline, routeActive: true, speedKmh: 90, incompleteFor: nil,
                                         deferredFor: AppConfig.styleReloadMaxDeferSeconds - 1))
        XCTAssertTrue(Policy.reloadsNow(.offline, routeActive: true, speedKmh: 90, incompleteFor: nil,
                                        deferredFor: AppConfig.styleReloadMaxDeferSeconds))
    }

    func testWithoutARouteEverythingReloadsAtOnce() {
        XCTAssertTrue(Policy.reloadsNow(.offline, routeActive: false, speedKmh: 90, incompleteFor: nil))
    }

    func testThemeHousesAndPlacesNeverWait() {
        for cause in [Policy.Cause.theme, .houses, .places] {
            XCTAssertTrue(Policy.reloadsNow(cause, routeActive: true, speedKmh: 90, incompleteFor: nil))
        }
    }
}
