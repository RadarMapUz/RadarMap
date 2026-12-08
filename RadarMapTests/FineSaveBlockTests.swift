//
//  FineSaveBlockTests.swift
//  RadarMapTests
//
//  Причина недоступной «Сохранить» в форме штрафа: дата важнее выбора
//  проезда, а при дате и без спорной сверки причины нет.
//

import XCTest
@testable import RadarMap

final class FineSaveBlockTests: XCTestCase {

    func testNoDateWinsOverChoice() {
        XCTAssertEqual(FineSaveBlock.of(hasDay: false, needsChoice: true), .noDate)
        XCTAssertEqual(FineSaveBlock.of(hasDay: false, needsChoice: false), .noDate)
    }

    func testSeveralCandidatesAskForAChoice() {
        XCTAssertEqual(FineSaveBlock.of(hasDay: true, needsChoice: true), .choosePass)
    }

    func testDateAndSettledMatchSave() {
        XCTAssertNil(FineSaveBlock.of(hasDay: true, needsChoice: false))
    }

    func testEveryBlockExplainsItself() {
        for block in [FineSaveBlock.noDate, .choosePass] {
            XCTAssertFalse(block.reason.isEmpty)
        }
    }
}
