//
//  ItogiEmptinessTests.swift
//  RadarMapTests
//
//  Приглашение «Здесь появятся ваши поездки» — только когда история прочитана
//  и в ней и в «за всё время» пусто.
//

import XCTest
@testable import RadarMap

final class ItogiEmptinessTests: XCTestCase {
    func testInvitationOnlyWhenLoadedAndEmpty() {
        XCTAssertTrue(ItogiEmptiness.isFirstRun(isLoaded: true, historyIsEmpty: true, lifetimeIsEmpty: true))
    }

    func testNoInvitationBeforeLoad() {
        XCTAssertFalse(ItogiEmptiness.isFirstRun(isLoaded: false, historyIsEmpty: true, lifetimeIsEmpty: true))
    }

    func testNoInvitationWithAnyData() {
        XCTAssertFalse(ItogiEmptiness.isFirstRun(isLoaded: true, historyIsEmpty: false, lifetimeIsEmpty: true))
        XCTAssertFalse(ItogiEmptiness.isFirstRun(isLoaded: true, historyIsEmpty: true, lifetimeIsEmpty: false))
    }
}
