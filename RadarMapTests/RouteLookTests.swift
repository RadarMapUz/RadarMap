//
//  RouteLookTests.swift
//  RadarMapTests
//
//  Линия или лента «Вождения 3D» (план 29.11, 2.3): в каждом кадре есть одно
//  из двух — линия гаснет только по нарисованной ленте, у конца прощупанного
//  гистерезис и минимум 2 с в виде, ленты нет — линия сразу.
//

import XCTest
@testable import RadarMap

final class RouteLookTests: XCTestCase {

    private func input(written: Bool = true, car: Double, end: Double = 900, drawn: Bool = false,
                       now: TimeInterval) -> RouteLook.Input {
        RouteLook.Input(written: written, car: car, verifiedEnd: end, drawn: drawn, now: now)
    }

    func testLineFadesOnlyAfterTheRibbonIsDrawn() {
        var look = RouteLook()
        XCTAssertEqual(look.step(input(written: false, car: 100, now: 0)), .line, "ленты нет — линия")
        XCTAssertEqual(look.step(input(car: 100, now: 0.1)), .rising, "лента записана — видна поверх линии")
        XCTAssertFalse(look.state.lineFaded)
        XCTAssertTrue(look.state.ribbonVisible)
        XCTAssertEqual(look.step(input(car: 105, now: 0.3)), .rising, "движок ещё не нарисовал — линия горит")
        XCTAssertEqual(look.step(input(car: 106, drawn: true, now: 0.4)), .ribbon)
        XCTAssertTrue(look.state.lineFaded)
    }

    /// Движок ленту не подтвердил — линия не гаснет по времени: видны обе,
    /// пока не придёт подтверждение или машина не выйдет к концу ленты.
    func testWithoutConfirmationBothStayVisible() {
        var look = RouteLook()
        look.step(input(car: 100, now: 0))
        XCTAssertEqual(look.step(input(car: 100, now: 0.6)), .rising)
        XCTAssertEqual(look.step(input(car: 400, now: 30)), .rising, "полминуты без подтверждения — обе видны")
        XCTAssertFalse(look.state.lineFaded)
        XCTAssertEqual(look.step(input(car: 891, now: 40)), .line, "к концу ленты — линия")
        look = RouteLook()
        look.step(input(car: 100, now: 0))
        XCTAssertEqual(look.step(input(car: 200, drawn: true, now: 30)), .ribbon, "подтвердил — линия гаснет")
    }

    /// Гистерезис у конца прощупанного: гаснет на −10 м, возвращается с −40 м.
    func testHysteresisAtTheVerifiedEnd() {
        var look = RouteLook()
        look.step(input(car: 100, now: 0))
        look.step(input(car: 100, drawn: true, now: 0.1))
        XCTAssertEqual(look.state, .ribbon)
        XCTAssertEqual(look.step(input(car: 889, now: 5)), .ribbon)
        XCTAssertEqual(look.step(input(car: 891, now: 6)), .line, "за −10 м — линия")
        // Лента выросла до 920 — машина в 29 м от конца: ещё рано.
        XCTAssertEqual(look.step(input(car: 891, end: 920, now: 9)), .line)
        XCTAssertEqual(look.step(input(car: 891, end: 931, now: 9.5)), .line, "ровно −40 м — ещё нет")
        XCTAssertEqual(look.step(input(car: 891, end: 940, now: 10)), .rising, "дальше 40 м — лента вернулась")
    }

    /// Не меньше 2 с в виде: дрожание конца ленты не мигает картинкой.
    func testMinimumDwellInEachLook() {
        var look = RouteLook()
        look.step(input(car: 100, now: 0))
        look.step(input(car: 100, drawn: true, now: 0.2))
        XCTAssertEqual(look.state, .ribbon)
        XCTAssertEqual(look.step(input(car: 895, now: 1.0)), .ribbon, "1,2 с в ленте — держим, хвост ещё впереди")
        XCTAssertEqual(look.step(input(car: 896, now: 2.3)), .line)
        XCTAssertEqual(look.step(input(car: 896, end: 1500, now: 3.1)), .line, "0,8 с в линии — лента ждёт")
        XCTAssertEqual(look.step(input(car: 896, end: 1500, now: 4.4)), .rising)
    }

    /// За самим концом ленты — линия без ожидания: хвост лёг бы позади машины.
    func testPastTheEndTheLineReturnsAtOnce() {
        var look = RouteLook()
        look.step(input(car: 100, now: 0))
        look.step(input(car: 100, drawn: true, now: 0.1))
        XCTAssertEqual(look.step(input(car: 900, now: 0.5)), .line)
    }

    /// Перестроение посреди ленты: ленты нового маршрута ещё нет — линия
    /// сразу, без 2 с; лента нового маршрута — через «подъём» и не раньше 2 с.
    func testRerouteMidRibbon() {
        var look = RouteLook()
        look.step(input(car: 300, now: 0))
        look.step(input(car: 300, drawn: true, now: 0.1))
        XCTAssertEqual(look.state, .ribbon)
        XCTAssertEqual(look.step(input(written: false, car: 0, end: 0, now: 0.5)), .line, "линия — сразу")
        XCTAssertEqual(look.since, 0.5)
        XCTAssertEqual(look.step(input(car: 0, end: 600, now: 1.5)), .line, "новая лента — после 2 с в линии")
        XCTAssertEqual(look.step(input(car: 10, end: 600, now: 2.5)), .rising)
        XCTAssertFalse(look.state.lineFaded, "линия горит, пока новая лента не нарисована")
        XCTAssertEqual(look.step(input(car: 12, end: 600, drawn: true, now: 2.6)), .ribbon)
    }

    func testRisingFallsBackToTheLineWhenTheRibbonIsGone() {
        var look = RouteLook()
        look.step(input(car: 100, now: 0))
        XCTAssertEqual(look.state, .rising)
        XCTAssertEqual(look.step(input(written: false, car: 100, now: 0.2)), .line)
        look = RouteLook()
        look.step(input(car: 100, now: 0))
        XCTAssertEqual(look.step(input(car: 892, now: 0.2)), .line, "подъём у самого конца — линия")
    }

    /// Новый стиль: источники пусты, вид — линия, и лента вправе вернуться сразу.
    func testResetAllowsTheRibbonBackAtOnce() {
        var look = RouteLook()
        look.step(input(car: 100, now: 0))
        look.step(input(car: 100, drawn: true, now: 0.1))
        look.reset()
        XCTAssertEqual(look.state, .line)
        XCTAssertEqual(look.step(input(car: 101, now: 0.2)), .rising)
    }

    /// Ни в одном переходе нет кадра без линии и без ленты: «лента» приходит
    /// только из «подъёма», где видны обе.
    func testNoStepGoesFromLineStraightToRibbon() {
        let states: [RouteLook.State] = [.line, .rising, .ribbon]
        for state in states {
            for written in [false, true] {
                for drawn in [false, true] {
                    for car in [0.0, 850, 880, 895, 905] {
                        for held in [0.0, 0.7, 3] {
                            let next = RouteLook.next(state, since: 0, input(written: written, car: car,
                                                                               drawn: drawn, now: held))
                            if state == .line { XCTAssertNotEqual(next, .ribbon) }
                            if !written { XCTAssertEqual(next, .line) }
                        }
                    }
                }
            }
        }
    }
}
