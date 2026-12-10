//
//  RouteHeadingTests.swift
//  RadarMapTests
//
//  Поворот карты без курса — по маршруту впереди (поездка 10.12: старт стоя,
//  карта севером вверх при маршруте на восток).
//

import CoreLocation
import MapKit
import XCTest
@testable import RadarMap

final class RouteHeadingTests: XCTestCase {

    private let origin = CLLocationCoordinate2D(latitude: 41.3111, longitude: 69.2797)

    /// Точка в `east`/`north` метрах от начала.
    private func point(east: Double, north: Double) -> MKMapPoint {
        let k = cos(origin.latitude * .pi / 180) * 111_320
        return MKMapPoint(CLLocationCoordinate2D(latitude: origin.latitude + north / 111_320,
                                                 longitude: origin.longitude + east / k))
    }

    private func line(_ points: [MKMapPoint]) -> (points: [MKMapPoint], cumulative: [Double]) {
        (points, RouteService.cumulative(of: points))
    }

    func testStraightRouteGivesItsDirection() {
        let route = line([point(east: 0, north: 0), point(east: 300, north: 0)])
        let bearing = RouteHeading.bearing(points: route.points, cumulative: route.cumulative, along: 50)
        XCTAssertEqual(bearing ?? -1, 90, accuracy: 1, "маршрут на восток — карта на восток, а не на север")
    }

    /// Смотрим на 20 м вперёд: у самого излома направление уже между
    /// отрезками, дальше от него — по своему отрезку.
    func testLooksAheadPastTheCarNotAtItsSegment() {
        let route = line([point(east: 0, north: 0), point(east: 100, north: 0), point(east: 100, north: 100)])
        let early = RouteHeading.bearing(points: route.points, cumulative: route.cumulative, along: 20)
        XCTAssertEqual(early ?? -1, 90, accuracy: 1)
        let atBend = RouteHeading.bearing(points: route.points, cumulative: route.cumulative, along: 90)
        XCTAssertEqual(atBend ?? -1, 45, accuracy: 3, "10 м до излома и 10 м после")
        let after = RouteHeading.bearing(points: route.points, cumulative: route.cumulative, along: 130)
        XCTAssertEqual(after ?? -1, 0, accuracy: 1)
    }

    func testNoLineOrItsEndGivesNothing() {
        XCTAssertNil(RouteHeading.bearing(points: [], cumulative: [], along: 0))
        let route = line([point(east: 0, north: 0), point(east: 100, north: 0)])
        XCTAssertNil(RouteHeading.bearing(points: route.points, cumulative: route.cumulative, along: 100),
                     "маршрут кончился — поворот не выдумываем")
        XCTAssertNil(RouteHeading.bearing(points: route.points, cumulative: [0], along: 0), "разные длины массивов")
    }

    /// Ревью 10.12: машина съехала с линии — направление маршрута не про
    /// нашу дорогу; рядом с линией — как прежде.
    func testCarFarFromTheLineGivesNothing() {
        let route = line([point(east: 0, north: 0), point(east: 300, north: 0)])
        let near = point(east: 50, north: 10).coordinate
        let far = point(east: 50, north: AppConfig.routeHeadingMaxOffsetMeters + 20).coordinate
        XCTAssertEqual(RouteHeading.bearing(points: route.points, cumulative: route.cumulative, along: 50,
                                            car: near) ?? -1, 90, accuracy: 1)
        XCTAssertNil(RouteHeading.bearing(points: route.points, cumulative: route.cumulative, along: 50, car: far))
    }

    /// Разворот в окне (отрезки расходятся круче 120°, шпилька из двух прямых
    /// углов — тоже) — направления нет: середина между
    /// «туда» и «обратно» повернула бы карту поперёк дороги.
    func testUTurnInTheWindowGivesNothing() {
        let uTurn = line([point(east: 0, north: 0), point(east: 100, north: 0), point(east: 100, north: 4),
                          point(east: 0, north: 4)])
        XCTAssertNil(RouteHeading.bearing(points: uTurn.points, cumulative: uTurn.cumulative, along: 92))
        XCTAssertEqual(RouteHeading.bearing(points: uTurn.points, cumulative: uTurn.cumulative, along: 40) ?? -1,
                       90, accuracy: 1, "до разворота — как обычно")
        // Прямой угол (90°) — ещё поворот, а не разворот.
        let corner = line([point(east: 0, north: 0), point(east: 100, north: 0), point(east: 100, north: 100)])
        XCTAssertNotNil(RouteHeading.bearing(points: corner.points, cumulative: corner.cumulative, along: 90))
    }

    /// Живой курс главнее маршрута; без обоих — −1 (движок держит последний поворот).
    func testLiveCourseWinsAndUnknownStaysUnknown() {
        XCTAssertEqual(RouteHeading.course(live: 200, route: 90), 200)
        XCTAssertEqual(RouteHeading.course(live: 0, route: 90), 0, "север — тоже курс")
        XCTAssertEqual(RouteHeading.course(live: -1, route: 90), 90)
        XCTAssertEqual(RouteHeading.course(live: -1, route: nil), -1)
        XCTAssertEqual(RouteHeading.course(live: .nan, route: 45), 45)
    }
}
