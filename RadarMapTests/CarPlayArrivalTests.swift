//
//  CarPlayArrivalTests.swift
//  RadarMapTests
//
//  Прибытие в машине — по фазам телефона (план 11.12, кейс 11): в последних
//  метрах манёвр «Цель справа / слева» со стороной в типе и расстоянием до
//  самой точки; сессия кончается только по прибытию телефона, а одиночный
//  фикс на соседней улице прибытием не считается.
//

import CarPlay
import XCTest
@testable import RadarMap

final class CarPlayArrivalTests: XCTestCase {

    private typealias Fix = ArrivalReached.Fix

    private func lastMetersStep(_ side: ArrivalDoor.Side?) -> RouteStep {
        RouteStep(distanceAlong: 2400, text: ArrivalDoor.approachText(side), icon: "flag.checkered",
                  kind: .arrive, lastMeters: ArrivalDoor.Approach(side: side))
    }

    // MARK: - Манёвр последних метров

    func testLastMetersCarriesTheSideOfTheTarget() {
        XCTAssertEqual(CarPlayArrival.maneuverType(lastMetersStep(.right)), .arriveAtDestinationRight)
        XCTAssertEqual(CarPlayArrival.maneuverType(lastMetersStep(.left)), .arriveAtDestinationLeft)
        XCTAssertEqual(CarPlayArrival.maneuverType(lastMetersStep(nil)), .arriveAtDestination,
                       "сторону по курсу не понять — без стороны, а не наугад")
    }

    func testOrdinaryStepsKeepTheirType() {
        let arrive = RouteStep(distanceAlong: 2400, text: "вы прибыли", icon: "flag.checkered", kind: .arrive)
        XCTAssertEqual(CarPlayArrival.maneuverType(arrive), .arriveAtDestination,
                       "до последних метров — как у телефона: шаг маршрута как есть")
        let turn = RouteStep(distanceAlong: 900, text: "поверните налево", icon: "arrow.turn.up.left", kind: .left)
        XCTAssertEqual(CarPlayArrival.maneuverType(turn), .leftTurn)
    }

    /// Карточка в машине — та же фраза, что на телефоне, и тип со стороной.
    func testCardSaysTargetOnTheRight() {
        let card = CarPlayGuidance.card(for: lastMetersStep(.right), carDark: false, metadata: false)
        XCTAssertEqual(card.maneuver.instructionVariants.first, ArrivalDoor.approachText(.right))
        XCTAssertFalse(card.maneuver.instructionVariants.contains(String(localized: "Вы прибыли")),
                       "не общий «вы прибыли»")
        XCTAssertEqual(card.maneuver.maneuverType, .arriveAtDestinationRight)
        XCTAssertNil(card.laneRow, "у цели полос нет")
    }

    /// Линия кончилась у бордюра, до цели во дворе 120 м — панель прибытия
    /// не пишет «0 м», пока карточка ведёт к точке.
    func testTripPanelCountsToTheTargetNotToTheLineEnd() {
        XCTAssertEqual(CarPlayArrival.tripMeters(remainingAlong: 4, step: lastMetersStep(.left), stepDistance: 120), 120)
        XCTAssertEqual(CarPlayArrival.tripMeters(remainingAlong: 300, step: lastMetersStep(.left), stepDistance: 120), 300,
                       "по линии ещё больше — остаток линии")
        let turn = RouteStep(distanceAlong: 900, text: "поверните налево", icon: "arrow.turn.up.left", kind: .left)
        XCTAssertEqual(CarPlayArrival.tripMeters(remainingAlong: 4, step: turn, stepDistance: 120), 4)
        XCTAssertEqual(CarPlayArrival.tripMeters(remainingAlong: 4, step: nil, stepDistance: 120), 4)
        XCTAssertEqual(CarPlayArrival.tripMeters(remainingAlong: 4, step: lastMetersStep(nil), stepDistance: .infinity), 4)
    }

    // MARK: - Конец сессии

    func testSessionLivesWhilePhoneGuides() {
        let now = Date(timeIntervalSince1970: 1_765_000_000)
        XCTAssertEqual(CarPlayArrival.sessionEnd(guides: true, arrivedAt: nil, now: now), .keep)
        XCTAssertEqual(CarPlayArrival.sessionEnd(guides: true, arrivedAt: now, now: now), .keep,
                       "прошлое прибытие не гасит новое ведение")
    }

