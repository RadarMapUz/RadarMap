//
//  CarPlayMomentsTests.swift
//  RadarMapTests
//
//  Каждый момент езды на экране машины (9.2): одно действие — одно место,
//  нет тупиков, частое — не дальше двух касаний. Таблица собрана из настоящих
//  раскладок, так что тест падает, когда кто-то добавит вторую такую же
//  кнопку или уберёт единственный путь.
//

import XCTest
@testable import RadarMap

final class CarPlayMomentsTests: XCTestCase {

    private typealias M = CarPlayMoments

    /// Все сочетания состояния.
    private var everyState: [M.State] {
        let flags = [false, true]
        return flags.flatMap { trip in flags.flatMap { route in flags.flatMap { following in
            flags.flatMap { panning in flags.flatMap { previewing in flags.map { panel in
                M.State(tripActive: trip, routeActive: route, following: following,
                        panning: panning, previewing: previewing, panel: panel)
            } } }
        } } }
    }

    /// Карта как карта: ни осмотра, ни выбора маршрута.
    private var drivingStates: [M.State] { everyState.filter { !$0.panning && !$0.previewing } }

    // MARK: - Одно действие — одно место

    func testNoActionStandsTwice() {
        for state in everyState {
            XCTAssertTrue(M.duplicates(state).isEmpty, "\(M.duplicates(state)) дважды: \(state)")
        }
    }

    private func places(_ state: M.State) -> [M.Action: [M.Place]] {
        Dictionary(grouping: M.entries(state), by: \.action).mapValues { $0.map(\.place) }
    }

    func testRouteMenuLivesInThePanelWhenThereIsOne() {
        let guiding = places(M.State(tripActive: true, routeActive: true, panel: true))
        XCTAssertEqual(guiding[.camerasAhead], [.panel])
        XCTAssertEqual(guiding[.overview], [.panel])
        // Без панели (до iOS 27) — в сетке «Куда», и только там.
        let old = places(M.State(tripActive: true, routeActive: true, panel: false))
        XCTAssertEqual(old[.camerasAhead], [.grid])
        XCTAssertEqual(old[.overview], [.grid])
    }

    func testStopEndsTheRouteWhileThereIsOne() {
        // Владелец 08.12: ■ снимает только маршрут — и это единственное место.
        for panel in [false, true] {
            let guiding = places(M.State(tripActive: true, routeActive: true, panel: panel))
            XCTAssertEqual(guiding[.endRoute], [.bar], "панель \(panel)")
            XCTAssertNil(guiding[.tripToggle], "с маршрутом ■ поездку не завершает")
        }
        // Маршрут без поездки: ■ нет (▶ начинает поездку) — снять его можно в сетке.
        let idleRoute = places(M.State(tripActive: false, routeActive: true))
        XCTAssertEqual(idleRoute[.endRoute], [.grid])
        XCTAssertEqual(idleRoute[.tripToggle], [.bar])
    }

    // MARK: - Частое — рядом

    func testFrequentActionsAreOneTapAway() {
        for state in drivingStates {
            XCTAssertEqual(M.taps(.report, in: state), 1, "\(state)")
            // ■ с маршрутом снимает маршрут; поездка завершается следующим ■.
            let stopAction: M.Action = state.tripActive && state.routeActive ? .endRoute : .tripToggle
            XCTAssertEqual(M.taps(stopAction, in: state), 1, "\(state)")
            XCTAssertEqual(M.taps(.sound, in: state), 1, "\(state)")
            XCTAssertEqual(M.taps(.zoomIn, in: state), 1, "\(state)")
            XCTAssertEqual(M.taps(.zoomOut, in: state), 1, "\(state)")
        }
    }

    func testDestinationIsTwoTapsAwayEverywhere() {
        // Лупа есть в каждом состоянии, включая осмотр и выбор маршрута.
        for state in everyState {
            XCTAssertEqual(M.taps(.destination, in: state), 2, "\(state)")
        }
    }

    func testRouteCanAlwaysBeEndedWithinTwoTaps() {
        // Маршрут есть — снять его можно всегда: панелью «…», а где её нет —
        // сеткой «Куда»; на выборе маршрута — «Отменой».
        for state in everyState where state.routeActive {
            if state.previewing && !state.panning {
                XCTAssertEqual(M.taps(.cancelPreview, in: state), 1, "\(state)")
            } else {
                XCTAssertNotNil(M.taps(.endRoute, in: state), "\(state)")
                XCTAssertLessThanOrEqual(M.taps(.endRoute, in: state) ?? .max, 2, "\(state)")
            }
        }
    }

    func testRouteExtrasAreWithinTwoTaps() {
        for state in drivingStates where state.routeActive {
            XCTAssertLessThanOrEqual(M.taps(.camerasAhead, in: state) ?? .max, 2, "\(state)")
            XCTAssertEqual(M.taps(.overview, in: state), 2, "\(state)")
        }
    }

    func testRouteMenuIsNotOfferedWithoutARoute() {
        for state in everyState where !state.routeActive {
            XCTAssertNil(M.taps(.endRoute, in: state), "\(state)")
            XCTAssertNil(M.taps(.camerasAhead, in: state), "\(state)")
            XCTAssertNil(M.taps(.overview, in: state), "\(state)")
        }
    }

    // MARK: - Нет тупиков

    func testPanningAlwaysHasItsWayOut() {
        for state in everyState where state.panning {
            XCTAssertEqual(M.taps(.leavePanning, in: state), 1, "\(state)")
        }
    }

    func testDetachedMapAlwaysHasTheWayBack() {
        // Карту сдвинули — «к себе» в одно касание; осмотр вернётся следом.
        for state in drivingStates where !state.following {
            XCTAssertEqual(M.taps(.recenter, in: state), 1, "\(state)")
        }
        for state in drivingStates where state.following {
            XCTAssertEqual(M.taps(.pan, in: state), 1, "\(state)")
        }
    }

    func testReportIsNotOfferedWhereItCannotAnswer() {
        // Осмотр и выбор маршрута: система оставляет две кнопки карты, а на
        // выборе машина стоит — отмечать нечего.
        for state in everyState where state.panning || state.previewing {
            XCTAssertNil(M.taps(.report, in: state), "\(state)")
        }
    }

    func testNothingIsDeeperThanTwoTaps() {
        for state in everyState {
            for entry in M.entries(state) {
                XCTAssertLessThanOrEqual(entry.taps, 2, "\(entry) в \(state)")
            }
        }
    }
}
