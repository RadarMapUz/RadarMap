//
//  MapBottomSlotTests.swift
//  RadarMapTests
//
//  Одна карточка снизу (каркас 26б): вопросы очереди делят слот с
//  прибытием, итогом поездки, «Похоже, вы едете» и парой «машина / карта
//  без интернета».
//

import XCTest
@testable import RadarMap

final class MapBottomSlotTests: XCTestCase {
    private typealias Slot = MapBottomSlot

    /// Прибытие и итог поездки старше «опаздываю», карты по пути и новых
    /// камер, младше погоды на перевале.
    func testArrivalAndTripEndHoldBackYoungerQuestions() {
        for floor in [Slot.promptFloor(arrival: true, tripEnd: false, driving: false),
                      Slot.promptFloor(arrival: false, tripEnd: true, driving: false)] {
            XCTAssertEqual(floor, .roadWeather)
        }
        XCTAssertLessThan(RoadPromptPolicy.Kind.late, .roadWeather)
        XCTAssertGreaterThan(RoadPromptPolicy.Kind.passQuestion, .roadWeather)
    }

    /// «Похоже, вы едете» придерживает только новые камеры.
    func testDrivingHintHoldsBackOnlyNewCameras() {
        let floor = Slot.promptFloor(arrival: false, tripEnd: false, driving: true)
        XCTAssertEqual(floor, .corridor)
        XCTAssertLessThan(RoadPromptPolicy.Kind.newCameras, .corridor)
    }

    func testNothingToHoldBack() {
        XCTAssertNil(Slot.promptFloor(arrival: false, tripEnd: false, driving: false))
    }

    /// Вопрос на экране — карточки вне очереди ждут под ним: одна снизу.
    func testQuestionOnScreenHidesTheRest() {
        let visible = Slot.visible(prompt: .passQuestion, arrival: true, tripEnd: true,
                                   driving: true, extrasWanted: true)
        XCTAssertEqual(visible, Slot.Visible())
    }

    /// Без вопроса — по порядку: прибытие, итог, «похоже, вы едете», машина и офлайн.
    func testOrderWithoutAQuestion() {
        XCTAssertEqual(Slot.visible(prompt: nil, arrival: true, tripEnd: true, driving: true, extrasWanted: true),
                       Slot.Visible(arrival: true))
        XCTAssertEqual(Slot.visible(prompt: nil, arrival: false, tripEnd: true, driving: true, extrasWanted: true),
                       Slot.Visible(tripEnd: true))
        XCTAssertEqual(Slot.visible(prompt: nil, arrival: false, tripEnd: false, driving: true, extrasWanted: true),
                       Slot.Visible(driving: true))
        XCTAssertEqual(Slot.visible(prompt: nil, arrival: false, tripEnd: false, driving: false, extrasWanted: true),
                       Slot.Visible(extras: true))
        XCTAssertEqual(Slot.visible(prompt: nil, arrival: false, tripEnd: false, driving: false, extrasWanted: false),
                       Slot.Visible())
    }
}
