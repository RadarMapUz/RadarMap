//
//  PhoneTripLandmarksTests.swift
//  RadarMapTests
//
//  Ориентиры на телефоне в поездке (план 16.12, Ж): мечеть, больница и
//  торговый центр видны на ходу, когда «в поездке» спрятал заведения, — тем
//  же фильтром, что в машине, своим слоем поверх «Мест». Первый ряд целиком
//  на ходу не возвращается; машина не меняется.
//

import XCTest
@testable import RadarMap

final class PhoneTripLandmarksTests: XCTestCase {

    private typealias P = MapDetailPolicy

    private func phone(standing: Bool = false, trip: Bool = true) -> P.Context {
        P.Context(surface: .phone, tripActive: trip, standing: standing, hasRoute: true,
                  remainingMeters: 5_000, remainingSeconds: 600, routeMeters: 8_000)
    }

    // MARK: - Решение

    func testPhoneOnTheMoveShowsLandmarksNotTheFirstRow() {
        let d = P.decide(phone())
        XCTAssertTrue(d.tripLandmarks)
        let shown = MapDetailLayers.shown(d)
        XCTAssertTrue(shown.contains(MapDetailLayers.tripLandmarks))
        XCTAssertFalse(shown.contains(MapDetailLayers.landmarkRow), "первый ряд целиком — нет: школа, банк")
        XCTAssertTrue(MapDetailLayers.hidden(d).contains(MapDetailLayers.landmarkRow))
    }

    func testLandmarksStayOffWhereTheyAreNotWanted() {
        XCTAssertFalse(P.decide(phone(standing: true)).tripLandmarks, "стоя — первый ряд, ориентиры в нём")
        XCTAssertFalse(P.decide(phone(trip: false)).tripLandmarks, "вне поездки — карта как была")
        XCTAssertTrue(MapDetailLayers.hidden(.browse).contains(MapDetailLayers.tripLandmarks))
        var hot = phone()
        hot.hot = true
        XCTAssertFalse(P.decide(hot).tripLandmarks, "горячий телефон")
        var covered = phone()
        covered.covered = true
        XCTAssertFalse(P.decide(covered).tripLandmarks, "под тревогой о камере")
        var car = phone()
        car.surface = .car
        XCTAssertFalse(P.decide(car).tripLandmarks, "машина — свои ориентиры (landmarks)")
    }

    func testLandmarksLieUnderTheRouteLikeTheCarRow() {
        XCTAssertTrue(MapDetailLayers.liesUnderRoute(MapDetailLayers.tripLandmarks))
        XCTAssertTrue(MapDetailLayers.managed.contains(MapDetailLayers.tripLandmarks))
    }

    // MARK: - Стиль

    private let base = URL(string: "https://radarmap.uz/radarmap")!

    private func release() throws -> TileRelease {
        try JSONDecoder().decode(TileRelease.self, from: Data("""
        {"bucketZoom":10,"sets":{"mvt":{"buckets":{"708_382":"aa","low":"bb"},"ext":"mvt","path":"mvt","tiles":2},\
        "omt":{"buckets":{"708_382":"cc","low":"dd"},"ext":"pbf","path":"omt","tiles":2}},"version":2610071018}
        """.utf8))
    }

    private func layers(places: Bool, landmarks: Bool) throws -> [[String: Any]] {
        let json = try XCTUnwrap(EngineModernStyle.json(daylight: true, base: base, release: release(), houses: true,
                                                        places: places, landmarks: landmarks))
        let style = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
        return style["layers"] as? [[String: Any]] ?? []
    }

    private func ids(_ layers: [[String: Any]]) -> [String] { layers.compactMap { $0["id"] as? String } }

    func testPhoneStyleCarriesTheLandmarkCopyNextToTheFirstRow() throws {
        let all = try layers(places: true, landmarks: true)
        let names = ids(all)
        let row = try XCTUnwrap(names.firstIndex(of: MapDetailLayers.landmarkRow))
        let own = try XCTUnwrap(names.firstIndex(of: MapDetailLayers.tripLandmarks))
        XCTAssertEqual(own, row + 1, "копия — рядом с первым рядом")
        let layer = all[own]
        let layout = try XCTUnwrap(layer["layout"] as? [String: Any])
        XCTAssertEqual(layout["visibility"] as? String, "none", "видимость — решение, а не шаблон")
        let filter = String(describing: layer["filter"] ?? "")
        for kind in MapDetailLayers.landmarkClasses {
            XCTAssertTrue(filter.contains(kind), "фильтр ориентиров: \(kind)")
        }
        XCTAssertNotEqual(layout["icon-image"] as? String, PoiClassIcons.spriteToken, "значки набора, не спрайта")
        // Первый ряд остаётся рядом заведений, без фильтра ориентиров.
        let first = String(describing: all[row]["filter"] ?? "")
        XCTAssertFalse(first.contains("place_of_worship"))
    }

    func testOtherStylesHaveNoCopy() throws {
        XCTAssertFalse(ids(try layers(places: true, landmarks: false)).contains(MapDetailLayers.tripLandmarks))
        // Машина: ориентиры — сам первый ряд с фильтром, как до 16.12.
        let car = ids(try layers(places: false, landmarks: true))
        XCTAssertFalse(car.contains(MapDetailLayers.tripLandmarks))
        XCTAssertTrue(car.contains(MapDetailLayers.landmarkRow))
    }
}
