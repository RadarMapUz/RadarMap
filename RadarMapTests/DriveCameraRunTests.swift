//
//  DriveCameraRunTests.swift
//  RadarMapTests
//
//  Прогон синтетической поездки через весь конвейер кадра (стоянка, кадр,
//  сглаживание): разгон, город 40 км/ч, светофор 40 с, пробка «стоп-поехал»
//  2 мин, поворот, магистраль 90 км/ч, стоп. Пишет CSV `t,speed,zoom,pitch`
//  во временную папку (экран машины 471 pt и телефон) — для графика до/после.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class DriveCameraRunTests: XCTestCase {

    /// Ключевые точки скорости: секунда, км/ч.
    static let speeds: [(t: Double, kmh: Double)] = {
        var s: [(Double, Double)] = [(0, 0), (5, 0), (15, 40), (75, 40), (80, 0), (120, 0),
                                     (125, 40), (145, 40), (150, 0)]
        // Пробка: каждые 10 с — тронулись до 25 км/ч и снова встали.
        var c = 150.0
        while c < 270 {
            s += [(c + 3, 0), (c + 5, 25), (c + 7, 25), (c + 9, 0), (c + 10, 0)]
            c += 10
        }
        s += [(275, 40), (300, 40), (305, 20), (310, 20), (325, 90), (415, 90), (430, 0), (450, 0)]
        return s
    }()

    /// Пройденный путь к секунде `t`, м (шаг 0,5 с, как в прогоне).
    static func along(at t: Double, trip: DriveCameraSim.Trip) -> Double {
        var s = 0.0, x = 0.0
        while x < t - 1e-9 {
            s += trip.speed(at: x) / 3.6 * 0.5
            x += 0.5
        }
        return s
    }

    static let trip: DriveCameraSim.Trip = {
        var trip = DriveCameraSim.Trip(name: "прогон", speeds: speeds, cameras: [])
        let light = along(at: 80, trip: trip)
        let turn = along(at: 307, trip: trip)
        // Поворот в 200 м за светофором, поворот после пробки, дальний — за концом.
        trip.maneuvers = [light + 200, turn, turn + 50_000]
        // Камера сбоку у светофора (стоя «ближайшая» — любая вокруг), камера
        // на маршруте сразу за светофором (позади после проезда) и на трассе.
        trip.cameras = [DriveCameraSim.Point(along: light + 40, lateral: 120),
                        DriveCameraSim.Point(along: light + 30, lateral: 0),
                        DriveCameraSim.Point(along: turn + 1_500, lateral: 0)]
        return trip
    }()

    struct Row {
        var t, kmh, zoom, pitch: Double
    }

    /// Конвейер как у CarPlayEngineLayer / MapBaseLayers: DriveCamera.Director.
    static func run(on screen: DriveCameraSim.Screen) -> [Row] {
        var director = DriveCamera.Director()
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        var rows: [Row] = []
        var s = 0.0, t = 0.0
        let step = 0.5
        while t <= trip.duration + 1e-9 {
            let now = t0 + t
            let kmh = trip.speed(at: t)
            let maneuver = trip.maneuvers.first(where: { $0 > s }).map { $0 - s }
            let keep = DriveCameraSim.nearest(trip, along: s, kmh: kmh).map {
                DriveCamera.Keep(forward: $0.along - s, right: $0.lateral, id: Int($0.along))
            }
            _ = director.observe(speedKmh: kmh, course: 0, at: now)
            let frame = director.step(speedKmh: kmh, maneuverDistance: maneuver, pitchAllowed: true,
                                      screen: screen.kind, keep: keep,
                                      viewHeight: screen.height, latitude: DriveCameraSim.latitude,
                                      clear: screen.clear, carY: screen.carY, at: now).frame
            rows.append(Row(t: t, kmh: kmh, zoom: frame.zoom, pitch: frame.pitchDegrees))
            s += kmh / 3.6 * step
            t += step
        }
        return rows
    }

    static func csv(_ rows: [Row]) -> String {
        "t,speed,zoom,pitch\n" + rows.map {
            String(format: "%.1f,%.1f,%.3f,%.1f", $0.t, $0.kmh, $0.zoom, $0.pitch)
        }.joined(separator: "\n") + "\n"
    }

    func testRunWritesCSV() throws {
        for (name, screen) in [("car", DriveCameraSim.car()), ("phone", DriveCameraSim.phone)] {
            let rows = Self.run(on: screen)
            XCTAssertFalse(rows.isEmpty)
            // Наклон один на всю поездку; светофор и пробка кадр не двигают.
            XCTAssertEqual(Set(rows.map(\.pitch)), [AppConfig.driveFollowPitchDegrees], name)
            let light = rows.filter { $0.t >= 82 && $0.t <= 120 }.map(\.zoom)
            XCTAssertEqual(Set(light).count, 1, "\(name): светофор")
            let url = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("drive_run_\(name).csv")
            try Self.csv(rows).write(to: url, atomically: true, encoding: .utf8)
            print("DRIVE_RUN_CSV \(name) \(url.path)")
        }
    }
}
