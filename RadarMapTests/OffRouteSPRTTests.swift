//
//  OffRouteSPRTTests.swift
//  RadarMapTests
//
//  М6: сход с линии по критерию Вальда. Шум — синтетика из квантилей замера
//  на 76 поездках (Fixtures/gps_noise_owner.json), генератор с фиксированным
//  зерном: шум на линии не решает никогда, параллельная улица — за 3–4 фикса.
//

import XCTest
@testable import RadarMap

final class OffRouteSPRTTests: XCTestCase {
    private let params = OffRouteSPRT.Params.standard

    // MARK: - Шум из замера

    /// Квантили |d| (м) и |ошибки курса| (°) одной полосы скоростей.
    private struct Bucket {
        let lateral: [(p: Double, v: Double)]
        let course: [(p: Double, v: Double)]
    }

    private static func bucket(_ name: String) throws -> Bucket {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("Fixtures/gps_noise_owner.json")
        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        let buckets = try XCTUnwrap(root["buckets"] as? [String: Any])
        let b = try XCTUnwrap(buckets[name] as? [String: Any])
        func table(_ key: String) throws -> [(p: Double, v: Double)] {
            let q = try XCTUnwrap(b[key] as? [String: Double])
            let points = try [50, 68, 90, 95, 99].map { p -> (p: Double, v: Double) in
                (Double(p) / 100, try XCTUnwrap(q["p\(p)"]))
            }
            // Хвост за p99 — до полуторного p99: шум замера занижен.
            return [(0, 0)] + points + [(1, points[4].v * 1.5)]
        }
        return Bucket(lateral: try table("lateral_abs_m"), course: try table("course_abs_deg"))
    }

    /// SplitMix64: одно зерно — одна последовательность на любой машине.
    private struct Rng {
        var state: UInt64
        mutating func next() -> Double {
            state &+= 0x9E37_79B9_7F4A_7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
            z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
            z ^= z >> 31
            return Double(z >> 11) / Double(1 << 53)
        }
    }

    private static func quantile(_ table: [(p: Double, v: Double)], _ u: Double) -> Double {
        for i in 1..<table.count where u <= table[i].p {
            let a = table[i - 1], b = table[i]
            return a.v + (b.v - a.v) * (u - a.p) / (b.p - a.p)
        }
        return table[table.count - 1].v
    }

    /// Боковой шум со знаком и ошибка курса.
    private static func noise(_ bucket: Bucket, _ rng: inout Rng) -> (d: Double, course: Double) {
        let d = quantile(bucket.lateral, rng.next()) * (rng.next() < 0.5 ? -1 : 1)
        return (d, quantile(bucket.course, rng.next()))
    }

    private func motion(_ kmh: Double, course: Double?, accuracy: Double = 5) -> OffRouteSPRT.Motion {
        OffRouteSPRT.Motion(accuracy: accuracy, speedKmh: kmh, courseError: course)
    }

    /// Шум на линии `warmup` фиксов, потом сдвиг на `offset` вбок (той же
    /// дорогой, курс параллелен): номер фикса решения после сдвига, nil — нет.
    private func fixesToDecision(offset: Double, bucket: Bucket, kmh: Double, seed: UInt64,
                                 warmup: Int = 120) -> Int? {
        var sprt = OffRouteSPRT(params: params)
        var rng = Rng(state: seed)
        for _ in 0..<warmup {
            let n = Self.noise(bucket, &rng)
            if sprt.note(deviation: n.d, motion: motion(kmh, course: n.course)) { return -1 }
        }
        for fix in 1...30 {
            let n = Self.noise(bucket, &rng)
            if sprt.note(deviation: offset + n.d, motion: motion(kmh, course: n.course)) { return fix }
        }
        return nil
    }

    // MARK: - Пороги

    func testWaldBoundsAndTwoFixesNeverDecide() {
        XCTAssertEqual(params.upper, 4.554, accuracy: 0.001)
        XCTAssertEqual(params.lower, -2.986, accuracy: 0.001)
        XCTAssertLessThan(params.lower + 2 * params.fixMax, params.upper, "два фикса не решают никогда")
        XCTAssertGreaterThanOrEqual(params.lower + 3 * params.fixMax, params.upper, "три далёких — решают")
        XCTAssertLessThan(params.lower + 3 * params.clip, params.upper, "у 30 м — четыре фикса от пола")
    }

    // MARK: - Шум на линии

    /// 1000 фиксов шума 30–60 км/ч и 1000 фиксов 20–30 км/ч (там курс в
    /// поворотах уходит до 86° на p99) — ни одного решения.
    func testNoiseOnTheLineNeverDecides() throws {
        for (name, kmh) in [("30-60", 45.0), ("10-30", 25.0)] {
            let bucket = try Self.bucket(name)
            var sprt = OffRouteSPRT(params: params)
            var rng = Rng(state: 0xC0FFEE)
            var decisions = 0
            for _ in 0..<1000 {
                let n = Self.noise(bucket, &rng)
                if sprt.note(deviation: n.d, motion: motion(kmh, course: n.course)) {
                    decisions += 1
                    sprt.reset()
                }
            }
            XCTAssertEqual(decisions, 0, name)
            XCTAssertEqual(sprt.score, params.lower, accuracy: 1e-9, "на линии сумма лежит на полу B")
        }
    }

