//
//  RouteAdoptionTests.swift
//  RadarMapTests
//
//  Дорога водителя вместо перестроения (3.6–3.8): посчитанный вариант и
//  свой путь профиля принимаются после четырёх фиксов на них; параллельная
//  улица со встречным курсом, фикс без курса и фикс у текущей линии — нет;
//  цикл «уход — перестроение — уход» гасится растущей паузой.
//

import CoreLocation
import MapKit
import simd
import XCTest
@testable import RadarMap

final class RouteAdoptionTests: XCTestCase {

    /// Прямая на восток вдоль y = `north`, от x = 0 до `length` (м).
    private func east(_ north: Double, length: Double = 3000) -> [SIMD2<Double>] {
        stride(from: 0.0, through: length, by: 100).map { SIMD2($0, north) }
    }

    private func fix(_ x: Double, _ y: Double, course: Double = 90, deviation: Double = 200) -> RouteAdoption.Fix {
        RouteAdoption.Fix(point: SIMD2(x, y), course: course, deviation: deviation)
    }

    /// Фиксы через 15 м вдоль линии; id принятой линии или nil.
    private func drive(_ tracker: inout RouteAdoption.Tracker, candidates: [RouteAdoption.Candidate],
                       fixes: [RouteAdoption.Fix]) -> [Int?] {
        fixes.map { tracker.note($0, candidates: candidates) }
    }

    // MARK: - Принятие

    func testAnotherComputedVariantIsAdoptedAfterFourFixes() {
        // Текущая линия — в 200 м южнее; вариант построения идёт там, где машина.
        let variant = RouteAdoption.Candidate(id: 1, points: east(200))
        var tracker = RouteAdoption.Tracker()
        let fixes = (0..<4).map { fix(500 + Double($0) * 15, 203) }
        XCTAssertEqual(drive(&tracker, candidates: [variant], fixes: fixes), [nil, nil, nil, 1])
        XCTAssertNil(tracker.candidateID, "после перехода счёт с нуля")
    }

    func testProfileLineIsAdopted() {
        let mine = RouteAdoption.Candidate(id: -1, points: east(120))
        let other = RouteAdoption.Candidate(id: 0, points: east(400))
        var tracker = RouteAdoption.Tracker()
        let fixes = (0..<4).map { fix(900 + Double($0) * 15, 110, deviation: 120) }
        XCTAssertEqual(drive(&tracker, candidates: [other, mine], fixes: fixes).last, -1)
    }

    func testParallelStreetFortyMetresAwayWithOncomingCourseIsNotAdopted() {
        // Кандидат — улица на запад; машина едет на восток параллельной в 40 м.
        let westward = RouteAdoption.Candidate(id: 2, points: east(0).reversed())
        var tracker = RouteAdoption.Tracker()
        let parallel = (0..<6).map { fix(500 + Double($0) * 15, 40) }
        XCTAssertEqual(drive(&tracker, candidates: [westward], fixes: parallel).compactMap { $0 }, [])
        // Каждое из двух условий отказывает и само: в 40 м попутным курсом…
        let eastward = RouteAdoption.Candidate(id: 3, points: east(0))
        tracker = RouteAdoption.Tracker()
        XCTAssertEqual(drive(&tracker, candidates: [eastward], fixes: parallel).compactMap { $0 }, [])
        // …и в 10 м встречным.
        tracker = RouteAdoption.Tracker()
        let oncoming = (0..<6).map { fix(500 + Double($0) * 15, 10) }
        XCTAssertEqual(drive(&tracker, candidates: [westward], fixes: oncoming).compactMap { $0 }, [])
    }

    func testCourseWithinFortyFiveDegreesCounts() {
        let line = RouteAdoption.Candidate(id: 4, points: east(0))
        XCTAssertNotNil(RouteAdoption.offset(of: fix(500, 5, course: 130), on: line))
        XCTAssertNil(RouteAdoption.offset(of: fix(500, 5, course: 140), on: line))
        XCTAssertNotNil(RouteAdoption.offset(of: fix(500, 5, course: 50), on: line))
        XCTAssertNil(RouteAdoption.offset(of: fix(500, 5, course: 40), on: line))
    }

