//
//  RouteProofTests.swift
//  RadarMapTests
//
//  Маршрут как доказательство «камера не наша» (поездка 19.12): камера прямо
//  по курсу за нашим поворотом молчит, проскочили поворот — снова говорит.
//

import CoreLocation
import MapKit
import XCTest
@testable import RadarMap

final class RouteProofTests: XCTestCase {

    private let me = CLLocationCoordinate2D(latitude: 41.3110, longitude: 69.2790)

    /// Маршрут: 100 м позади нас, 200 м на север, затем 1000 м на восток.
    private var line: [CLLocationCoordinate2D] {
        let start = GeoMath.destination(from: me, bearing: 180, distanceMeters: 100)
        let turn = GeoMath.destination(from: me, bearing: 0, distanceMeters: 200)
        let end = GeoMath.destination(from: turn, bearing: 90, distanceMeters: 1000)
        return [start, me, turn, end]
    }

    private func proof(car: CLLocationCoordinate2D? = nil, progress: Double = 100,
                       accuracy: Double = 5) -> RouteProof? {
        let points = line.map(MKMapPoint.init)
        var cumulative = [0.0]
        for index in 1..<points.count {
            cumulative.append(cumulative[index - 1] + points[index - 1].distance(to: points[index]))
        }
        return RouteProof.make(points: points, cumulative: cumulative, progress: progress,
                               car: car ?? me, accuracy: accuracy)
    }

    private func situation(speed: Double = 60, at point: CLLocationCoordinate2D? = nil) -> LocationGates.Situation {
        LocationGates.Situation(coordinate: point ?? me, course: 0, speedKmh: speed,
                                horizontalAccuracy: 5, context: .city)
    }

    private func camera(north: Double, east: Double = 0, type: String = "Стационар радар",
                        needsReview: Bool? = false) -> Camera {
        var at = GeoMath.destination(from: me, bearing: 0, distanceMeters: north)
        at = GeoMath.destination(from: at, bearing: 90, distanceMeters: east)
        return Camera(id: 7, region: "Т", city: "", location: "к", lat: at.latitude, lon: at.longitude,
                      type: type, violations: [], needsReview: needsReview, axis: nil, dir: nil,
                      lanes: 2, cls: "primary", road: nil, split: nil, twin: nil)
    }

    /// Камера прямо по курсу за нашим правым поворотом: коридор назвал бы её
    /// нашей, маршрут доказывает, что мы до неё не доедем.
    func testCameraPastOurTurnIsNotOurs() throws {
        let straight = camera(north: 450)
        XCTAssertEqual(LocationGates.verdict(straight, in: situation(), isOnRoute: false), .ours,
                       "без маршрута — коридор, как прежде")
        let proof = try XCTUnwrap(proof())
        XCTAssertEqual(LocationGates.verdict(straight, in: situation(), isOnRoute: false, routeProof: proof),
                       .provenOffRoute)
        XCTAssertEqual(LocationGates.Verdict.provenOffRoute.provenNotOurs, true)
    }

    /// Проскочили поворот: фикс в 60 м за ним — мы не на линии, доказательства
    /// нет, и камера снова судится коридором.
    func testMissedTurnRestoresTheCamera() {
        let past = GeoMath.destination(from: me, bearing: 0, distanceMeters: 260)
        XCTAssertNil(proof(car: past, progress: 300))
        let straight = camera(north: 450)
        XCTAssertEqual(LocationGates.verdict(straight, in: situation(at: past), isOnRoute: false,
                                             routeProof: proof(car: past, progress: 300)), .ours)
    }

    /// Стоя гейты молчат, и ближайшей становилась камера соседней улицы.
    func testStandingStillSkipsAStreetAside() throws {
        let aside = camera(north: 0, east: -390)
        let proof = try XCTUnwrap(proof())
        XCTAssertEqual(LocationGates.verdict(aside, in: situation(speed: 0), isOnRoute: false), .unfiltered)
        XCTAssertEqual(LocationGates.verdict(aside, in: situation(speed: 0), isOnRoute: false,
                                             routeProof: proof), .provenOffRoute)
    }

    /// Чего маршрут не глушит: камеру маршрута, обратную сторону дороги,
    /// внезапную точку и камеру с непроверенной позицией.
    func testWhatTheRouteNeverMutes() throws {
        let proof = try XCTUnwrap(proof())
        let onRoute = camera(north: 450)
        XCTAssertEqual(LocationGates.verdict(onRoute, in: situation(), isOnRoute: true, routeProof: proof), .ours)
        XCTAssertFalse(proof.excludes(camera(north: 120, east: 60)), "60 м — обратная проезжая часть")
        XCTAssertFalse(proof.excludes(camera(north: 450, type: "Тренога")))
        XCTAssertFalse(proof.excludes(camera(north: 450, needsReview: true)))
        XCTAssertTrue(proof.excludes(camera(north: 450)))
    }

    /// Плохой фикс ничего не доказывает.
    func testPoorFixProvesNothing() {
        XCTAssertNil(proof(accuracy: 40))
        XCTAssertNil(proof(accuracy: -1))
        XCTAssertNotNil(proof(accuracy: 10))
    }

    /// Линия доказательства — впереди: давно пройденная часть маршрута её не
    /// продлевает.
    func testOnlyTheLineAheadCounts() throws {
        let points = line.map(MKMapPoint.init)
        var cumulative = [0.0]
        for index in 1..<points.count {
            cumulative.append(cumulative[index - 1] + points[index - 1].distance(to: points[index]))
        }
        let end = line[3]
        let proof = try XCTUnwrap(RouteProof.make(points: points, cumulative: cumulative,
                                                  progress: cumulative[3] - 50,
                                                  car: GeoMath.destination(from: end, bearing: 270, distanceMeters: 50),
                                                  accuracy: 5))
        XCTAssertTrue(proof.excludes(camera(north: -100)), "начало маршрута позади — не наша линия")
    }
}