    // MARK: - Другая дорога

    func testParallelRoad30mIsFoundWithinFourFixes() throws {
        let bucket = try Self.bucket("30-60")
        let found = (1...20).map { fixesToDecision(offset: 30, bucket: bucket, kmh: 45, seed: UInt64($0)) }
        XCTAssertFalse(found.contains(-1), "ложное решение на прогреве")
        XCTAssertTrue(found.allSatisfy { ($0 ?? 99) <= 4 }, "\(found)")
    }

    func testRoad60mAwayIsFoundWithinThreeFixes() throws {
        let bucket = try Self.bucket("30-60")
        let found = (1...20).map { fixesToDecision(offset: 60, bucket: bucket, kmh: 45, seed: UInt64($0)) }
        XCTAssertTrue(found.allSatisfy { ($0 ?? 99) <= 3 }, "\(found)")
    }

    /// 200 м — жёсткое правило RerouteGate (150 м, три фикса) и Вальд сам: не дольше трёх.
    func testFarAwayIsFoundWithinThreeFixes() throws {
        let bucket = try Self.bucket("30-60")
        let found = (1...20).map { fixesToDecision(offset: 200, bucket: bucket, kmh: 45, seed: UInt64($0)) }
        XCTAssertTrue(found.allSatisfy { $0 == 3 }, "\(found)")
        var gate = RerouteGate()
        var rng = Rng(state: 7)
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        let fired = (0..<3).map { tick -> Bool in
            let n = Self.noise(bucket, &rng)
            return gate.note(deviation: 200 + n.d, now: t0.addingTimeInterval(Double(tick)),
                             drift: AppConfig.rerouteDriftMeters,
                             motion: motion(5, course: nil))
        }
        XCTAssertEqual(fired, [false, false, true], "и стоя: 150 м решают за три фикса")
    }

    // MARK: - Что не решает

    /// Стоим (5 км/ч), позицию уводит на 40 м: сумма заморожена, снос 50 м не
    /// набирается — ни решения, ни сдвига суммы.
    func testStandingDriftDoesNotDecide() throws {
        let bucket = try Self.bucket("0-10")
        var gate = RerouteGate()
        var rng = Rng(state: 42)
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        for tick in 0..<300 {
            let n = Self.noise(bucket, &rng)
            XCTAssertFalse(gate.note(deviation: 40 + n.d, now: t0.addingTimeInterval(Double(tick)),
                                     drift: RerouteGate.driftLimit(accuracy: 10),
                                     motion: motion(5, course: n.course, accuracy: 10)), "фикс \(tick)")
        }
        XCTAssertEqual(gate.sprt.score, params.lower, accuracy: 1e-9)
    }

    /// Ниже 20 км/ч сумма не растёт и не сбрасывается: накопленное на ходу
    /// переживает светофор.
    func testSlowFixesFreezeTheScore() {
        var sprt = OffRouteSPRT(params: params)
        sprt.note(deviation: 30, motion: motion(40, course: 1))
        sprt.note(deviation: 30, motion: motion(40, course: 1))
        let held = sprt.score
        for _ in 0..<20 { sprt.note(deviation: 2, motion: motion(5, course: 1)) }
        XCTAssertEqual(sprt.score, held, "на светофоре — ни за линию, ни против")
        XCTAssertFalse(sprt.note(deviation: 30, motion: motion(40, course: 1)))
        XCTAssertTrue(sprt.note(deviation: 30, motion: motion(40, course: 1)), "тронулись — дособрали")
    }

    /// Одиночный выброс 25 м и даже два подряд на 80 м посреди линии — нет.
    func testOutliersDoNotDecide() throws {
        let bucket = try Self.bucket("30-60")
        for burst in [[25.0], [80, 80]] {
            var sprt = OffRouteSPRT(params: params)
            var rng = Rng(state: 99)
            var decided = false
            for tick in 0..<200 {
                let n = Self.noise(bucket, &rng)
                let jump = tick >= 100 && tick < 100 + burst.count ? burst[tick - 100] : 0
                decided = decided || sprt.note(deviation: jump + n.d, motion: motion(45, course: n.course))
            }
            XCTAssertFalse(decided, "\(burst)")
        }
    }

    // MARK: - Курс

    /// Курс в пределах шума замера (p99 на 30–60, p95 на 10–30) ничего не
    /// добавляет; 60° и больше — полный вклад.
    func testCourseEvidenceStartsBeyondMeasuredNoise() throws {
        let fast = try Self.bucket("30-60"), slow = try Self.bucket("10-30")
        XCTAssertEqual(OffRouteSPRT.course(error: fast.course[5].v, params: params), 0)
        XCTAssertEqual(OffRouteSPRT.course(error: slow.course[4].v, params: params), 0)
        XCTAssertEqual(OffRouteSPRT.course(error: 25, params: params), 0)
        XCTAssertEqual(OffRouteSPRT.course(error: 60, params: params), params.clip)
        XCTAssertEqual(OffRouteSPRT.course(error: 180, params: params), params.clip)
        XCTAssertEqual(OffRouteSPRT.course(error: .nan, params: params), 0)
    }

