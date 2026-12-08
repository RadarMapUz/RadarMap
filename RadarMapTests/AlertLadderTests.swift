//
//  AlertLadderTests.swift
//  RadarMapTests
//
//  Лестница тревоги вне телефона — Live Activity, остров, часы: далеко —
//  нейтральный, ближе — янтарь, у камеры — красный (аудит D10: полоса была
//  красной вдали при синей цифре).
//

import XCTest
@testable import RadarMap

final class AlertLadderTests: XCTestCase {
    func testFarIsNeutralNearIsAmberAtTheCameraIsRed() {
        XCTAssertEqual(AlertLadder.tone(level: nil), .neutral)
        XCTAssertEqual(AlertLadder.tone(level: 0), .neutral)
        XCTAssertEqual(AlertLadder.tone(level: 1), .neutral)
        XCTAssertEqual(AlertLadder.tone(level: 2), .near)
        XCTAssertEqual(AlertLadder.tone(level: 3), .atCamera)
        XCTAssertEqual(AlertLadder.tone(level: 7), .atCamera)
    }

    func testColorsComeFromThePaletteAndFarIsNeverBlueOrRed() {
        XCTAssertEqual(AlertLadder.darkHex(.neutral), WidgetPalette.primary.dark)
        XCTAssertEqual(AlertLadder.darkHex(.near), WidgetPalette.warning.dark)
        XCTAssertEqual(AlertLadder.darkHex(.atCamera), WidgetPalette.danger.dark)
        XCTAssertNotEqual(AlertLadder.darkHex(.neutral), WidgetPalette.accent.dark, "синий — то, что нажимается")
        XCTAssertNotEqual(AlertLadder.darkHex(.neutral), WidgetPalette.danger.dark)
    }
}
