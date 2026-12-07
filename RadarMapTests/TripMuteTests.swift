//
//  TripMuteTests.swift
//  RadarMapTests
//
//  «Без звука» из окна оповещения — до конца поездки.
//

import XCTest
@testable import RadarMap

final class TripMuteTests: XCTestCase {
    private func next(_ pending: Bool, muted: Bool = true, _ event: TripMute.Event) -> TripMute.Outcome {
        TripMute.next(pending: pending, isMuted: muted, on: event)
    }

    func testAlertMuteReturnsAtTripEnd() {
        XCTAssertEqual(next(false, muted: false, .muteFromAlert), .init(pending: true, restore: false))
        XCTAssertEqual(next(true, .tripEnded), .init(pending: false, restore: true))
    }

    /// Закрыли приложение посреди поездки — звук вернётся на старте следующей.
    func testStalePendingReturnsOnNextStart() {
        XCTAssertEqual(next(true, .tripStarted), .init(pending: false, restore: true))
    }

    /// Ручной выбор отменяет отложенный возврат: кнопка на карте глушит насовсем.
    func testManualChoiceCancelsTheReturn() {
        XCTAssertEqual(next(true, .muteByHand), .init(pending: false, restore: false))
        XCTAssertEqual(next(true, muted: false, .unmuteByHand), .init(pending: false, restore: false))
        XCTAssertEqual(next(false, .tripEnded), .init(pending: false, restore: false))
    }

    /// Звук уже включили иначе (тумблер голоса, машина) — возвращать нечего.
    func testNothingToRestoreWhenSoundIsAlreadyOn() {
        XCTAssertEqual(next(true, muted: false, .tripEnded), .init(pending: false, restore: false))
    }
}
