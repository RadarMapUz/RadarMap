//
//  AlongRouteDetailTests.swift
//  RadarMapTests
//
//  Полоса номеров домов и заведений вдоль пути (AlongRouteDetail): дома у
//  своей дороги — внутри, соседний квартал, дальняя часть пути и пройденное —
//  снаружи; фильтр переписывается по шагу пути, а не на тике.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class AlongRouteDetailTests: XCTestCase {
    private let start = CLLocationCoordinate2D(latitude: 41.3111, longitude: 69.2797)

    private func at(_ bearing: Double, _ meters: Double,
                    from origin: CLLocationCoordinate2D? = nil) -> CLLocationCoordinate2D {
        GeoMath.destination(from: origin ?? start, bearing: bearing, distanceMeters: meters)
    }

    private func cumulative(_ line: [CLLocationCoordinate2D]) -> [Double] {
        var out = [0.0]
        for i in 1..<line.count {
            out.append(out[i - 1] + GeoMath.fastDistance(line[i - 1].latitude, line[i - 1].longitude,
                                                         line[i].latitude, line[i].longitude))
        }
        return out
    }

    private func inside(_ p: CLLocationCoordinate2D, _ ring: [CLLocationCoordinate2D]) -> Bool {
        var hit = false
        var j = ring.count - 1
        for i in ring.indices {
            let a = ring[i], b = ring[j]
            if (a.latitude > p.latitude) != (b.latitude > p.latitude),
               p.longitude < (b.longitude - a.longitude) * (p.latitude - a.latitude)
                   / (b.latitude - a.latitude) + a.longitude {
                hit.toggle()
            }
            j = i
        }
        return hit
    }

    /// Прямой маршрут на восток 2 км, машина прошла 500 м.
    func testCorridorKeepsHousesAlongTheRoadAhead() throws {
        let route = stride(from: 0.0, through: 2_000, by: 250).map { at(90, $0) }
        let ring = try XCTUnwrap(AlongRouteDetail.corridor(route: route, cumulative: cumulative(route),
                                                           from: 460, to: 1_200, halfWidth: 60))
        XCTAssertTrue(inside(at(0, 40, from: at(90, 700)), ring), "дом у дороги впереди")
        XCTAssertTrue(inside(at(180, 40, from: at(90, 1_100)), ring), "дом с другой стороны")
        XCTAssertFalse(inside(at(0, 150, from: at(90, 700)), ring), "соседний квартал")
        XCTAssertFalse(inside(at(90, 1_500), ring), "дальняя часть пути")
        XCTAssertFalse(inside(at(90, 300), ring), "пройденное")
    }

    /// На повороте полоса идёт за маршрутом, а не по прямой.
    func testCorridorFollowsTheTurn() throws {
        let corner = at(90, 500)
        let route = [start, corner, at(0, 500, from: corner)]
        let ring = try XCTUnwrap(AlongRouteDetail.corridor(route: route, cumulative: cumulative(route),
                                                           from: 300, to: 900, halfWidth: 60))
        XCTAssertTrue(inside(at(90, 40, from: at(0, 300, from: corner)), ring), "дом после поворота")
        XCTAssertFalse(inside(at(90, 300, from: corner), ring), "прямо за поворотом — не наш путь")
    }

    func testNoCorridorPastTheEnd() {
        let route = [start, at(90, 300)]
        XCTAssertNil(AlongRouteDetail.corridor(route: route, cumulative: cumulative(route),
                                               from: 400, to: 1_000, halfWidth: 60))
    }

    func testStraightCorridorWithoutRouteLooksAhead() {
        let ring = AlongRouteDetail.straight(origin: start, course: 0, ahead: 450, behind: 40, halfWidth: 60)
        XCTAssertTrue(inside(at(90, 30, from: at(0, 300)), ring))
        XCTAssertFalse(inside(at(0, 600), ring))
        XCTAssertFalse(inside(at(180, 200), ring))
    }

    func testRewriteByStepNotByTick() {
        let anchor = AlongRouteDetail.Anchor(route: nil, progress: 0, latitude: start.latitude,
                                             longitude: start.longitude, course: 90)
        var near = anchor
        let step = at(90, 30)
        near.latitude = step.latitude
        near.longitude = step.longitude
        XCTAssertFalse(AlongRouteDetail.needsRewrite(anchor, near))
        var far = anchor
        let further = at(90, AppConfig.alongRouteRewriteMeters + 10)
        far.latitude = further.latitude
        far.longitude = further.longitude
        XCTAssertTrue(AlongRouteDetail.needsRewrite(anchor, far))
        var turned = anchor
        turned.course = 90 + AppConfig.alongRouteRewriteDegrees + 5
        XCTAssertTrue(AlongRouteDetail.needsRewrite(anchor, turned))
        XCTAssertTrue(AlongRouteDetail.needsRewrite(nil, anchor))
        XCTAssertTrue(AlongRouteDetail.needsRewrite(anchor, nil))
        XCTAssertFalse(AlongRouteDetail.needsRewrite(nil, nil))
    }

    // MARK: - Скорость и цель

    /// Гаснут выше 65, возвращаются ниже 55: на 60 км/ч не мигают.
    func testLabelsFollowSpeedWithHysteresis() {
        XCTAssertTrue(AlongRouteDetail.labelsShown(speedKmh: 50, was: true))
        XCTAssertTrue(AlongRouteDetail.labelsShown(speedKmh: 60, was: true), "60 — ещё видны")
        XCTAssertFalse(AlongRouteDetail.labelsShown(speedKmh: 70, was: true))
        XCTAssertFalse(AlongRouteDetail.labelsShown(speedKmh: 60, was: false), "с трассы на 60 — ещё нет")
        XCTAssertTrue(AlongRouteDetail.labelsShown(speedKmh: 50, was: false))
        XCTAssertFalse(AlongRouteDetail.labelsShown(speedKmh: -1, was: false), "скорость неизвестна — как было")
        XCTAssertTrue(AlongRouteDetail.labelsShown(speedKmh: -1, was: true))
    }

    func testLastKilometre() {
        XCTAssertTrue(AlongRouteDetail.nearDestination(900))
        XCTAssertFalse(AlongRouteDetail.nearDestination(1_500))
        XCTAssertFalse(AlongRouteDetail.nearDestination(nil))
    }

    func testHouseNumberFromAddress() {
        XCTAssertEqual(AlongRouteDetail.houseNumber(inAddress: "улица Беруни, 30а"), "30а")
        XCTAssertEqual(AlongRouteDetail.houseNumber(inAddress: "Юнусабад, 4-квартал, 12/3"), "12/3")
        XCTAssertNil(AlongRouteDetail.houseNumber(inAddress: "Чорсу базар"))
        XCTAssertNil(AlongRouteDetail.houseNumber(inAddress: "Метро, Беруни"))
        XCTAssertNil(AlongRouteDetail.houseNumber(inAddress: "улица, 998909661110"), "телефон — не номер")
    }

    private func square(_ centre: CLLocationCoordinate2D, _ half: Double) -> [CLLocationCoordinate2D] {
        let n = at(0, half, from: centre), s = at(180, half, from: centre)
        let ne = at(90, half, from: n), nw = at(270, half, from: n)
        let se = at(90, half, from: s), sw = at(270, half, from: s)
        return [nw, ne, se, sw, nw]
    }

    /// Точка в доме — этот дом; на тротуаре у подъезда — ближайший; в поле — никакой.
    func testDestinationBuilding() {
        let home = square(start, 15)
        let neighbour = square(at(90, 60), 15)
        XCTAssertEqual(AlongRouteDetail.building(at: start, among: [neighbour, home], within: 35), 1)
        let porch = at(180, 25)
        XCTAssertEqual(AlongRouteDetail.building(at: porch, among: [neighbour, home], within: 35), 1)
        XCTAssertNil(AlongRouteDetail.building(at: at(180, 200), among: [neighbour, home], within: 35))
    }
}