    /// Свернули под прямым углом на 30 км/ч: курс учитывается только дальше 40 м
    /// от линии и не ускоряет решение — прыжок фикса с отставшим курсом важнее.
    func testTurnOffIsFasterWithCourse() {
        func decideAt(course: Double?) -> Int? {
            var sprt = OffRouteSPRT(params: params)
            for fix in 1...12 where sprt.note(deviation: 8 * Double(fix), motion: motion(30, course: course)) {
                return fix
            }
            return nil
        }
        XCTAssertEqual(decideAt(course: nil), 6)
        XCTAssertEqual(decideAt(course: 90), 6)
    }

    /// Поворот по маршруту: курс отстаёт от ветки на 70°, машина на линии —
    /// сумма не двигается с пола.
    func testCourseLagInARouteTurnDoesNotMove() {
        var sprt = OffRouteSPRT(params: params)
        for _ in 0..<6 { XCTAssertFalse(sprt.note(deviation: 9, motion: motion(25, course: 70))) }
        XCTAssertEqual(sprt.score, params.lower, accuracy: 1e-9)
    }

    /// Плохой фикс (точность 30 м): та же параллельная улица в 30 м — не
    /// за три фикса, шумный фикс маршрут у соседней улицы не дёргает.
    func testPoorFixesNeedMoreEvidence() {
        var sprt = OffRouteSPRT(params: params)
        let fixes = (1...20).first { _ in sprt.note(deviation: 30, motion: motion(45, course: 1, accuracy: 30)) }
        XCTAssertNotNil(fixes)
        XCTAssertGreaterThan(fixes ?? 0, 5)
    }

    // MARK: - В RerouteGate

    /// Свернул мимо (прогон 21.10, 31 км/ч, отклонение пляшет вокруг 150 м):
    /// снос 50 м решал на седьмом фиксе, Вальд — на шестом.
    func testDancingTurnOffIsDecidedEarlier() {
        let recorded: [Double] = [0, 8, 12, 55, 56, 82, 122, 126, 72, 155, 133, 106, 96, 118, 152, 214, 167]
        var gate = RerouteGate()
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        let fired = recorded.enumerated().compactMap { index, deviation in
            gate.note(deviation: deviation, now: t0.addingTimeInterval(Double(index)),
                      drift: AppConfig.rerouteDriftMeters, motion: motion(31, course: nil)) ? index : nil
        }
        XCTAssertEqual(fired, [5])
    }

    /// Дублёр в 40 м на ходу — теперь съезд (правило сноса его не видело): линию
    /// после этого выбирает сравнение с возвратом (`switchesLine`).
    func testServiceRoadAtSpeedIsSeen() {
        var gate = RerouteGate()
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        let fired = (0..<10).compactMap { tick in
            gate.note(deviation: 40, now: t0.addingTimeInterval(Double(tick)),
                      drift: AppConfig.rerouteDriftMeters, motion: motion(45, course: 1)) ? tick : nil
        }
        XCTAssertEqual(fired, [3])
    }

    /// Перестроение сбрасывает сумму вместе со счётчиками.
    func testRebuildResetsTheScore() {
        var gate = RerouteGate()
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        for tick in 0..<3 {
            _ = gate.note(deviation: 60, now: t0.addingTimeInterval(Double(tick)),
                          drift: AppConfig.rerouteDriftMeters, motion: motion(45, course: nil))
        }
        XCTAssertEqual(gate.sprt.score, params.lower, accuracy: 1e-9)
        XCTAssertFalse(gate.isConfirmedOff)
    }

    func testCourseErrorNeedsTrustedCourseAndBranch() {
        XCTAssertEqual(RerouteGate.courseError(course: 350, routeCourse: 10), 20)
        XCTAssertNil(RerouteGate.courseError(course: -1, routeCourse: 10))
        XCTAssertNil(RerouteGate.courseError(course: 90, routeCourse: nil))
        XCTAssertNil(RerouteGate.courseError(course: .nan, routeCourse: 10))
    }

    // MARK: - Новый путь против возврата

    func testNewLineMustBeatTheReturnClearly() {
        XCTAssertTrue(RerouteGate.switchesLine(newTime: 600, backTime: 700), "выигрыш 100 с ≥ 60 с")
        XCTAssertFalse(RerouteGate.switchesLine(newTime: 650, backTime: 700), "50 с — назад на старую")
        XCTAssertFalse(RerouteGate.switchesLine(newTime: 2860, backTime: 3000), "5 % от 50 мин — 150 с")
        XCTAssertTrue(RerouteGate.switchesLine(newTime: 2850, backTime: 3000))
        XCTAssertFalse(RerouteGate.switchesLine(newTime: 800, backTime: 700), "новый дольше")
        XCTAssertTrue(RerouteGate.switchesLine(newTime: 800, backTime: nil), "возврата нет — новый")
    }
}
