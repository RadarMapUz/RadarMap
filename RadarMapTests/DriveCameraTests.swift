//
//  DriveCameraTests.swift
//  RadarMapTests
//
//  Камера поездки (09.12, как у профессиональных навигаторов): один наклон
//  55° на любой скорости и стоя; зум — три ступени по скорости с выдержкой и
//  не чаще раза в 8 с; стоя кадр заморожен; у развилки — только крупнее и
//  до выхода из поворота; камера в кадре — только впереди, отъезд ради неё —
//  не больше ступени и до её проезда; «+ / −» водителя держится до конца
//  поездки. Плюс геометрия движка и место машины на экране.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class DriveCameraTests: XCTestCase {

    private typealias Cam = DriveCamera
    private let tashkent = 41.31
    /// Высоты вида: CarPlay 1920×720 (382 pt), CarPlay 800×480, телефон.
    private let heights: [Double] = [382, 480, 760, 900]
    private let maxPitch = AppConfig.engineMapPitchDegrees
    private let follow = AppConfig.driveFollowPitchDegrees
    private let t0 = Date(timeIntervalSince1970: 3_000_000)

    private func frame(_ kmh: Double, turn: Double? = nil, height: Double,
                       carY: Double = 0.7, pitch: Bool = true) -> Cam.Frame {
        Cam.target(speedKmh: kmh, maneuverDistance: turn, pitchAllowed: pitch, maxPitch: maxPitch,
                   viewHeight: height, latitude: tashkent, carY: { _ in carY })
    }

    private func ahead(_ f: Cam.Frame, height: Double, carY: Double = 0.7) -> Double {
        Cam.visibleAhead(zoom: f.zoom, pitchDegrees: f.pitchDegrees, viewHeight: height,
                         carY: carY, latitude: tashkent)
    }

    private func carShare(_ kmh: Double, pitch: Bool) -> Double {
        Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: pitch, screen: .car,
                   viewHeight: 471, latitude: tashkent, carY: { _ in 0.88 }).carShare
    }

    // MARK: - Наклон

    func testPitchIsOneAngleAtEverySpeedStandingAndAtTheTurn() {
        // Владелец, 09.12: «наклон непрофессиональный» — 35° стоя, 48° на 30,
        // 58° на трассе и 20° у поворота. Теперь — один угол (55°, решение владельца).
        XCTAssertEqual(follow, 55)
        XCTAssertLessThan(follow, AppConfig.engineMapPitchDegrees, "ниже потолка движка")
        for screen in [Cam.Screen.phone, .car] {
            for kmh in stride(from: 0.0, through: 200, by: 5) {
                for turn in [nil, 400.0, 150, 80, 20, 0] {
                    let f = Cam.target(speedKmh: kmh, maneuverDistance: turn, pitchAllowed: true, screen: screen,
                                       viewHeight: 471, latitude: tashkent, carY: { _ in 0.8 })
                    XCTAssertEqual(f.pitchDegrees, follow, "\(screen) \(kmh) км/ч, развилка \(turn ?? -1)")
                }
            }
        }
    }

    func testPitchIsConstantThroughAWholeDrive() {
        // Через ведение: разгон, город, светофор, трасса, поворот — наклон тот же.
        for screen in [DriveCameraSim.car(), DriveCameraSim.phone] {
            for trip in DriveCameraSim.trips {
                let pitches = Set(DriveCameraSim.run(trip, on: screen).map(\.frame.pitchDegrees))
                XCTAssertEqual(pitches, [follow], "\(trip.name), \(screen.name)")
            }
        }
    }

    func testHotPhoneClusterAndTileCeilings() {
        // Горячий телефон и приборка — сверху; плитка — тот же угол и во «Вождении 3D».
        for kmh in [0.0, 40, 100] {
            XCTAssertEqual(frame(kmh, height: 760, pitch: false).pitchDegrees, 0, "\(kmh) км/ч, горячий")
            let cluster = CarPlaySurface.cluster.pitchAllowed(performance: .full)
            XCTAssertEqual(Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: cluster, screen: .car,
                                      viewHeight: 300, latitude: tashkent, carY: { _ in 0.7 }).pitchDegrees, 0)
            for drive3D in [false, true] {
                let tile = Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true,
                                      maxPitch: CarPlaySurface.dashboard.maxPitch(drive3D: drive3D), screen: .car,
                                      viewHeight: 463, latitude: tashkent, carY: { _ in 0.8 })
                XCTAssertEqual(tile.pitchDegrees, follow, "плитка, 3D \(drive3D), \(kmh) км/ч")
            }
        }
        XCTAssertFalse(CarPlaySurface.car.pitchAllowed(performance: .reduced))
        XCTAssertLessThanOrEqual(follow, AppConfig.engineMapPitchDegrees)
        XCTAssertLessThanOrEqual(follow, AppConfig.carPlayDashboardMaxPitch)
    }

    func testHotPhoneWhileParkedLowersOnlyThePitch() {
        var d = Cam.Director()
        var zooms: [Double] = [], pitches: [Double] = []
        for i in 0...40 {
            let now = t0 + Double(i)
            let kmh = i < 10 ? 40.0 : 0
            _ = d.observe(speedKmh: kmh, course: 90, at: now)
            let f = d.step(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: i < 20, screen: .car,
                           viewHeight: 471, latitude: tashkent, carY: { _ in 0.85 }, at: now).frame
            if i >= 12 { zooms.append(f.zoom); pitches.append(f.pitchDegrees) }
        }
        XCTAssertEqual(Set(zooms).count, 1, "масштаб стоя не трогается")
        XCTAssertEqual(pitches.first, follow)
        XCTAssertEqual(pitches.last, 0, "нагрелся стоя — наклон к нулю")
    }

    func testPitchComesBackWhileParked() {
        // Ревью 09.12: наклон стоя брался из замороженного кадра — нажал «3D»
        // на светофоре или телефон остыл, и карта плоская до старта.
        var d = Cam.Director()
        var zooms: [Double] = [], pitches: [Double] = []
        for i in 0...60 {
            let now = t0 + Double(i)
            let kmh = i < 10 ? 40.0 : 0
            _ = d.observe(speedKmh: kmh, course: 90, at: now)
            // Горячий с самого начала, остыл стоя на 25-й секунде.
            let f = d.step(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: i >= 25, screen: .car,
                           viewHeight: 471, latitude: tashkent, carY: { _ in 0.85 }, at: now).frame
            if i >= 12 { zooms.append(f.zoom); pitches.append(f.pitchDegrees) }
        }
        XCTAssertTrue(d.parked)
        XCTAssertEqual(Set(zooms).count, 1, "масштаб стоя не трогается")
        XCTAssertEqual(pitches.first, 0)
        XCTAssertEqual(pitches.last, follow, "остыл стоя — наклон вернулся")
        for (a, b) in zip(pitches, pitches.dropFirst()) {
            XCTAssertGreaterThanOrEqual(b, a, "плавно, без рывка назад")
        }
    }

    // MARK: - Ступени зума

    func testTiersByPlainSpeed() {
        XCTAssertEqual(Cam.Tier.plain(speedKmh: 0), .city)
        XCTAssertEqual(Cam.Tier.plain(speedKmh: 50), .city, "≤ 50 — город")
        XCTAssertEqual(Cam.Tier.plain(speedKmh: 50.5), .fast)
        XCTAssertEqual(Cam.Tier.plain(speedKmh: 80), .fast)
        XCTAssertEqual(Cam.Tier.plain(speedKmh: 81), .highway)
        XCTAssertEqual(Cam.Tier.plain(speedKmh: .nan), .city)
    }

    func testTierZoomsStepOutWithSpeedAndCityKeepsTheLanes() {
        for screen in [Cam.Screen.phone, .car] {
            let city = Cam.zoom(.city, screen: screen), fast = Cam.zoom(.fast, screen: screen)
            let highway = Cam.zoom(.highway, screen: screen)
            XCTAssertGreaterThan(city, fast, "\(screen)")
            XCTAssertGreaterThan(fast, highway, "\(screen)")
            XCTAssertLessThan(Cam.keepFloor(.highway, screen: screen), highway)
            XCTAssertEqual(Cam.keepFloor(.city, screen: screen), fast)
        }
        // Телефон в городе — порог полос; машина — пунктир полос машины (с 16,4).
        XCTAssertEqual(Cam.zoom(.city, screen: .phone), Cam.laneZoom)
        XCTAssertGreaterThanOrEqual(Cam.zoom(.city, screen: .car), 16.4)
    }

    func testLanesAreVisibleInTownOnEveryPhoneScreen() {
        // Владелец, 12.10: «полосы делали — не видны». Разметка в стиле — с 17.
        for height in heights {
            for kmh in stride(from: 0.0, through: 50, by: 5) {
                XCTAssertGreaterThanOrEqual(frame(kmh, height: height).zoom, Cam.laneZoom,
                                            "\(kmh) км/ч, экран \(height) pt")
            }
        }
    }

    func testBiggerScreenShowsMoreNotBigger() {
        // Масштаб не падает с ростом экрана: полоса не мельчает, а дороги больше.
        for kmh in stride(from: 0.0, through: 130, by: 10) {
            let small = frame(kmh, height: 382), big = frame(kmh, height: 900)
            XCTAssertGreaterThanOrEqual(big.zoom, small.zoom - 1e-9, "\(kmh) км/ч")
            XCTAssertGreaterThan(ahead(big, height: 900), ahead(small, height: 382) - 1e-6, "\(kmh) км/ч")
        }
    }

    private func tracker(_ speeds: [(t: Double, kmh: Double)], step: Double = 0.5) -> [(t: Double, tier: Cam.Tier)] {
        var tracker = Cam.TierTracker()
        var out: [(Double, Cam.Tier)] = []
        guard let end = speeds.last?.t else { return [] }
        var t = 0.0
        while t <= end + 1e-9 {
            let kmh = DriveCameraSim.Trip(name: "", speeds: speeds, cameras: []).speed(at: t)
            out.append((t, tracker.update(speedKmh: kmh, at: t0 + t)))
            t += step
        }
        return out
    }

    private func firstTime(_ run: [(t: Double, tier: Cam.Tier)], _ tier: Cam.Tier) -> Double? {
        run.first { $0.tier == tier }?.t
    }

    func testTierGoesUpAfterFiveSecondsAboveTheThreshold() {
        // 40 → 60 км/ч на 10-й секунде (50 пройдено на 10,5): быстрая — через 5 с.
        let run = tracker([(0, 40), (10, 40), (11, 60), (40, 60)])
        let up = try? XCTUnwrap(firstTime(run, .fast))
        XCTAssertEqual(up ?? 0, 15.5, accuracy: 0.51)
        // Короткий рывок выше порога (4 с) ступень не меняет.
        let spike = tracker([(0, 40), (10, 40), (10.5, 60), (14, 60), (14.5, 40), (40, 40)])
        XCTAssertNil(firstTime(spike, .fast))
    }

    func testTierGoesDownWithHysteresisAfterFiveSeconds() {
        // С быстрой: 45 км/ч (ниже 50, но выше 40) — остаётся; 35 — вниз через 5 с.
        let stay = tracker([(0, 65), (20, 65), (21, 45), (60, 45)])
        XCTAssertEqual(stay.last?.tier, .fast, "гистерезис 10 км/ч")
        let down = tracker([(0, 65), (20, 65), (21, 35), (60, 35)])
        let at = try? XCTUnwrap(down.first { $0.t > 20 && $0.tier == .city }?.t)
        XCTAssertEqual(at ?? 0, 25.5, accuracy: 0.51)
        // С магистрали на 30 км/ч — сразу в город, одной сменой.
        var tiers = Cam.TierTracker()
        tiers.update(speedKmh: 100, at: t0)
        for i in 1...20 { tiers.update(speedKmh: 30, at: t0 + Double(i)) }
        XCTAssertEqual(tiers.tier, .city)
        XCTAssertEqual(tiers.changes, 1)
    }

    func testTierChangesAtMostOnceInEightSeconds() {
        // Скорость прыгает через оба порога каждые 6 с.
        var speeds: [(t: Double, kmh: Double)] = []
        for i in 0..<30 { speeds += [(Double(i) * 6, i % 2 == 0 ? 95 : 20), (Double(i) * 6 + 5.5, i % 2 == 0 ? 95 : 20)] }
        let run = tracker(speeds)
        var last: Double?
        for (a, b) in zip(run, run.dropFirst()) where a.tier != b.tier {
            if let last { XCTAssertGreaterThanOrEqual(b.t - last, AppConfig.driveTierMinIntervalSeconds - 1e-9) }
            last = b.t
        }
    }

    // MARK: - Стоянка

    /// Подъезд на 40 км/ч, остановка, `standSeconds` стоим с шумом GPS и
    /// развилкой маршрута в ~200 м, камерой сбоку и позади, затем трогаемся.
    private func parkedRun(screen: DriveCameraSim.Screen, standSeconds: Double = 60,
                           turnAhead: Double = 200) -> (parked: [Cam.Frame], all: [(Double, Cam.Frame)]) {
        var d = Cam.Director()
        var seed: UInt64 = 0x9E37_79B9_7F4A_7C15
        func noise() -> Double {
            seed ^= seed << 13; seed ^= seed >> 7; seed ^= seed << 17
            return Double(seed % 1_000_000) / 1_000_000
        }
        var parked: [Cam.Frame] = [], all: [(Double, Cam.Frame)] = []
        var along = 0.0
        let stopAt = 20.0
        var t = 0.0
        while t <= stopAt + standSeconds + 15 {
            let real = t < stopAt - 6 ? 40 : t < stopAt ? 40 * (stopAt - t) / 6
                : t < stopAt + standSeconds ? 0 : min(40, (t - stopAt - standSeconds) * 7)
            along += real / 3.6 * 0.5
            let standing = t >= stopAt && t < stopAt + standSeconds
            let kmh = standing ? noise() * 4 : real
            let course = standing ? noise() * 360 : 0
            let jitter = standing ? (noise() * 2 - 1) * 8 : 0
            let stopAlong = 40 / 3.6 * (stopAt - 6) + 40 / 3.6 * 3
            let turn = stopAlong + turnAhead - along + jitter
            let now = t0 + t
            _ = d.observe(speedKmh: kmh, course: course, at: now)
            let keep = standing ? Cam.Keep(forward: -30 + jitter, right: 120 + jitter, anyDirection: noise() < 0.5, id: 7)
                : Cam.Keep(forward: 600 - along, right: 0, id: 7)
            let f = d.step(speedKmh: kmh, maneuverDistance: turn, pitchAllowed: true, screen: screen.kind,
                           keep: keep, viewHeight: screen.height, latitude: tashkent, clear: screen.clear,
                           carY: screen.carY, at: now).frame
            all.append((t, f))
            if t >= stopAt + 2, t < stopAt + standSeconds { parked.append(f) }
            t += 0.5
        }
        return (parked, all)
    }

    func testMinuteInAJamWithATurnAheadFreezesZoomAndPitch() {
        // Главная жалоба 09.12: стоя карта сама отдалялась (вид на остановке до
        // z16 к развилке в 200 м и концу пробки) и возвращалась.
        for screen in [DriveCameraSim.car(), DriveCameraSim.car(height: 382, width: 1015), DriveCameraSim.phone] {
            let run = parkedRun(screen: screen)
            XCTAssertFalse(run.parked.isEmpty)
            XCTAssertEqual(Set(run.parked.map(\.zoom)).count, 1, "\(screen.name): масштаб")
            XCTAssertEqual(Set(run.parked.map(\.pitchDegrees)), [follow], "\(screen.name): наклон")
            XCTAssertEqual(Set(run.parked.map(\.carShare)).count, 1, "\(screen.name): машина на экране")
        }
    }

    func testMovingOffFromTheFrozenFrameGlides() {
        for screen in [DriveCameraSim.car(), DriveCameraSim.phone] {
            let run = parkedRun(screen: screen).all
            for (a, b) in zip(run, run.dropFirst()) where a.0 >= 75 {
                XCTAssertLessThanOrEqual(abs(b.1.zoom - a.1.zoom), AppConfig.driveZoomInLevelsPerSecond * 0.5 + 0.011,
                                         "\(screen.name) \(b.0) с — рывок")
            }
        }
    }

    func testStopAndGoChangesTheTierAtMostOncePerEightSeconds() {
        // 60 км/ч, затем две минуты «стоп-поехал» 0–25 км/ч каждые 10 с.
        var speeds: [(t: Double, kmh: Double)] = [(0, 60), (20, 60), (25, 0)]
        var c = 25.0
        while c < 145 {
            speeds += [(c + 3, 0), (c + 5, 25), (c + 7, 25), (c + 9, 0), (c + 10, 0)]
            c += 10
        }
        let trip = DriveCameraSim.Trip(name: "пробка", speeds: speeds, cameras: [], route: false)
        for screen in [DriveCameraSim.car(), DriveCameraSim.phone] {
            let run = DriveCameraSim.run(trip, on: screen)
            var changes: [Double] = []
            for (a, b) in zip(run, run.dropFirst()) where a.tier != b.tier { changes.append(b.t) }
            for (a, b) in zip(changes, changes.dropFirst()) {
                XCTAssertGreaterThanOrEqual(b - a, AppConfig.driveTierMinIntervalSeconds - 1e-9, screen.name)
            }
            XCTAssertLessThanOrEqual(changes.filter { $0 > 25 }.count, 1, "\(screen.name): \(changes)")
            // Кадр в пробке идёт в одну сторону — без «дыхания».
            let zooms = run.filter { $0.t >= 25 }.map(\.frame.zoom)
            var direction = 0, reversals = 0
            for (a, b) in zip(zooms, zooms.dropFirst()) where abs(b - a) > 1e-9 {
                let now = b > a ? 1 : -1
                if direction != 0, now != direction { reversals += 1 }
                direction = now
            }
            XCTAssertEqual(reversals, 0, screen.name)
        }
    }

    // MARK: - Развилка

    func testTurnApproachOnlyZoomsIn() {
        for screen in [Cam.Screen.phone, .car] {
            for height in [382.0, 480, 760] {
                for kmh in stride(from: 10.0, through: 130, by: 10) {
                    let plain = Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true, screen: screen,
                                           viewHeight: height, latitude: tashkent, carY: { _ in 0.75 })
                    var previous = plain.zoom
                    for d in stride(from: Cam.maneuverWindow(speedKmh: kmh) - 1, through: 0, by: -5) {
                        let f = Cam.target(speedKmh: kmh, maneuverDistance: d, pitchAllowed: true, screen: screen,
                                           viewHeight: height, latitude: tashkent, carY: { _ in 0.75 })
                        XCTAssertGreaterThanOrEqual(f.zoom, previous - 1e-9, "\(screen) \(height) \(kmh) км/ч, \(d) м")
                        previous = f.zoom
                    }
                }
            }
        }
    }

    func testAtTheTurnLaneArrowsAreVisibleAndTheTurnIsInFrame() {
        for screen in [Cam.Screen.phone, .car] {
            for height in [382.0, 480, 760] {
                for kmh in stride(from: 20.0, through: 130, by: 10) {
                    for d in [0.0, 40, 80] {
                        let f = Cam.target(speedKmh: kmh, maneuverDistance: d, pitchAllowed: true, screen: screen,
                                           viewHeight: height, latitude: tashkent, carY: { _ in 0.75 })
                        XCTAssertGreaterThanOrEqual(f.zoom, Cam.laneZoom, "\(screen) \(kmh) км/ч, \(d) м, \(height)")
                        XCTAssertGreaterThanOrEqual(ahead(f, height: height, carY: 0.75), d, "развилка в кадре")
                    }
                }
            }
        }
    }

    func testTurnAndRoadAheadAreInFrameOnAllThreeSurfacesAtTheOnePitch() {
        // 55° (решение владельца 09.12) и 0° (горячий телефон, «3D» выключено):
        // на телефоне, экране машины и плитке поворот в окне подъезда виден под
        // панелями на всём подъезде, и впереди без поворота — не меньше 12 с
        // пути на быстрой и магистрали.
        let tileY: (Double, Double) -> (Double) -> Double = { w, h in
            { CarPlaySurface.tileMeY(width: w, height: h, safeLeading: 0, safeTrailing: 0, safeBottom: 0,
                                     cursor: .pickup, share: $0) }
        }
        let surfaces: [(String, Cam.Screen, Double, Double, Cam.Clear, (Double) -> Double)] = [
            ("телефон", .phone, 760, AppConfig.engineMapPitchDegrees, phone, { _ in 0.72 }),
            ("машина 940×471", .car, 471, AppConfig.engineMapPitchDegrees,
             CarPlaySurface.carClear(width: 940, height: 471, safeTop: 50, safeBottom: 0, side: 60),
             { CarPlaySurface.carMeY(height: 471, safeTop: 50, safeBottom: 0, share: $0) }),
            ("машина 1015×382", .car, 382, AppConfig.engineMapPitchDegrees,
             CarPlaySurface.carClear(width: 1015, height: 382, safeTop: 50, safeBottom: 0, side: 60),
             { CarPlaySurface.carMeY(height: 382, safeTop: 50, safeBottom: 0, share: $0) }),
            ("плитка 672×463", .car, 463, CarPlaySurface.dashboard.maxPitch,
             CarPlaySurface.dashboardClear(width: 672, height: 463), tileY(672, 463)),
            ("плитка 480×400", .car, 400, CarPlaySurface.dashboard.maxPitch(drive3D: true),
             CarPlaySurface.dashboardClear(width: 480, height: 400), tileY(480, 400)),
        ]
        for (name, screen, height, maxPitch, clear, carY) in surfaces {
            for pitched in [true, false] {
            for kmh in stride(from: 10.0, through: 130, by: 10) {
                func seen(_ d: Double?) -> Double {
                    let f = Cam.target(speedKmh: kmh, maneuverDistance: d, pitchAllowed: pitched, maxPitch: maxPitch,
                                       screen: screen, viewHeight: height, latitude: tashkent, clear: clear, carY: carY)
                    XCTAssertEqual(f.pitchDegrees, pitched ? follow : 0, name)
                    return Cam.visibleAhead(zoom: f.zoom, pitchDegrees: f.pitchDegrees, viewHeight: height,
                                            carY: carY(f.carShare), latitude: tashkent, clearTop: clear.top)
                }
                for d in stride(from: Cam.maneuverWindow(speedKmh: kmh) - 1, through: 0, by: -10) {
                    XCTAssertGreaterThanOrEqual(seen(d), d, "\(name), \(kmh) км/ч, поворот в \(Int(d)) м")
                }
                if kmh > AppConfig.driveTierFastKmh {
                    XCTAssertGreaterThanOrEqual(seen(nil), kmh / 3.6 * 12, "\(name), \(kmh) км/ч, \(pitched): обзор")
                }
            }
            }
        }
    }

    func testFlatShowsAsMuchRoadAsTheOnePitch() {
        // Ревью 09.12: на 0° та же ступень видела вдвое меньше дороги.
        for (screen, height, carY, top) in [(Cam.Screen.phone, 760.0, 0.72, 0.17), (.car, 471, 0.87, 0.11),
                                            (.car, 300, 0.7, 0.0)] {
            for kmh in [30.0, 65, 100] {
                // Город на телефоне — порог светофоров (testPhoneFlatCityKeepsTheApproachLights).
                if screen == .phone, Cam.Tier.plain(speedKmh: kmh) == .city { continue }
                func frame(_ pitched: Bool) -> Cam.Frame {
                    Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: pitched, screen: screen,
                               viewHeight: height, latitude: tashkent, clear: Cam.Clear(top: top), carY: { _ in carY })
                }
                func ahead(_ f: Cam.Frame) -> Double {
                    Cam.visibleAhead(zoom: f.zoom, pitchDegrees: f.pitchDegrees, viewHeight: height, carY: carY,
                                     latitude: tashkent, clearTop: top)
                }
                XCTAssertEqual(ahead(frame(false)), ahead(frame(true)), accuracy: 1, "\(screen) \(height), \(kmh)")
                XCTAssertLessThan(frame(false).zoom, frame(true).zoom)
            }
        }
    }

    /// Поездка 10.12: «на некоторых местах светофоров нет» — плоский кадр
    /// телефона в городе отъезжал до ≈z16, а светофоры подходов рисуются с
    /// 16,5. Город на телефоне не мельче порога; быстрые ступени и машина —
    /// как были (обзор впереди как в 3D).
    func testPhoneFlatCityKeepsTheApproachLights() {
        for (height, carY) in [(667.0, 0.77), (760, 0.72), (956, 0.82)] {
            let flat = Cam.target(speedKmh: 30, maneuverDistance: nil, pitchAllowed: false, screen: .phone,
                                  viewHeight: height, latitude: tashkent, clear: Cam.Clear(top: 0.2),
                                  carY: { _ in carY })
            XCTAssertGreaterThanOrEqual(flat.zoom, AppConfig.drivePhoneFlatCityMinZoom - 1e-9, "\(height)")
            XCTAssertEqual(flat.pitchDegrees, 0)
            let pitched = Cam.target(speedKmh: 30, maneuverDistance: nil, pitchAllowed: true, screen: .phone,
                                     viewHeight: height, latitude: tashkent, clear: Cam.Clear(top: 0.2),
                                     carY: { _ in carY })
            XCTAssertEqual(pitched.zoom, AppConfig.driveTierZoomPhone.city, accuracy: 1e-9, "3D — ступень как была")
        }
        XCTAssertGreaterThanOrEqual(AppConfig.drivePhoneFlatCityMinZoom, AppConfig.signalNodeMinZoom + 1,
                                    "узел виден и на пол-ступени ниже порога подходов")
        // Машина в городе — без порога: обзор впереди как в 3D.
        let car = Cam.target(speedKmh: 30, maneuverDistance: nil, pitchAllowed: false, screen: .car,
                             viewHeight: 471, latitude: tashkent, clear: Cam.Clear(top: 0.11), carY: { _ in 0.87 })
        let carPitched = Cam.target(speedKmh: 30, maneuverDistance: nil, pitchAllowed: true, screen: .car,
                                    viewHeight: 471, latitude: tashkent, clear: Cam.Clear(top: 0.11),
                                    carY: { _ in 0.87 })
        XCTAssertLessThan(car.zoom, carPitched.zoom)
    }

    func testFarTurnDoesNotTouchTheView() {
        XCTAssertEqual(frame(90, turn: 2_000, height: 760), frame(90, height: 760))
        XCTAssertEqual(frame(50, turn: 600, height: 382), frame(50, height: 382))
    }

    func testApproachingATurnZoomNeverDropsUntilTheTurnThenReturns() {
        // 40 км/ч, развилка в 400 м, у неё тормозим до 15, после — снова 40;
        // камера впереди появляется посреди подъезда.
        for screen in [DriveCameraSim.car(), DriveCameraSim.phone] {
            var d = Cam.Director()
            var along = 0.0, t = 0.0
            var before: [Double] = [], after: [Double] = []
            while t <= 80 {
                let kmh = along > 330 && along < 420 ? 15.0 : 40
                let now = t0 + t
                _ = d.observe(speedKmh: kmh, course: 0, at: now)
                let turn: Double? = along < 400 ? 400 - along : 5_000 - along
                let keep: Cam.Keep? = along > 200 && along < 380 ? Cam.Keep(forward: 520 - along, right: 0, id: 3) : nil
                let f = d.step(speedKmh: kmh, maneuverDistance: turn, pitchAllowed: true, screen: screen.kind,
                               keep: keep, viewHeight: screen.height, latitude: tashkent, clear: screen.clear,
                               carY: screen.carY, at: now).frame
                if along >= 400 - Cam.maneuverWindow(speedKmh: 40), along < 400 { before.append(f.zoom) }
                if along > 400 { after.append(f.zoom) }
                along += kmh / 3.6 * 0.5
                t += 0.5
            }
            for (a, b) in zip(before, before.dropFirst()) {
                XCTAssertGreaterThanOrEqual(b, a - 1e-9, "\(screen.name): подъезд только крупнее")
            }
            XCTAssertGreaterThan(before.last ?? 0, Cam.zoom(.city, screen: screen.kind), screen.name)
            XCTAssertEqual(after.last ?? 0, Cam.zoom(.city, screen: screen.kind), accuracy: 1e-9,
                           "\(screen.name): после поворота — ступень скорости")
            for (a, b) in zip(after, after.dropFirst()) {
                XCTAssertLessThanOrEqual(b, a + 1e-9, "\(screen.name): обратно плавно, без возврата")
                XCTAssertLessThanOrEqual(a - b, AppConfig.driveZoomOutLevelsPerSecond * 0.5 + 0.011)
            }
        }
    }

    // MARK: - Камера в кадре

    private func aheadPoint(_ d: Double) -> Cam.Keep { Cam.Keep(forward: d, right: 0) }

    /// Телефон 402×760, HUD сверху, панель поездки снизу, кнопки справа.
    private let phone = Cam.Clear(top: 0.17, bottom: 0.12, width: 402, side: 60)

    /// Точка (вперёд, вправо) в незакрытой части экрана при этом кадре — с
    /// перспективой (`rowShare`, `lateralScale`).
    private func isVisible(_ keep: Cam.Keep, in f: Cam.Frame, carY: Double = 0.72) -> Bool {
        let row = Cam.rowShare(forward: keep.forward, zoom: f.zoom, pitchDegrees: f.pitchDegrees,
                               viewHeight: 760, carY: carY, latitude: tashkent)
        let perPoint = Cam.metersPerPoint(zoom: f.zoom, latitude: tashkent)
            * Cam.lateralScale(share: row, pitchDegrees: f.pitchDegrees)
        let y = 0.5 + row
        let side = 402 / 2 - phone.side
        return abs(keep.right / perPoint) <= side && y >= phone.top && y <= 1 - phone.bottom
    }

    private func phoneFrame(_ kmh: Double, keep: Cam.Keep?) -> Cam.Frame {
        Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true, keep: keep,
                   viewHeight: 760, latitude: tashkent, clear: phone, carY: { _ in 0.72 })
    }

    func testCameraBehindOrBesideIsNotKeptAtAnySpeed() {
        // 09.12: камера позади на 3 км/ч уводила кадр к z15,5. С известным
        // курсом держим только впереди, в конусе ±45°.
        for kmh in [0.0, 3, 20, 60, 100] {
            for keep in [Cam.Keep(forward: -40, right: 5), Cam.Keep(forward: -2, right: 136),
                         Cam.Keep(forward: 20, right: 130), Cam.Keep(forward: 0, right: -60)] {
                XCTAssertTrue(Cam.isPassed(keep), "\(keep)")
                XCTAssertEqual(phoneFrame(kmh, keep: keep), phoneFrame(kmh, keep: nil), "\(kmh) км/ч, \(keep)")
            }
        }
        XCTAssertFalse(Cam.isPassed(Cam.Keep(forward: 100, right: 60)))
        XCTAssertFalse(Cam.isPassed(Cam.Keep(forward: -40, right: 0, anyDirection: true)), "без курса — держим")
    }

    func testCameraBehindAtCrawlDoesNotMoveTheFrame() {
        for screen in [DriveCameraSim.car(), DriveCameraSim.phone] {
            func run(_ keep: Cam.Keep?) -> [Cam.Frame] {
                var d = Cam.Director()
                return (0...40).map { i in
                    let now = t0 + Double(i) * 0.5
                    let kmh = i < 10 ? 20.0 : 3
                    _ = d.observe(speedKmh: kmh, course: 0, at: now)
                    return d.step(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true, screen: screen.kind,
                                  keep: keep, viewHeight: screen.height, latitude: tashkent, clear: screen.clear,
                                  carY: screen.carY, at: now).frame
                }
            }
            XCTAssertEqual(run(Cam.Keep(forward: -35, right: 4, id: 1)), run(nil), screen.name)
        }
    }

    func testCameraAheadZoomsOutAtMostOneTierAndOnlyWhenThatShowsIt() {
        for kmh in [0.0, 30, 60, 100] {
            let tier = Cam.Tier.plain(speedKmh: kmh)
            let base = Cam.zoom(tier, screen: .phone), floor = Cam.keepFloor(tier, screen: .phone)
            for d in stride(from: 20.0, through: 500, by: 20) {
                for right in [0.0, 30, -60] where right == 0 || abs(right) < d {
                    let keep = Cam.Keep(forward: d, right: right)
                    let f = phoneFrame(kmh, keep: keep)
                    XCTAssertGreaterThanOrEqual(f.zoom, floor - 1e-9, "\(kmh) км/ч, \(keep)")
                    XCTAssertLessThanOrEqual(f.zoom, base + 1e-9)
                    if f.zoom < base - 1e-9 {
                        XCTAssertTrue(isVisible(keep, in: f), "отъехали — камера видна: \(kmh) км/ч, \(keep)")
                    }
                }
            }
        }
        // Камера в 60 м впереди — полосы остаются.
        XCTAssertGreaterThanOrEqual(phoneFrame(0, keep: aheadPoint(60)).zoom, Cam.laneZoom)
        // Дальняя камера вид не трогает.
        XCTAssertEqual(phoneFrame(40, keep: aheadPoint(2_000)), phoneFrame(40, keep: nil))
    }

    func testCameraZoomOutHoldsUntilPassed() {
        // 40 км/ч, камера впереди с 500 м: отъехали — держим, пока не
        // проехали (не возвращается по мере приближения), потом — ступень.
        for screen in [DriveCameraSim.car(), DriveCameraSim.phone] {
            var d = Cam.Director()
            var along = 0.0, t = 0.0
            var approach: [Double] = [], past: [Double] = []
            while t <= 70 {
                let now = t0 + t
                _ = d.observe(speedKmh: 40, course: 0, at: now)
                let keep: Cam.Keep? = 500 - along > -60 ? Cam.Keep(forward: 500 - along, right: 8, id: 9) : nil
                let f = d.step(speedKmh: 40, maneuverDistance: nil, pitchAllowed: true, screen: screen.kind,
                               keep: keep, viewHeight: screen.height, latitude: tashkent, clear: screen.clear,
                               carY: screen.carY, at: now)
                if 500 - along > 10 { approach.append(f.target.zoom) } else if along > 500 { past.append(f.frame.zoom) }
                along += 40 / 3.6 * 0.5
                t += 0.5
            }
            let base = Cam.zoom(.city, screen: screen.kind), floor = Cam.keepFloor(.city, screen: screen.kind)
            XCTAssertLessThan(approach.min() ?? base, base, "\(screen.name): камера дальше обзора — отъезд был")
            XCTAssertGreaterThanOrEqual(approach.min() ?? 0, floor - 1e-9, "\(screen.name): не больше ступени")
            for (a, b) in zip(approach, approach.dropFirst()) {
                XCTAssertLessThanOrEqual(b, a + 1e-9, "\(screen.name): до проезда не возвращается")
            }
            XCTAssertEqual(past.last ?? 0, base, accuracy: 1e-9, "\(screen.name): проехали — обратно")
        }
    }

    func testUnknownDirectionFitsAnySideWithinOneTier() {
        // Курса нет, поворот карты неизвестен — точка влезает в любую сторону,
        // если на ступень дальше она помещается; дальше — кадр не трогает.
        for d in stride(from: 20.0, through: 200, by: 10) {
            let keep = Cam.Keep(forward: d, right: 0, anyDirection: true)
            let f = phoneFrame(0, keep: keep)
            XCTAssertGreaterThanOrEqual(f.zoom, Cam.keepFloor(.city, screen: .phone) - 1e-9, "\(d) м")
            let cap = Cam.maxZoom(keeping: keep, pitchDegrees: f.pitchDegrees, viewHeight: 760, carY: 0.72,
                                  latitude: tashkent, clear: phone)
            guard cap >= Cam.keepFloor(.city, screen: .phone) else {
                XCTAssertEqual(f, phoneFrame(0, keep: nil), "\(d) м: не влезает и на ступень — не трогаем")
                continue
            }
            for side in [Cam.Keep(forward: d, right: 0), Cam.Keep(forward: -d, right: 0),
                         Cam.Keep(forward: 0, right: d), Cam.Keep(forward: 0, right: -d)] {
                XCTAssertTrue(isVisible(side, in: f), "\(d) м, в сторону \(side)")
            }
        }
    }

    /// Старт поездки без фикса: кадр замер без камеры. Фикс приносит камеру
    /// сбоку — стоя она в кадре, а не за краем до трогания.
    func testCameraArrivingAfterTheFrameFroze() throws {
        var d = Cam.Director()
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        func step(_ second: Double, keep: Cam.Keep?) -> Cam.Frame {
            _ = d.observe(speedKmh: 0, course: -1, at: t0.addingTimeInterval(second), standsAtStart: true)
            return d.step(speedKmh: 0, maneuverDistance: nil, pitchAllowed: true, keep: keep,
                          viewHeight: 760, latitude: tashkent, clear: phone, carY: { _ in 0.72 },
                          at: t0.addingTimeInterval(second)).target
        }
        _ = step(0, keep: nil)
        XCTAssertTrue(d.standing)
        XCTAssertFalse(d.parked, "без фикса кадр не морозится сразу")
        let still = step(AppConfig.driveParkEnterSeconds + 0.5, keep: nil)
        XCTAssertTrue(d.parked, "секунда стоя — кадр замер без камеры")
        // Камера сбоку, которую план держит стоя: самая дальняя из тех, что
        // влезают отъездом на ступень (дальше план кадр не трогает и на ходу).
        let base = phoneFrame(0, keep: nil)
        let candidates = [Cam.Keep(forward: 0, right: 300, id: 7)]
            + stride(from: 300.0, through: 30, by: -10).map { Cam.Keep(forward: 0, right: $0, anyDirection: true, id: 7) }
        let side = try XCTUnwrap(candidates.first { phoneFrame(0, keep: $0).zoom < base.zoom - 1e-6 },
                                 "ни одна камера сбоку не держится стоя")
        let wanted = phoneFrame(0, keep: side)
        let target = step(AppConfig.driveParkEnterSeconds + 1.5, keep: side)
        XCTAssertTrue(d.parked, "всё ещё стоим")
        XCTAssertLessThanOrEqual(target.zoom, wanted.zoom + 1e-6, "кадр отъехал к камере \(side)")
        XCTAssertTrue(isVisible(side, in: target, carY: target.carShare), "камера сбоку в кадре стоя \(side)")
        // Та же камера дальше кадр не трогает.
        XCTAssertEqual(step(AppConfig.driveParkEnterSeconds + 2.5, keep: side).zoom, target.zoom, accuracy: 1e-9)
    }

    func testHoldIsDroppedWhenTheCameraChangesOrWeTurnAway() {
        let car = DriveCameraSim.car()
        func run(_ keepAt: (Int, Double) -> Cam.Keep?) -> [Double] {
            var d = Cam.Director()
            var along = 0.0
            return (0...80).map { i in
                let now = t0 + Double(i) * 0.5
                _ = d.observe(speedKmh: 40, course: 0, at: now)
                let f = d.step(speedKmh: 40, maneuverDistance: nil, pitchAllowed: true, screen: .car,
                               keep: keepAt(i, along), viewHeight: car.height, latitude: tashkent, clear: car.clear,
                               carY: car.carY, at: now).target.zoom
                along += 40 / 3.6 * 0.5
                return f
            }
        }
        let base = Cam.zoom(.city, screen: .car)
        // Камера в 500 м впереди с 0 до 10 с; потом свернули — та же камера сбоку.
        let turned = run { i, along in
            i < 20 ? Cam.Keep(forward: 500 - along, right: 0, id: 1) : Cam.Keep(forward: 60, right: 300, id: 1)
        }
        XCTAssertLessThan(turned[19], base, "отъехали ради камеры")
        XCTAssertEqual(turned.last ?? 0, base, "свернули — удержание снято")
        XCTAssertLessThan(turned[21], base, "шум конуса — секунда-другая держится")
        // Ближайшей стала другая камера — удержание снято сразу.
        let other = run { i, along in
            i < 20 ? Cam.Keep(forward: 500 - along, right: 0, id: 1) : Cam.Keep(forward: 50, right: 200, id: 2)
        }
        XCTAssertEqual(other[20], base)
    }

    func testArrivalPointsAreKeptWithoutTheCone() {
        // Цель и парковки бывают сбоку — для них конуса нет (ревью 09.12).
        let clear = CarPlaySurface.carClear(width: 940, height: 471, safeTop: 50, safeBottom: 0, side: 60)
        func frame(keep: Cam.Keep? = nil, also: [Cam.Keep] = []) -> Cam.Frame {
            Cam.target(speedKmh: 20, maneuverDistance: nil, pitchAllowed: true, screen: .car, keep: keep,
                       alsoKeep: also, viewHeight: 471, latitude: tashkent, clear: clear,
                       carY: { CarPlaySurface.carMeY(height: 471, safeTop: 50, safeBottom: 0, share: $0) })
        }
        let beside = (stride(from: 100.0, through: 300, by: 10)).map { Cam.Keep(forward: 20, right: $0) }
        XCTAssertTrue(beside.contains { frame(also: [$0]).zoom < frame().zoom }, "точка прибытия сбоку держится")
        for point in beside {
            XCTAssertEqual(frame(keep: point), frame(), "камера сбоку — нет")
            XCTAssertGreaterThanOrEqual(frame(also: [point]).zoom, Cam.keepFloor(.city, screen: .car) - 1e-9)
        }
    }

    func testCameraAppearingInTheApproachWindowDoesNotPushTheFrameOut() {
        for screen in [DriveCameraSim.car(), DriveCameraSim.phone] {
            var d = Cam.Director()
            var along = 0.0
            var zooms: [Double] = []
            for i in 0...60 {
                let now = t0 + Double(i) * 0.5
                _ = d.observe(speedKmh: 40, course: 0, at: now)
                // Поворот в 160 м (уже в окне), камера появляется в 300 м за ним.
                let keep: Cam.Keep? = i >= 6 ? Cam.Keep(forward: 460 - along, right: 0, id: 4) : nil
                // Шум расстояния до поворота +20 м — не «проехали».
                let jitter = i % 4 == 0 ? 20.0 : 0
                zooms.append(d.step(speedKmh: 40, maneuverDistance: max(0, 160 - along) + jitter, pitchAllowed: true,
                                    screen: screen.kind, keep: keep, viewHeight: screen.height, latitude: tashkent,
                                    clear: screen.clear, carY: screen.carY, at: now).target.zoom)
                along += 40 / 3.6 * 0.5
                if along > 150 { break }
            }
            for (a, b) in zip(zooms, zooms.dropFirst()) {
                XCTAssertGreaterThanOrEqual(b, a - 1e-9, screen.name)
            }
        }
    }

    func testFamiliarCameraIsNotAKeep() {
        let car = CLLocationCoordinate2D(latitude: tashkent, longitude: 69.24)
        let point = CLLocationCoordinate2D(latitude: tashkent + 0.002, longitude: 69.24)
        XCTAssertNil(Cam.keep(camera: 5, at: point, familiar: [5], from: car, bearing: 0))
        XCTAssertEqual(Cam.keep(camera: 5, at: point, familiar: [], from: car, bearing: 0)?.id, 5)
    }

    func testKeptObjectIsNotHiddenUnderTheTopPanel() {
        // Под панелью видно меньше, чем до края экрана, — и никогда не ноль.
        let carY = 0.72
        let plain = Cam.visibleAhead(zoom: 17, pitchDegrees: 30, viewHeight: 760, carY: carY, latitude: tashkent)
        let covered = Cam.visibleAhead(zoom: 17, pitchDegrees: 30, viewHeight: 760, carY: carY, latitude: tashkent,
                                       clearTop: 0.17)
        XCTAssertLessThan(covered, plain)
        XCTAssertGreaterThan(Cam.visibleAhead(zoom: 17, pitchDegrees: 0, viewHeight: 760, carY: carY,
                                              latitude: tashkent, clearTop: 0.95), 0, "панель ниже «я» — бред, не ноль")
    }

    func testKeptCameraAheadAndAsideKeepsItsMargin() {
        let carY = 0.72
        for keep in [Cam.Keep(forward: 150, right: 100), Cam.Keep(forward: 200, right: -110)] {
            let f = phoneFrame(30, keep: keep)
            guard f.zoom < Cam.zoom(.city, screen: .phone) - 1e-9 else { continue }
            let row = Cam.rowShare(forward: keep.forward, zoom: f.zoom, pitchDegrees: f.pitchDegrees,
                                   viewHeight: 760, carY: carY, latitude: tashkent)
            let perPoint = Cam.metersPerPoint(zoom: f.zoom, latitude: tashkent)
                * Cam.lateralScale(share: row, pitchDegrees: f.pitchDegrees)
            XCTAssertLessThanOrEqual(abs(keep.right) / perPoint, 402 / 2 - phone.side - Cam.keepMarginPoints + 1,
                                     "камера \(keep)")
        }
    }

    func testRowShareIsTheInverseOfTheGroundOffset() {
        for pitch in [0.0, 35, 58] {
            let span = Cam.span(zoom: 17.5, viewHeight: 760, latitude: tashkent)
            for share in [-0.4, -0.1, 0, 0.2, 0.45] {
                let toward = Cam.groundOffset(spanMeters: span, share: share, pitchDegrees: pitch)
                let forward = Cam.centreAhead(spanMeters: span, anchorY: 0.72, pitchDegrees: pitch) - toward
                XCTAssertEqual(Cam.rowShare(forward: forward, zoom: 17.5, pitchDegrees: pitch, viewHeight: 760,
                                            carY: 0.72, latitude: tashkent), share, accuracy: 1e-9,
                               "\(pitch)°, строка \(share)")
            }
        }
    }

    func testKeepOffsetFollowsTheMapRotation() {
        let car = CLLocationCoordinate2D(latitude: tashkent, longitude: 69.24)
        let east = CLLocationCoordinate2D(latitude: tashkent, longitude: 69.24 + 100 / (cos(tashkent * .pi / 180) * 111_320))
        let north = Cam.Keep.offset(from: car, to: east, bearing: 0)
        XCTAssertEqual(north.forward, 0, accuracy: 0.5)
        XCTAssertEqual(north.right, 100, accuracy: 0.5, "север вверху — восток справа")
        let facingEast = Cam.Keep.offset(from: car, to: east, bearing: 90)
        XCTAssertEqual(facingEast.forward, 100, accuracy: 0.5, "едем на восток — точка впереди")
        XCTAssertEqual(facingEast.right, 0, accuracy: 0.5)
        let unknown = Cam.Keep.offset(from: car, to: east, bearing: nil)
        XCTAssertTrue(unknown.anyDirection)
        XCTAssertEqual(unknown.distance, 100, accuracy: 0.5)
    }

    // MARK: - Экран машины

    /// CarPlay 1920×720 (382 pt) и 800×480.
    private let carHeights: [Double] = [382, 480]

    private func carFrame(_ kmh: Double, turn: Double? = nil, height: Double,
                          carY: Double = 0.7, pitch: Bool = true) -> Cam.Frame {
        Cam.target(speedKmh: kmh, maneuverDistance: turn, pitchAllowed: pitch, maxPitch: maxPitch,
                   screen: .car, viewHeight: height, latitude: tashkent, carY: { _ in carY })
    }

    func testCarSeesFartherOnEachTier() {
        // 18.10, «при езде нормального вида нет»: впереди — секунды пути.
        for height in carHeights {
            let city = ahead(carFrame(40, height: height), height: height)
            let fast = ahead(carFrame(65, height: height), height: height)
            let highway = ahead(carFrame(100, height: height), height: height)
            XCTAssertGreaterThanOrEqual(city, 190, "город, \(height) pt")
            XCTAssertGreaterThan(fast, city * 1.3, "быстрая, \(height) pt")
            XCTAssertGreaterThan(highway, fast * 1.2, "магистраль, \(height) pt")
        }
    }

    func testCarTurnBringsTheLanesBack() {
        // На ходу в городе разметки z17 нет — у манёвра она обязана вернуться.
        for height in carHeights {
            for kmh in stride(from: 20.0, through: 130, by: 10) {
                for d in [0.0, 40, 80] {
                    let f = carFrame(kmh, turn: d, height: height)
                    XCTAssertGreaterThanOrEqual(f.zoom, Cam.laneZoom, "\(kmh) км/ч, \(d) м, \(height) pt")
                }
            }
        }
    }

    func testCarPitchNeverPassesTheEngineLimitAndFlatHasNone() {
        for kmh in stride(from: 0.0, through: 200, by: 5) {
            XCTAssertLessThanOrEqual(carFrame(kmh, height: 382).pitchDegrees, maxPitch, "\(kmh) км/ч")
            XCTAssertEqual(carFrame(kmh, height: 382, pitch: false).pitchDegrees, 0, "\(kmh) км/ч плоско")
        }
        XCTAssertGreaterThanOrEqual(ahead(carFrame(60, height: 382, pitch: false), height: 382), 160)
    }

    func testCarBiggerScreenShowsMoreNotBigger() {
        for kmh in stride(from: 0.0, through: 130, by: 10) {
            let small = carFrame(kmh, height: 382), big = carFrame(kmh, height: 480)
            XCTAssertGreaterThanOrEqual(big.zoom, small.zoom - 1e-9, "\(kmh) км/ч")
            XCTAssertGreaterThan(ahead(big, height: 480), ahead(small, height: 382) - 1e-6, "\(kmh) км/ч")
        }
    }

    // MARK: - Геометрия

    func testTopDownGeometryIsThePlainFormula() {
        let span = 300.0
        XCTAssertEqual(Cam.centreAhead(spanMeters: span, anchorY: 0.7, pitchDegrees: 0), span * 0.2, accuracy: 1e-6)
        let zoom = 17.0
        let full = Cam.span(zoom: zoom, viewHeight: 382, latitude: tashkent)
        XCTAssertEqual(Cam.visibleAhead(zoom: zoom, pitchDegrees: 0, viewHeight: 382, carY: 0.7, latitude: tashkent),
                       full * 0.7, accuracy: 1e-6)
        // z17 на 382 pt в Ташкенте — около 171 м по высоте.
        XCTAssertEqual(full, 171, accuracy: 2)
    }

    func testPitchedCarNeedsMoreGroundToSitWhereIntended() {
        // Формула вида сверху на наклоне ставила машину выше задуманного:
        // чтобы она стояла на anchorY, центр уходит дальше вперёд.
        let flat = Cam.centreAhead(spanMeters: 300, anchorY: 0.72, pitchDegrees: 0)
        let pitched = Cam.centreAhead(spanMeters: 300, anchorY: 0.72, pitchDegrees: 45)
        XCTAssertGreaterThan(pitched, flat * 1.15)
        XCTAssertEqual(Cam.centreAhead(spanMeters: 300, anchorY: 0.5, pitchDegrees: 45), 0, accuracy: 1e-6)
    }

    func testZoomShowingInvertsVisibleAhead() {
        for pitch in [0.0, 30, 45] {
            let z = Cam.zoomShowing(250, pitchDegrees: pitch, viewHeight: 480, carY: 0.7, latitude: tashkent)
            XCTAssertEqual(Cam.visibleAhead(zoom: z, pitchDegrees: pitch, viewHeight: 480, carY: 0.7,
                                            latitude: tashkent), 250, accuracy: 0.5)
        }
    }

    // MARK: - Место машины на экране машины (85)

    /// Окна CarPlay: бар 50 сверху, плашка улицы снизу, кнопки справа.
    private let carWindows: [(width: Double, height: Double)] = [(800, 480), (940, 471), (1015, 382)]
    private let carSpeeds: [Double] = [0, 5, 15, 30, 50, 70, 90, 130]

    /// До 85: доля по скорости (0,62 стоя … 0,75) и док снизу на всю ширину.
    private func oldCarShare(_ kmh: Double) -> Double {
        let knots: [(Double, Double)] = [(0, 0.62), (15, 0.62), (30, 0.66), (50, 0.70), (70, 0.72), (90, 0.74),
                                         (110, 0.75)]
        guard kmh > 0 else { return 0.62 }
        for (a, b) in zip(knots, knots.dropFirst()) where kmh <= b.0 {
            return a.1 + (b.1 - a.1) * (kmh - a.0) / (b.0 - a.0)
        }
        return 0.75
    }

    /// 29.11 (Р1): машина внизу, как у Яндекса (0,91), — 0,86–0,90 окна; позади
    /// меньше, чем при 0,8 (до 29.11), и меньше, чем до 85.
    func testCarSitsLowAsInYandex() {
        for w in carWindows {
            for kmh in carSpeeds {
                let share = carShare(kmh, pitch: true)
                let y = CarPlaySurface.carMeY(height: w.height, safeTop: 50, safeBottom: 0, share: share)
                let wanted: ClosedRange<Double> = w.height >= 470 ? 0.86...0.90 : 0.855...0.90
                XCTAssertTrue(wanted.contains(y), "\(w), \(kmh) км/ч: машина на \(y)")
                let behind = (1 - y) * w.height / (w.height - 50)
                let before = (w.height - (62 + (w.height - 74) * oldCarShare(kmh))) / (w.height - 50)
                XCTAssertLessThan(behind, before, "\(w), \(kmh) км/ч: машина ниже прежнего")
                XCTAssertLessThan(behind, 0.2, "\(w), \(kmh) км/ч: ниже 0,8 поля")
            }
        }
    }

    /// Машина стоит в строке плашек (29.11): позади неё до нижних плашек
    /// открытой дороги нет — только полоса HUD до края окна, — и камеру позади
    /// при известном курсе кадр не держит.
    func testCarSitsInTheBottomRowAndTheCameraBehindIsNotKept() {
        for w in carWindows {
            let clear = CarPlaySurface.carClear(width: w.width, height: w.height, safeTop: 50, safeBottom: 0, side: 60)
            for kmh in carSpeeds {
                let share = carShare(kmh, pitch: true)
                let y = CarPlaySurface.carMeY(height: w.height, safeTop: 50, safeBottom: 0, share: share)
                // Низ значка с полями и ростом под наклоном — над полем HUD.
                XCTAssertLessThanOrEqual(y * w.height + CursorStyle.largestHalfHeight,
                                         w.height - 12 - AppConfig.carPlayMeBottomGapPoints + 1e-6,
                                         "\(w), \(kmh) км/ч")
                let f = Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true, screen: .car,
                                   viewHeight: w.height, latitude: tashkent, clear: clear,
                                   carY: { CarPlaySurface.carMeY(height: w.height, safeTop: 50, safeBottom: 0,
                                                                 share: $0) })
                XCTAssertEqual(Cam.visibleBehind(zoom: f.zoom, pitchDegrees: f.pitchDegrees, viewHeight: w.height,
                                                 carY: y, latitude: tashkent, clearBottom: clear.bottom), 0,
                               "\(w), \(kmh) км/ч: позади до плашек открытого нет")
                XCTAssertGreaterThan(Cam.visibleBehind(zoom: f.zoom, pitchDegrees: f.pitchDegrees, viewHeight: w.height,
                                                       carY: y, latitude: tashkent), 0,
                                     "\(w), \(kmh) км/ч: полоса HUD под машиной")
                let kept = Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true, screen: .car,
                                      keep: Cam.Keep(forward: -30, right: 5),
                                      viewHeight: w.height, latitude: tashkent, clear: clear,
                                      carY: { CarPlaySurface.carMeY(height: w.height, safeTop: 50, safeBottom: 0,
                                                                    share: $0) })
                XCTAssertEqual(kept, f, "\(w), \(kmh) км/ч: камера позади кадр не трогает")
            }
        }
    }

    func testLoweredCarSeesNoLessRoadAhead() {
        for w in carWindows {
            let clear = CarPlaySurface.carClear(width: w.width, height: w.height, safeTop: 50, safeBottom: 0, side: 60)
            let oldClear = Cam.Clear(top: 50 / w.height, bottom: 112 / w.height, width: w.width, side: 120,
                                     topKeepPoints: Cam.keepMarginPoints)
            for kmh in carSpeeds {
                let newY: (Double) -> Double = { CarPlaySurface.carMeY(height: w.height, safeTop: 50, safeBottom: 0,
                                                                       share: $0) }
                let oldY: (Double) -> Double = { _ in (62 + (w.height - 74) * self.oldCarShare(kmh)) / w.height }
                func seen(_ carY: @escaping (Double) -> Double, _ clear: Cam.Clear) -> Double {
                    let f = Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true, screen: .car,
                                       viewHeight: w.height, latitude: tashkent, clear: clear, carY: carY)
                    return Cam.visibleAhead(zoom: f.zoom, pitchDegrees: f.pitchDegrees, viewHeight: w.height,
                                            carY: carY(f.carShare), latitude: tashkent, clearTop: clear.top)
                }
                XCTAssertGreaterThanOrEqual(seen(newY, clear), seen(oldY, oldClear) - 0.5, "\(w), \(kmh) км/ч")
            }
        }
    }

    func testCarRowDoesNotRideWithSpeed() {
        let shares = carSpeeds.map { carShare($0, pitch: true) }
        XCTAssertEqual(Set(shares), [AppConfig.carPlayMeShare], "машина не ездит по экрану со скоростью")
        XCTAssertEqual(carShare(40, pitch: false), AppConfig.carPlayMeShare)
    }

    func testPhoneAlreadyKeepsAQuarterBehind() {
        // Телефон: «я» на 0,78 видимой части между панелями — позади 22 %, менять нечего.
        XCTAssertTrue((0.20...0.25).contains(1 - MapViewport.meY))
    }

    // MARK: - Плавность

    func testSmootherGlidesWithoutOvershootAndArrives() {
        var smoother = Cam.Smoother()
        let t0 = Date(timeIntervalSince1970: 1_000)
        let start = Cam.Frame(zoom: 18, pitchDegrees: 0, carShare: 0.62)
        let goal = Cam.Frame(zoom: 17, pitchDegrees: 40, carShare: 0.72)
        XCTAssertEqual(smoother.step(toward: start, at: t0), start, "первый кадр — сразу")
        var previous = start
        for second in 1...15 {
            let f = smoother.step(toward: goal, at: t0 + Double(second))
            XCTAssertLessThanOrEqual(f.zoom, previous.zoom)
            XCTAssertGreaterThanOrEqual(f.zoom, goal.zoom, "без перелёта")
            XCTAssertGreaterThanOrEqual(f.pitchDegrees, previous.pitchDegrees)
            XCTAssertLessThanOrEqual(f.pitchDegrees, goal.pitchDegrees)
            if second == 1 {
                // 25.A: отъезд не быстрее уровня за 8 с (было «за секунду
                // ниже 17,8» — экспонента τ 2 с, которая и повторяла скачки цели).
                XCTAssertLessThan(f.zoom, 18, "движется сразу")
                XCTAssertGreaterThanOrEqual(f.zoom, 18 - AppConfig.driveZoomOutLevelsPerSecond - 0.011,
                                            "но не быстрее предела отъезда")
            }
            previous = f
        }
        XCTAssertEqual(previous, goal, "доходит ровно до цели")
    }

    func testSteadyTargetDoesNotDrift() {
        var smoother = Cam.Smoother()
        let t0 = Date(timeIntervalSince1970: 0)
        let goal = Cam.Frame(zoom: 17.23, pitchDegrees: 36.5, carShare: 0.7)
        _ = smoother.step(toward: goal, at: t0)
        for second in 1...30 {
            XCTAssertEqual(smoother.step(toward: goal, at: t0 + Double(second)), goal)
        }
    }

    func testLongPauseJumpsStraightToTarget() {
        var smoother = Cam.Smoother()
        let t0 = Date(timeIntervalSince1970: 0)
        _ = smoother.step(toward: Cam.Frame(zoom: 18, pitchDegrees: 0, carShare: 0.62), at: t0)
        let goal = Cam.Frame(zoom: 16.5, pitchDegrees: 45, carShare: 0.75)
        XCTAssertEqual(smoother.step(toward: goal, at: t0 + 60), goal)
    }

    // MARK: - Поворот карты (снимок CarPlay 21.10, 08:28)

    /// MapLibre молча выбрасывает отрицательный курс камеры. Карта шла на 2°
    /// (на север по маршруту), машина повернула налево на запад: развёрнутый
    /// «кратчайший» угол давал −90°, движок его не применял, и карта стояла
    /// на севере, пока стрелка «я» смотрела влево (прогон: курс 321°, карта
    /// 30° — тридцать секунд). Камере — только [0, 360).
    func testCameraHeadingAfterALeftTurnThroughNorthIsNeverNegative() {
        XCTAssertEqual(EngineMapPresentation.heading(270, near: 2), -90,
                       "развёрнутый угол — для стрелки, камере такой нельзя")
        XCTAssertEqual(EngineMapPresentation.cameraHeading(270, current: 2), 270)
        XCTAssertEqual(EngineMapPresentation.cameraHeading(321, current: 30), 321)
        // После перестроения «назад» карта стояла на 90°, а машина ехала на 271°.
        XCTAssertEqual(EngineMapPresentation.cameraHeading(271, current: 90), 271)
        XCTAssertEqual(EngineMapPresentation.cameraHeading(1, current: 359), 1)
        for current in stride(from: -720.0, through: 720, by: 37) {
            for course in stride(from: 0.0, through: 359.5, by: 13.5) {
                let heading = EngineMapPresentation.cameraHeading(course, current: current)
                XCTAssertGreaterThanOrEqual(heading, 0, "карта \(current)°, курс \(course)°")
                XCTAssertLessThan(heading, 360)
                XCTAssertEqual(heading, course, accuracy: 1e-9)
            }
        }
    }

    /// Без курса карта держит свой поворот — тоже в [0, 360).
    func testCameraHeadingWithoutCourseKeepsTheMapTurn() {
        XCTAssertEqual(EngineMapPresentation.cameraHeading(-1, current: 123), 123)
        XCTAssertEqual(EngineMapPresentation.cameraHeading(.nan, current: 123), 123)
        XCTAssertEqual(EngineMapPresentation.cameraHeading(-1, current: -30), 330)
        XCTAssertEqual(EngineMapPresentation.cameraHeading(-1, current: 725), 5)
        XCTAssertEqual(EngineMapPresentation.cameraHeading(720.5, current: 0), 0.5, accuracy: 1e-9)
        XCTAssertEqual(EngineMapPresentation.cameraHeading(-1, current: .nan), 0)
    }

    // MARK: - Поправка водителя «+ / −»

    func testBiasHoldsUntilTheTripEnds() {
        // 09.12: окно поворота и новый маршрут поправку не снимают — только новая поездка.
        XCTAssertTrue(DriveCamera.biasResets(wasTrip: false, isTrip: true))
        XCTAssertFalse(DriveCamera.biasResets(wasTrip: true, isTrip: true))
        XCTAssertFalse(DriveCamera.biasResets(wasTrip: true, isTrip: false), "конец — не начало: поправку не трогаем")
    }

    /// Телефон: «−» обзора города не переносится в кадр поездки, «−»
    /// поездки — в обзор после неё.
    func testPhoneBiasResetsOnTripStartAndEnd() {
        XCTAssertTrue(DriveCamera.phoneBiasResets(wasTrip: false, isTrip: true), "старт: поправка обзора не в поездку")
        XCTAssertTrue(DriveCamera.phoneBiasResets(wasTrip: true, isTrip: false), "конец: поправка поездки не в обзор")
        XCTAssertFalse(DriveCamera.phoneBiasResets(wasTrip: true, isTrip: true))
        XCTAssertFalse(DriveCamera.phoneBiasResets(wasTrip: false, isTrip: false))
    }

    func testZoomStepsWithinTheLimit() {
        XCTAssertEqual(DriveCamera.steppedBias(-2, zoomIn: true, limit: 3), -1)
        XCTAssertEqual(DriveCamera.steppedBias(-3, zoomIn: false, limit: 3), -3)
        XCTAssertEqual(DriveCamera.steppedBias(0, zoomIn: false, limit: 3), -1, "«−» действует и у развилки")
        XCTAssertEqual(DriveCamera.steppedBias(3, zoomIn: true, limit: 3), 3)
    }
}
