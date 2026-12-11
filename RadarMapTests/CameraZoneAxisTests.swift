//
//  CameraZoneAxisTests.swift
//  RadarMapTests
//
//  Пунктирная осевая зоны камеры без маршрута (10.12; заменила две кромки
//  09.12, CameraZoneEdgesTests). Выражения вычисляются тем же JSON, что
//  уходит в движок: смещение — ровно метры осевой на любом масштабе (на
//  нашей половине двусторонней дороги, на оси односторонней), толщина — в
//  меру линии экрана (машина толще), штрих — длиннее промежутка.
//

import XCTest
@testable import RadarMap

final class CameraZoneAxisTests: XCTestCase {

    /// Значение interpolate по зуму (linear или exponential с основанием).
    private func interpolate(_ expression: [Any], zoom: Double, o: Double) throws -> Double {
        let kind = try XCTUnwrap(expression[1] as? [Any])
        let base = (kind.first as? String) == "exponential" ? try XCTUnwrap(kind[1] as? Double ?? (kind[1] as? Int).map(Double.init)) : 1
        var stops: [(Double, Double)] = []
        for i in stride(from: 3, to: expression.count - 1, by: 2) {
            let z = try XCTUnwrap(expression[i] as? Double ?? (expression[i] as? Int).map(Double.init))
            let value: Double
            if let number = expression[i + 1] as? Double {
                value = number
            } else {
                let product = try XCTUnwrap(expression[i + 1] as? [Any])
                XCTAssertEqual(product.first as? String, "*")
                XCTAssertEqual((product[1] as? [Any])?.last as? String, "o")
                value = o * (try XCTUnwrap(product[2] as? Double))
            }
            stops.append((z, value))
        }
        guard zoom > stops[0].0 else { return stops[0].1 }
        for (a, b) in zip(stops, stops.dropFirst()) where zoom <= b.0 {
            let span = b.0 - a.0
            let t = base == 1 ? (zoom - a.0) / span : (pow(base, zoom - a.0) - 1) / (pow(base, span) - 1)
            return a.1 + (b.1 - a.1) * t
        }
        return stops[stops.count - 1].1
    }

    func testOffsetIsTheAxisMetresOnEveryZoom() throws {
        let latitude = 41.3
        let offsetMeters = 7.0   // четверть четырёхполосной дороги
        let o = offsetMeters / CameraZone.metersPerPointAtZoomZero(latitude: latitude)
        let expression = CameraZoneAxis.offsetExpression()
        for zoom in stride(from: 15.0, through: 20, by: 0.5) {
            let points = try interpolate(expression, zoom: zoom, o: o)
            let perPoint = CameraZone.metersPerPointAtZoomZero(latitude: latitude) / pow(2, zoom)
            XCTAssertEqual(points * perPoint, offsetMeters, accuracy: 0.01, "z\(zoom)")
        }
        XCTAssertEqual(try interpolate(expression, zoom: 17, o: 0), 0, "односторонняя — на оси")
    }

    func testWidthFollowsTheScreenRouteScale() throws {
        let phone = CameraZoneAxis.widthExpression(routeScale: 1)
        let car = CameraZoneAxis.widthExpression(routeScale: 1.4)
        for zoom in [15.0, 16.5, 17, 19, 20] {
            let a = try interpolate(phone, zoom: zoom, o: 0), b = try interpolate(car, zoom: zoom, o: 0)
            XCTAssertEqual(b, a * 1.4, accuracy: 1e-9, "z\(zoom)")
        }
        XCTAssertEqual(try interpolate(phone, zoom: 17, o: 0), AppConfig.cameraZoneAxisPoints.z17)
    }

    func testDashIsLongerThanItsGap() {
        XCTAssertEqual(CameraZoneAxis.dash.count, 2)
        XCTAssertGreaterThan(CameraZoneAxis.dash[0], CameraZoneAxis.dash[1])
    }
}
