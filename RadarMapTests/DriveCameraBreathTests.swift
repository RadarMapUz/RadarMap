//
//  DriveCameraBreathTests.swift
//  RadarMapTests
//
//  Камера поездки без «дыхания» (25.A, владелец 21.10: «карта в CarPlay то
//  уменьшается, то увеличивается»; 09.12: «на остановке сама отдаляется и
//  приближается»). Синтетические поездки (DriveCameraSim) через
//  DriveCamera.Director: размах за минуту, смены направления, скорость хода,
//  развилка в кадре, камеры позади и сбоку.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class DriveCameraBreathTests: XCTestCase {

    private typealias Cam = DriveCamera
    private typealias Sim = DriveCameraSim
    private let screens = [Sim.car(), Sim.car(height: 382, width: 1015), Sim.phone]

    private func eachRun(_ check: (Sim.Trip, Sim.Screen, Sim.Metrics) -> Void) {
        for trip in Sim.trips {
            for screen in screens {
                check(trip, screen, Sim.metrics(Sim.run(trip, on: screen), on: screen))
            }
        }
    }

    // MARK: - Поездки

    func testZoomSwingPerMinuteIsBounded() {
        // До 25.A машина в городе гуляла на 5,9 уровня за минуту. Теперь в
        // городе — ступень, отъезд ради камеры (≤ ступени) и подъезд к развилке.
        eachRun { trip, screen, m in
            XCTAssertLessThanOrEqual(m.swingPerMinute, 1.0, "\(trip.name), \(screen.name)")
            XCTAssertGreaterThanOrEqual(m.minZoom, Cam.keepFloor(.city, screen: screen.kind) - 1e-9,
                                        "\(trip.name), \(screen.name): не вид района")
        }
    }

    func testZoomDirectionChangesAreRare() {
        // Направление меняют только события: камера проехана, развилка пройдена.
        // Разворот ползком: ниже 10 км/ч «ближайшей» становится камера соседней
        // улицы — это другая камера, и удержание прежней снимается (ревью
        // 09.12), поэтому там промежуток короче.
        eachRun { trip, screen, m in
            let limit = trip.name.hasPrefix("разворот") ? 4.0 : 8.0
            XCTAssertGreaterThanOrEqual(m.shortestReversalGap, limit, "\(trip.name), \(screen.name): \(m.reversals) смен")
        }
    }

    func testZoomOutIsSlowAndZoomInFaster() {
        XCTAssertGreaterThan(AppConfig.driveZoomInLevelsPerSecond, AppConfig.driveZoomOutLevelsPerSecond)
        XCTAssertLessThanOrEqual(AppConfig.driveZoomOutLevelsPerSecond, 1.0 / 6, "не больше уровня за 6 с")
        eachRun { trip, screen, m in
            // Кадр округляется до 0,01 — запас на одно округление.
            XCTAssertLessThanOrEqual(m.fastestOut, AppConfig.driveZoomOutLevelsPerSecond + 0.011,
                                     "\(trip.name), \(screen.name)")
            XCTAssertLessThanOrEqual(m.fastestIn, AppConfig.driveZoomInLevelsPerSecond + 0.011,
                                     "\(trip.name), \(screen.name)")
        }
    }

    func testTurnIsInFrameAtTheManeuver() {
        eachRun { trip, screen, m in
            XCTAssertEqual(m.turnMissed, 0, "\(trip.name), \(screen.name)")
        }
    }

    func testFamiliarCameraTripStaysOnItsTier() {
        // Снимок 63: своя камера в 403 м, 10 км/ч, разворот через 580 м —
        // кадр машины уходил к виду района. Своя камера кадр не трогает.
        for screen in screens {
            let run = Sim.run(Sim.uTurnFamiliar, on: screen)
            let m = Sim.metrics(run, on: screen)
            XCTAssertGreaterThanOrEqual(m.minZoom, Cam.zoom(.city, screen: screen.kind) - 1e-9, screen.name)
        }
    }

    // MARK: - Удерживаемая камера

    private let car = Sim.car()

    private func carTarget(_ kmh: Double, keep: Cam.Keep?, turn: Double? = nil) -> Cam.Frame {
        Cam.target(speedKmh: kmh, maneuverDistance: turn, pitchAllowed: true,
                   screen: .car, keep: keep, viewHeight: car.height, latitude: Sim.latitude,
                   clear: car.clear, carY: car.carY)
    }

    func testFamiliarCameraIsNotKept() {
        let me = CLLocationCoordinate2D(latitude: Sim.latitude, longitude: 69.24)
        let ahead = CLLocationCoordinate2D(latitude: Sim.latitude + 380 / 111_320, longitude: 69.24)
        XCTAssertNil(Cam.keep(camera: 7, at: ahead, familiar: [7], from: me, bearing: 0))
        let foreign = Cam.keep(camera: 8, at: ahead, familiar: [7], from: me, bearing: 0)
        XCTAssertEqual(foreign?.forward ?? 0, 380, accuracy: 0.5)
        let own = carTarget(10, keep: Cam.keep(camera: 7, at: ahead, familiar: [7], from: me, bearing: 0))
        XCTAssertEqual(own, carTarget(10, keep: nil))
        // Чужая в 380 м (55°: на ступени города видно ~330 м) видна на ступень дальше — кадр отъезжает, но не дальше ступени.
        XCTAssertLessThan(carTarget(10, keep: foreign).zoom, own.zoom)
        XCTAssertGreaterThanOrEqual(carTarget(10, keep: foreign).zoom, Cam.keepFloor(.city, screen: .car) - 1e-9)
    }

    func testForeignCameraNearbyIsInFrame() {
        for d in [80.0, 150, 220] {
            let f = carTarget(10, keep: Cam.Keep(forward: d, right: 0))
            let seen = Cam.visibleAhead(zoom: f.zoom, pitchDegrees: f.pitchDegrees, viewHeight: car.height,
                                        carY: car.carY(f.carShare), latitude: Sim.latitude,
                                        clearTop: car.clear.top)
            XCTAssertGreaterThanOrEqual(seen, d, "камера в \(d) м")
        }
    }

    func testKeptCameraNeverPullsMoreThanOneTier() {
        let keeps = [Cam.Keep(forward: 480, right: 0), Cam.Keep(forward: -60, right: 0),
                     Cam.Keep(forward: 0, right: 300), Cam.Keep(forward: 300, right: 0, anyDirection: true),
                     Cam.Keep(forward: 400, right: 200)]
        for keep in keeps {
            for kmh in stride(from: 0.0, through: 130, by: 5) {
                let tier = Cam.Tier.plain(speedKmh: kmh)
                XCTAssertGreaterThanOrEqual(carTarget(kmh, keep: keep).zoom, Cam.keepFloor(tier, screen: .car) - 1e-9,
                                            "\(keep), \(kmh) км/ч")
            }
        }
    }

    func testPassedCameraDoesNotPullTheFrame() {
        // Город, 21.10: камера в 20–55 м позади оставалась «ближайшей» (допуск
        // маршрута 60 м), и кадр машины уходил к z10,6; стоя — к z15,5.
        for kmh in [0.0, 3, 35] {
            for back in [5.0, 30, 55, 110] {
                XCTAssertEqual(carTarget(kmh, keep: Cam.Keep(forward: -back, right: 0)), carTarget(kmh, keep: nil),
                               "\(kmh) км/ч, позади \(back) м")
            }
        }
        // Без курса сторона неизвестна — точка рядом держится.
        XCTAssertEqual(carTarget(0, keep: Cam.Keep(forward: 60, right: 0, anyDirection: true)).carShare,
                       AppConfig.carPlayNoCourseMeShare)
        XCTAssertTrue(stride(from: 10.0, through: 200, by: 10).contains {
            carTarget(0, keep: Cam.Keep(forward: $0, right: 0, anyDirection: true)).zoom < carTarget(0, keep: nil).zoom
        })
    }

    func testSideStreetCameraIsNotKept() {
        // Ниже 10 км/ч гейты выключены, и ближайшей становится камера соседней
        // улицы в 140 м сбоку: с известным курсом — не держим ни стоя, ни на ходу.
        let side = Cam.Keep(forward: 70, right: 140)
        XCTAssertEqual(carTarget(8, keep: side), carTarget(8, keep: nil))
        XCTAssertEqual(carTarget(0, keep: side), carTarget(0, keep: nil))
        // Камера впереди на изгибе своей дороги (в конусе) — держится.
        XCTAssertLessThan(carTarget(40, keep: Cam.Keep(forward: 390, right: 80)).zoom,
                          carTarget(40, keep: nil).zoom)
    }

    // MARK: - Сглаживание

    private let t0 = Date(timeIntervalSince1970: 5_000)

    private func frame(_ zoom: Double) -> Cam.Frame {
        Cam.Frame(zoom: zoom, pitchDegrees: AppConfig.driveFollowPitchDegrees, carShare: 0.66)
    }

    func testStepTargetArrivesExactlyWithoutResidue() {
        // Прежнее сглаживание с мёртвой зоной 0,3 оставляло кадр в 0,2 уровня от
        // цели навсегда. Ступень (0,3–0,5 уровня) доходит ровно.
        for (from, to) in [(17.0, 16.8), (16.8, 17.0), (16.5, 16.0), (16.0, 17.3)] {
            var smoother = Cam.Smoother()
            _ = smoother.step(toward: frame(from), at: t0)
            var last = frame(from)
            for i in 1...80 { last = smoother.step(toward: frame(to), at: t0 + Double(i) * 0.25) }
            XCTAssertEqual(last.zoom, to, "\(from) → \(to)")
        }
    }

    func testDirectionChangeFollowsAtOnce() {
        // Решения принимает Director; сглаживание не держит обратный ход.
        var smoother = Cam.Smoother()
        _ = smoother.step(toward: frame(17.0), at: t0)
        for i in 1...8 { _ = smoother.step(toward: frame(17.3), at: t0 + Double(i) * 0.25) }
        let up = smoother.frame?.zoom ?? 0
        let back = smoother.step(toward: frame(16.8), at: t0 + 2.5).zoom
        XCTAssertLessThan(back, up)
    }

    func testManyCallsPerSecondStillMove() {
        // Кадр SwiftUI — 60 раз в секунду: округлённый шаг не должен стоять.
        var smoother = Cam.Smoother()
        _ = smoother.step(toward: frame(17.0), at: t0)
        var last = 17.0
        for i in 1...240 { last = smoother.step(toward: frame(16.5), at: t0 + Double(i) / 60).zoom }
        XCTAssertLessThan(last, 17.0 - 0.3, "за 4 с отъезд не меньше 0,3 уровня")
    }
}
