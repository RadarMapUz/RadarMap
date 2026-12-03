//
//  TripodMemoryTests.swift
//  RadarMapTests
//
//  Своя память мест треног (план 03.12, 4.4): одна отметка — не место, две в
//  разные дни — место, две в один день — нет; рядом — одно место; серверное
//  и своё ближе 200 м — одно; живая тренога рядом — серого нет.
//

import XCTest
import CoreLocation
@testable import RadarMap

final class TripodMemoryTests: XCTestCase {

    private var calendar: Calendar {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Asia/Tashkent")!
        return c
    }

    private func date(_ day: Int, _ hour: Int) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: 12, day: day, hour: hour))!
    }

    private let lat = 41.3111, lon = 69.2797

    private func mark(_ dLat: Double = 0, day: Int, hour: Int = 9) -> TripodMemory.Mark {
        TripodMemory.Mark(lat: lat + dLat, lon: lon, at: date(day, hour))
    }

    func testOneMarkIsNoPlace() {
        XCTAssertTrue(TripodMemory.places(from: [mark(day: 1)], calendar: calendar).isEmpty)
    }

    func testTwoMarksOnDifferentDaysMakeAPlace() throws {
        let places = TripodMemory.places(from: [mark(day: 1, hour: 19), mark(0.0005, day: 3, hour: 20)],
                                         calendar: calendar)
        let place = try XCTUnwrap(places.first)
        XCTAssertEqual(places.count, 1)
        XCTAssertEqual(place.marks, 2)
        XCTAssertEqual(place.days, 2)
        XCTAssertTrue(place.own)
        XCTAssertEqual(place.peak, 3, "обе отметки вечером")
    }

    func testTwiceOnTheSameDayIsNoPlace() {
        let marks = [mark(day: 2, hour: 8), mark(0.0003, day: 2, hour: 18)]
        XCTAssertTrue(TripodMemory.places(from: marks, calendar: calendar).isEmpty)
    }

    func testFarMarksAreNotMerged() {
        // ~1,1 км друг от друга: два разных места, ни у одного двух дней.
        let marks = [mark(day: 1), mark(0.01, day: 2)]
        XCTAssertTrue(TripodMemory.places(from: marks, calendar: calendar).isEmpty)
    }

    func testCloseMarksMergeIntoOnePlace() {
        // ~110 м к северу и ~100 м к югу — одно место из трёх отметок.
        let marks = [mark(day: 1), mark(0.001, day: 2), mark(-0.0009, day: 4)]
        let places = TripodMemory.places(from: marks, calendar: calendar)
        XCTAssertEqual(places.count, 1)
        XCTAssertEqual(places.first?.marks, 3)
        XCTAssertEqual(places.first?.days, 3)
    }

    func testOwnPlaceNearServerSpotIsOnePlace() {
        let own = TripodMemory.places(from: [mark(day: 1), mark(day: 2)], calendar: calendar)
        let near = TripodHotspots.Spot(lat: lat + 0.001, lon: lon, n: 7, days: 5, peak: 3)
        let merged = TripodMemory.merged(server: [near], own: own)
        XCTAssertEqual(merged.count, 1)
        XCTAssertFalse(merged[0].own, "серверное место главнее своего")
        let far = TripodHotspots.Spot(lat: lat + 0.02, lon: lon, n: 4, days: 3, peak: -1)
        XCTAssertEqual(TripodMemory.merged(server: [far], own: own).count, 2)
    }

    func testLiveTripodNearbyHidesTheGrayPlace() {
        let place = TripodPlace(lat: lat, lon: lon, marks: 3, days: 3, peak: -1, own: false)
        let near = CLLocationCoordinate2D(latitude: lat + 0.0015, longitude: lon)
        let far = CLLocationCoordinate2D(latitude: lat + 0.005, longitude: lon)
        XCTAssertTrue(TripodMemory.shown([place], live: [near]).isEmpty)
        XCTAssertEqual(TripodMemory.shown([place], live: [far]), [place])
    }

    func testOldMarksAreForgotten() {
        let now = date(20, 12)
        let old = TripodMemory.Mark(lat: lat, lon: lon, at: now.addingTimeInterval(-91 * 86_400))
        let fresh = TripodMemory.Mark(lat: lat, lon: lon, at: now)
        XCTAssertEqual(TripodMemory.noted(fresh, into: [old], now: now), [fresh])
        let many = (0..<10).map { TripodMemory.Mark(lat: lat, lon: lon, at: now.addingTimeInterval(-Double($0) * 60)) }
        XCTAssertEqual(TripodMemory.noted(fresh, into: many, now: now, cap: 4).count, 4)
    }

    /// Стирание: выключатель оставляет пустую память, и мест из неё больше нет.
    @MainActor
    func testClearErasesTheMemory() {
        let store = TripodMemoryStore()
        store.clear()
        store.note(CLLocationCoordinate2D(latitude: lat, longitude: lon), at: Date().addingTimeInterval(-2 * 86_400))
        store.note(CLLocationCoordinate2D(latitude: lat, longitude: lon), at: Date())
        XCTAssertEqual(store.ownPlaces.count, 1)
        XCTAssertEqual(store.places(server: [], live: []).count, 1)
        store.clear()
        XCTAssertTrue(store.marks.isEmpty)
        XCTAssertTrue(store.ownPlaces.isEmpty)
        XCTAssertTrue(store.places(server: [], live: []).isEmpty)
        XCTAssertTrue(TripodMemoryStore().marks.isEmpty, "на диске тоже пусто")
    }

    func testDetailLine() {
        let server = TripodPlace(lat: lat, lon: lon, marks: 7, days: 5, peak: 3, own: false)
        XCTAssertTrue(server.detail.contains("7"))
        XCTAssertTrue(server.detail.contains(" · "))
        let noPeak = TripodPlace(lat: lat, lon: lon, marks: 2, days: 2, peak: -1, own: true)
        XCTAssertFalse(noPeak.detail.contains(" · "))
    }
}
