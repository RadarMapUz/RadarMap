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

    func testRouteMenuLivesInThePanelWhenThereIsOne() {
        let guiding = M.State(tripActive: true, routeActive: true, panel: true)
        let places = Dictionary(grouping: M.entries(guiding), by: \.action).mapValues { $0.map(\.place) }
        XCTAssertEqual(places[.endRoute], [.panel])
        XCTAssertEqual(places[.camerasAhead], [.panel])
        XCTAssertEqual(places[.overview], [.panel])
        // Без панели (до iOS 27) — в сетке «Куда», и только там.
        let old = M.State(tripActive: true, routeActive: true, panel: false)
        let oldPlaces = Dictionary(grouping: M.entries(old), by: \.action).mapValues { $0.map(\.place) }
        XCTAssertEqual(oldPlaces[.endRoute], [.grid])
        XCTAssertEqual(oldPlaces[.camerasAhead], [.grid])
    }

    // MARK: - Частое — рядом

    func testFrequentActionsAreOneTapAway() {
        for state in drivingStates {
            XCTAssertEqual(M.taps(.report, in: state), 1, "\(state)")
            XCTAssertEqual(M.taps(.tripToggle, in: state), 1, "\(state)")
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
