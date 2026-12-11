//
//  TripodHabitQuietTests.swift
//  RadarMapTests
//
//  Привыкание к фразе «здесь вечером часто стоит тренога»: место, о котором
//  водитель слышал в разные дни, напоминает о себе только при превышении.
//  И свои места треног (TripodMemory) — голосом, по правилам серверных.
//

import XCTest
import CoreLocation
@testable import RadarMap

final class TripodHabitQuietTests: XCTestCase {

    private let me = CLLocationCoordinate2D(latitude: 41.3100, longitude: 69.2800)

    private var calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 5 * 3600)!
        return calendar
    }()

    /// 1 декабря 2026, 20:00 по Ташкенту — вечер, четверть 3.
    private var evening: Date {
        calendar.date(from: DateComponents(year: 2026, month: 12, day: 1, hour: 20))!
    }

    private func spot(ahead meters: Double, side: Double = 0) -> TripodHotspots.Spot {
        TripodHotspots.Spot(lat: me.latitude + meters / 111_320.0,
                            lon: me.longitude + side / (111_320.0 * cos(me.latitude * .pi / 180)),
                            n: 8, days: 6, peak: 3, src: 4, pdays: 4)
    }

    private func heard(_ key: Int64, daysAgo: Double) -> TripodHabit.Heard {
        TripodHabit.Heard(key: key, at: evening.addingTimeInterval(-daysAgo * 86_400))
    }

    private func habitSituation(over: Bool) -> TripodHabit.Situation {
        TripodHabit.Situation(coordinate: me, course: 0, speedKmh: 50, isTripActive: true,
                              isOverspeeding: over, enabled: true, now: evening)
    }

    // MARK: - Привыкание

    func testHeardOnThreeDaysBecomesQuiet() {
        let log = (1...3).map { heard(7, daysAgo: Double($0)) }
        XCTAssertEqual(TripodHabit.quietKeys(log, now: evening, calendar: calendar), [7])
    }

    func testHeardThreeTimesInOneDayIsNotQuiet() {
        let log = [0.01, 0.1, 0.2].map { heard(7, daysAgo: $0) }
        XCTAssertTrue(TripodHabit.quietKeys(log, now: evening, calendar: calendar).isEmpty)
    }

    func testOldHearingsAreForgotten() {
        let window = Double(AppConfig.tripodHabitQuietWindowDays)
        let log = [heard(7, daysAgo: 1), heard(7, daysAgo: 2), heard(7, daysAgo: window + 1)]
        XCTAssertTrue(TripodHabit.quietKeys(log, now: evening, calendar: calendar).isEmpty,
                      "давно не слышал — место снова напомнит о себе")
    }

    func testNotedPrunesAndCaps() {
        let old = heard(1, daysAgo: Double(AppConfig.tripodHabitQuietWindowDays) + 1)
        let out = TripodHabit.noted(heard(2, daysAgo: 0), into: [old], now: evening)
        XCTAssertEqual(out.map(\.key), [2])
        let many = (0..<10).map { heard(Int64($0), daysAgo: 0) }
        XCTAssertEqual(TripodHabit.noted(heard(99, daysAgo: 0), into: many, now: evening, cap: 4).map(\.key),
                       [7, 8, 9, 99])
    }

    func testQuietSpotSilentWhenCalm() {
        let target = spot(ahead: 300)
        XCTAssertNil(TripodHabit.spotToAnnounce(in: [target], situation: habitSituation(over: false),
                                                alreadyVoiced: [], quiet: [target.key]))
    }

    func testQuietSpotStillSpeaksWhenSpeeding() {
        let target = spot(ahead: 300)
        XCTAssertEqual(TripodHabit.spotToAnnounce(in: [target], situation: habitSituation(over: true),
                                                  alreadyVoiced: [], quiet: [target.key]), target,
                       "превышаем — знакомое место говорит «сбавьте»")
    }

    func testOtherSpotsAreNotQuietened() {
        let known = spot(ahead: 200)
        let fresh = spot(ahead: 320)
        XCTAssertEqual(TripodHabit.spotToAnnounce(in: [known, fresh], situation: habitSituation(over: false),
                                                  alreadyVoiced: [], quiet: [known.key]), fresh)
    }

    // MARK: - Свои места голосом

    private func place(ahead meters: Double, side: Double = 0, own: Bool = true) -> TripodPlace {
        TripodPlace(lat: me.latitude + meters / 111_320.0,
                    lon: me.longitude + side / (111_320.0 * cos(me.latitude * .pi / 180)),
                    marks: 3, days: 2, peak: 3, own: own)
    }

    private func alertSituation(over: Bool = true, hints: Bool = true, trip: Bool = true,
                                course: CLLocationDegrees = 0) -> HotspotAlert.Situation {
        HotspotAlert.Situation(coordinate: me, course: course, isTripActive: trip,
                               isOverspeeding: over, hintsEnabled: hints)
    }

    func testOwnPlaceAheadSpeaksWhenSpeeding() {
        let mine = place(ahead: 200)
        XCTAssertEqual(HotspotAlert.ownPlaceToAnnounce(in: [mine], server: [], situation: alertSituation(),
                                                       alreadyVoiced: []), mine)
    }

    func testOwnPlaceSilentCases() {
        let mine = place(ahead: 200)
        XCTAssertNil(HotspotAlert.ownPlaceToAnnounce(in: [mine], server: [], situation: alertSituation(over: false),
                                                     alreadyVoiced: []), "в лимите — только на карте")
        XCTAssertNil(HotspotAlert.ownPlaceToAnnounce(in: [mine], server: [], situation: alertSituation(hints: false),
                                                     alreadyVoiced: []))
        XCTAssertNil(HotspotAlert.ownPlaceToAnnounce(in: [mine], server: [], situation: alertSituation(trip: false),
                                                     alreadyVoiced: []))
        XCTAssertNil(HotspotAlert.ownPlaceToAnnounce(in: [mine], server: [], situation: alertSituation(course: -1),
                                                     alreadyVoiced: []))
        XCTAssertNil(HotspotAlert.ownPlaceToAnnounce(in: [mine], server: [], situation: alertSituation(),
                                                     alreadyVoiced: [mine.key]))
        XCTAssertNil(HotspotAlert.ownPlaceToAnnounce(in: [place(ahead: -200)], server: [],
                                                     situation: alertSituation(), alreadyVoiced: []))
        XCTAssertNil(HotspotAlert.ownPlaceToAnnounce(in: [place(ahead: 200, side: 250)], server: [],
                                                     situation: alertSituation(), alreadyVoiced: []))
        XCTAssertNil(HotspotAlert.ownPlaceToAnnounce(in: [place(ahead: 200, own: false)], server: [],
                                                     situation: alertSituation(), alreadyVoiced: []))
    }

    func testOwnPlaceNextToServerSpotStaysSilent() {
        XCTAssertNil(HotspotAlert.ownPlaceToAnnounce(in: [place(ahead: 200)], server: [spot(ahead: 260)],
                                                     situation: alertSituation(), alreadyVoiced: []),
                     "о месте уже сказала серверная точка — второй фразы не нужно")
    }

    func testOwnPhraseNamesTheDriver() {
        XCTAssertEqual(HotspotAlert.phrase(forOwn: place(ahead: 200)), "Здесь вы уже видели треногу")
    }
}
