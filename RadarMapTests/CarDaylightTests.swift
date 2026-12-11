//
//  CarDaylightTests.swift
//  RadarMapTests
//
//  Тема экрана машины в «Авто»: солнце главное, сигнал машины — только если
//  он сменился посреди подключения; ручная тема старше всего.
//

import XCTest
@testable import RadarMap

final class CarDaylightTests: XCTestCase {

    func testSunriseWithPermanentlyDarkCar() {
        var state = CarDaylight()
        XCTAssertFalse(state.decide(appearance: .auto, sunDay: false, carDark: true).day)
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: true).day)
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: true).day)
    }

    func testInitialCarSignalDoesNotBeatSun() {
        var state = CarDaylight()
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: true).day)
        var other = CarDaylight()
        XCTAssertFalse(other.decide(appearance: .auto, sunDay: false, carDark: false).day)
    }

    func testTunnelByDay() {
        var state = CarDaylight()
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: false).day)
        XCTAssertFalse(state.decide(appearance: .auto, sunDay: true, carDark: true).day)
        XCTAssertFalse(state.decide(appearance: .auto, sunDay: true, carDark: true).day)
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: false).day)
    }

    func testManualNightByDay() {
        var state = CarDaylight()
        XCTAssertFalse(state.decide(appearance: .dark, sunDay: true, carDark: false).day)
        XCTAssertFalse(state.decide(appearance: .dark, sunDay: true, carDark: true).day)
        XCTAssertTrue(state.decide(appearance: .light, sunDay: false, carDark: true).day)
    }

    func testSunsetAfterCarSwitchedToLightByDay() {
        var state = CarDaylight()
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: true).day)
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: false).day)
        XCTAssertFalse(state.decide(appearance: .auto, sunDay: false, carDark: false).day)
    }

    func testManualBackToAutoFollowsSun() {
        var state = CarDaylight()
        _ = state.decide(appearance: .auto, sunDay: true, carDark: false)
        _ = state.decide(appearance: .auto, sunDay: true, carDark: true)
        XCTAssertFalse(state.decide(appearance: .auto, sunDay: true, carDark: true).day)
        XCTAssertFalse(state.decide(appearance: .dark, sunDay: true, carDark: true).day)
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: true).day)
    }

    func testUnknownCarSignalFollowsSun() {
        var state = CarDaylight()
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: nil).day)
    }

    func testCarFlipWinsOverSunChangeInOneCall() {
        var state = CarDaylight()
        _ = state.decide(appearance: .auto, sunDay: false, carDark: true)
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: false).day)
    }

    func testFirstRealValueAfterNilIsBaseline() {
        var state = CarDaylight()
        _ = state.decide(appearance: .auto, sunDay: true, carDark: nil)
        XCTAssertTrue(state.decide(appearance: .auto, sunDay: true, carDark: true).day)
    }

    func testReconnectWithDifferentSignalIsNotAFlip() {
        let source = CarThemeSource()
        source.connect(main: true, dark: false)
        _ = source.decide(appearance: .auto, sunDay: true)
        source.connect(main: true, dark: true)
        XCTAssertTrue(source.decide(appearance: .auto, sunDay: true).day)
    }

    func testUnspecifiedStyleIsUnknown() {
        XCTAssertNil(CarThemeSource.dark(from: .unspecified))
        XCTAssertEqual(CarThemeSource.dark(from: .dark), true)
        XCTAssertEqual(CarThemeSource.dark(from: .light), false)
    }

    func testBackgroundTraitCallbacksAreIgnored() {
        let source = CarThemeSource()
        source.connect(main: false, dark: false)
        _ = source.decide(appearance: .auto, sunDay: true)
        source.signal(dark: true, fromMain: false, onScreen: false)
        source.signal(dark: false, fromMain: false, onScreen: false)
        XCTAssertTrue(source.decide(appearance: .auto, sunDay: true).day)
        XCTAssertFalse(source.carDark ?? true)
    }

    func testTileTraitIgnoredWhileMainConnected() {
        let source = CarThemeSource()
        source.connect(main: true, dark: false)
        _ = source.decide(appearance: .auto, sunDay: true)
        source.signal(dark: true, fromMain: false)
        source.connect(main: false, dark: true)
        XCTAssertTrue(source.decide(appearance: .auto, sunDay: true).day)
        source.disconnectMain()
        source.signal(dark: true, fromMain: false)
        XCTAssertEqual(source.carDark, true)
    }

    /// Трейт плитки пришёл раньше сигнала основной сцены: плитка решила по
    /// старому, основная — по новому. Ревизия решения растёт, плитка по ней
    /// пересчитывает и получает то же, что основная; повторный пересчёт
    /// ревизию не двигает (без петли).
    func testMainFlipRevisesTheDecisionForTileAndCluster() {
        let source = CarThemeSource()
        source.connect(main: true, dark: false)
        XCTAssertTrue(source.decide(appearance: .auto, sunDay: true).day)
        let before = source.revision
        source.signal(dark: true, fromMain: false)            // трейт плитки — мимо
        XCTAssertTrue(source.decide(appearance: .auto, sunDay: true).day, "плитка — по старому")
        XCTAssertEqual(source.revision, before)
        source.signal(dark: true, fromMain: true)             // основная: фары
        XCTAssertFalse(source.decide(appearance: .auto, sunDay: true).day, "основная — ночь")
        XCTAssertGreaterThan(source.revision, before, "плитка и приборка узнают о смене")
        let after = source.revision
        XCTAssertFalse(source.decide(appearance: .auto, sunDay: true).day, "плитка по ревизии — тоже ночь")
        XCTAssertEqual(source.revision, after, "то же решение ревизию не двигает")
    }
}
