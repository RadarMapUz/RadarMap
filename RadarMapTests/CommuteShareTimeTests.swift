//
//  CommuteShareTimeTests.swift
//  RadarMapTests
//
//  «Время в пути» на карточке: только поездка из выборки «обычно» и только
//  когда «обычно» уже есть.
//

import XCTest
@testable import RadarMap

final class CommuteShareTimeTests: XCTestCase {

    private func trip(_ id: Double, minutes: Double) -> Commute.Trip {
        Commute.Trip(id: id, direction: .toWork, departure: Date(timeIntervalSince1970: id),
                     arrival: Date(timeIntervalSince1970: id + minutes * 60),
                     duration: minutes * 60, distanceMeters: 12_000)
    }

    private func summary(usual: TimeInterval?, trips: [Commute.Trip], other: [Commute.Trip] = []) -> Commute.Summary {
        var summary = Commute.Summary(direction: .toWork, last: trips[0], usual: usual,
                                      usualDepartureMinute: nil, lastDelay: nil, best: nil, trips: trips)
        summary.other = other
        return summary
    }

    func testTripInTheUsualSampleComparesWithUsual() {
        let s = summary(usual: 39 * 60, trips: [trip(1, minutes: 31), trip(2, minutes: 40)])
        let time = Commute.shareTime(tripID: 1, in: [s])
        XCTAssertEqual(time?.actual, 31 * 60)
        XCTAssertEqual(time?.delta, -8)
    }

    func testNoUsualOrOtherTripMeansNoBlock() {
        let noUsual = summary(usual: nil, trips: [trip(1, minutes: 31)])
        XCTAssertNil(Commute.shareTime(tripID: 1, in: [noUsual]))
        let errand = summary(usual: 39 * 60, trips: [trip(1, minutes: 31)], other: [trip(5, minutes: 12)])
        XCTAssertNil(Commute.shareTime(tripID: 5, in: [errand]))
        XCTAssertNil(Commute.shareTime(tripID: 9, in: [errand]))
    }
}
