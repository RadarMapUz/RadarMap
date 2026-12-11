//
//  HistoryMapContentTests.swift
//  RadarMapTests
//
//  Содержимое «Карты проездов» на движке: те же линии и точки, что рисовала
//  карта Apple, фильтр «Только превышения», кадр на всё и на зону риска.
//

import XCTest
import CoreLocation
import MapKit
@testable import RadarMap

final class HistoryMapContentTests: XCTestCase {

    private let base = CLLocationCoordinate2D(latitude: 41.3110, longitude: 69.2790)

    private func track(points: Int, stepMeters: Double = 100) -> [TrackPoint] {
        (0..<points).map { step in
            let p = GeoMath.destination(from: base, bearing: 90, distanceMeters: Double(step) * stepMeters)
            return TrackPoint(lat: p.latitude, lon: p.longitude, speedKmh: 60)
        }
    }

    private func marker(_ id: Int, over: Int = 0, edge: Int = 0, times: Int = 1,
                        limit: Int? = 60, offsetMeters: Double = 0) -> PassMarker {
        let p = GeoMath.destination(from: base, bearing: 0, distanceMeters: offsetMeters)
        return PassMarker(cameraID: id, lat: p.latitude, lon: p.longitude, location: "",
                          times: times, overTimes: over, maxSpeedKmh: 70, limitKmh: limit,
                          edgeTimes: edge)
    }

    private func heat(_ times: Int, id: Int) -> HeatLine {
        HeatLine(id: id, points: track(points: 3), times: times)
    }

    // MARK: - Линии

    func testSingleTripTracksDrawFullWithCasing() {
        let data = PeriodMapData(tracks: [track(points: 5), track(points: 1)], markers: [])
        let lines = HistoryMapContent.lines(data)
        XCTAssertEqual(lines.count, 1, "трек из одной точки линией не рисуется")
        XCTAssertEqual(lines[0].width, 4.5)
        XCTAssertEqual(lines[0].opacity, 1)
        XCTAssertEqual(lines[0].casingWidth, 9)
        XCTAssertEqual(lines[0].casingOpacity, 0.8)
        XCTAssertEqual(lines[0].coordinates.count, 5)
    }

    func testHeatTiersKeepWidthsAndOnlyRareHasNoCasing() {
        let data = PeriodMapData(tracks: [track(points: 5)], markers: [],
                                 heat: [heat(1, id: 0), heat(AppConfig.heatRepeatedTimes, id: 1),
                                        heat(AppConfig.heatFrequentTimes, id: 2)])
        let lines = HistoryMapContent.lines(data)
        XCTAssertEqual(lines.count, 3, "есть слой частоты — треки поверх него не рисуются")
        XCTAssertEqual(lines.map(\.width), [2.5, 4, 5.5])
        XCTAssertEqual(lines.map(\.opacity), [0.55, 0.75, 1])
        XCTAssertEqual(lines.map(\.casingWidth), [0, 7, 9])
    }

    func testLinesKeyChangesWithContentAndHoldsForSame() {
        let one = HistoryMapContent.lines(PeriodMapData(tracks: [track(points: 5)]))
        let other = HistoryMapContent.lines(PeriodMapData(tracks: [track(points: 6)]))
        XCTAssertEqual(HistoryMapContent.key(one), HistoryMapContent.key(one))
        XCTAssertNotEqual(HistoryMapContent.key(one), HistoryMapContent.key(other))
    }

    // MARK: - Точки

    func testFilterKeepsOnlyViolations() {
        let markers = [marker(1), marker(2, over: 1), marker(3, edge: 1), marker(4, limit: nil)]
        XCTAssertEqual(HistoryMapContent.dots(markers, onlyViolations: false).map(\.id), [1, 2, 3, 4])
        XCTAssertEqual(HistoryMapContent.dots(markers, onlyViolations: true).map(\.id), [2])
    }

