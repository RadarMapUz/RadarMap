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
            XCTAssertEqual(R.refusal(from: data).reason, reason)
        }
        XCTAssertEqual(R.refusal(from: body(#"{"error": "rate_limited", "reason": "other"}"#)).reason, .other)
    }

    func testRetryAfterIsReadOnlyForTooSoon() {
        let soon = R.refusal(from: body(#"{"error": "rate_limited", "reason": "too_soon", "retry_after": 87}"#))
        XCTAssertEqual(soon, R.Refusal(reason: .tooSoon, retryAfter: 87))
        let cap = R.refusal(from: body(#"{"error": "rate_limited", "reason": "daily_cap", "retry_after": 87}"#))
        XCTAssertNil(cap.retryAfter, "лимит на день временем в окне отметки не лечится")
        let bad = R.refusal(from: body(#"{"reason": "too_soon", "retry_after": -5}"#))
        XCTAssertEqual(bad, R.Refusal(reason: .tooSoon, retryAfter: nil))
    }

    /// Новый код, которого эта сборка не знает, — общая фраза, а не догадка
    /// по строке `error`.
    func testUnknownReasonIsOther() {
        XCTAssertEqual(R.refusal(from: body(#"{"error": "too fast", "reason": "moon_phase"}"#)).reason, .other)
    }

    func testLegacyServerStrings() {
        XCTAssertEqual(R.refusal(from: body(#"{"error": "too fast"}"#)), R.Refusal(reason: .tooSoon))
        XCTAssertEqual(R.refusal(from: body(#"{"error": "too many active reports"}"#)).reason, .tooManyActive)
        XCTAssertEqual(R.refusal(from: body(#"{"error": "too many active"}"#)).reason, .ipCap)
        XCTAssertEqual(R.refusal(from: body(#"{"error": "too many"}"#)).reason, .dailyCap)
        XCTAssertEqual(R.refusal(from: body(#"{"error": "slow down"}"#)).reason, .other)
    }

    func testUnreadableBodyIsOther() {
        XCTAssertEqual(R.refusal(from: Data()).reason, .other)
        XCTAssertEqual(R.refusal(from: body("<html>429</html>")).reason, .other)
        XCTAssertEqual(R.refusal(from: body(#"{"reason": 5}"#)).reason, .other)
    }

    // MARK: - Повтор

    private func retry(_ refusal: R.Refusal, answers: Int) -> Date? {
        R.retryAt(refusal, answers: answers, now: t0, maxAnswers: 4, fallback: 125, margin: 3, minimum: 5)
    }

    /// Повторяется только «рано»; лимиты на день, на сеть и «много живых» — нет.
    func testOnlyTooSoonIsRetried() {
        XCTAssertNotNil(retry(R.Refusal(reason: .tooSoon, retryAfter: 60), answers: 1))
        for reason in [R.Reason.tooManyActive, .dailyCap, .ipCap, .other] {
            XCTAssertNil(retry(R.Refusal(reason: reason, retryAfter: 60), answers: 1), reason.rawValue)
        }
    }

    /// Ждём столько, сколько сказал сервер, с запасом; не меньше минимума.
    func testRetryWaitsForServerRetryAfter() {
        XCTAssertEqual(retry(R.Refusal(reason: .tooSoon, retryAfter: 87), answers: 1), t0.addingTimeInterval(90))
        XCTAssertEqual(retry(R.Refusal(reason: .tooSoon, retryAfter: 0), answers: 2), t0.addingTimeInterval(5))
    }

    /// Старый сервер без `retry_after` — его полная пауза.
    func testLegacyServerWaitsFullPause() {
        XCTAssertEqual(retry(R.Refusal(reason: .tooSoon), answers: 1), t0.addingTimeInterval(125))
    }

    /// Четвёртый отказ подряд — очередь сдаётся и честно говорит «не ушла».
    func testRetryGivesUpAfterMaxAnswers() {
        XCTAssertNotNil(retry(R.Refusal(reason: .tooSoon, retryAfter: 10), answers: 3))
        XCTAssertNil(retry(R.Refusal(reason: .tooSoon, retryAfter: 10), answers: 4))
    }

    // MARK: - Очередь после «рано»

    /// Очередь ждёт срока сервера и после перезапуска: срок лежит на диске,
    /// и до него досылки нет, после — есть.
    func testQueueWaitsUntilServerMomentAcrossRelaunch() throws {
        let notBefore = try XCTUnwrap(retry(R.Refusal(reason: .tooSoon, retryAfter: 87), answers: 1))
        // «Перезапуск»: срок прочитан с диска как Date — то же значение.
        let restored = try JSONDecoder().decode(Date.self, from: JSONEncoder().encode(notBefore))
        XCTAssertFalse(ReportQueue.isDue(count: 1, notBefore: restored, now: t0.addingTimeInterval(60)))
        XCTAssertTrue(ReportQueue.isDue(count: 1, notBefore: restored, now: t0.addingTimeInterval(90)))
        XCTAssertFalse(ReportQueue.isDue(count: 0, notBefore: nil, now: t0), "пустая очередь")
        XCTAssertTrue(ReportQueue.isDue(count: 1, notBefore: nil, now: t0), "без «рано» — сразу")
    }

    /// Отметка, ждущая «рано», хранит число отказов: после перезапуска счёт
    /// продолжается, а момент касания не меняется — `age` всегда истинный.
    func testQueuedItemKeepsAnswersAndTouchMoment() throws {
        var item = PendingReport(kind: "tripod", lat: 41.3, lon: 69.2, cls: "", at: t0)
        item.tooSoonAnswers = 2
        let restored = try JSONDecoder().decode(PendingReport.self, from: JSONEncoder().encode(item))
        XCTAssertEqual(restored.tooSoonAnswers, 2)
        XCTAssertEqual(restored.at, t0)
        let old = #"{"kind":"tripod","lat":41.3,"lon":69.2,"cls":"","at":0}"#
        XCTAssertNil(try JSONDecoder().decode(PendingReport.self, from: body(old)).tooSoonAnswers,
                     "старые записи очереди читаются")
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
