//
//  CommuteQuestionTests.swift
//  RadarMapTests
//
//  Вопросы о распорядке в конце поездки: только после поездки на работу,
//  срок раньше напоминаний, отвеченное не повторяется.
//

import XCTest
@testable import RadarMap

final class CommuteQuestionTests: XCTestCase {
    private func state(toWork: Bool = true, suggestion: Int? = 540, set: Bool = false, asked: Bool = false,
                       available: Bool = true, on: Bool = false, remAsked: Bool = false) -> CommuteQuestion.State {
        .init(tripWasToWork: toWork, targetSuggestion: suggestion, targetIsSet: set, targetAsked: asked,
              reminderAvailable: available, remindersOn: on, remindersAsked: remAsked)
    }

    func testTargetFirstAfterWorkTrip() {
        XCTAssertEqual(CommuteQuestion.next(state()), .arrivalTarget(minute: 540))
    }

    func testNotAfterOtherTrips() {
        XCTAssertNil(CommuteQuestion.next(state(toWork: false)))
    }

    func testAnsweredTargetMovesToReminder() {
        XCTAssertEqual(CommuteQuestion.next(state(asked: true)), .departureReminder)
        XCTAssertEqual(CommuteQuestion.next(state(set: true)), .departureReminder)
    }

    func testNoSuggestionGoesToReminder() {
        XCTAssertEqual(CommuteQuestion.next(state(suggestion: nil)), .departureReminder)
    }

    func testNothingLeftToAsk() {
        XCTAssertNil(CommuteQuestion.next(state(asked: true, remAsked: true)))
        XCTAssertNil(CommuteQuestion.next(state(asked: true, on: true)))
        XCTAssertNil(CommuteQuestion.next(state(suggestion: nil, available: false)))
    }
}
