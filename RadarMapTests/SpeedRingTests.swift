//
//  SpeedRingTests.swift
//  RadarMapTests
//
//  Выдержка кольца превышения: не мигает на границе лимита.
//

import XCTest
@testable import RadarMap

final class SpeedRingTests: XCTestCase {

    func testAppearsOnlyAfterHold() {
        var gate = SpeedRingGate()
        XCTAssertFalse(gate.update(over: true, visible: true, now: 0))
        XCTAssertFalse(gate.update(over: true, visible: true, now: AppConfig.speedRingAppearSeconds - 0.1))
        XCTAssertTrue(gate.update(over: true, visible: true, now: AppConfig.speedRingAppearSeconds))
    }

    func testShortSpikeNeverShows() {
        var gate = SpeedRingGate()
        gate.update(over: true, visible: true, now: 0)
        gate.update(over: false, visible: true, now: 1)
        // Новый всплеск отсчитывается заново.
        XCTAssertFalse(gate.update(over: true, visible: true, now: 1.5))
        XCTAssertFalse(gate.update(over: true, visible: true, now: 1.5 + AppConfig.speedRingAppearSeconds - 0.1))
    }

    func testClearsOnlyAfterHold() {
        var gate = SpeedRingGate()
        gate.update(over: true, visible: true, now: 0)
        XCTAssertTrue(gate.update(over: true, visible: true, now: 3))
        XCTAssertTrue(gate.update(over: false, visible: true, now: 4))
        XCTAssertTrue(gate.update(over: false, visible: true, now: 4 + AppConfig.speedRingClearSeconds - 0.1))
        XCTAssertFalse(gate.update(over: false, visible: true, now: 4 + AppConfig.speedRingClearSeconds))
    }

    func testBlinkAtBoundaryKeepsRingOn() {
        var gate = SpeedRingGate()
        gate.update(over: true, visible: true, now: 0)
        gate.update(over: true, visible: true, now: 2)
        XCTAssertTrue(gate.isOn)
        // Лимит то выше, то ниже каждую секунду — кольцо не гаснет.
        var t = 3.0
        for i in 0..<10 {
            XCTAssertTrue(gate.update(over: i % 2 == 1, visible: true, now: t))
            t += 1
        }
    }

    func testSecondsToChange() {
        var gate = SpeedRingGate()
        XCTAssertNil(gate.secondsToChange(now: 0))
        gate.update(over: true, visible: true, now: 10)
        XCTAssertEqual(gate.secondsToChange(now: 10.5) ?? -1, AppConfig.speedRingAppearSeconds - 0.5, accuracy: 1e-9)
        gate.update(over: true, visible: true, now: 12)
        XCTAssertNil(gate.secondsToChange(now: 12))
        gate.update(over: false, visible: true, now: 13)
        XCTAssertEqual(gate.secondsToChange(now: 13) ?? -1, AppConfig.speedRingClearSeconds, accuracy: 1e-9)
    }

    func testRadiusFollowsLongestSide() {
        XCTAssertEqual(SpeedRingGate.radius(cursorSize: CGSize(width: 30, height: 36)),
                       36 * AppConfig.speedRingRadiusScale)
        XCTAssertEqual(SpeedRingGate.radius(cursorSize: CGSize(width: 40, height: 20)),
                       40 * AppConfig.speedRingRadiusScale)
    }

    private func lit() -> SpeedRingGate {
        var gate = SpeedRingGate()
        gate.update(over: true, visible: true, now: 0)
        gate.update(over: true, visible: true, now: 3)
        XCTAssertTrue(gate.isOn)
        return gate
    }

    func testNilVerdictClearsAtOnce() {
        var gate = lit()
        XCTAssertFalse(gate.update(over: nil, visible: true, now: 3.1))
        XCTAssertNil(gate.secondsToChange(now: 3.1))
        // После сброса новое появление снова ждёт выдержку.
        XCTAssertFalse(gate.update(over: true, visible: true, now: 3.2))
    }

    func testInvisibleClearsAtOnce() {
        var gate = lit()
        XCTAssertFalse(gate.update(over: true, visible: false, now: 3.1))
        XCTAssertFalse(gate.isOn)
    }

    func testVerdict() {
        XCTAssertNil(SpeedRingGate.verdict(allowed: false, stale: false, over: true))
        XCTAssertNil(SpeedRingGate.verdict(allowed: true, stale: true, over: true))
        XCTAssertEqual(SpeedRingGate.verdict(allowed: true, stale: false, over: true), true)
        XCTAssertEqual(SpeedRingGate.verdict(allowed: true, stale: false, over: false), false)
    }
}
