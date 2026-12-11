//
//  ArrivalMemoryTests.swift
//  RadarMapTests
//
//  Где водитель на самом деле встаёт у цели (план 11.12, кейс 9): место,
//  где встали 2+ раза, ведёт последние метры; разовая стоянка, стоянка у
//  самой точки и старые визиты — нет.
//

import XCTest
@testable import RadarMap

final class ArrivalMemoryTests: XCTestCase {

    private typealias Point = ArrivalMemory.Point

    private let destination = Point(lat: 41.3000, lon: 69.2800)
    private let start = Date(timeIntervalSince1970: 1_800_000_000)

    private func north(_ meters: Double, of point: Point) -> Point {
        Point(lat: point.lat + meters / 111_195, lon: point.lon)
    }

    private func day(_ n: Double) -> Date { start.addingTimeInterval(n * 86_400) }

    /// Встаём с торца в 120 м от входа — со второго раза ведём туда.
    func testTwoVisitsMakeTheUsualSpot() {
        var memory = ArrivalMemory()
        let corner = north(120, of: destination)
        memory.note(destination: destination, parked: corner, at: day(0))
        XCTAssertNil(memory.usualSpot(for: destination, now: day(1)), "один раз — случайность")
        memory.note(destination: destination, parked: north(125, of: destination), at: day(3))
        let spot = memory.usualSpot(for: destination, now: day(4))
        XCTAssertNotNil(spot)
        if let spot {
            XCTAssertEqual(GeoMath.fastDistance(spot.lat, spot.lon, corner.lat, corner.lon), 2.5, accuracy: 1.5)
        }
        // Та же цель, выбранная чуть иначе (точка поиска в 50 м), — та же память.
        XCTAssertNotNil(memory.usualSpot(for: north(-50, of: destination), now: day(4)))
    }

    /// Встаём у самой точки — вести некуда, последние метры и так к ней.
    func testSpotAtTheTargetIsNotSuggested() {
        var memory = ArrivalMemory()
        memory.note(destination: destination, parked: north(15, of: destination), at: day(0))
        memory.note(destination: destination, parked: north(20, of: destination), at: day(1))
        XCTAssertNil(memory.usualSpot(for: destination, now: day(2)))
    }

    /// Стоянка в 600 м от цели — не про неё (уехали дальше, другое дело).
    func testFarStopIsNotRemembered() {
        var memory = ArrivalMemory()
        memory.note(destination: destination, parked: north(600, of: destination), at: day(0))
        memory.note(destination: destination, parked: north(600, of: destination), at: day(1))
        XCTAssertTrue(memory.targets.isEmpty)
    }

    /// Два разных места по разу — ни одно не «обычное».
    func testTwoDifferentSpotsOnceEachAreNotUsual() {
        var memory = ArrivalMemory()
        memory.note(destination: destination, parked: north(120, of: destination), at: day(0))
        memory.note(destination: destination, parked: north(-150, of: destination), at: day(1))
        XCTAssertNil(memory.usualSpot(for: destination, now: day(2)))
    }

    /// Переехал офис: визиты затухают, через полгода память не ведёт.
    func testOldVisitsFade() {
        var memory = ArrivalMemory()
        let corner = north(120, of: destination)
        memory.note(destination: destination, parked: corner, at: day(0))
        memory.note(destination: destination, parked: corner, at: day(1))
        XCTAssertNotNil(memory.usualSpot(for: destination, now: day(2)))
        XCTAssertNil(memory.usualSpot(for: destination, now: day(180)))
    }

    /// Не больше `arrivalMemoryMaxTargets` целей: уходят самые давние.
    func testTargetsAreCapped() {
        var memory = ArrivalMemory()
        let count = AppConfig.arrivalMemoryMaxTargets + 5
        for i in 0..<count {
            let target = north(Double(i) * 1000, of: destination)
            memory.note(destination: target, parked: north(100, of: target), at: day(Double(i)))
        }
        XCTAssertEqual(memory.targets.count, AppConfig.arrivalMemoryMaxTargets)
        XCTAssertFalse(memory.targets.contains { $0.point == destination }, "самая давняя цель забыта")
    }

    /// Память переживает запись и чтение (Codable) и стирается целиком.
    func testRoundTripAndWipe() throws {
        var memory = ArrivalMemory()
        memory.note(destination: destination, parked: north(120, of: destination), at: day(0))
        let decoded = try JSONDecoder().decode(ArrivalMemory.self, from: JSONEncoder().encode(memory))
        XCTAssertEqual(decoded, memory)
        memory.removeAll()
        XCTAssertTrue(memory.targets.isEmpty)
    }
}
