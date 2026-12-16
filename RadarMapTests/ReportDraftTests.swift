//
//  ReportDraftTests.swift
//  RadarMapTests
//
//  Черновик отметки (вариант B, 02.11): тренога молчанием или «тап-тап»,
//  «✕» — ничего, точка и скорость — с первого касания, одна отправка на все
//  входы, тип с другого входа закрывает выбор, окно «Отменить» 8 с.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class ReportDraftTests: XCTestCase {

    private let t0 = Date(timeIntervalSince1970: 1_800_000_000)

    private func touch(_ source: ReportDraft.Source = .phone, at: Date? = nil, lat: Double = 41.3,
                       speed: Double = 60) -> ReportDraft.Touch {
        ReportDraft.Touch(latitude: lat, longitude: 69.2, speedKmh: speed, course: 90, isTripActive: true,
                          fix: nil, at: at ?? t0, source: source)
    }

    /// Касание ничего не отправляет: открывает выбор с отсчётом 3 с.
    func testTapOpensChoiceAndSendsNothing() {
        var draft = ReportDraft()
        XCTAssertEqual(draft.tap(touch(), refusal: nil, showsChoice: true),
                       .choose(deadline: t0.addingTimeInterval(AppConfig.reportChooseSeconds)))
        XCTAssertFalse(draft.isInFlight)
        XCTAssertNotNil(draft.choosing)
    }

    /// Ждали годную точку 2,5 с — выбор всё равно живёт свои 3 с от показа,
    /// а точка и время остаются от касания (ревью 40b, Н2).
    func testChoiceWindowStartsWhenShown() {
        var draft = ReportDraft()
        let shown = t0.addingTimeInterval(2.5)
        XCTAssertEqual(draft.tap(touch(), refusal: nil, showsChoice: true, shownAt: shown),
                       .choose(deadline: shown.addingTimeInterval(3)))
        XCTAssertEqual(draft.expire(now: t0.addingTimeInterval(3)), .none, "от касания срок ещё не вышел")
        XCTAssertEqual(draft.cancel(), .cancelled, "«✕» успевает")
        _ = draft.tap(touch(), refusal: nil, showsChoice: true, shownAt: shown)
        XCTAssertEqual(draft.expire(now: shown.addingTimeInterval(3)), .send(touch(), .tripod))
    }

    /// Молчание 3 с — тренога, по точке касания.
    func testSilenceSendsTripod() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: true)
        XCTAssertEqual(draft.expire(now: t0.addingTimeInterval(2.9)), .none, "до срока — ничего")
        XCTAssertEqual(draft.expire(now: t0.addingTimeInterval(3)), .send(touch(), .tripod))
        XCTAssertTrue(draft.isInFlight)
    }

    func testChoiceSendsThatKind() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: true)
        XCTAssertEqual(draft.choose(.post), .send(touch(), .post))
        XCTAssertEqual(draft.expire(now: t0.addingTimeInterval(10)), .none, "выбранное не уходит второй раз треногой")
    }

    /// «✕» — не уходит ничего, и отсчёт после этого ничего не отправит.
    func testCancelSendsNothing() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: true)
        XCTAssertEqual(draft.cancel(), .cancelled)
        XCTAssertEqual(draft.phase, .idle)
        XCTAssertEqual(draft.expire(now: t0.addingTimeInterval(5)), .none)
        XCTAssertEqual(draft.choose(.tripod), .none)
    }

    /// «Тап-тап» вслепую — тренога сразу и по ПЕРВОЙ точке.
    func testDoubleTapSendsTripodAtFirstPoint() {
        var draft = ReportDraft()
        let first = touch(at: t0, lat: 41.300)
        _ = draft.tap(first, refusal: nil, showsChoice: true)
        let second = touch(at: t0.addingTimeInterval(0.6), lat: 41.301)
        XCTAssertEqual(draft.tap(second, refusal: nil, showsChoice: true), .send(first, .tripod))
    }

    /// Одна отправка на все входы: касание во время полёта — проглочено.
    func testTapWhileSendingIsBusy() {
        var draft = ReportDraft()
        _ = draft.tap(touch(.watch), refusal: nil, showsChoice: false)
        XCTAssertTrue(draft.isInFlight)
        XCTAssertEqual(draft.tap(touch(.carMap), refusal: nil, showsChoice: true), .busy)
        XCTAssertEqual(draft.explicit(.post, touch: touch(.siri), refusal: nil), .busy)
    }

    /// Siri «Пост здесь» при открытом выборе: тот же черновик, тип поста,
    /// точка — первого касания.
    func testExplicitKindClosesOpenChoice() {
        var draft = ReportDraft()
        let first = touch(.phone, lat: 41.300)
        _ = draft.tap(first, refusal: nil, showsChoice: true)
        XCTAssertEqual(draft.explicit(.post, touch: touch(.siri, lat: 41.305), refusal: nil), .send(first, .post))
    }

    /// Точка, скорость и курс — из момента касания, без изменений.
    func testTouchSnapshotTravelsUnchanged() {
        var draft = ReportDraft()
        let first = touch(at: t0, lat: 41.3123, speed: 72)
        _ = draft.tap(first, refusal: nil, showsChoice: true)
        guard case .send(let sent, _) = draft.expire(now: t0.addingTimeInterval(4)) else {
            return XCTFail("молчание должно отправить")
        }
        XCTAssertEqual(sent, first)
        XCTAssertEqual(sent.speedKmh, 72)
    }

    /// Отказ ReportGuard по точке касания — черновика нет.
    func testRefusalAtTapCreatesNoDraft() {
        var draft = ReportDraft()
        XCTAssertEqual(draft.tap(touch(), refusal: .notDriving, showsChoice: true), .refused(.notDriving))
        XCTAssertEqual(draft.phase, .idle)
        XCTAssertEqual(draft.serial, 0)
    }

    /// Часы, плашка, Siri — выбор не встаёт, тренога уходит сразу. Окно
    /// камеры на телефоне и машина — выбор есть (10.12: мгновенная тренога у
    /// камеры читалась «подтверждаю камеру»).
    func testNoChoiceSendsTripodAtOnce() {
        var draft = ReportDraft()
        XCTAssertEqual(draft.tap(touch(.watch), refusal: nil, showsChoice: false), .send(touch(.watch), .tripod))
        XCTAssertFalse(ReportDraft.Source.watch.offersChoice)
        XCTAssertFalse(ReportDraft.Source.liveActivity.offersChoice)
        XCTAssertFalse(ReportDraft.Source.siri.offersChoice)
        XCTAssertTrue(ReportDraft.Source.phoneAlert.offersChoice)
        XCTAssertTrue(ReportDraft.Source.carMap.offersChoice)
    }

    /// Касание в окне камеры открывает тот же выбор, а не шлёт треногу.
    func testAlertTapOpensChoice() {
        var draft = ReportDraft()
        let effect = draft.tap(touch(.phoneAlert), refusal: nil,
                               showsChoice: ReportDraft.Source.phoneAlert.offersChoice)
        XCTAssertEqual(effect, .choose(deadline: t0.addingTimeInterval(AppConfig.reportChooseSeconds)))
        XCTAssertFalse(draft.isInFlight)
    }

    /// Окно «Отменить» — 8 с; потом черновик закрывается сам.
    func testUndoWindowIsEightSeconds() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        let answered = t0.addingTimeInterval(1)
        draft.finished(delivered: true, serverID: 42, queued: false, now: answered)
        XCTAssertEqual(draft.sent?.undoUntil, answered.addingTimeInterval(8))
        XCTAssertEqual(draft.sent?.canUndo, true)
        XCTAssertFalse(draft.closeUndo(now: answered.addingTimeInterval(7.9)))
        XCTAssertTrue(draft.closeUndo(now: answered.addingTimeInterval(8)))
        XCTAssertEqual(draft.phase, .idle)
    }

    /// Отзыв на сервере не прошёл (сервер лёг) — точка висит у всех, и
    /// «Отменить» возвращается, а не «убрана».
    func testFailedServerUndoBringsTheButtonBack() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        draft.finished(delivered: true, serverID: 42, queued: false, now: t0)
        let sent = draft.sent!
        draft.undone()
        XCTAssertEqual(draft.phase, .idle)
        XCTAssertEqual(draft.undoFailed(sent, now: t0.addingTimeInterval(1)), sent.undoUntil)
        XCTAssertEqual(draft.sent, sent)
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        let busy = draft.phase
        XCTAssertNil(draft.undoFailed(sent, now: t0.addingTimeInterval(2)))
        XCTAssertEqual(draft.phase, busy, "новая отметка уже начата — старую не возвращаем")
    }

    /// «Отменить» нажата на 7-й секунде, сервер думал 4 с и не ответил: окно
    /// вышло, пока ждали. Кнопка возвращается со своим сроком — не меньше
    /// `reportUndoResumeSeconds` — и закрывается по нему, а не залипает.
    func testFailedUndoAfterTheWindowGetsItsOwnDeadline() throws {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        draft.finished(delivered: true, serverID: 42, queued: false, now: t0)
        let sent = try XCTUnwrap(draft.sent)
        draft.undone()
        let answered = t0.addingTimeInterval(11)
        let until = try XCTUnwrap(draft.undoFailed(sent, now: answered))
        XCTAssertEqual(until, answered.addingTimeInterval(AppConfig.reportUndoResumeSeconds))
        XCTAssertEqual(draft.sent?.undoUntil, until)
        XCTAssertGreaterThan(draft.undoRemaining(now: answered), 0)
        XCTAssertFalse(draft.closeUndo(now: until.addingTimeInterval(-0.1)))
        XCTAssertTrue(draft.closeUndo(now: until), "карточка уходит по сроку")
        XCTAssertEqual(draft.phase, .idle)
    }

    /// Без сети: отметка в очереди — «Отменить» снимает её оттуда по времени
    /// касания.
    func testQueuedReportCanBeUndone() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        draft.finished(delivered: true, serverID: nil, queued: true, now: t0)
        XCTAssertEqual(draft.sent?.canUndo, true)
        XCTAssertEqual(draft.sent?.touchedAt, t0)
        draft.undone()
        XCTAssertEqual(draft.phase, .idle)
    }

    /// Влилась в чужую точку — отменять нечего (точка не своя).
    func testMergedReportCannotBeUndone() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        draft.finished(delivered: true, serverID: nil, queued: false, now: t0)
        XCTAssertEqual(draft.sent?.canUndo, false)
    }

    /// Не ушла — черновика нет, отменять нечего.
    func testFailureClosesDraft() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        draft.finished(delivered: false, serverID: nil, queued: false, now: t0)
        XCTAssertEqual(draft.phase, .idle)
    }

    /// Сетка машины до iOS 27: водитель сказал «не тренога» — молчание
    /// теперь не отправляет ничего.
    func testHoldTurnsSilenceIntoNothing() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: true)
        draft.hold(until: t0.addingTimeInterval(10))
        XCTAssertEqual(draft.expire(now: t0.addingTimeInterval(5)), .none)
        XCTAssertEqual(draft.expire(now: t0.addingTimeInterval(10)), .cancelled)
    }

    /// Новое касание в окне «Отменить» — новый черновик; отказ по нему не
    /// трогает прежнюю отметку.
    func testRefusedTapKeepsPreviousUndo() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        draft.finished(delivered: true, serverID: 7, queued: false, now: t0)
        XCTAssertEqual(draft.tap(touch(), refusal: .duplicate, showsChoice: true), .refused(.duplicate))
        XCTAssertNotNil(draft.sent)
    }

    /// Siri — поправка на фразу; остальные — общая реакция.
    func testReactionBySource() {
        XCTAssertEqual(ReportDraft.Source.phone.reactionSeconds, AppConfig.reportReactionSeconds)
        XCTAssertGreaterThan(ReportDraft.Source.siri.reactionSeconds, ReportDraft.Source.carMap.reactionSeconds)
    }

    /// Род у каждого типа свой: «Тренога отмечена», «Пост ДПС отмечен».
    func testSpokenTypeAgreesInGender() {
        XCTAssertEqual(ReportWords.marked(.tripod), "Тренога отмечена")
        XCTAssertEqual(ReportWords.marked(.post), "Пост ДПС отмечен")
        XCTAssertEqual(ReportWords.marked(.accident), "ДТП отмечено")
        XCTAssertEqual(ReportWords.marked(.radar), "Радар отмечен")
        XCTAssertEqual(ReportKind.chosenOnTheGo.first, ReportDraft.defaultKind)
        XCTAssertEqual(ReportDraft.defaultKind, .tripod)
        XCTAssertEqual(ReportKind.chosenOnTheGo.map(ReportWords.title), ["Тренога", "Пост ДПС", "ДТП"])
    }

    /// Оповещение о камере на 10 с посреди выбора: срок стоит, после него
    /// выбор возвращается с остатком, тренога не уходит раньше (этап 45, Р1).
    func testCameraAlertHoldsChoice() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: true)
        XCTAssertTrue(draft.pause(now: t0.addingTimeInterval(1)))
        XCTAssertEqual(draft.expire(now: t0.addingTimeInterval(11)), .none, "под оповещением тренога не уходит")
        XCTAssertNotNil(draft.choosing)
        let back = draft.resume(now: t0.addingTimeInterval(11), minimum: 1.5)
        XCTAssertEqual(back, t0.addingTimeInterval(13), "остаток 2 с")
        XCTAssertEqual(draft.expire(now: t0.addingTimeInterval(12.9)), .none)
        XCTAssertEqual(draft.cancel(), .cancelled, "«✕» снова успевает")
    }

    /// Оповещение мигает три раза подряд — выбор не потерян, и после каждого
    /// возврата на «✕» остаётся не меньше 1,5 с.
    func testFlickeringAlertKeepsChoice() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: true)
        var now = t0.addingTimeInterval(1)
        for _ in 0..<3 {
            XCTAssertTrue(draft.pause(now: now))
            now = now.addingTimeInterval(0.4)
            guard let deadline = draft.resume(now: now, minimum: 1.5) else { return XCTFail("выбор потерян") }
            XCTAssertGreaterThanOrEqual(deadline.timeIntervalSince(now), 1.5)
            now = now.addingTimeInterval(1.2)
            XCTAssertEqual(draft.expire(now: now), .none)
        }
        XCTAssertNotNil(draft.choosing)
        XCTAssertTrue(draft.pause(now: now))
        XCTAssertFalse(draft.pause(now: now), "уже стоит — второй раз не останавливается")
    }

    /// Остановка вне выбора ничего не делает, а новый выбор начинает с идущих часов.
    func testPauseOnlyWhileChoosing() {
        var draft = ReportDraft()
        XCTAssertFalse(draft.pause(now: t0))
        XCTAssertNil(draft.resume(now: t0, minimum: 1.5))
        _ = draft.tap(touch(), refusal: nil, showsChoice: true)
        XCTAssertTrue(draft.pause(now: t0))
        XCTAssertEqual(draft.choose(.post), .send(touch(), .post))
        XCTAssertNil(draft.resume(now: t0.addingTimeInterval(1), minimum: 1.5))
    }

    /// «Отменить» под оповещением о камере не истекает: окно стоит и
    /// возвращается с остатком (10.12).
    func testCameraAlertHoldsUndo() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        draft.finished(delivered: true, serverID: 7, queued: false, now: t0)
        XCTAssertTrue(draft.pause(now: t0.addingTimeInterval(2)))
        XCTAssertTrue(draft.isPaused)
        XCTAssertFalse(draft.closeUndo(now: t0.addingTimeInterval(30)), "под оповещением окно не закрывается")
        let back = draft.resume(now: t0.addingTimeInterval(30), minimum: 1.5, undoMinimum: 5)
        XCTAssertEqual(back, t0.addingTimeInterval(36), "остаток 6 с")
        XCTAssertEqual(draft.sent?.undoUntil, t0.addingTimeInterval(36))
        XCTAssertFalse(draft.closeUndo(now: t0.addingTimeInterval(35)))
        XCTAssertTrue(draft.closeUndo(now: t0.addingTimeInterval(36)))
    }

    /// Оповещение пришло в последнюю секунду окна — «Отменить» вернётся не
    /// меньше чем на порог, а не мелькнёт.
    func testUndoComesBackWithMinimum() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        draft.finished(delivered: true, serverID: 7, queued: false, now: t0)
        XCTAssertTrue(draft.pause(now: t0.addingTimeInterval(7.5)))
        let back = draft.resume(now: t0.addingTimeInterval(20), minimum: 1.5, undoMinimum: 5)
        XCTAssertEqual(back, t0.addingTimeInterval(25))
    }

    /// Окно уже вышло — останавливать нечего; смена стадии снимает паузу.
    func testUndoPauseEdges() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        draft.finished(delivered: true, serverID: 7, queued: false, now: t0)
        XCTAssertFalse(draft.pause(now: t0.addingTimeInterval(8)), "окно вышло")
        XCTAssertTrue(draft.pause(now: t0.addingTimeInterval(1)))
        draft.undone()
        XCTAssertFalse(draft.isPaused, "отменили — часов больше нет")
        XCTAssertNil(draft.resume(now: t0.addingTimeInterval(2), minimum: 1.5))
    }

    /// «Рано» — отметка в очереди не из-за связи; подпись говорит, когда уйдёт.
    func testWaitingForServerPauseIsSaidSo() {
        var draft = ReportDraft()
        _ = draft.tap(touch(), refusal: nil, showsChoice: false)
        draft.finished(delivered: true, serverID: nil, queued: true, waitsForPause: true, now: t0)
        let sent = try? XCTUnwrap(draft.sent)
        XCTAssertEqual(sent?.waitsForPause, true)
        XCTAssertTrue(sent?.canUndo ?? false, "из очереди снимается")
        XCTAssertEqual(sent.map(ReportWords.sentDetail), "Уйдёт через пару минут")
    }

    /// Черновик, начатый в машине, оповещение на телефоне не держит: выбор и
    /// «Отменить» видны в машине, и баннер поверх камеры не тянется весь подъезд.
    func testCarDraftIsNotPausedByPhone() {
        var draft = ReportDraft()
        _ = draft.tap(touch(.carMap), refusal: nil, showsChoice: true)
        XCTAssertEqual(draft.origin, .carMap)
        XCTAssertFalse(draft.pause(now: t0.addingTimeInterval(1)))
        XCTAssertEqual(draft.choose(.tripod), .send(touch(.carMap), .tripod))
        draft.finished(delivered: true, serverID: 3, queued: false, now: t0.addingTimeInterval(2))
        XCTAssertFalse(draft.pause(now: t0.addingTimeInterval(3)), "и «Отменить» тоже")
    }
}
