//
//  ReportRateLimitTests.swift
//  RadarMapTests
//
//  429 на отметку: причина по новому и старому телу, политика повтора и
//  момент, которым отметку можно предъявить после «рано» (10.12).
//

import XCTest
@testable import RadarMap

final class ReportRateLimitTests: XCTestCase {

    private typealias R = ReportRateLimit
    private let t0 = Date(timeIntervalSince1970: 1_800_000_000)

    private func body(_ json: String) -> Data { Data(json.utf8) }

    // MARK: - Причина

    func testNewContractReasons() {
        for reason in R.Reason.allCases where reason != .other {
            let data = body(#"{"error": "rate_limited", "reason": "\#(reason.rawValue)"}"#)
            XCTAssertEqual(R.reason(from: data), reason)
        }
        XCTAssertEqual(R.reason(from: body(#"{"error": "rate_limited", "reason": "other"}"#)), .other)
    }

    /// Новый код, которого эта сборка не знает, — общая фраза, а не догадка
    /// по строке `error`.
    func testUnknownReasonIsOther() {
        XCTAssertEqual(R.reason(from: body(#"{"error": "too fast", "reason": "moon_phase"}"#)), .other)
    }

    func testLegacyServerStrings() {
        XCTAssertEqual(R.reason(from: body(#"{"error": "too fast"}"#)), .tooSoon)
        XCTAssertEqual(R.reason(from: body(#"{"error": "too many active reports"}"#)), .tooManyActive)
        XCTAssertEqual(R.reason(from: body(#"{"error": "too many active"}"#)), .ipCap)
        XCTAssertEqual(R.reason(from: body(#"{"error": "too many"}"#)), .dailyCap)
        XCTAssertEqual(R.reason(from: body(#"{"error": "slow down"}"#)), .other)
    }

    func testUnreadableBodyIsOther() {
        XCTAssertEqual(R.reason(from: Data()), .other)
        XCTAssertEqual(R.reason(from: body("<html>429</html>")), .other)
        XCTAssertEqual(R.reason(from: body(#"{"reason": 5}"#)), .other)
    }

    // MARK: - Повтор

    /// Повторяется только «рано»; лимиты на день и на сеть — нет.
    func testOnlyTooSoonIsRetried() {
        XCTAssertNotNil(R.retryDelay(.tooSoon, attempts: 1, wait: 60))
        for reason in [R.Reason.tooManyActive, .dailyCap, .ipCap, .other] {
            XCTAssertNil(R.retryDelay(reason, attempts: 1, wait: 60), reason.rawValue)
        }
    }

    func testRetryWaitsForTheServerMomentButNotLessThanMinimum() {
        XCTAssertEqual(R.retryDelay(.tooSoon, attempts: 1, wait: 95, maxAttempts: 4, minimum: 20), 95)
        XCTAssertEqual(R.retryDelay(.tooSoon, attempts: 2, wait: 3, maxAttempts: 4, minimum: 20), 20)
        XCTAssertEqual(R.retryDelay(.tooSoon, attempts: 2, wait: -40, maxAttempts: 4, minimum: 20), 20)
    }

    /// Попытки кончаются: очередь сдаётся и честно говорит «не ушла».
    func testRetryGivesUpAfterMaxAttempts() {
        XCTAssertNotNil(R.retryDelay(.tooSoon, attempts: 3, wait: 0, maxAttempts: 4, minimum: 20))
        XCTAssertNil(R.retryDelay(.tooSoon, attempts: 4, wait: 0, maxAttempts: 4, minimum: 20))
    }

    // MARK: - Момент

    /// Вторая отметка через минуту после первой — предъявляется через паузу
    /// после первой: с прежним моментом сервер отвечал бы «рано» вечно.
    func testSecondReportShiftsPastThePause() {
        let first = t0
        let second = t0.addingTimeInterval(60)
        XCTAssertEqual(R.sendMoment(touchedAt: second, previous: [first], pause: 125),
                       t0.addingTimeInterval(125))
    }

    func testNoConflictKeepsTouchMoment() {
        let touched = t0.addingTimeInterval(600)
        XCTAssertEqual(R.sendMoment(touchedAt: touched, previous: [t0], pause: 125), touched)
        XCTAssertEqual(R.sendMoment(touchedAt: touched, previous: [], pause: 125), touched)
    }

    /// Отметка из очереди старше живой: момент уходит вперёд за обе соседки,
    /// и никогда — раньше касания.
    func testShiftClearsEveryNeighbour() {
        let queued = t0
        let live = t0.addingTimeInterval(30)
        let later = t0.addingTimeInterval(200)
        let moment = R.sendMoment(touchedAt: queued, previous: [later, live], pause: 125)
        XCTAssertEqual(moment, t0.addingTimeInterval(325))
        for neighbour in [live, later] {
            XCTAssertGreaterThanOrEqual(abs(moment.timeIntervalSince(neighbour)), 125)
        }
        XCTAssertGreaterThanOrEqual(moment, queued)
    }

    // MARK: - Фразы

    /// Каждая причина — своя фраза, общая — та же записанная, что была.
    func testEveryReasonHasItsOwnPhrase() {
        typealias Failure = MobileCameraService.ReportResult.Failure
        let phrases = R.Reason.allCases.map { Failure.rateLimited($0).spoken }
        XCTAssertEqual(Set(phrases).count, phrases.count)
        XCTAssertEqual(Failure.rateLimited(.other).spoken, "Слишком часто, подождите минуту")
        XCTAssertTrue(Failure.rateLimited(.tooSoon).isWorthRetrying)
        XCTAssertFalse(Failure.rateLimited(.dailyCap).isWorthRetrying)
        XCTAssertFalse(Failure.rateLimited(.ipCap).isWorthRetrying)
        XCTAssertFalse(Failure.rateLimited(.tooManyActive).isWorthRetrying)
    }

    /// «Рано» в очереди обещает доставку, а не «нет связи».
    func testQueuedTooSoonPromisesLaterDelivery() {
        typealias Outcome = MobileCameraService.QuickOutcome
        let queued = Outcome.queued(.rateLimited(.tooSoon))
        XCTAssertEqual(queued.spoken, "Только что отмечали — отправлю через пару минут")
        XCTAssertTrue(queued.isSuccess)
        XCTAssertNotEqual(queued.spoken, Outcome.queued(.offline).spoken)
    }
}
