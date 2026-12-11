//
//  ManeuverClarityTests.swift
//  RadarMapTests
//
//  Развилка Навои → Беруни (снимки владельца 11.12): ветки расходятся на 10°,
//  полос нет, «держитесь правее» висело с 2 км. Здесь — что карточка
//  показывает издалека, какую ветку называет соседней и докуда тянется
//  стрелка врезки.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class ManeuverClarityTests: XCTestCase {

    // MARK: - «Прямо» издалека

    func testGentleManeuverFarAwayShowsStraightAhead() {
        let p = ManeuverPresentation.self
        XCTAssertEqual(p.stage(kind: .slightRight, isFork: true, distance: 2000, speedKmh: 50), .ahead)
        XCTAssertEqual(p.stage(kind: .slightRight, isFork: true, distance: 951, speedKmh: 14), .ahead)
        XCTAssertEqual(p.stage(kind: .slightRight, isFork: true, distance: 208, speedKmh: 0), .maneuver)
    }

    func testSharpTurnsAndUturnsShowAtOnce() {
        let p = ManeuverPresentation.self
        for kind: ManeuverKind in [.straight, .left, .right, .sharpLeft, .sharpRight, .uturn, .roundabout, .arrive] {
            XCTAssertEqual(p.stage(kind: kind, isFork: false, distance: 3000, speedKmh: 60), .maneuver, "\(kind)")
        }
    }

    func testFastRoadShowsGentleManeuverEarlier() {
        let p = ManeuverPresentation.self
        // 100 км/ч × 25 с ≈ 694 м: за 600 м съезд уже крупно.
        XCTAssertEqual(p.stage(kind: .slightRight, isFork: true, distance: 600, speedKmh: 100), .maneuver)
        XCTAssertEqual(p.stage(kind: .slightRight, isFork: true, distance: 600, speedKmh: 40), .ahead)
    }

    func testOnceShownTheManeuverStays() {
        // Скорость упала на подходе — порог сузился, но карточка не прыгает обратно в «Прямо».
        XCTAssertEqual(ManeuverPresentation.stage(kind: .slightRight, isFork: true, distance: 650, speedKmh: 20,
                                                  shownBefore: true), .maneuver)
    }

    func testNoticePhraseNamesTheCrossroads() {
        XCTAssertEqual(ManeuverPresentation.noticePhrase("Из любого ряда, кроме левого"),
                       "Перекрёсток прямо: из любого ряда, кроме левого")
        XCTAssertEqual(ManeuverPresentation.noticePhrase(nil), "Ряд для проезда прямо")
    }

    func testForkCardNamesTheStreetWithoutRepeatingTheSide() {
        let fork = RouteStep(distanceAlong: 500, text: "держитесь правее на улицу Беруни", icon: "arrow.up.right",
                             kind: .slightRight, shortText: "держитесь правее",
                             junction: JunctionInset.Facts(type: "fork", node: nil, roads: 4))
        XCTAssertEqual(ManeuverPresentation.cardText(fork), "На улицу Беруни")
        // Не развилка — фраза целиком.
        let turn = RouteStep(distanceAlong: 500, text: "поверните направо на улицу Беруни", icon: "arrow.turn.up.right",
                             kind: .right, shortText: "поверните направо")
        XCTAssertEqual(ManeuverPresentation.cardText(turn), "поверните направо на улицу Беруни")
    }

    // MARK: - Соседняя ветка

    private let node = CLLocationCoordinate2D(latitude: 41.322471, longitude: 69.23772)

    private func road(_ name: String, bearing: Double, from start: Double = 0, to end: Double = 200) -> RoadLine {
        let points = stride(from: start, through: end, by: 40).map {
            GeoMath.destination(from: node, bearing: bearing, distanceMeters: $0)
        }
        return RoadLine(points: points, name: name)
    }

    /// Курс подъезда 274, наш выход +1 (275), соседний −9 (265): как в ответе OSRM.
    private func other(roads: [RoadLine], approach: String = "Navoiy ko'chasi") -> ForkBranch.Other? {
        ForkBranch.other(node: node, course: 274, deviation: 1, rivals: [-9, 91],
                         approachName: approach, takenName: "Beruniy shoh ko'chasi", roads: roads)
    }

    func testOtherBranchIsTheRoadWeAreOn() {
        let roads = [road("Navoiy ko'chasi", bearing: 94, to: 200),       // позади — подъезд
                     road("Navoiy ko'chasi", bearing: 265),               // соседняя ветка
                     road("Beruniy shoh ko'chasi", bearing: 275)]
        let found = other(roads: roads)
        XCTAssertEqual(found?.name, "Navoiy ko'chasi")
        XCTAssertEqual(found?.side, .left)
        // Подпись врезки — на самой дальней доказавшей точке соседней ветки.
        let far = GeoMath.destination(from: node, bearing: 265, distanceMeters: 200)
        XCTAssertEqual(found?.latitude ?? 0, far.latitude, accuracy: 1e-6)
    }

    func testNoProofNoCaption() {
        // Улица подъезда есть только позади — что впереди слева, не знаем.
        XCTAssertNil(other(roads: [road("Navoiy ko'chasi", bearing: 94), road("Beruniy shoh ko'chasi", bearing: 275)]))
        // Сети нет вовсе.
        XCTAssertNil(other(roads: []))
        // Имя подъезда неизвестно.
        XCTAssertNil(other(roads: [road("Navoiy ko'chasi", bearing: 265)], approach: ""))
    }

    func testParallelRoadOffTheRayIsNoProof() {
        // Дублёр с тем же именем в 40 м левее луча соседней ветки — не она.
        let parallel = RoadLine(points: [60, 120, 180].map {
            let along = GeoMath.destination(from: node, bearing: 265, distanceMeters: $0)
            return GeoMath.destination(from: along, bearing: 175, distanceMeters: 40)
        }, name: "Navoiy ko'chasi")
        XCTAssertNil(other(roads: [parallel, road("Beruniy shoh ko'chasi", bearing: 275)]))
    }

    func testSameStreetAfterForkIsNotAContrast() {
        XCTAssertNil(ForkBranch.other(node: node, course: 274, deviation: 1, rivals: [-9],
                                      approachName: "Navoiy ko'chasi", takenName: "Navoiy ko'chasi",
                                      roads: [road("Navoiy ko'chasi", bearing: 265)]))
    }

    func testCaptionNamesStreetAndSide() {
        let caption = ForkBranch.caption(ForkBranch.Other(name: "Navoiy ko'chasi", side: .left), language: "ru")
        XCTAssertTrue(caption.hasSuffix("— левее"), caption)
        XCTAssertTrue(caption.contains("Навои"), caption)
    }

    // MARK: - Стрелка врезки

    func testNarrowForkArrowReachesTheSplit() throws {
        let ahead = try XCTUnwrap(JunctionInset.forkAhead(divergence: 10))
        // К концу стрелки ветки разошлись вбок на 28 м — разница видна.
        XCTAssertGreaterThanOrEqual(ahead * sin(10 * .pi / 180), AppConfig.junctionInsetForkSeparationMeters)
        XCTAssertLessThanOrEqual(ahead, AppConfig.junctionInsetForkAheadMaxMeters)
    }

    func testWideForkKeepsTheShortArrow() {
        XCTAssertNil(JunctionInset.forkAhead(divergence: 40))
        XCTAssertNil(JunctionInset.forkAhead(divergence: nil))
    }

    func testDivergenceIsTheClosestRival() {
        let node = ManeuverRule.Node(deviation: 1, rivals: [-9, 91])
        XCTAssertEqual(JunctionInset.divergence(node) ?? 0, 10, accuracy: 0.001)
    }
}
