//
//  WatchLinkTests.swift
//  RadarMapTests
//
//  Часы без связи с телефоном (каркас E1b): короткое мигание доступности
//  экран не трогает, долгая потеря прячет расстояние.
//

import XCTest
@testable import RadarMap

final class WatchLinkTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    func testReachablePhoneIsNeverLost() {
        XCTAssertFalse(WatchLink.isLost(unreachableSince: nil, now: now))
    }

    func testBriefBlinkKeepsTheNumbers() {
        XCTAssertFalse(WatchLink.isLost(unreachableSince: now.addingTimeInterval(-5), now: now, lostAfter: 20))
    }

    func testLongLossHidesTheDistance() {
        XCTAssertTrue(WatchLink.isLost(unreachableSince: now.addingTimeInterval(-20), now: now, lostAfter: 20))
        XCTAssertTrue(WatchLink.isLost(unreachableSince: now.addingTimeInterval(-600), now: now))
    }
}
