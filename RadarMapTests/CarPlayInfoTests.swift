//
//  CarPlayInfoTests.swift
//  RadarMapTests
//
//  Справка на ходу — баннером с голосом, стоя — окном (аудит 08.12).
//

import XCTest
@testable import RadarMap

final class CarPlayInfoTests: XCTestCase {

    func testMovingGetsABannerParkedGetsAWindow() {
        XCTAssertEqual(CarPlayInfo.channel(speedKmh: 40, threshold: 10), .banner)
        XCTAssertEqual(CarPlayInfo.channel(speedKmh: 10, threshold: 10), .banner)
        XCTAssertEqual(CarPlayInfo.channel(speedKmh: 3, threshold: 10), .window)
        XCTAssertEqual(CarPlayInfo.channel(speedKmh: 0), .window)
    }

    func testBannerFallsBackToTheTitle() {
        XCTAssertEqual(CarPlayInfo.bannerVariants(title: "Дом не задан", message: "Задайте на стоянке"),
                       ["Дом не задан. Задайте на стоянке", "Дом не задан"])
        XCTAssertEqual(CarPlayInfo.bannerVariants(title: "Дом не задан", message: ""), ["Дом не задан"])
    }

    // MARK: - Круг 2 (08.12)

    func testRepliesFollowTheSoundSwitch() {
        XCTAssertTrue(CarPlayInfo.speaksReply(voiceEnabled: true))
        XCTAssertFalse(CarPlayInfo.speaksReply(voiceEnabled: false), "«Без звука» — без голосовых ответов")
    }

    func testArrivalLinesNameThePlaceAndFallBack() {
        let full = CarPlayInfo.arrivalLines(name: "Дом", side: .right)
        XCTAssertEqual(full.count, 2)
        XCTAssertEqual(full[1], ArrivalDoor.phrase(.right))
        XCTAssertTrue(full[0].hasPrefix(ArrivalDoor.phrase(.right)))
        XCTAssertTrue(full[0].hasSuffix("Дом"))
        XCTAssertEqual(CarPlayInfo.arrivalLines(name: "  ", side: nil), [ArrivalDoor.phrase(nil)])
    }

    func testRouteClearedSaysCamerasStayWhileTripGoes() {
        XCTAssertNotEqual(CarPlayInfo.routeClearedText(tripActive: true), CarPlayInfo.routeClearedText(tripActive: false))
    }

    func testOneTimeShowSurvivesACableBlinkButNotTheNextRide() {
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        XCTAssertTrue(CarPlayInfo.stillSpent(at: t0, now: t0.addingTimeInterval(60), window: 1200))
        XCTAssertFalse(CarPlayInfo.stillSpent(at: t0, now: t0.addingTimeInterval(1300), window: 1200))
        XCTAssertFalse(CarPlayInfo.stillSpent(at: nil, now: t0, window: 1200))
        XCTAssertFalse(CarPlayInfo.stillSpent(at: t0, now: t0.addingTimeInterval(-5), window: 1200), "часы назад — не потрачен")
    }

    func testATripSavedAfterTheOfferStartsANewRide() {
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        XCTAssertFalse(CarPlayInfo.stillSpent(at: t0, now: t0.addingTimeInterval(600), window: 1200,
                                              tripSavedAt: t0.addingTimeInterval(300)), "заехал в магазин — спросим снова")
        XCTAssertTrue(CarPlayInfo.stillSpent(at: t0, now: t0.addingTimeInterval(600), window: 1200,
                                             tripSavedAt: t0.addingTimeInterval(-300)))
    }

    // MARK: - «Куда едем?» (09.12)

    /// Не показан — ждёт всё окно, а не одну попытку через 4 с.
    func testDestinationOfferWaitsThroughTheWindow() {
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        XCTAssertTrue(CarPlayInfo.destinationOfferPending(offered: false, connectedAt: t0,
                                                          now: t0.addingTimeInterval(4), window: 300))
        XCTAssertTrue(CarPlayInfo.destinationOfferPending(offered: false, connectedAt: t0,
                                                          now: t0.addingTimeInterval(200), window: 300))
        XCTAssertFalse(CarPlayInfo.destinationOfferPending(offered: false, connectedAt: t0,
                                                           now: t0.addingTimeInterval(301), window: 300))
    }

    func testDestinationOfferStopsOnceShownOrDisconnected() {
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        XCTAssertFalse(CarPlayInfo.destinationOfferPending(offered: true, connectedAt: t0,
                                                           now: t0.addingTimeInterval(10), window: 300))
        XCTAssertFalse(CarPlayInfo.destinationOfferPending(offered: false, connectedAt: nil,
                                                           now: t0, window: 300))
        XCTAssertFalse(CarPlayInfo.destinationOfferPending(offered: false, connectedAt: t0,
                                                           now: t0.addingTimeInterval(-5), window: 300))
    }
}
