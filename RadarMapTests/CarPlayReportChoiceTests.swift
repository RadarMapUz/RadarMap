//
//  CarPlayReportChoiceTests.swift
//  RadarMapTests
//
//  «Радар!» в машине (каркас C12a/b): баннер говорит видом и живым отсчётом,
//  «Отменить» без красного и «Скрыть» вторым.
//

import XCTest
@testable import RadarMap

final class CarPlayReportChoiceTests: XCTestCase {
    private typealias C = CarPlayReportChoice

    func testCountdownSpeaksTheKindAndTicksDown() {
        let three = C.countdownTitles(kind: .tripod, secondsLeft: 2.4)
        XCTAssertEqual(three.first, String(format: String(localized: "%1$@ · через %2$lld с"),
                                           ReportWords.title(.tripod), 3))
        XCTAssertTrue(three.allSatisfy { $0.contains(ReportWords.title(.tripod)) })
        XCTAssertTrue(C.countdownTitles(kind: .tripod, secondsLeft: 0.9).first?.contains("1") == true)
        XCTAssertTrue(C.countdownTitles(kind: .tripod, secondsLeft: -2).first?.contains("1") == true,
                      "отсчёт не уходит в ноль и минус")
    }

    func testSentActionsFollowThePlatform() {
        XCTAssertEqual(C.sentActions(canUndo: true, rewritable: false), .undoAndHide, "до iOS 27 — две кнопки")
        XCTAssertEqual(C.sentActions(canUndo: true, rewritable: true), .undoOnly, "iOS 27 — одна «Отменить»")
        XCTAssertEqual(C.sentActions(canUndo: false, rewritable: true), .hideOnly)
        XCTAssertEqual(C.sentActions(canUndo: false, rewritable: false), .hideOnly)
    }

    func testFewButtonsGoTheGridWay() {
        XCTAssertEqual(C.layout(maximumActions: nil), .viaGrid)
        XCTAssertEqual(C.layout(maximumActions: 2), .viaGrid)
        XCTAssertEqual(C.layout(maximumActions: 3), .inBanner(ReportKind.chosenOnTheGo))
    }
}
