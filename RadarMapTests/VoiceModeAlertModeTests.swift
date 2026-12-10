//
//  VoiceModeAlertModeTests.swift
//  RadarMapTests
//

import XCTest
@testable import RadarMap

final class VoiceModeAlertModeTests: XCTestCase {
    /// «При превышении» держит только «Авто»: скрытая «Длина фраз» не глушит трассу.
    func testSmartKeepsOnlyAuto() {
        XCTAssertTrue(VoiceMode.smart.keepsAlertMode(.auto))
        XCTAssertFalse(VoiceMode.smart.keepsAlertMode(.city))
        XCTAssertFalse(VoiceMode.smart.keepsAlertMode(.highway))
    }

    /// «Обо всех» показывает выбор, «Без голоса» переживает выключение звука.
    func testAlwaysAndOffKeepAnyChoice() {
        for mode in AlertMode.allCases {
            XCTAssertTrue(VoiceMode.always.keepsAlertMode(mode))
            XCTAssertTrue(VoiceMode.off.keepsAlertMode(mode))
        }
    }
}
