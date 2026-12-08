//
//  MapNavTextTests.swift
//  RadarMapTests
//
//  Чистые правила карты по каркасам 08.12: строка выбора маршрута, ряд
//  полос в карточке манёвра, число камер, топливо в «Перед дальней дорогой».
//

import XCTest
@testable import RadarMap

final class MapNavTextTests: XCTestCase {

    /// Причина ярлыка и прибытие — одной строкой; причины нет — одно прибытие.
    func testChoiceLineJoinsReasonAndArrival() {
        let both = RoutePanel.choiceLine(reason: "Знакомый · поездок этим путём: 12", arrival: "19:38")
        XCTAssertTrue(both.hasPrefix("Знакомый · поездок этим путём: 12 · "), both)
        XCTAssertTrue(both.hasSuffix("19:38"), both)
        let bare = RoutePanel.choiceLine(reason: nil, arrival: "19:38")
        XCTAssertFalse(bare.contains("Знакомый"))
        XCTAssertTrue(bare.hasSuffix("19:38"))
        XCTAssertEqual(RoutePanel.choiceLine(reason: "", arrival: "19:38"), bare, "пустая причина — не причина")
    }

    /// Число камер — числом в начале строки (форма слова — из каталога).
    func testCamerasTextStartsWithCount() {
        XCTAssertTrue(RoutePanel.camerasText(3).hasPrefix("3"))
        XCTAssertTrue(RoutePanel.camerasText(0).hasPrefix("0"))
    }

    /// Фраза над рядом полос — только при пяти и больше: меньше считается взглядом.
    func testLanePhraseOnlyForManyLanes() {
        XCTAssertFalse(ManeuverBanner.showsLanePhrase(laneCount: 4))
        XCTAssertTrue(ManeuverBanner.showsLanePhrase(laneCount: 5))
    }

    /// Ряд прямого проезда ближе манёвра — он первым; дальше — ряд манёвра.
    func testLaneNoticeFirstWhileCloser() {
        XCTAssertTrue(ManeuverBanner.noticeFirst(noticeDistance: 180, maneuverDistance: 600))
        XCTAssertFalse(ManeuverBanner.noticeFirst(noticeDistance: 600, maneuverDistance: 180))
    }

    /// «3 заправки с метаном» — число, неразрывный пробел и форма по числу.
    func testFuelTallyAgreesWithCount() {
        XCTAssertEqual(LongTripText.fuelLabel(.cng, 1), "заправка с метаном")
        XCTAssertEqual(LongTripText.fuelLabel(.cng, 3), "заправки с метаном")
        XCTAssertEqual(LongTripText.fuelLabel(.cng, 5), "заправок с метаном")
        XCTAssertEqual(LongTripText.fuelTally(.cng, count: 3), "3\u{00A0}заправки с метаном")
        XCTAssertEqual(LongTripText.fuelLabel(.lpg, 21), "заправка с пропаном")
    }
}
