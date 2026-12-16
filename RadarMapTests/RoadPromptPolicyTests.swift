//
//  RoadPromptPolicyTests.swift
//  RadarMapTests
//
//  Очередь вопросов на ходу (этап 45): один вопрос на экране, камера выше
//  всех, вытесненный возвращается по своему правилу.
//

import XCTest
@testable import RadarMap

final class RoadPromptPolicyTests: XCTestCase {

    private typealias Policy = RoadPromptPolicy
    private typealias Candidate = RoadPromptPolicy.Candidate

    private func decide(_ candidates: [Candidate], covered: Bool = false,
                        standing: Bool = false) -> Policy.Outcome {
        Policy.decide(candidates, covered: covered, standing: standing, minReturn: 5)
    }

    /// Порядок из таблицы дизайнера (26б): своё касание > «без звука» >
    /// объезд > вопрос о проезде > погода > «опаздываю» > «карта по пути» >
    /// новые камеры.
    func testOrderMatchesTheTable() {
        XCTAssertEqual(Policy.Kind.allCases.sorted(by: >),
                       [.ownTouch, .muteNotice, .detour, .passQuestion, .roadWeather, .late, .corridor,
                        .newCameras])
    }

    /// «Без звука · Вернуть» вытесняет чужой вопрос, но не «Радар!».
    func testMuteNoticeSitsBetweenOwnTouchAndDetour() {
        let mute = Candidate(kind: .muteNotice, id: "m", remaining: 6)
        XCTAssertEqual(decide([mute, Candidate(kind: .detour, id: "d", remaining: 20)]).shown?.id, "m")
        XCTAssertEqual(decide([mute, Candidate(kind: .ownTouch, id: "o")]).shown?.id, "o")
    }

    /// Вытесненная камерой плашка звука возвращается только с остатком ≥ 5 с —
    /// иначе снимается: звук и так виден янтарным кругом.
    func testMuteNoticeComesBackOnlyWithTimeLeft() {
        XCTAssertEqual(decide([Candidate(kind: .muteNotice, id: "m", remaining: 5, preempted: true)]).shown?.id, "m")
        let gone = decide([Candidate(kind: .muteNotice, id: "m", remaining: 3, preempted: true)])
        XCTAssertNil(gone.shown)
        XCTAssertEqual(gone.expired, ["m"])
    }

    /// Новые камеры — ниже всех и ждут сколько угодно: вытесненные возвращаются.
    func testNewCamerasAreLowestAndAlwaysComeBack() {
        let news = Candidate(kind: .newCameras, id: "n", preempted: true)
        XCTAssertEqual(decide([news]).shown?.id, "n")
        XCTAssertEqual(decide([news, Candidate(kind: .corridor, id: "c")]).shown?.id, "c")
    }

    /// Нижний слот занят старшей карточкой (прибытие, итог поездки): младшие
    /// вопросы ждут и не снимаются, старшие встают.
    func testFloorMakesYoungerQuestionsWait() {
        let late = Candidate(kind: .late, id: "l", remaining: 30)
        let news = Candidate(kind: .newCameras, id: "n")
        let weather = Candidate(kind: .roadWeather, id: "w", remaining: 15)
        let blocked = Policy.decide([late, news], covered: false, standing: true, floor: .roadWeather, minReturn: 5)
        XCTAssertNil(blocked.shown)
        XCTAssertEqual(blocked.expired, [])
        XCTAssertEqual(Policy.decide([late, weather], covered: false, standing: true, floor: .roadWeather,
                                     minReturn: 5).shown?.id, "w")
    }

    /// Никогда две сразу: из всех ждущих показан один, старший.
    func testShowsOnlyTheMostImportant() {
        let all = [Candidate(kind: .corridor, id: "c"),
                   Candidate(kind: .passQuestion, id: "q", remaining: 20),
                   Candidate(kind: .late, id: "l", remaining: 30),
                   Candidate(kind: .detour, id: "d", remaining: 20),
                   Candidate(kind: .roadWeather, id: "w", remaining: 15)]
        XCTAssertEqual(decide(all, standing: true).shown?.id, "d")
        XCTAssertEqual(decide(all + [Candidate(kind: .ownTouch, id: "o")], standing: true).shown?.id, "o")
    }

    /// Камера: на экране никого, и никто не снимается — все ждут, отсчёт стоит.
    func testCameraCoversEveryoneAndExpiresNoOne() {
        let all = [Candidate(kind: .ownTouch, id: "o"),
                   Candidate(kind: .passQuestion, id: "q", remaining: 12, preempted: true),
                   Candidate(kind: .corridor, id: "c")]
        let outcome = decide(all, covered: true)
        XCTAssertNil(outcome.shown)
        XCTAssertEqual(outcome.expired, [])
    }

