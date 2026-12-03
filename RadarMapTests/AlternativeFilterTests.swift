//
//  AlternativeFilterTests.swift
//  RadarMapTests
//
//  Допуск вариантов маршрута (М3): почти двойник лучшего, слишком долгий,
//  крюк и разворот на отличающейся части не показываются; своя дорога
//  допускается мягче; проигравший по всем осям уходит из фронта, лучший
//  по времени остаётся всегда.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class AlternativeFilterTests: XCTestCase {

    private typealias Candidate = AlternativeFilter.Candidate

    private let origin = CLLocationCoordinate2D(latitude: 41.30, longitude: 69.20)
    private var lonMeters: Double { 111_320 * cos(origin.latitude * .pi / 180) }

    /// Ломаная по углам в метрах (восток, север), точки через 10 м.
    private func path(_ corners: [(Double, Double)]) -> [CLLocationCoordinate2D] {
        func coordinate(_ x: Double, _ y: Double) -> CLLocationCoordinate2D {
            CLLocationCoordinate2D(latitude: origin.latitude + y / 111_320, longitude: origin.longitude + x / lonMeters)
        }
        var points = [coordinate(corners[0].0, corners[0].1)]
        for i in 1..<corners.count {
            let (ax, ay) = corners[i - 1], (bx, by) = corners[i]
            let steps = max(1, Int((hypot(bx - ax, by - ay) / 10).rounded(.up)))
            for k in 1...steps {
                let t = Double(k) / Double(steps)
                points.append(coordinate(ax + (bx - ax) * t, ay + (by - ay) * t))
            }
        }
        return points
    }

    /// Прямая 10 км на восток.
    private var straight: [CLLocationCoordinate2D] { path([(0, 0), (10_000, 0)]) }
    /// Параллельная улица в 1,5 км к северу, общие только первый и последний километр.
    private var north: [CLLocationCoordinate2D] {
        path([(0, 0), (1000, 0), (1000, 1500), (9000, 1500), (9000, 0), (10_000, 0)])
    }
    private var south: [CLLocationCoordinate2D] {
        path([(0, 0), (1000, 0), (1000, -1500), (9000, -1500), (9000, 0), (10_000, 0)])
    }
    /// Объезд квартала в середине: общая с прямой часть ~89 %.
    private var twin: [CLLocationCoordinate2D] {
        path([(0, 0), (4500, 0), (4500, 100), (5500, 100), (5500, 0), (10_000, 0)])
    }

    private func best(_ seconds: TimeInterval = 1200) -> Candidate {
        Candidate(path: straight, travelTime: seconds, hardManeuvers: 3, cameras: 4)
    }

    func testNearTwinRefused() {
        let outcome = AlternativeFilter.filter([best(), Candidate(path: twin, travelTime: 1220, hardManeuvers: 1, cameras: 0)])
        XCTAssertEqual(outcome.kept, [0])
        guard case .overlap(let share, 0)? = outcome.refused[1] else { return XCTFail("\(outcome.refused)") }
        XCTAssertGreaterThan(share, 0.85)
    }

    func testDistinctAndTenPercentSlowerAdmitted() {
        let outcome = AlternativeFilter.filter([best(), Candidate(path: north, travelTime: 1320, hardManeuvers: 3, cameras: 2)])
        XCTAssertEqual(outcome.kept, [0, 1], "\(outcome.refused)")
    }

    func testFortyPercentSlowerRefused() {
        let outcome = AlternativeFilter.filter([best(), Candidate(path: north, travelTime: 1680, hardManeuvers: 0, cameras: 0)])
        XCTAssertEqual(outcome.kept, [0])
        XCTAssertEqual(outcome.refused[1], .slow(extra: 480))
    }

    func testLoopOnDivergingPieceRefused() {
        // Отличается от прямой почти целиком, но на одном куске 2,3 км — крюк туда-обратно через 300 м.
        let loop = path([(0, 0), (1000, 0), (1000, 1500), (6000, 1500), (6000, 0), (6500, 0),
                         (6500, 1000), (6800, 1000), (6800, 0), (10_000, 0)])
        let outcome = AlternativeFilter.filter([best(), Candidate(path: loop, travelTime: 1380, hardManeuvers: 1, cameras: 0)])
        XCTAssertEqual(outcome.kept, [0])
        guard case .detour(let ratio, _)? = outcome.refused[1] else { return XCTFail("\(outcome.refused)") }
        XCTAssertGreaterThan(ratio, AppConfig.routeAltDetourMaxRatio)
    }

    func testUturnOnDivergingPieceRefusedButNotOnSharedPart() {
        let refused = AlternativeFilter.filter([best(), Candidate(path: north, travelTime: 1320, hardManeuvers: 3,
                                                                  uturns: [5000], cameras: 2)])
        XCTAssertEqual(refused.refused[1], .uturn(at: 5000))
        let shared = AlternativeFilter.filter([best(), Candidate(path: north, travelTime: 1320, hardManeuvers: 3,
                                                                 uturns: [500], cameras: 2)])
        XCTAssertEqual(shared.kept, [0, 1])
    }

    func testPersonalThirtyPercentSlowerAdmitted() {
        // Своя дорога — даже почти двойник и с худшими осями: это выбор водителя.
        var mine = Candidate(path: twin, travelTime: 1560, hardManeuvers: 5, cameras: 9)
        mine.isPersonal = true
        XCTAssertEqual(AlternativeFilter.filter([best(), mine]).kept, [0, 1])
        var tooSlow = Candidate(path: twin, travelTime: 2400, hardManeuvers: 5, cameras: 9)
        tooSlow.isPersonal = true
        XCTAssertEqual(AlternativeFilter.filter([best(), tooSlow]).kept, [0])
    }

    func testDominatedRemovedFromFront() {
        let better = Candidate(path: north, travelTime: 1320, hardManeuvers: 2, cameras: 3)
        let worse = Candidate(path: south, travelTime: 1440, hardManeuvers: 4, cameras: 5)
        let outcome = AlternativeFilter.filter([worse, best(), better])
        XCTAssertEqual(outcome.kept, [1, 2])
        guard case .dominated? = outcome.refused[0] else { return XCTFail("\(outcome.refused)") }
    }

    func testFastestAlwaysKept() {
        let worst = Candidate(path: straight, travelTime: 1200, hardManeuvers: 9, cameras: 20)
        let outcome = AlternativeFilter.filter([Candidate(path: north, travelTime: 1250, hardManeuvers: 0, cameras: 0), worst])
        XCTAssertTrue(outcome.kept.contains(1))
    }

    func testFrontKeepsLabelReasons() {
        // «Проще» на 2 манёвра — фронт не трогает; на 1 — в допуске, но вариант только
        // медленнее — честная альтернатива, тоже остаётся.
        XCTAssertEqual(AlternativeFilter.filter([best(), Candidate(path: north, travelTime: 1300, hardManeuvers: 1, cameras: 4)]).kept,
                       [0, 1])
        XCTAssertEqual(AlternativeFilter.filter([best(), Candidate(path: north, travelTime: 1300, hardManeuvers: 2, cameras: 4)]).kept,
                       [0, 1])
        // Медленнее и с лишними камерами — проигрывает по двум осям, уходит.
        XCTAssertEqual(AlternativeFilter.filter([best(), Candidate(path: north, travelTime: 1300, hardManeuvers: 3, cameras: 6)]).kept,
                       [0])
        // Знакомый и «без ваших превышений» — свои оси.
        var familiar = Candidate(path: north, travelTime: 1300, hardManeuvers: 3, cameras: 4)
        familiar.familiarShare = 0.8
        XCTAssertEqual(AlternativeFilter.filter([best(), familiar]).kept, [0, 1])
        var clean = Candidate(path: north, travelTime: 1300, hardManeuvers: 3, cameras: 4)
        var fastest = best()
        fastest.overspeedCameras = 2
        clean.overspeedCameras = 0
        XCTAssertEqual(AlternativeFilter.filter([fastest, clean]).kept, [0, 1])
        // Сложность неизвестна — превосходство не доказано.
        XCTAssertEqual(AlternativeFilter.filter([best(), Candidate(path: north, travelTime: 1300, hardManeuvers: nil, cameras: 4)]).kept,
                       [0, 1])
    }

    func testBeatsIsNeverMutual() {
        let a = Candidate(path: straight, travelTime: 1200, hardManeuvers: 2, cameras: 3)
        let b = Candidate(path: north, travelTime: 1250, hardManeuvers: 1, cameras: 3)
        XCTAssertFalse(AlternativeFilter.beats(a, b) && AlternativeFilter.beats(b, a))
    }
}
