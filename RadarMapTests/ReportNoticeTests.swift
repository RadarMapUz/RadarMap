//
//  ReportNoticeTests.swift
//  RadarMapTests
//
//  Итог отметки словами на экране (94): без звука водитель должен понять,
//  ушла отметка или нет и почему.
//

import XCTest
@testable import RadarMap

final class ReportNoticeTests: XCTestCase {

    private typealias Outcome = MobileCameraService.QuickOutcome

    private static let everyOutcome: [Outcome] = {
        let failures: [MobileCameraService.ReportResult.Failure] = [
            .offline, .refused, .serverBroken, .disabled, .badAnswer, .tooLate]
            + ReportRateLimit.Reason.allCases.map { .rateLimited($0) }
        var all: [Outcome] = [.sent(.created), .sent(.confirmed), .sent(.amended), .sent(.mine),
                              .refused(.duplicate), .refused(.noPosition), .refused(.notDriving),
                              .queued(.offline), .queued(.serverBroken)]
        all += failures.map { .sent(.failed($0)) }
        return all
    }()

    /// Экран говорит то же, что голос: заголовок — сказанная фраза (у новой
    /// точки — «Тренога отмечена»), у каждого итога есть пояснение.
    func testTitleMatchesVoiceAndEveryOutcomeExplainsItself() {
        for outcome in Self.everyOutcome {
            let notice = ReportNotice(outcome, kind: .tripod)
            XCTAssertFalse(notice.title.isEmpty)
            XCTAssertFalse((notice.detail ?? "").isEmpty, "\(outcome)")
            switch outcome {
            case .sent(.confirmed), .sent(.amended):
                break   // голос записан коротким, экран объясняет подробнее
            default:
                XCTAssertEqual(notice.title, outcome.spoken(for: .tripod), "\(outcome)")
            }
        }
    }

    /// Отказ ЧИТАЕТСЯ отказом: «не ушла» — только там, где не ушло ничего, и
    /// никогда у ушедшей или ждущей связи.
    func testToneSeparatesSentFromRefused() {
        for outcome in Self.everyOutcome {
            let tone = ReportNotice(outcome, kind: .post).tone
            switch outcome {
            case .sent(.created), .sent(.confirmed), .sent(.amended):
                XCTAssertEqual(tone, .done, "\(outcome)")
            case .sent(.mine), .refused(.duplicate):
                XCTAssertEqual(tone, .already, "\(outcome)")
            case .queued:
                XCTAssertEqual(tone, .pending, "\(outcome)")
            case .refused, .sent(.failed):
                XCTAssertEqual(tone, .refused, "\(outcome)")
            }
        }
    }

    /// «Уже отметили здесь» — главный случай 92: на экране словами, а не
    /// только крестиком на кнопке.
    func testDuplicateSaysAlreadyMarked() {
        let notice = ReportNotice(.refused(.duplicate), kind: .tripod)
        XCTAssertEqual(notice.title, String(localized: "Уже отметили здесь"))
        XCTAssertEqual(ReportNotice(.sent(.mine), kind: .tripod).title, notice.title)
    }

    /// Новая точка называет тип; уточнение — новый тип.
    func testCreatedAndAmendedNameTheKind() {
        XCTAssertEqual(ReportNotice(.sent(.created), kind: .post).title, ReportWords.marked(.post))
        XCTAssertTrue(ReportNotice(.sent(.amended), kind: .accident).detail?
            .contains(ReportWords.title(.accident)) ?? false)
    }

    /// Карточку «Отменить» получает только то, что можно отменить: своя новая
    /// точка и ждущая связи. «Своя уже стоит» и влитая в чужую — словами:
    /// «Тренога отмечена» над ними было бы неправдой.
    func testUndoCardOnlyForUndoable() {
        for outcome in Self.everyOutcome {
            let expected: Bool
            switch outcome {
            case .sent(.created), .queued: expected = true
            default: expected = false
            }
            XCTAssertEqual(ReportNotice.showsUndoCard(outcome), expected, "\(outcome)")
        }
    }

    /// Отзыв не прошёл: «Отменить» возвращается, только когда повтор может
    /// пройти. Точку подтвердил другой водитель (409) — кнопки нет, итог
    /// словами: точка осталась.
    func testUndoFailureFinalOrRetryable() {
        typealias Failure = MobileCameraService.ReportResult.Failure
        XCTAssertTrue(ReportNotice.undoCanRetry(after: .offline))
        XCTAssertTrue(ReportNotice.undoCanRetry(after: .serverBroken))
        for final: Failure in [.tooLate, .refused, .disabled, .badAnswer, .rateLimited(.dailyCap)] {
            XCTAssertFalse(ReportNotice.undoCanRetry(after: final), "\(final)")
        }
        let notice = ReportNotice(undoRefused: .tooLate)
        XCTAssertEqual(notice.tone, .refused)
        XCTAssertEqual(notice.title, Failure.tooLate.spoken)
        XCTAssertEqual(notice.detail, String(localized: "Отметка осталась на карте"))
    }

    /// Отказ телефона до отправки (прицел далеко) — причина и «не ушла».
    func testPhoneRefusal() {
        let notice = ReportNotice(refusal: "Только рядом с вами")
        XCTAssertEqual(notice.tone, .refused)
        XCTAssertEqual(notice.title, "Только рядом с вами")
        XCTAssertEqual(notice.detail, String(localized: "Отметка не ушла"))
    }

    /// Пять секунд — прочесть две строки; не дольше окна «Отменить».
    func testNoticeDuration() {
        XCTAssertGreaterThanOrEqual(AppConfig.reportNoticeSeconds, AppConfig.roadPromptMinReturnSeconds)
        XCTAssertLessThanOrEqual(AppConfig.reportNoticeSeconds, AppConfig.reportUndoSeconds)
    }
}