    /// Вытесненный вопрос о проезде возвращается с остатком ≥ 5 с; с меньшим
    /// снимается молча — как молчание, ничего не уходит.
    func testPreemptedQuestionReturnsOnlyWithTimeLeft() {
        let back = Candidate(kind: .passQuestion, id: "q", remaining: 6, preempted: true)
        XCTAssertEqual(decide([back]).shown?.id, "q")
        let gone = Candidate(kind: .passQuestion, id: "q", remaining: 4, preempted: true)
        let outcome = decide([gone])
        XCTAssertNil(outcome.shown)
        XCTAssertEqual(outcome.expired, ["q"])
    }

    /// Порог — для вытесненного; впервые вставший вопрос показывается с
    /// любым остатком (его срок ещё не начинался или начался не у нас).
    func testThresholdAppliesOnlyToPreempted() {
        XCTAssertEqual(decide([Candidate(kind: .roadWeather, id: "w", remaining: 3)]).shown?.id, "w")
    }

    /// Срок вышел целиком — вопрос снят, кто бы он ни был.
    func testZeroLeftExpires() {
        let outcome = decide([Candidate(kind: .detour, id: "d", remaining: 0)])
        XCTAssertNil(outcome.shown)
        XCTAssertEqual(outcome.expired, ["d"])
    }

    /// Объезд, вытесненный камерой, возвращается так же, как вопрос.
    func testDetourComesBackAfterCamera() {
        let detour = Candidate(kind: .detour, id: "d", remaining: 14, preempted: true)
        XCTAssertNil(decide([detour], covered: true).shown)
        XCTAssertEqual(decide([detour]).shown?.id, "d")
    }

    /// Выбор типа, перебитый камерой, не возвращается (тренога уходит по сроку
    /// ReportFlow), и снять его как «молчание» очередь не вправе.
    func testOwnChoiceNeverComesBackAndIsNotExpiredByQueue() {
        let own = Candidate(kind: .ownTouch, id: "o", preempted: true)
        let outcome = decide([own, Candidate(kind: .corridor, id: "c")])
        XCTAssertEqual(outcome.shown?.id, "c")
        XCTAssertEqual(outcome.expired, [])
    }

    /// «Отменить», перебитое камерой, возвращается, пока окно отмены открыто
    /// не меньше порога; меньше — ждёт, но очередь его не снимает.
    func testOwnUndoComesBackWhileWindowIsOpen() {
        let undo = Candidate(kind: .ownTouch, id: "o-sent", remaining: 6, preempted: true)
        XCTAssertNil(decide([undo], covered: true).shown)
        XCTAssertEqual(decide([undo, Candidate(kind: .passQuestion, id: "q", remaining: 20)]).shown?.id, "o-sent")
        let late = Candidate(kind: .ownTouch, id: "o-sent", remaining: 3, preempted: true)
        let outcome = decide([late, Candidate(kind: .passQuestion, id: "q", remaining: 20)])
        XCTAssertEqual(outcome.shown?.id, "q")
        XCTAssertEqual(outcome.expired, [])
        XCTAssertEqual(decide([Candidate(kind: .ownTouch, id: "o-sent", remaining: 0)]).expired, [])
    }

    /// Экран занят ровно тогда, когда оповещение на экране: скрытое кнопкой
    /// «Скрыть» не накрывает выбор типа и «Отменить».
    func testDismissedAlertDoesNotCover() {
        XCTAssertTrue(Policy.cameraCovers(approaching: true, cameraID: 7, dismissedID: nil))
        XCTAssertTrue(Policy.cameraCovers(approaching: true, cameraID: 7, dismissedID: 3))
        XCTAssertFalse(Policy.cameraCovers(approaching: true, cameraID: 7, dismissedID: 7))
        XCTAssertFalse(Policy.cameraCovers(approaching: false, cameraID: 7, dismissedID: nil))
        XCTAssertFalse(Policy.cameraCovers(approaching: true, cameraID: nil, dismissedID: nil))
    }

    /// «Опаздываю», вытесненное на ходу, ждёт следующей остановки.
    func testLateReturnsOnNextStop() {
        let late = Candidate(kind: .late, id: "l", remaining: 20, preempted: true)
        XCTAssertNil(decide([late], standing: false).shown)
        XCTAssertEqual(decide([late], standing: false).expired, [])
        XCTAssertEqual(decide([late], standing: true).shown?.id, "l")
        let short = Candidate(kind: .late, id: "l", remaining: 2, preempted: true)
        XCTAssertEqual(decide([short], standing: true).expired, ["l"])
    }

