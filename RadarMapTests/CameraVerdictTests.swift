//
//  CameraVerdictTests.swift
//  RadarMapTests
//
//  Вердикт у камер — одна формулировка на «Итоги», виджет, Live Activity и
//  уведомление; денег в нём нет.
//

import XCTest
@testable import RadarMap

final class CameraVerdictTests: XCTestCase {

    func testNoCamerasMeansNoVerdict() {
        XCTAssertNil(CameraVerdict.of(judged: 0, over: 0))
    }

    /// «На грани» штрафа не даёт: проезды с известным исходом без штрафуемых — чисто.
    func testEdgeOnlyIsClean() {
        XCTAssertEqual(CameraVerdict.of(judged: 3, over: 0), .clean)
    }

    func testAnyFineablePassIsOver() {
        XCTAssertEqual(CameraVerdict.of(judged: 12, over: 2), .over(2))
        XCTAssertEqual(CameraVerdict.of(judged: 0, over: 1), .over(1))
        XCTAssertFalse(CameraVerdict.over(1).isClean)
    }

    /// Финальный кадр Live Activity старой сборки — с `fineRisk` и без новых
    /// полей — читается, и вердикта в нём нет.
    func testOldTripFinishDecodesWithoutVerdict() throws {
        let json = #"{"tripID":1,"distanceMeters":12400,"minutes":29,"cameras":3,"score":80,"fineRisk":340000}"#
        let finish = try JSONDecoder().decode(CameraActivityAttributes.TripFinish.self, from: Data(json.utf8))
        XCTAssertNil(finish.overPasses)
        XCTAssertNil(finish.judgedPasses)
        XCTAssertNil(CameraVerdict.of(judged: finish.judgedPasses ?? 0, over: finish.overPasses ?? 0))
        XCTAssertEqual(finish.minutes, 29)
    }

    func testTripSummaryBodySaysVerdictNotMoney() {
        let clean = NotificationService.tripSummaryBody(rating: 82, verdict: .clean)
        XCTAssertTrue(clean.contains(CameraVerdict.clean.title))
        XCTAssertFalse(clean.contains("сум"))
        let quiet = NotificationService.tripSummaryBody(rating: 82, verdict: nil)
        XCTAssertFalse(quiet.contains(CameraVerdict.clean.title))
        XCTAssertFalse(quiet.contains("·"), "без вердикта — только рейтинг")
    }
}