    func testDotCarriesVerdictOfMarker() {
        let dots = HistoryMapContent.dots([marker(1), marker(2, over: 1), marker(3, edge: 1),
                                           marker(4, limit: nil)], onlyViolations: false)
        XCTAssertEqual(dots.map(\.verdict), [.clean, .over, .edge, .unknown],
                       "лимит неизвестен — не зелёная точка")
    }

    func testDiameterGrowsWithPassesUpToCap() {
        XCTAssertEqual(HistoryMapContent.diameter(times: 1), 22.5)
        XCTAssertEqual(HistoryMapContent.diameter(times: 4), 30)
        XCTAssertEqual(HistoryMapContent.diameter(times: 100), AppConfig.historyDotMaxDiameter)
    }

    func testLabelOnlyForRepeatedPasses() {
        let dots = HistoryMapContent.dots([marker(1), marker(2, times: 3)], onlyViolations: false)
        XCTAssertNil(dots[0].label)
        XCTAssertEqual(dots[1].label, "3")
    }

    func testSelectedOnTopThenViolations() {
        let dots = HistoryMapContent.dots([marker(1, times: 40), marker(2, over: 1), marker(3, edge: 1)],
                                          onlyViolations: false)
        XCTAssertGreaterThan(dots[1].rank(selected: false), dots[2].rank(selected: false))
        XCTAssertGreaterThan(dots[2].rank(selected: false), dots[0].rank(selected: false),
                             "частая зелёная не ложится поверх жёлтой")
        XCTAssertGreaterThan(dots[0].rank(selected: true), dots[1].rank(selected: false))
    }

    // MARK: - Кадр

    func testFrameCoversTracksAndMarkersWithPadding() throws {
        let data = PeriodMapData(tracks: [track(points: 11)], markers: [marker(1, offsetMeters: 800)])
        let rect = try XCTUnwrap(HistoryMapContent.make(data).frame)
        for point in data.tracks[0] {
            XCTAssertTrue(rect.contains(MKMapPoint(CLLocationCoordinate2D(latitude: point.lat, longitude: point.lon))))
        }
        let camera = MKMapPoint(data.markers[0].coordinate)
        XCTAssertTrue(rect.contains(camera))
        XCTAssertLessThan(camera.y - rect.minY, rect.height * 0.2, "у края — запас, а не край вида")
        XCTAssertGreaterThan(camera.y - rect.minY, 0)
    }

    func testSinglePointFrameIsNotDegenerate() throws {
        let rect = try XCTUnwrap(HistoryMapContent.frame(tracks: [], markers: [marker(1)]))
        let meters = rect.width / MKMapPointsPerMeterAtLatitude(base.latitude)
        XCTAssertEqual(meters, 2 * AppConfig.historyFrameMinPadMeters, accuracy: 1)
    }

    func testFocusFramesRiskZoneNotWholePeriod() throws {
        let focus = marker(2, over: 1, offsetMeters: 3000)
        let data = PeriodMapData(tracks: [track(points: 50)], markers: [marker(1), focus])
        let rect = try XCTUnwrap(HistoryMapContent.make(data, focus: focus).frame)
        XCTAssertEqual(rect.midX, MKMapPoint(focus.coordinate).x, accuracy: 1)
        XCTAssertEqual(rect.midY, MKMapPoint(focus.coordinate).y, accuracy: 1)
        let meters = rect.width / MKMapPointsPerMeterAtLatitude(focus.lat)
        XCTAssertEqual(meters, AppConfig.historyFocusMeters, accuracy: 1)
    }

    func testEmptyDataHasNoFrame() {
        XCTAssertNil(HistoryMapContent.make(PeriodMapData()).frame)
    }

    func testFilterDoesNotChangeFrame() {
        let data = PeriodMapData(tracks: [track(points: 5)], markers: [marker(1, offsetMeters: 2000), marker(2, over: 1)])
        let all = HistoryMapContent.make(data)
        let filtered = HistoryMapContent.make(data, onlyViolations: true)
        XCTAssertEqual(all.frame?.width, filtered.frame?.width, "фильтр меняет точки, а не кадр")
        XCTAssertNotEqual(all, filtered)
    }
}