    /// «Карта по пути» без срока ждёт сколько угодно.
    func testCorridorAlwaysWaits() {
        let corridor = Candidate(kind: .corridor, id: "c", preempted: true)
        let withLate = decide([corridor, Candidate(kind: .late, id: "l", remaining: 30)], standing: true)
        XCTAssertEqual(withLate.shown?.id, "l")
        XCTAssertEqual(withLate.expired, [])
        XCTAssertEqual(decide([corridor]).shown?.id, "c")
    }

    // MARK: - Часы

    /// Время копится только на экране: под камерой отсчёт стоит.
    func testClockStopsWhileHidden() {
        let start = Date(timeIntervalSince1970: 1_000)
        var clock = RoadPromptClock()
        XCTAssertFalse(clock.wasShown)
        clock.show(at: start)
        XCTAssertEqual(clock.deadline(total: 20), start.addingTimeInterval(20))
        clock.hide(at: start.addingTimeInterval(8))
        XCTAssertTrue(clock.preempted)
        XCTAssertNil(clock.deadline(total: 20))
        // Камера стояла 40 секунд — остаток прежний.
        XCTAssertEqual(clock.remaining(total: 20, at: start.addingTimeInterval(48)), 12)
        clock.show(at: start.addingTimeInterval(48))
        XCTAssertEqual(clock.deadline(total: 20), start.addingTimeInterval(60))
        XCTAssertEqual(clock.remaining(total: 20, at: start.addingTimeInterval(58)), 2)
    }

    /// Повторный показ не сбрасывает начало, повторное скрытие — не копит.
    func testClockIsIdempotent() {
        let start = Date(timeIntervalSince1970: 0)
        var clock = RoadPromptClock()
        clock.show(at: start)
        clock.show(at: start.addingTimeInterval(5))
        clock.hide(at: start.addingTimeInterval(10))
        clock.hide(at: start.addingTimeInterval(30))
        XCTAssertEqual(clock.shown(at: start.addingTimeInterval(30)), 10)
    }

    // MARK: - Вопрос о проезде, перебитый камерой (94)

    /// Хвост меньше порога, но проезд свежий: вопрос возвращается и его срок
    /// добирают до порога — а не снимают навсегда, как до 94.
    func testShortTailComesBackOnceWhilePassIsFresh() {
        let tail = Candidate(kind: .passQuestion, id: "q", remaining: 2, preempted: true, canTopUp: true)
        let outcome = decide([tail])
        XCTAssertEqual(outcome.shown?.id, "q")
        XCTAssertEqual(outcome.toppedUp, "q")
        XCTAssertEqual(outcome.expired, [])
    }

    /// Под камерой добираемый ждёт — не снимается и не добирается раньше показа.
    func testToppableWaitsUnderCamera() {
        let tail = Candidate(kind: .passQuestion, id: "q", remaining: 2, preempted: true, canTopUp: true)
        let outcome = decide([tail], covered: true)
        XCTAssertNil(outcome.shown)
        XCTAssertNil(outcome.toppedUp)
        XCTAssertEqual(outcome.expired, [])
    }

    /// Хвост ≥ порога — обычный возврат, добирать нечего.
    func testEnoughTailIsNotToppedUp() {
        let back = Candidate(kind: .passQuestion, id: "q", remaining: 8, preempted: true, canTopUp: true)
        XCTAssertEqual(decide([back]).shown?.id, "q")
        XCTAssertNil(decide([back]).toppedUp)
    }

    /// Добирают только вопрос о проезде: объезд и погода живут по срокам владельцев.
    func testOnlyPassQuestionIsToppedUp() {
        for kind in [Policy.Kind.detour, .roadWeather] {
            let tail = Candidate(kind: kind, id: "x", remaining: 2, preempted: true, canTopUp: true)
            XCTAssertEqual(decide([tail]).expired, ["x"], kind.description)
        }
        XCTAssertEqual(Policy.Kind.allCases.filter(\.topsUpOnce), [.passQuestion])
    }

    /// Старший вопрос на экране — добираемый ждёт, а не снимается.
    func testToppableWaitsBehindSeniorPrompt() {
        let tail = Candidate(kind: .passQuestion, id: "q", remaining: 2, preempted: true, canTopUp: true)
        let detour = Candidate(kind: .detour, id: "d", remaining: 20)
        let outcome = decide([tail, detour])
        XCTAssertEqual(outcome.shown?.id, "d")
        XCTAssertNil(outcome.toppedUp)
        XCTAssertEqual(outcome.expired, [])
    }