    func testNoCourseMeansNoProof() {
        let line = RouteAdoption.Candidate(id: 5, points: east(200))
        var tracker = RouteAdoption.Tracker()
        let fixes = (0..<6).map { fix(500 + Double($0) * 15, 200, course: -1) }
        XCTAssertEqual(drive(&tracker, candidates: [line], fixes: fixes).compactMap { $0 }, [])
    }

    func testStillNearTheCurrentLineResets() {
        // Три фикса у кандидата, потом машина вернулась к текущей линии — счёт с нуля.
        let line = RouteAdoption.Candidate(id: 6, points: east(200))
        var tracker = RouteAdoption.Tracker()
        var fixes = (0..<3).map { fix(500 + Double($0) * 15, 200) }
        fixes.append(fix(545, 200, deviation: 30))
        fixes += (0..<3).map { fix(560 + Double($0) * 15, 200) }
        XCTAssertEqual(drive(&tracker, candidates: [line], fixes: fixes).compactMap { $0 }, [])
        XCTAssertEqual(tracker.ticks, 3)
    }

    func testNearestOfTwoCandidatesCountsAndSwitchingRestarts() {
        let a = RouteAdoption.Candidate(id: 7, points: east(200))
        let b = RouteAdoption.Candidate(id: 8, points: east(225))
        var tracker = RouteAdoption.Tracker()
        // Два фикса у a, два у b — ни одна не набрала четырёх подряд.
        let fixes = [fix(500, 201), fix(515, 202), fix(530, 224), fix(545, 223)]
        XCTAssertEqual(drive(&tracker, candidates: [a, b], fixes: fixes).compactMap { $0 }, [])
        XCTAssertEqual(tracker.candidateID, 8)
        XCTAssertEqual(tracker.ticks, 2)
    }

    // MARK: - Против цикла (3.8)

    func testQuickLeavesDoubleThePause() {
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        var loop = RouteAdoption.LoopGuard()
        XCTAssertEqual(loop.pause, 20)
        var now = t0
        for expected in [40.0, 80, 120, 120] {
            loop.rebuilt(at: now)
            now += 30
            loop.note(onLine: false, confirmedOff: true, now: now)
            XCTAssertEqual(loop.pause, expected)
            // Повторный «съезд» с той же линии — не второй уход.
            loop.note(onLine: false, confirmedOff: true, now: now + 1)
            XCTAssertEqual(loop.pause, expected)
            now += 200
        }
    }

    func testSlowLeaveIsNotALoopAndThreeMinutesOnTheLineReset() {
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        var loop = RouteAdoption.LoopGuard()
        loop.rebuilt(at: t0)
        loop.note(onLine: false, confirmedOff: true, now: t0 + 70)
        XCTAssertEqual(loop.pause, 20, "ушли через 70 с — это не цикл")
        loop.rebuilt(at: t0 + 100)
        loop.note(onLine: false, confirmedOff: true, now: t0 + 110)
        XCTAssertEqual(loop.pause, 40)
        // Вернулись на линию и держимся три минуты — снова обычная пауза.
        for second in stride(from: 120.0, through: 290, by: 1) {
            loop.note(onLine: true, confirmedOff: false, now: t0 + second)
        }
        XCTAssertEqual(loop.pause, 40, "2 мин 50 с — ещё нет")
        loop.note(onLine: true, confirmedOff: false, now: t0 + 300)
        XCTAssertEqual(loop.pause, 20)
    }

    func testGateWaitsForThePause() {
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        var gate = RerouteGate()
        XCTAssertFalse(gate.note(deviation: 200, now: t0, pause: 40))
        _ = gate.note(deviation: 200, now: t0 + 1, pause: 40)
        XCTAssertTrue(gate.note(deviation: 200, now: t0 + 2, pause: 40), "первое перестроение — сразу")
        for second in 3..<42 {
            XCTAssertFalse(gate.note(deviation: 200, now: t0 + Double(second), pause: 40), "\(second) с")
        }
        XCTAssertTrue(gate.note(deviation: 200, now: t0 + 43, pause: 40))
    }