    func testSessionFinishesOnlyOnPhoneArrival() {
        let now = Date(timeIntervalSince1970: 1_765_000_000)
        XCTAssertEqual(CarPlayArrival.sessionEnd(guides: false, arrivedAt: now.addingTimeInterval(-2), now: now), .finish)
        XCTAssertEqual(CarPlayArrival.sessionEnd(guides: false, arrivedAt: nil, now: now), .cancel,
                       "маршрут сняли рукой — «отменить»")
        XCTAssertEqual(CarPlayArrival.sessionEnd(guides: false,
                                                 arrivedAt: now.addingTimeInterval(-AppConfig.carPlayArrivalFreshSeconds - 1),
                                                 now: now), .cancel, "старое прибытие — не это")
        XCTAssertEqual(CarPlayArrival.sessionEnd(guides: false, arrivedAt: now.addingTimeInterval(5), now: now), .cancel,
                       "прибытие из будущего (часы) — не доказательство")
    }

    // MARK: - Правила телефона, глазами машины

    /// Машина ведёт, пока у телефона есть маршрут: снимается он только в
    /// фазе arrived (RouteService.arrive).
    private func carSession(_ tracker: ArrivalPhase.Tracker, arrivedAt: Date?, now: Date) -> CarPlayArrival.SessionEnd {
        let phase = NavigationFlow.phase(hasRoute: tracker.phase != .arrived, isTripActive: true)
        return CarPlayArrival.sessionEnd(guides: NavigationFlow.carGuides(phase: phase, choosing: false),
                                         arrivedAt: arrivedAt, now: now)
    }

    /// Цель во дворе: линия кончилась у бордюра — последние метры, сессия
    /// живёт; одиночный фикс у цели мимо линии (соседняя улица, скачок GPS)
    /// — не прибытие; второй подряд медленный — прибытие, «завершить».
    func testCarEndsOnlyWhenThePhoneArrives() {
        let now = Date(timeIntervalSince1970: 1_765_000_000)
        var tracker = ArrivalPhase.Tracker()
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 1500, remainingAlong: 1700, deviation: 3, speedKmh: 40)))
        XCTAssertEqual(tracker.observe(Fix(destinationDistance: 200, remainingAlong: 40, deviation: 60, speedKmh: 30)),
                       .lastMeters(.lineEnded))
        XCTAssertEqual(carSession(tracker, arrivedAt: nil, now: now), .keep, "линия кончилась — ведение в машине идёт")

        let neighbour = Fix(destinationDistance: 45, remainingAlong: 0, deviation: 90, speedKmh: 12)
        XCTAssertNil(tracker.observe(neighbour))
        XCTAssertEqual(carSession(tracker, arrivedAt: nil, now: now), .keep, "один фикс у цели — не приезд")
        // Поехали дальше по соседней улице — счёт сначала.
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 70, remainingAlong: 0, deviation: 90, speedKmh: 35)))
        XCTAssertNil(tracker.observe(neighbour))
        XCTAssertEqual(carSession(tracker, arrivedAt: nil, now: now), .keep)

        XCTAssertEqual(tracker.observe(neighbour), .arrived(.near))
        XCTAssertEqual(carSession(tracker, arrivedAt: now, now: now), .finish)
    }

    /// Проехали цель, разворачиваемся — не прибытие: сессия живёт.
    func testPassingTheTargetKeepsTheCarGuiding() {
        let now = Date(timeIntervalSince1970: 1_765_000_000)
        var tracker = ArrivalPhase.Tracker()
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 1500, remainingAlong: 1700, deviation: 3, speedKmh: 40)))
        XCTAssertEqual(tracker.observe(Fix(destinationDistance: 150, remainingAlong: 160, deviation: 3, speedKmh: 40)),
                       .lastMeters(.close))
        XCTAssertNil(tracker.observe(Fix(destinationDistance: 90, remainingAlong: 100, deviation: 3, speedKmh: 40)))
        XCTAssertEqual(tracker.observe(Fix(destinationDistance: 200, remainingAlong: 0, deviation: 30, speedKmh: 40)),
                       .passed)
        XCTAssertEqual(carSession(tracker, arrivedAt: nil, now: now), .keep)
    }
}
