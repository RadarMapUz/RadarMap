//
//  ArrivalPhaseTests.swift
//  RadarMapTests
//
//  Три фазы прибытия (план 11.12, «при приезде рано завершается»): линия
//  кончилась у бордюра — последние метры, а не «Вы прибыли»; прибытие —
//  у точки или по признаку парковки в зоне цели; проехали цель, остановка
//  по пути и шлагбаум — не прибытие.
//

import XCTest
@testable import RadarMap

final class ArrivalPhaseTests: XCTestCase {

    private typealias Fix = ArrivalReached.Fix

    /// Трекер, который уже был дальше зоны цели — к ней приехали.
    private func arriving() -> ArrivalPhase.Tracker {
        var tracker = ArrivalPhase.Tracker()
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 1500, remainingAlong: 1700, deviation: 3, speedKmh: 40)))
        return tracker
    }

    private func parking(distance: Double? = 120, speedKmh: Double = 0, standing: TimeInterval = 0,
                         leftCar: Bool = false, carOff: Bool = false, knownPlace: Bool = false,
                         pendingStop: Bool = false, tripActive: Bool = true,
                         phase: ArrivalPhase = .lastMeters) -> ArrivalPhase.ParkingDecision {
        ArrivalPhase.parking(.init(phase: phase, isTripActive: tripActive, destinationDistance: distance,
                                   speedKmh: speedKmh, standingSeconds: standing, leftCar: leftCar,
                                   carOff: carOff, atKnownPlace: knownPlace, hasPendingStop: pendingStop))
    }

    // MARK: - Кейс 1: цель в глубине квартала

    /// Линия кончилась у бордюра в 200 м от цели во дворе: последние метры,
    /// маршрут не снимается; двором к цели медленно — прибытие.
    func testYardBehindTheKerbIsLastMetersThenArrival() {
        var tracker = arriving()
        XCTAssertEqual(tracker.observe(Fix(destinationDistance: 200, remainingAlong: 40, deviation: 60, speedKmh: 30)),
                       .lastMeters(.lineEnded))
        XCTAssertEqual(tracker.phase, .lastMeters)
        // Въезд во двор: линия позади, до цели 120 м — ещё не на месте.
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 120, remainingAlong: 0, deviation: 110, speedKmh: 12)))
        // У самой цели мимо линии, медленно, два фикса подряд — приехали.
        let atDoor = Fix(destinationDistance: 40, remainingAlong: 0, deviation: 190, speedKmh: 6)
        XCTAssertNil(tracker.observe(atDoor))
        XCTAssertEqual(tracker.observe(atDoor), .arrived(.near))
        XCTAssertEqual(tracker.phase, .arrived)
        XCTAssertNil(tracker.observe(atDoor), "после прибытия событий нет")
    }

    /// Цель в 280 м по прямой и 300 м по линии — последние метры «рядом».
    func testCloseToTheTargetAlongTheLineIsLastMeters() {
        var tracker = arriving()
        XCTAssertEqual(tracker.observe(Fix(destinationDistance: 280, remainingAlong: 300, deviation: 3, speedKmh: 30)),
                       .lastMeters(.close))
    }

    /// Петля развязки в 250 м от цели, а по линии ещё 1,2 км — не последние метры.
    func testInterchangeLoopNearTheTargetIsNotLastMeters() {
        var tracker = arriving()
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 250, remainingAlong: 1200, deviation: 4, speedKmh: 50)))
        XCTAssertEqual(tracker.phase, .approaching)
    }

    /// Маршрут построен в 200 м от цели — к ней не «приехали»: ни последних
    /// метров по близости, ни прибытия по стоянке (мотор греется 5 минут).
    func testRouteBuiltNextToTheTargetIsNotLastMeters() {
        var tracker = ArrivalPhase.Tracker()
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 200, remainingAlong: 260, deviation: 3)))
        XCTAssertEqual(tracker.phase, .approaching)
        XCTAssertEqual(parking(standing: 5 * 60, phase: tracker.phase), .ignore)
    }

    // MARK: - Кейс 4: проехали цель

    /// Проехали мимо: удаляемся на ходу — «проехали», но не прибытие; уехали
    /// дальше зоны — снова обычное ведение.
    func testPassingTheTargetIsNotArrival() {
        var tracker = arriving()
        XCTAssertEqual(tracker.observe(Fix(destinationDistance: 240, remainingAlong: 60, deviation: 5, speedKmh: 40)),
                       .lastMeters(.lineEnded))
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 90, remainingAlong: 0, deviation: 70, speedKmh: 40)))
        XCTAssertEqual(tracker.observe(Fix(destinationDistance: 180, remainingAlong: 0, deviation: 160, speedKmh: 40)),
                       .passed)
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 300, remainingAlong: 0, deviation: 280, speedKmh: 40)),
                     "«проехали» — один раз")
        XCTAssertEqual(tracker.observe(Fix(destinationDistance: AppConfig.arrivalZoneLeaveMeters + 10, remainingAlong: 0,
                                           deviation: 450, speedKmh: 40)), .left)
        XCTAssertEqual(tracker.phase, .approaching)
    }

    /// Стоя «удаляться» нельзя: дрожь GPS на парковке — не «проехали».
    func testStandingJitterIsNotPassing() {
        var tracker = arriving()
        _ = tracker.observe(Fix(destinationDistance: 150, remainingAlong: 30, deviation: 20, speedKmh: 10))
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 90, remainingAlong: 0, deviation: 60, speedKmh: 5)))
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 200, remainingAlong: 0, deviation: 150, speedKmh: 0)))
        XCTAssertFalse(tracker.passedNoted)
    }

    /// Проехали, развернулись и снова у цели: опять «подъезжаем» — двор
    /// мимо новой линии не перестраивает маршрут по кругу.
    func testTurningBackAfterPassingRearmsTheApproach() {
        var tracker = arriving()
        _ = tracker.observe(Fix(destinationDistance: 240, remainingAlong: 60, deviation: 5, speedKmh: 40))
        _ = tracker.observe(Fix(destinationDistance: 90, remainingAlong: 0, deviation: 70, speedKmh: 40))
        XCTAssertEqual(tracker.observe(Fix(destinationDistance: 200, remainingAlong: 0, deviation: 180, speedKmh: 40)),
                       .passed)
        XCTAssertTrue(tracker.passedNoted)
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 100, remainingAlong: 120, deviation: 5, speedKmh: 20)))
        XCTAssertFalse(tracker.passedNoted)
        XCTAssertEqual(tracker.phase, .lastMeters)
    }

    // MARK: - Кейс 8: «Ещё не приехал»

    /// Вернули маршрут в 55 м от цели: прибытие у точки — только заметно ближе.
    func testResumeNeedsToComeCloser() {
        var tracker = ArrivalPhase.Tracker(resumedAt: 55)
        XCTAssertEqual(tracker.phase, .lastMeters)
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 50, remainingAlong: 10, deviation: 5)))
        XCTAssertEqual(tracker.observe(Fix(destinationDistance: 25, remainingAlong: 5, deviation: 5)), .arrived(.near))
    }

    /// Вернули у самой точки — порог не ниже минимума; уехали из зоны — обычные правила.
    func testResumeAtTheDoorAndAfterLeaving() {
        var atDoor = ArrivalPhase.Tracker(resumedAt: 10)
        XCTAssertNil(atDoor.observe(Fix(destinationDistance: 20, remainingAlong: 5, deviation: 5)))
        XCTAssertEqual(atDoor.observe(Fix(destinationDistance: AppConfig.arrivalResumeMinMeters, remainingAlong: 5,
                                          deviation: 5)), .arrived(.near))
        var away = ArrivalPhase.Tracker(resumedAt: 55)
        XCTAssertEqual(away.observe(Fix(destinationDistance: 400, remainingAlong: 600, deviation: 5, speedKmh: 30)),
                       .passed)
        XCTAssertEqual(away.observe(Fix(destinationDistance: 50, remainingAlong: 60, deviation: 5)), .arrived(.near))
    }

    /// Перестроение к той же цели счётчик «мимо линии» обнуляет, фазу — нет.
    func testRerouteKeepsThePhase() {
        var tracker = arriving()
        _ = tracker.observe(Fix(destinationDistance: 200, remainingAlong: 40, deviation: 60, speedKmh: 30))
        let offLine = Fix(destinationDistance: 40, remainingAlong: 0, deviation: 190, speedKmh: 6)
        XCTAssertNil(tracker.observe(offLine))
        tracker.resetFixes()
        XCTAssertEqual(tracker.phase, .lastMeters)
        XCTAssertNil(tracker.observe(offLine), "после новой линии — снова два фикса")
        XCTAssertEqual(tracker.observe(offLine), .arrived(.near))
    }

    // MARK: - Кейсы 2, 3: признаки парковки в зоне цели

    /// Встали на парковке в 200 м от цели и вышли — прибытие сразу.
    func testLeavingTheCarInTheZoneIsArrival() {
        XCTAssertEqual(parking(distance: 200, standing: 20, leftCar: true), .arrived(.leftCar))
    }

    /// Заглушили машину (CarPlay или магнитола) в зоне — прибытие сразу.
    func testCarOffInTheZoneIsArrival() {
        XCTAssertEqual(parking(distance: 250, standing: 5, carOff: true), .arrived(.carOff))
    }

    /// Шлагбаум, очередь на въезд — три минуты стоим: ещё не прибытие;
    /// четыре — прибытие.
    func testBarrierThreeMinutesIsNotArrivalFourIs() {
        XCTAssertEqual(parking(distance: 150, standing: 3 * 60),
                       .wait(recheckIn: AppConfig.arrivalAutoFinishSeconds - 3 * 60))
        XCTAssertEqual(parking(distance: 150, standing: AppConfig.arrivalAutoFinishSeconds), .arrived(.parked))
    }

    /// На ходу — никогда, даже «пешком» и с отключённой машиной: ищем место.
    func testMovingIsNeverParking() {
        guard case .wait = parking(speedKmh: 12, standing: 10 * 60, leftCar: true, carOff: true) else {
            return XCTFail("на ходу прибытия по парковке нет")
        }
    }

    // MARK: - Кейс 5: остановка по пути

    /// Заправка в 600 м от цели — не парковка у неё.
    func testStopOutsideTheZoneIsNotArrival() {
        XCTAssertEqual(parking(distance: 600, standing: 20 * 60, leftCar: true), .ignore)
    }

    /// Остановка по пути ещё впереди — едем к ней, а не к цели.
    func testPendingStopIsNotArrival() {
        XCTAssertEqual(parking(distance: 150, standing: 20 * 60, leftCar: true, pendingStop: true), .ignore)
    }

    // MARK: - Кейс 7: Дом и Работа

    /// Цель — Дом: встали в его зоне — двух минут хватает; дальше зоны дома — общее правило.
    func testKnownPlaceArrivesSooner() {
        XCTAssertEqual(parking(distance: 100, standing: AppConfig.arrivalKnownPlaceStandSeconds, knownPlace: true),
                       .arrived(.knownPlace))
        XCTAssertEqual(parking(distance: 100, standing: AppConfig.arrivalKnownPlaceStandSeconds - 30, knownPlace: true),
                       .wait(recheckIn: 30))
        guard case .wait = parking(distance: 250, standing: AppConfig.arrivalKnownPlaceStandSeconds,
                                   knownPlace: true) else {
            return XCTFail("в 250 м от дома — общий срок")
        }
    }

    // MARK: - Без поездки и без позиции

    func testNoTripOrNotLastMetersIsNotParking() {
        XCTAssertEqual(parking(standing: 10 * 60, leftCar: true, tripActive: false), .ignore)
        XCTAssertEqual(parking(standing: 10 * 60, leftCar: true, phase: .approaching), .ignore)
    }

    func testNoPositionWaits() {
        XCTAssertEqual(parking(distance: nil, standing: 10 * 60),
                       .wait(recheckIn: AppConfig.arrivalAutoFinishRecheckSeconds))
    }

    // MARK: - Что прибытие доказало

    func testParkingReasonsProveParking() {
        XCTAssertTrue(ArrivalPhase.Reason.leftCar.provesParking)
        XCTAssertTrue(ArrivalPhase.Reason.carOff.provesParking)
        XCTAssertTrue(ArrivalPhase.Reason.parked.provesParking)
        XCTAssertTrue(ArrivalPhase.Reason.knownPlace.provesParking)
        XCTAssertFalse(ArrivalPhase.Reason.near.provesParking, "у точки — ещё катимся к месту")
        XCTAssertFalse(ArrivalPhase.Reason.manualEnd.provesParking)
    }

    // MARK: - Признак «вышли из машины» (MotionService)

    func testOutOfCarNeedsConfidentWalking() {
        XCTAssertTrue(MotionService.isOutOfCar(automotive: false, walking: true, running: false, lowConfidence: false))
        XCTAssertTrue(MotionService.isOutOfCar(automotive: false, walking: false, running: true, lowConfidence: false))
        XCTAssertFalse(MotionService.isOutOfCar(automotive: true, walking: true, running: false, lowConfidence: false),
                       "в машине — не выход")
        XCTAssertFalse(MotionService.isOutOfCar(automotive: false, walking: true, running: false, lowConfidence: true))
        XCTAssertFalse(MotionService.isOutOfCar(automotive: false, walking: false, running: false, lowConfidence: false),
                       "просто стоим — не выход")
    }

    // MARK: - Голос и карточка последних метров (ArrivalDoor)

    func testApproachPhraseRoundsToTens() {
        XCTAssertEqual(ArrivalDoor.spokenMeters(123), 120)
        XCTAssertEqual(ArrivalDoor.spokenMeters(296), 300)
        XCTAssertEqual(ArrivalDoor.spokenMeters(3), 10, "не «0 метров»")
        XCTAssertNotEqual(ArrivalDoor.approachText(.right), ArrivalDoor.approachText(.left))
        XCTAssertNotEqual(ArrivalDoor.approachPhrase(.right, meters: 120), ArrivalDoor.approachPhrase(nil, meters: 120))
    }

    // MARK: - «Ещё не приехал» после закрытия у цели склеивается (TripMerge)

    func testResumeAfterAutoFinishAtDestinationMerges() {
        let context = TripMerge.Context(stopDuration: 3 * 60, metersFromPreviousEnd: 40, endedManually: false,
                                        stopNearSavedPlace: false, crossesDay: false, existingStops: 0,
                                        previousDuration: 25 * 60, stopAtDestination: true)
        XCTAssertTrue(TripMerge.shouldMerge(context))
    }
}
