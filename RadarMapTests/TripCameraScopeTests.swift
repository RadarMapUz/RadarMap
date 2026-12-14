//
//  TripCameraScopeTests.swift
//  RadarMapTests
//

import CoreLocation
import XCTest
@testable import RadarMap

final class TripCameraScopeTests: XCTestCase {
    private let me = CLLocationCoordinate2D(latitude: 41.3111, longitude: 69.2797)

    private func camera(_ id: Int, bearing: Double, meters: Double) -> Camera {
        let point = GeoMath.destination(from: me, bearing: bearing, distanceMeters: meters)
        return Camera(id: id, region: "", city: "", location: "", lat: point.latitude, lon: point.longitude,
                      type: AddPointKind.speedCamera.cameraType.sourceString, violations: [], needsReview: nil)
    }

    func testWithoutRouteKeepsAroundAndAhead() {
        let scope = TripCameraScope(origin: me, course: 90, routeActive: false)
        let near = camera(1, bearing: 200, meters: 800)
        let ahead = camera(2, bearing: 91, meters: 2_500)
        let behind = camera(3, bearing: 270, meters: 2_500)
        let aside = camera(4, bearing: 120, meters: 2_500)
        let far = camera(5, bearing: 90, meters: 8_000)
        XCTAssertEqual(scope.visible([near, ahead, behind, aside, far], keep: []).map(\.id), [1, 2])
    }

    func testWithRouteOnlyPathAndClose() {
        let scope = TripCameraScope(origin: me, course: 90, routeActive: true)
        let onRoute = camera(1, bearing: 10, meters: 5_000)
        let close = camera(2, bearing: 200, meters: 250)
        let aheadOffRoute = camera(3, bearing: 90, meters: 1_500)
        XCTAssertEqual(scope.visible([onRoute, close, aheadOffRoute], keep: [1]).map(\.id), [1, 2])
    }

    func testUnknownCourseKeepsOnlyTheRadius() {
        let scope = TripCameraScope(origin: me, course: -1, routeActive: false)
        XCTAssertNil(scope.course)
        XCTAssertEqual(scope.visible([camera(1, bearing: 90, meters: 900), camera(2, bearing: 90, meters: 2_000)],
                                     keep: []).map(\.id), [1])
    }

    func testAlertAndPathCamerasAreNeverHidden() {
        let scope = TripCameraScope(origin: me, course: 0, routeActive: true)
        let alert = camera(7, bearing: 180, meters: 9_000)
        XCTAssertEqual(scope.visible([alert], keep: [7]).map(\.id), [7])
    }

    func testSmallMovesDoNotChangeTheScope() {
        let a = TripCameraScope(origin: me, course: 88, routeActive: false)
        let moved = GeoMath.destination(from: me, bearing: 0, distanceMeters: 20)
        let b = TripCameraScope(origin: moved, course: 92, routeActive: false)
        XCTAssertEqual(a, b)
    }

    /// Маршрут построен — только его камеры и `keep` (тревога, путь), без
    /// круга вокруг машины и где бы ни стояла машина (владелец, 14.12).
    func testRouteShowsOnlyItsCamerasAndKeep() {
        let scope = TripCameraScope(origin: me, course: 90, routeActive: true)
        let onRoute = camera(1, bearing: 90, meters: 3_000)
        let nearOffRoute = camera(2, bearing: 200, meters: 100)
        let alert = camera(3, bearing: 0, meters: 400)
        let drawn = TripCameraScope.drawn([onRoute, nearOffRoute, alert], route: [1], scope: scope, keep: [3])
        XCTAssertEqual(drawn.map(\.id), [1, 3])
    }

    /// Нет маршрута — решает прежнее правило поездки, вне поездки — все.
    func testWithoutRouteFallsBackToScope() {
        let scope = TripCameraScope(origin: me, course: 90, routeActive: false)
        let near = camera(1, bearing: 200, meters: 800)
        let far = camera(2, bearing: 90, meters: 8_000)
        XCTAssertEqual(TripCameraScope.drawn([near, far], route: nil, scope: scope, keep: []).map(\.id), [1])
        XCTAssertEqual(TripCameraScope.drawn([near, far], route: nil, scope: nil, keep: []).map(\.id), [1, 2])
    }
}