    /// Окно: один раз и не дальше 90 с после проезда; без времени проезда — нет.
    func testTopUpWindow() {
        let passed = Date(timeIntervalSince1970: 10_000)
        XCTAssertTrue(Policy.canTopUp(alreadyToppedUp: false, passedAt: passed,
                                      now: passed.addingTimeInterval(60), window: 90))
        XCTAssertTrue(Policy.canTopUp(alreadyToppedUp: false, passedAt: passed,
                                      now: passed.addingTimeInterval(90), window: 90))
        XCTAssertFalse(Policy.canTopUp(alreadyToppedUp: false, passedAt: passed,
                                       now: passed.addingTimeInterval(91), window: 90), "проезд давний")
        XCTAssertFalse(Policy.canTopUp(alreadyToppedUp: true, passedAt: passed,
                                       now: passed.addingTimeInterval(10), window: 90), "второй раз не добираем")
        XCTAssertFalse(Policy.canTopUp(alreadyToppedUp: false, passedAt: nil,
                                       now: passed, window: 90), "возраст неизвестен")
        XCTAssertFalse(Policy.canTopUp(alreadyToppedUp: false, passedAt: passed.addingTimeInterval(5),
                                       now: passed, window: 90), "проезд из будущего — часы сбиты")
        XCTAssertEqual(AppConfig.roadPromptTopUpWindowSeconds, 90)
    }

    /// Часы: остаток поднимается до порога ровно один раз, затем идёт как обычно;
    /// вытеснили второй раз с коротким хвостом — снимается.
    func testClockTopUpOnce() {
        let start = Date(timeIntervalSince1970: 0)
        var clock = RoadPromptClock()
        clock.show(at: start)
        clock.hide(at: start.addingTimeInterval(18))            // камера: осталось 2 из 20
        XCTAssertEqual(clock.remaining(total: 20, at: start.addingTimeInterval(50)), 2)
        clock.topUp(total: 20, minimum: 5, at: start.addingTimeInterval(50))
        XCTAssertTrue(clock.toppedUp)
        XCTAssertEqual(clock.remaining(total: 20, at: start.addingTimeInterval(50)), 5)
        clock.show(at: start.addingTimeInterval(50))
        XCTAssertEqual(clock.deadline(total: 20), start.addingTimeInterval(55), "полный порог на экране")
        clock.hide(at: start.addingTimeInterval(53))            // снова камера: хвост 2
        clock.topUp(total: 20, minimum: 5, at: start.addingTimeInterval(80))
        XCTAssertEqual(clock.remaining(total: 20, at: start.addingTimeInterval(80)), 2, "второй раз не добирается")
        let again = Candidate(kind: .passQuestion, id: "q", remaining: 2, preempted: true,
                              canTopUp: Policy.canTopUp(alreadyToppedUp: clock.toppedUp, passedAt: start,
                                                        now: start.addingTimeInterval(80), window: 90))
        XCTAssertEqual(decide([again]).expired, ["q"])
    }

    /// Добирать нечего (хвост уже ≥ порога) — часы не трогаются, но попытка
    /// засчитана: второй возврат с коротким хвостом не добирается.
    func testClockTopUpWithEnoughTailAddsNothing() {
        let start = Date(timeIntervalSince1970: 0)
        var clock = RoadPromptClock()
        clock.show(at: start)
        clock.hide(at: start.addingTimeInterval(4))
        clock.topUp(total: 20, minimum: 5, at: start.addingTimeInterval(10))
        XCTAssertEqual(clock.remaining(total: 20, at: start.addingTimeInterval(10)), 16)
        XCTAssertTrue(clock.toppedUp)
    }

    /// Вернувшийся на экран вопрос — не «вытесненный»: его хвост тает ниже
    /// порога, а снять его вправе только его срок (94: добранные 5 с иначе
    /// снимались на следующем тике, через 22 мс).
    func testShownAfterReturnIsNotPreemptedAnyMore() {
        let start = Date(timeIntervalSince1970: 0)
        var clock = RoadPromptClock()
        clock.show(at: start)
        clock.hide(at: start.addingTimeInterval(18))
        XCTAssertTrue(clock.waitsToReturn)
        clock.topUp(total: 20, minimum: 5, at: start.addingTimeInterval(50))
        clock.show(at: start.addingTimeInterval(50))
        XCTAssertFalse(clock.waitsToReturn, "на экране — не ждёт возврата")
        let later = start.addingTimeInterval(50.5)
        let shown = Candidate(kind: .passQuestion, id: "q", remaining: clock.remaining(total: 20, at: later),
                              preempted: clock.waitsToReturn, canTopUp: false)
        XCTAssertEqual(decide([shown]).shown?.id, "q", "4,5 с хвоста на экране — показываем до срока")
        XCTAssertEqual(decide([shown]).expired, [])
        clock.hide(at: start.addingTimeInterval(52))
        XCTAssertTrue(clock.waitsToReturn, "снова вытеснен — снова ждёт")
    }
}