    /// Водитель едет своей дорогой: каждая новая линия через 25 с уводит
    /// в сторону. Без паузы против цикла — перестроение каждые ~23 с, с ней —
    /// реже вчетверо, а промежуток доходит до двух минут.
    func testLoopIsDamped() {
        func rebuilds(guarded: Bool) -> [Double] {
            let t0 = Date(timeIntervalSince1970: 1_800_000_000)
            var gate = RerouteGate()
            var loop = RouteAdoption.LoopGuard()
            loop.rebuilt(at: t0)
            var lineSince = 0.0
            var times: [Double] = []
            for second in 1...600 {
                let t = Double(second)
                let deviation = t - lineSince > 25 ? 200.0 : 5
                let confirmed = gate.observe(deviation: deviation)
                if guarded { loop.note(onLine: deviation <= 50, confirmedOff: confirmed, now: t0 + t) }
                if confirmed, gate.fire(now: t0 + t, pause: guarded ? loop.pause : AppConfig.rerouteCooldownSeconds) {
                    times.append(t)
                    lineSince = t
                    loop.rebuilt(at: t0 + t)
                }
            }
            return times
        }
        let plain = rebuilds(guarded: false)
        let damped = rebuilds(guarded: true)
        XCTAssertGreaterThanOrEqual(plain.count, 20)
        XCTAssertLessThan(damped.count * 3, plain.count, "\(damped)")
        let gaps = zip(damped, damped.dropFirst()).map { $1 - $0 }
        XCTAssertGreaterThanOrEqual(gaps.max() ?? 0, AppConfig.rerouteLoopMaxPauseSeconds)
    }
    // MARK: - После перехода (ревью: прогресс, манёвры, остаток)

    /// Вариант построения от старта маршрута: 10 км на восток, точки через
    /// 100 м, повороты на 2, 5 и 8 км. Машина приняла его на шестом километре.
    func testAdoptedVariantSeatsAtTheCarNotAtItsStart() {
        let lat = 41.30, k = 111_320 * cos(41.30 * .pi / 180)
        func at(_ x: Double, _ y: Double = 0) -> CLLocationCoordinate2D {
            CLLocationCoordinate2D(latitude: lat + y / 111_320, longitude: 69.20 + x / k)
        }
        let points = stride(from: 0.0, through: 10_000, by: 100).map { MKMapPoint(at($0)) }
        let cumulative = RouteService.cumulative(of: points)
        let seated = RouteService.seat(MKMapPoint(at(6000, 8)), onto: points, cum: cumulative, course: 90)
        // (b) прогресс — у машины сразу, а не 0 до следующего фикса: окно
        // вокруг старта линии её бы не нашло.
        XCTAssertEqual(seated.along, 6000, accuracy: 30)
        XCTAssertLessThan(seated.deviation, 15)
        var hint = 0
        let windowed = RouteService.project(MKMapPoint(at(6000, 8)), onto: points, cum: cumulative, hint: &hint,
                                            allowFullScan: false, course: 90)
        XCTAssertGreaterThan(windowed.deviation, 1000, "без полного перебора машину ищут у старта")
        // (a) пройденные манёвры — не «следующий»: голос до них не дойдёт.
        let steps = [2000.0, 5000, 8000, 10_000].map {
            RouteStep(distanceAlong: $0, text: "", icon: "arrow.up", kind: $0 == 10_000 ? .arrive : .left)
        }
        XCTAssertEqual(RouteService.firstStepAhead(steps, along: seated.along), 2)
        XCTAssertNil(RouteService.firstStepAhead(steps, along: 10_000))
        // (c) остаток — от машины: 4 км из 10, время графа — его доля.
        let variant = RouteService.Variant(id: 0, points: points,
                                           polyline: MKPolyline(points: points, count: points.count),
                                           distance: cumulative.last ?? 0, travelTime: 1200, cameras: [], steps: steps)
        let remaining = variant.distance - seated.along
        XCTAssertEqual(remaining, 4000, accuracy: 40)
        XCTAssertEqual(RouteService.graphRemaining(variant, remainingDistance: remaining), 480, accuracy: 10)
    }
}
