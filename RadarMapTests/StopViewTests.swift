//
//  StopViewTests.swift
//  RadarMapTests
//
//  «Стоим» с гистерезисом: светофор в 2 с ничего не меняет, пробка «ползком»
//  не качает детали; конец пробки на пути вперёд; значки заведений стоя.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class StopViewTests: XCTestCase {

    private let t0 = Date(timeIntervalSince1970: 0)

    // MARK: - Гистерезис

    func testStandsOnlyAfterFourSlowSeconds() {
        var t = StopView.Tracker()
        t.update(speedKmh: 40, active: true, at: t0)
        XCTAssertFalse(t.update(speedKmh: 0, active: true, at: t0 + 1))
        XCTAssertFalse(t.update(speedKmh: 0, active: true, at: t0 + 3),
                       "2 с на перекрёстке — ещё не остановка")
        XCTAssertTrue(t.update(speedKmh: 0, active: true,
                               at: t0 + 1 + AppConfig.stopViewEnterSeconds))
    }

    func testLeavesAtExitSpeedNotBefore() {
        var t = standing()
        XCTAssertTrue(t.update(speedKmh: 8, active: true, at: t0 + 20),
                      "ползком — всё ещё стоим")
        XCTAssertTrue(t.update(speedKmh: 20, active: true, at: t0 + 20.5),
                      "рывок на пару метров — тоже")
        XCTAssertFalse(t.update(speedKmh: AppConfig.stopViewExitKmh, active: true,
                                at: t0 + 21))
    }

    func testOffTripResets() {
        var t = standing()
        XCTAssertFalse(t.update(speedKmh: 0, active: false, at: t0 + 20))
        XCTAssertFalse(t.update(speedKmh: 0, active: true, at: t0 + 21),
                       "после сброса гистерезис заново")
    }

    func testCrawlInJamDoesNotToggle() {
        // Пробка: стоим 12 с, ползём 3–9 км/ч 6 с — по кругу три минуты.
        var t = StopView.Tracker()
        var flips = 0, last = false
        var noise: UInt64 = 0x2545_F491_4F6C_DD1D
        for second in 0..<180 {
            let phase = second % 18
            noise ^= noise << 13; noise ^= noise >> 7; noise ^= noise << 17
            let speed = phase < 12 ? 0 : 3 + Double(noise % 600) / 100
            let s = t.update(speedKmh: speed, active: true,
                             at: t0 + TimeInterval(second))
            if s != last { flips += 1; last = s }
        }
        XCTAssertEqual(flips, 1, "встали один раз — и стоим, пока ползём")
    }

    func testStopAndGoDoesNotPump() {
        // Рывками: 6 с стоим, 4 с едем 20 км/ч (~22 м) — вид не входит и не
        // выходит на каждом рывке.
        var t = StopView.Tracker()
        var flips = 0, last = false
        for second in 0..<120 {
            let speed = second % 10 < 6 ? 0.0 : 20
            let s = t.update(speedKmh: speed, active: true,
                             at: t0 + TimeInterval(second))
            if s != last { flips += 1; last = s }
        }
        XCTAssertEqual(flips, 1, "встали один раз")
    }

    func testStartFromLightLeavesWithinSeconds() {
        // Зелёный: разгон 1,5 м/с² — вид снят на 4–6-й секунде.
        var t = standing()
        var left: Int?
        for second in 1...10 {
            let kmh = 1.5 * Double(second) * 3.6
            if !t.update(speedKmh: kmh, active: true,
                         at: t0 + 20 + TimeInterval(second)) {
                left = second
                break
            }
        }
        XCTAssertNotNil(left)
        XCTAssertLessThanOrEqual(left ?? 99, 6)
    }

    func testSteadyCrawlEventuallyCountsAsMoving() {
        // 6 км/ч без остановок — это уже езда: через 40 м вид снят.
        var t = standing()
        var left = false
        for second in 1...40 where !left {
            left = !t.update(speedKmh: 6, active: true,
                             at: t0 + 20 + TimeInterval(second))
        }
        XCTAssertTrue(left)
    }

    func testReentryWaitsAfterStart() {
        var t = standing()
        XCTAssertFalse(t.update(speedKmh: 30, active: true, at: t0 + 20))
        for second in 21...28 {
            XCTAssertFalse(t.update(speedKmh: 0, active: true,
                                    at: t0 + TimeInterval(second)),
                           "снова встать — не раньше чем через \(AppConfig.stopViewReenterSeconds) с")
        }
        XCTAssertTrue(t.update(speedKmh: 0, active: true,
                               at: t0 + 20 + AppConfig.stopViewReenterSeconds))
    }

    // MARK: - Пробка

    private let start = CLLocationCoordinate2D(latitude: 41.30, longitude: 69.28)

    /// Путь на север длиной `meters`, уровень по расстоянию от начала.
    private func jam(_ meters: Double, levels: (Double) -> Int?) -> Double? {
        let end = CLLocationCoordinate2D(latitude: start.latitude + meters / 111_320, longitude: start.longitude)
        return StopView.jamEnd(path: [start, end]) { point, _ in
            levels((point.latitude - self.start.latitude) * 111_320)
        }
    }

    func testJamEndWhenWeAreInIt() throws {
        let end = try XCTUnwrap(jam(450) { $0 < 300 ? 3 : 1 })
        XCTAssertEqual(end, 300, accuracy: 26)
    }

    func testJamStartingFarAheadIsNotOurs() {
        XCTAssertNil(jam(450) { $0 > 150 ? 3 : nil }, "пробка в 150 м — не та, в которой стоим")
    }

    func testShortSlowPatchIsNotAJam() {
        XCTAssertNil(jam(450) { $0 < 60 ? 2 : 1 })
    }

    func testShortGapDoesNotSplitTheJam() throws {
        let end = try XCTUnwrap(jam(450) { ($0 > 100 && $0 < 130) ? 1 : ($0 < 300 ? 2 : nil) })
        XCTAssertEqual(end, 300, accuracy: 26, "одно свободное ребро на перекрёстке — та же пробка")
    }

    func testJamToThePathEnd() throws {
        let end = try XCTUnwrap(jam(450) { _ in 3 })
        XCTAssertEqual(end, 450, accuracy: 1)
    }

    func testNoTrafficDataNoJam() {
        XCTAssertNil(jam(450) { _ in nil })
    }

    // MARK: - Детали (какие значки стоя — MapDetailPolicyTests)

    func testCarClearRingIsAClosedCircle() {
        let c = CLLocationCoordinate2D(latitude: 41.3, longitude: 69.28)
        let ring = StopView.carClearRing(center: c, radius: 40)
        XCTAssertEqual(ring.first?.latitude, ring.last?.latitude)
        XCTAssertEqual(ring.first?.longitude, ring.last?.longitude)
        for p in ring {
            XCTAssertEqual(GeoMath.fastDistance(c.latitude, c.longitude, p.latitude, p.longitude), 40, accuracy: 1)
        }
    }

    func testCarClearRewritesOnlyOnRealMoves() {
        let a = CLLocationCoordinate2D(latitude: 41.3, longitude: 69.28)
        let jitter = CLLocationCoordinate2D(latitude: 41.3 + 3 / 111_320, longitude: 69.28)
        let moved = CLLocationCoordinate2D(latitude: 41.3 + 12 / 111_320, longitude: 69.28)
        XCTAssertFalse(StopView.carClearNeedsRewrite(a, jitter), "шум позиции стоя — фильтр тот же")
        XCTAssertTrue(StopView.carClearNeedsRewrite(a, moved))
        XCTAssertTrue(StopView.carClearNeedsRewrite(nil, a))
        XCTAssertFalse(StopView.carClearNeedsRewrite(nil, nil))
    }

    // MARK: -

    private func standing() -> StopView.Tracker {
        var t = StopView.Tracker()
        t.update(speedKmh: 40, active: true, at: t0)
        var s = false
        for second in 1...10 {
            s = t.update(speedKmh: 0, active: true, at: t0 + TimeInterval(second))
        }
        XCTAssertTrue(s)
        return t
    }
}
