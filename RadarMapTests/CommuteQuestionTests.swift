//
//  CommuteQuestionTests.swift
//  RadarMapTests
//
//  Вопросы о распорядке: только о дороге на работу (карточка конца поездки
//  или лист дороги), срок раньше напоминаний, отвеченное не повторяется.
//

import XCTest
@testable import RadarMap

final class CommuteQuestionTests: XCTestCase {
    private func state(toWork: Bool = true, suggestion: Int? = 540, set: Bool = false, asked: Bool = false,
                       available: Bool = true, on: Bool = false, remAsked: Bool = false,
                       place: CommuteQuestion.Place? = nil) -> CommuteQuestion.State {
        .init(place: place ?? .tripEnd(wasToWork: toWork), targetSuggestion: suggestion, targetIsSet: set,
              targetAsked: asked, reminderAvailable: available, remindersOn: on, remindersAsked: remAsked)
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

    /// Автостоп с погашенным экраном: карточки конца поездки не было. Лист
    /// «Дорога на работу» задаёт тот же вопрос, пока он не отвечен; лист
    /// «Домой» — нет.
    func testCommuteSheetAsksWhenTheEndCardNeverShowed() {
        XCTAssertEqual(CommuteQuestion.next(state(place: .commute(.toWork))), .arrivalTarget(minute: 540))
        XCTAssertEqual(CommuteQuestion.next(state(asked: true, place: .commute(.toWork))), .departureReminder)
        XCTAssertNil(CommuteQuestion.next(state(asked: true, remAsked: true, place: .commute(.toWork))))
        XCTAssertNil(CommuteQuestion.next(state(place: .commute(.toHome))))
    }

    func testNothingLeftToAsk() {
        XCTAssertNil(CommuteQuestion.next(state(asked: true, remAsked: true)))
        XCTAssertNil(CommuteQuestion.next(state(asked: true, on: true)))
        XCTAssertNil(CommuteQuestion.next(state(suggestion: nil, available: false)))
    }
}
