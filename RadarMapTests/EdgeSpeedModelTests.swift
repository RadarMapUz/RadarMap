//
//  EdgeSpeedModelTests.swift
//  RadarMapTests
//
//  Одна модель времени (М1): скорость ребра v = (n·v_набл + k·v_опорн)/(n + k),
//  живое затухает exp(−возраст/10 мин), время — длина/v (гармоническое
//  среднее), пробка ищется по направленной паре узлов в 1e-5°.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class EdgeSpeedModelTests: XCTestCase {

    private let k = AppConfig.edgeReferenceWeight
    private let base = CLLocationCoordinate2D(latitude: 41.31120, longitude: 69.27950)
    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    private func north(_ meters: Double) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: base.latitude + meters / 111_320, longitude: base.longitude)
    }

    /// Маршрут на север по 100 м, граф 36 км/ч (10 с на ребро).
    private func route(edges count: Int, nodeSeconds: Double = 0) -> EdgeSpeedModel.Route {
        let points = (0...count).map { north(Double($0) * 100) }
        let lengths = (0..<count).map { i in
            GeoMath.fastDistance(points[i].latitude, points[i].longitude, points[i + 1].latitude, points[i + 1].longitude)
        }
        let durations = lengths.map { $0 / 10 }
        return EdgeSpeedModel.Route(points: points, distances: lengths, durations: durations,
                                    duration: durations.reduce(0, +) + nodeSeconds)!
    }

    private func live(on route: EdgeSpeedModel.Route, kmh: Double, age: TimeInterval = 0,
                      reversed: Bool = false) -> TrafficSnapshot {
        let edges = route.keys.indices.map { i in
            TrafficEdge(a: reversed ? route.points[i + 1] : route.points[i],
                        b: reversed ? route.points[i] : route.points[i + 1],
                        level: 3, kmh: kmh, modelKmh: 36)
        }
        return TrafficSnapshot(generated: now.addingTimeInterval(-age), edges: edges)
    }

    // MARK: - Формула

    func testNoLiveDataIsTheReference() {
        XCTAssertEqual(EdgeSpeedModel.speed(observed: nil, weight: 0, reference: 40), 40)
        XCTAssertEqual(EdgeSpeedModel.speed(observed: 10, weight: 0, reference: 40), 40)
    }

    func testFreshObservationAtHalfSpeedLandsBetween() {
        let n = EdgeSpeedModel.liveWeight(age: 0)
        XCTAssertEqual(n, AppConfig.edgeLiveWeight)
        let v = EdgeSpeedModel.speed(observed: 20, weight: n, reference: 40)
        XCTAssertEqual(v, (n * 20 + k * 40) / (n + k), accuracy: 1e-9)
        XCTAssertGreaterThan(v, 20)
        XCTAssertLessThan(v, 40)
    }

    func testOldObservationIsAlmostTheReference() {
        let n = EdgeSpeedModel.liveWeight(age: 40 * 60)
        XCTAssertEqual(n, AppConfig.edgeLiveWeight * exp(-4), accuracy: 1e-9)
        let v = EdgeSpeedModel.speed(observed: 20, weight: n, reference: 40)
        XCTAssertGreaterThan(v, 39.8, "40 мин — вес 0,04 против k = 5")
    }

    func testRouteTimeIsHarmonicNotArithmetic() {
        // Два ребра по 100 м: опорная 10 м/с (граф) — одно ребро в живой пробке.
        let r = route(edges: 2)
        let jam = TrafficSnapshot(generated: now, edges: [
            TrafficEdge(a: r.points[0], b: r.points[1], level: 3, kmh: 3.6, modelKmh: 36),
        ])
        let estimate = EdgeSpeedModel.estimate(r, departure: now, now: now,
                                               sources: .init(live: jam))
        let n = AppConfig.edgeLiveWeight
        let slow = EdgeSpeedModel.speed(observed: 1, weight: n, reference: 10)
        let expected = r.lengths[0] / slow + r.lengths[1] / 10
        XCTAssertEqual(estimate.seconds, expected, accuracy: 0.01)
        let arithmetic = (r.lengths[0] + r.lengths[1]) / ((slow + 10) / 2)
        XCTAssertGreaterThan(estimate.seconds, arithmetic, "по времени, а не по средней скорости")
    }

    // MARK: - Ключ ребра

    func testKeyIsDirected() {
        let a = north(0), b = north(100)
        XCTAssertNotEqual(EdgeSpeedModel.key(a, b), EdgeSpeedModel.key(b, a))
        let r = route(edges: 3)
        let backward = live(on: r, kmh: 5, reversed: true)
        XCTAssertNil(backward.index(of: r.keys[0]), "встречное ребро по ключу не наше")
        let forward = live(on: r, kmh: 5)
        XCTAssertEqual(forward.index(of: r.keys[1]), 1)
    }

    func testKeyRoundsLikeTheServer() {
        // Сервер: round(x, 5) по точному двоичному значению (Python).
        XCTAssertEqual(EdgeSpeedModel.grid(69.240135), 6_924_013, "69.240135 в двоичном чуть меньше половины")
        XCTAssertEqual(EdgeSpeedModel.grid(41.311235), 4_131_124, "41.311235 в двоичном чуть больше половины")
        XCTAssertEqual(EdgeSpeedModel.grid(41.311236), 4_131_124)
        XCTAssertEqual(EdgeSpeedModel.grid(41.311234), 4_131_123)
        XCTAssertEqual(EdgeSpeedModel.grid(41.31124), 4_131_124)
        // Точка геометрии OSRM (1e-6) и узел now.json (1e-5) — один ключ.
        let osrm = CLLocationCoordinate2D(latitude: 41.311236, longitude: 69.279504)
        let server = CLLocationCoordinate2D(latitude: 41.31124, longitude: 69.2795)
        XCTAssertEqual(EdgeSpeedModel.node(osrm), EdgeSpeedModel.node(server))
    }

    // MARK: - Маршрут

    func testWithoutSourcesTheModelIsTheGraph() {
        let r = route(edges: 10, nodeSeconds: 30)
        let estimate = EdgeSpeedModel.estimate(r, departure: now, now: now, sources: .init())
        XCTAssertEqual(estimate.seconds, r.totalGraph + 30, accuracy: 1e-6)
        XCTAssertEqual(estimate.pacedSeconds, estimate.seconds, accuracy: 1e-6)
        XCTAssertFalse(estimate.usedLive)
        XCTAssertFalse(estimate.usedReference)
    }

    func testLiveMatchesByKeyAndPaceSkipsTheLivePart() {
        let r = route(edges: 10)
        let estimate = EdgeSpeedModel.estimate(r, departure: now, now: now, sources: .init(live: live(on: r, kmh: 18)))
        XCTAssertEqual(estimate.liveByKey, 10)
        XCTAssertEqual(estimate.liveByPlace, 0)
        XCTAssertGreaterThan(estimate.seconds, r.totalGraph)
        XCTAssertLessThan(estimate.pacedSeconds, estimate.seconds, "темп — только на опорную долю")
        XCTAssertEqual(estimate.liveSeconds, estimate.seconds - r.totalGraph, accuracy: 1e-6)
    }

    func testOncomingJamDoesNotSlowUsEvenByPlace() {
        let r = route(edges: 10)
        let estimate = EdgeSpeedModel.estimate(r, departure: now, now: now,
                                               sources: .init(live: live(on: r, kmh: 5, reversed: true)))
        XCTAssertEqual(estimate.liveByKey + estimate.liveByPlace, 0)
        XCTAssertEqual(estimate.seconds, r.totalGraph, accuracy: 1e-6)
    }

    func testFreeLiveEdgeNeverBeatsTheGraph() {
        let r = route(edges: 5)
        let estimate = EdgeSpeedModel.estimate(r, departure: now, now: now, sources: .init(live: live(on: r, kmh: 90)))
        XCTAssertEqual(estimate.seconds, r.totalGraph, accuracy: 1e-6)
    }

    func testRemainderStartsInsideASegment() {
        let r = route(edges: 10, nodeSeconds: 20)
        let at = r.position(traveled: 250, lineLength: r.totalLength)
        XCTAssertEqual(at.index, 2)
        XCTAssertEqual(at.rest, 0.5, accuracy: 0.01)
        let estimate = EdgeSpeedModel.estimate(r, start: at.index, rest: at.rest, departure: now, now: now,
                                               sources: .init())
        XCTAssertEqual(estimate.seconds, (r.totalGraph + 20) * 0.75, accuracy: 0.5)
    }

    func testAnnotationsMustMatchTheGeometry() {
        let points = [north(0), north(100), north(200)]
        XCTAssertNil(EdgeSpeedModel.Route(points: points, distances: [100], durations: [10], duration: 10))
        XCTAssertNotNil(EdgeSpeedModel.Route(points: points, distances: [100, 100], durations: [10, 10], duration: 25))
    }
}
