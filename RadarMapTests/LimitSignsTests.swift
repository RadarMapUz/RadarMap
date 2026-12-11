//
//  LimitSignsTests.swift
//  RadarMapTests
//
//  Знаки «60» на карте: смена по продолжению дороги в обе стороны, въезд,
//  повторы по общей сетке, один знак на разделённой дороге — правый по ходу,
//  в поездке — только путь впереди и подтверждённая смена.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class LimitSignsTests: XCTestCase {

    private let origin = CLLocationCoordinate2D(latitude: 41.3, longitude: 69.24)

    /// Точка в метрах к востоку (x) и северу (y) от начала.
    private func at(_ x: Double, _ y: Double, from base: CLLocationCoordinate2D? = nil) -> CLLocationCoordinate2D {
        let o = base ?? origin
        return CLLocationCoordinate2D(latitude: o.latitude + y / 111_320,
                                      longitude: o.longitude + x / (111_320 * cos(o.latitude * .pi / 180)))
    }

    private func road(_ limit: Int, _ points: [(Double, Double)], cls: RoadClass = .primary,
                      from base: CLLocationCoordinate2D? = nil) -> LimitSigns.Road {
        LimitSigns.Road(limit: limit, cls: cls, points: points.map { at($0.0, $0.1, from: base) })
    }

    private func box(around base: CLLocationCoordinate2D? = nil, meters: Double = 3_000) -> LimitSigns.Box {
        let o = base ?? origin
        let dLat = meters / 111_320, dLon = meters / (111_320 * cos(o.latitude * .pi / 180))
        return LimitSigns.Box(minLatitude: o.latitude - dLat, maxLatitude: o.latitude + dLat,
                              minLongitude: o.longitude - dLon, maxLongitude: o.longitude + dLon)
    }

    private func marks(_ signs: [LimitSigns.Sign]) -> [LimitSigns.Sign] {
        signs.filter { $0.kind != .reminder }
    }

    private func changes(_ signs: [LimitSigns.Sign]) -> [LimitSigns.Sign] {
        signs.filter { $0.kind == .change }
    }

    private func northward(_ sign: LimitSigns.Sign) -> Bool { GeoMath.angleDifference(sign.facing, 0) < 10 }
    private func southward(_ sign: LimitSigns.Sign) -> Bool { GeoMath.angleDifference(sign.facing, 180) < 10 }

    private func distance(_ sign: LimitSigns.Sign, _ point: CLLocationCoordinate2D) -> Double {
        GeoMath.fastDistance(sign.axisLatitude, sign.axisLongitude, point.latitude, point.longitude)
    }

    // MARK: - Обзор

    func testChangeAlongRoadSignsBothDirections() throws {
        let roads = [road(60, [(0, 0), (0, 500)]), road(40, [(0, 500), (0, 1_000)])]
        let signs = changes(LimitSigns.inView(roads, box: box(), focus: origin))
        XCTAssertEqual(signs.count, 2)
        let into40 = try XCTUnwrap(signs.first(where: northward))
        XCTAssertEqual(into40.limit, 40, "едущий на север въезжает в сороковую зону")
        XCTAssertEqual(into40.kind, .change)
        XCTAssertEqual(distance(into40, at(0, 500)), AppConfig.limitSignInsetMeters, accuracy: 1, "за узлом, а не в нём")
        XCTAssertGreaterThan(into40.longitude, into40.axisLongitude, "справа по ходу — к востоку")
        let into60 = try XCTUnwrap(signs.first(where: southward))
        XCTAssertEqual(into60.limit, 60, "обратно — шестидесятая")
        XCTAssertLessThan(into60.longitude, into60.axisLongitude, "справа по ходу на юг — к западу")
    }

    func testSplitWithSameLimitIsNoSign() {
        let roads = [road(60, [(0, 0), (0, 500)]), road(60, [(0, 500), (5, 1_000)])]
        XCTAssertFalse(marks(LimitSigns.inView(roads, box: box(), focus: origin)).contains {
            distance($0, at(0, 500)) < 50
        }, "дорога разрезана в данных, лимит тот же — знака нет")
    }

    func testTurnOntoOtherLimitIsEntryNotChange() {
        // Перпендикулярная улица: это не продолжение дороги.
        let roads = [road(60, [(0, 0), (0, 500)]), road(40, [(0, 500), (500, 500)], cls: .residential)]
        let signs = marks(LimitSigns.inView(roads, box: box(), focus: origin))
        XCTAssertFalse(signs.contains { $0.kind == .change })
        XCTAssertTrue(signs.contains { $0.limit == 40 && $0.kind == .entry
            && GeoMath.angleDifference($0.facing, 90) < 10 }, "после поворота на улицу — её лимит")
    }

    func testSideStreetOfSameLimitIsNoEntry() {
        let roads = [road(40, [(0, 0), (0, 500)]), road(40, [(0, 500), (0, 1_000)]),
                     road(40, [(0, 500), (400, 500)], cls: .residential)]
        XCTAssertFalse(marks(LimitSigns.inView(roads, box: box(), focus: origin)).contains {
            GeoMath.angleDifference($0.facing, 90) < 10
        }, "с сороковой на сороковую знак не нужен")
    }

    func testShortStubHasNoEntrySign() {
        let roads = [road(60, [(0, 0), (0, 500)]), road(30, [(0, 500), (80, 500)], cls: .service)]
        XCTAssertFalse(marks(LimitSigns.inView(roads, box: box(), focus: origin)).contains { $0.limit == 30 },
                       "съезд в 80 м знаком не метим")
    }

    func testDividedRoadKeepsOneSignPerDirectionOnTheRight() throws {
        // Две проезжие части в 20 м, смена 60 → 40 на обеих.
        let roads = [road(60, [(10, 0), (10, 500)]), road(40, [(10, 500), (10, 1_000)]),
                     road(60, [(-10, 0), (-10, 500)]), road(40, [(-10, 500), (-10, 1_000)])]
        let signs = changes(LimitSigns.inView(roads, box: box(), focus: origin))
        XCTAssertEqual(signs.filter(northward).count, 1, "рядом два одинаковых знака — один")
        XCTAssertEqual(signs.filter(southward).count, 1)
        let north = try XCTUnwrap(signs.first(where: northward))
        XCTAssertEqual(north.limit, 40)
        XCTAssertGreaterThan(north.axisLongitude, origin.longitude, "на север едут по восточной части — она правая")
        let south = try XCTUnwrap(signs.first(where: southward))
        XCTAssertEqual(south.limit, 60)
        XCTAssertLessThan(south.axisLongitude, origin.longitude)
    }

    func testDividedRoadWithOffsetChangeNodesNeverSignsTheMedian() {
        // Узлы смены на проезжих частях в 60 м друг от друга: слияние не сработает,
        // а знак встречной части стоял бы между ними.
        let roads = [road(60, [(10, -1_000), (10, 560)]), road(40, [(10, 560), (10, 2_000)]),
                     road(60, [(-10, -1_000), (-10, 500)]), road(40, [(-10, 500), (-10, 2_000)])]
        let signs = LimitSigns.inView(roads, box: box(), focus: origin, maxCount: 100)
        XCTAssertEqual(changes(signs).filter(northward).count, 1)
        XCTAssertEqual(changes(signs).filter(southward).count, 1)
        for sign in signs where northward(sign) {
            XCTAssertGreaterThan(sign.axisLongitude, origin.longitude, "на север — только восточная часть")
        }
        for sign in signs where southward(sign) {
            XCTAssertLessThan(sign.axisLongitude, origin.longitude, "на юг — только западная часть")
        }
    }

    func testServiceRoadOnTheRightDoesNotSilenceTheAvenue() {
        // Дублёр в 20 м справа от проспекта — не встречная проезжая часть.
        let roads = [road(60, [(0, 0), (0, 500)]), road(40, [(0, 500), (0, 1_000)]),
                     road(40, [(20, -200), (20, 1_200)], cls: .service)]
        XCTAssertTrue(changes(LimitSigns.inView(roads, box: box(), focus: origin)).contains {
            $0.limit == 40 && northward($0) && abs($0.axisLongitude - origin.longitude) < 1e-9
        })
    }

    func testRemindersAreSpacedAndDoNotMoveWithTheView() {
        let long = [road(90, [(0, -4_000), (0, 4_000)], cls: .trunk)]
        let first = LimitSigns.inView(long, box: box(around: at(0, -500)), focus: origin, maxCount: 100)
        let second = LimitSigns.inView(long, box: box(around: at(0, 700)), focus: at(0, 700), maxCount: 100)
        let north = first.filter { $0.kind == .reminder && northward($0) }.map(\.axisLatitude).sorted()
        XCTAssertGreaterThanOrEqual(north.count, 3)
        for (a, b) in zip(north, north.dropFirst()) {
            let gap = (b - a) * 111_320
            XCTAssertGreaterThanOrEqual(gap, AppConfig.limitSignRepeatMeters - 1)
            XCTAssertLessThanOrEqual(gap, AppConfig.limitSignRepeatMeters * 1.5)
        }
        let again = Set(second.filter { $0.kind == .reminder && northward($0) }.map(\.axisLatitude))
        let overlap = north.filter { $0 > at(0, -2_300).latitude && $0 < at(0, 2_500).latitude }
        XCTAssertFalse(overlap.isEmpty)
        for latitude in overlap {
            XCTAssertTrue(again.contains(latitude), "повтор на том же месте при другой области экрана")
        }
    }

    func testReminderStaysClearOfChange() {
        // Узел смены — в 100 м за линией сетки: повтор у линии был бы рядом со знаком смены.
        let step = AppConfig.limitSignRepeatMeters / 111_320
        let grid = CLLocationCoordinate2D(latitude: (origin.latitude / step).rounded(.up) * step,
                                          longitude: origin.longitude)
        let roads = [road(60, [(0, -900), (0, 100)], from: grid), road(40, [(0, 100), (0, 1_100)], from: grid)]
        let signs = LimitSigns.inView(roads, box: box(around: grid), focus: grid, maxCount: 100)
        for reminder in signs where reminder.kind == .reminder {
            for mark in signs where mark.kind != .reminder
                && GeoMath.angleDifference(mark.facing, reminder.facing) < 60 {
                XCTAssertGreaterThanOrEqual(
                    GeoMath.fastDistance(reminder.axisLatitude, reminder.axisLongitude,
                                         mark.axisLatitude, mark.axisLongitude),
                    AppConfig.limitSignRepeatClearMeters - 1)
            }
        }
        XCTAssertFalse(signs.contains { $0.kind == .reminder && abs($0.axisLatitude - grid.latitude) < 1e-7 })
    }

    func testFootwayLimitIsNotForDrivers() {
        let roads = [road(20, [(0, 0), (0, 2_000)], cls: .pedestrian)]
        XCTAssertTrue(LimitSigns.inView(roads, box: box(), focus: origin).isEmpty)
    }

    func testCapKeepsChangesBeforeReminders() {
        var roads: [LimitSigns.Road] = []
        for column in 0 ..< 12 {
            let x = Double(column) * 150
            roads.append(road(60, [(x, -2_500), (x, 0)]))
            roads.append(road(40, [(x, 0), (x, 2_500)]))
        }
        let signs = LimitSigns.inView(roads, box: box(), focus: origin, maxCount: 10)
        XCTAssertEqual(signs.count, 10)
        XCTAssertTrue(signs.allSatisfy { $0.kind == .change }, "потолок — сначала смены")
    }

    func testOnlySignsInsideTheBox() {
        let roads = [road(60, [(0, 5_000), (0, 5_500)]), road(40, [(0, 5_500), (0, 6_000)])]
        XCTAssertTrue(LimitSigns.inView(roads, box: box(meters: 1_000), focus: origin).isEmpty)
    }

    func testGridVertexOnLineCountsOnce() {
        let step = AppConfig.limitSignRepeatMeters / 111_320
        let line = (origin.latitude / step).rounded(.up) * step
        let points = [CLLocationCoordinate2D(latitude: line - step / 3, longitude: origin.longitude),
                      CLLocationCoordinate2D(latitude: line, longitude: origin.longitude),
                      CLLocationCoordinate2D(latitude: line + step / 3, longitude: origin.longitude)]
        XCTAssertEqual(LimitSigns.gridCrossings(points).count, 1)
        XCTAssertEqual(LimitSigns.gridCrossings(points.reversed()).count, 1)
    }

    // MARK: - Поездка

    private func samples(_ limits: [Int?], cls: RoadClass = .primary) -> [LimitSigns.Sample] {
        limits.enumerated().map { index, limit in
            LimitSigns.Sample(coordinate: at(0, Double(index) * AppConfig.limitSignProbeStepMeters),
                              bearing: 0, limit: limit, cls: cls)
        }
    }

    func testAheadSignsConfirmedChangeFacingUs() throws {
        let signs = LimitSigns.ahead(samples(Array(repeating: 60, count: 10) + Array(repeating: 40, count: 10)))
        let change = try XCTUnwrap(signs.first { $0.kind != .reminder })
        XCTAssertEqual(change.limit, 40)
        XCTAssertEqual(change.kind, .change)
        XCTAssertEqual(change.axisLatitude, at(0, 200).latitude, accuracy: 1e-9)
        XCTAssertGreaterThan(change.longitude, change.axisLongitude, "справа по ходу")
        XCTAssertTrue(signs.allSatisfy { GeoMath.angleDifference($0.facing, 0) < 1 }, "только наше направление")
    }

    func testAheadIgnoresSingleProbeAndCurrentLimit() {
        XCTAssertTrue(marks(LimitSigns.ahead(samples([60, 60, 40, 60, 60, 60]))).isEmpty, "одна проба — съезд")
        XCTAssertTrue(marks(LimitSigns.ahead(samples(Array(repeating: 60, count: 30)))).isEmpty,
                      "текущий лимит — у скорости, не на карте")
        XCTAssertTrue(marks(LimitSigns.ahead(samples([nil, 60, 60, 60]))).isEmpty,
                      "пустая первая проба на перекрёстке — не въезд")
        XCTAssertTrue(marks(LimitSigns.ahead(samples([60, 60, 60, 60, 40]))).isEmpty,
                      "последняя проба без подтверждения")
    }

    func testAheadFirstProbeOnSlipIsNotTheCurrentLimit() {
        // Первая проба легла на карман с сороковой — едем по шестидесятой.
        XCTAssertTrue(marks(LimitSigns.ahead(samples([40] + Array(repeating: 60, count: 20)))).isEmpty,
                      "лимит, под которым уже едем, — не смена")
        XCTAssertEqual(LimitSigns.currentLimit([40, 60, 60]), 60)
        XCTAssertEqual(LimitSigns.currentLimit([60, 40]), 40, "поровну — более поздняя проба")
        XCTAssertNil(LimitSigns.currentLimit([]))
    }

    func testAheadNoRepeatAcrossSameLimitGapAndCalmCityEntry() throws {
        // Едем 60 → неразмеченный квартал 240 м → снова 60: лимит не менялся, знак не нужен.
        let sameAfterGap = LimitSigns.ahead(samples([60, 60, 60] + Array(repeating: nil, count: 12) + [60, 60, 60]))
        XCTAssertTrue(sameAfterGap.isEmpty, "тот же лимит после пробела не плодит знаки «60»")

        // Но смена после пробела (60 → пробел → 40) обязана показаться.
        let dropAfterGap = LimitSigns.ahead(samples([60, 60, 60] + Array(repeating: nil, count: 12) + [40, 40, 40]))
        XCTAssertEqual(try XCTUnwrap(dropAfterGap.first).limit, 40)
        XCTAssertEqual(try XCTUnwrap(dropAfterGap.first).kind, .change)

        // Выезд с неразмеченного переулка на обычную городскую «60» — без знака на карте.
        let cityEntry60 = LimitSigns.ahead(samples([nil, nil, nil, 60, 60, 60], cls: .primary))
        XCTAssertTrue(cityEntry60.isEmpty, "обычный городской 60 на въезде показывает спидометр")

        // Выезд на строгую зону «40» или на трассу («70») — показываем въезд.
        let cityEntry40 = LimitSigns.ahead(samples([nil, nil, nil, 40, 40, 40], cls: .primary))
        XCTAssertEqual(try XCTUnwrap(cityEntry40.first).limit, 40)
        XCTAssertEqual(try XCTUnwrap(cityEntry40.first).kind, .entry)

        let highwayEntry = LimitSigns.ahead(samples([nil, nil, nil, 70, 70, 70], cls: .trunk))
        XCTAssertEqual(try XCTUnwrap(highwayEntry.first).limit, 70)
        XCTAssertEqual(try XCTUnwrap(highwayEntry.first).kind, .entry)
    }

    func testAheadHasNoRemindersOnSteadyLimit() {
        let signs = LimitSigns.ahead(samples(Array(repeating: 60, count: 125)), maxCount: 20)
        XCTAssertTrue(signs.isEmpty, "повторов «60» каждые 600 м на полотне быть не должно")
    }

    func testRoadAheadFollowsContinuationNotTurn() throws {
        let roads = [road(60, [(0, 0), (0, 400)]), road(40, [(0, 400), (0, 900)]),
                     road(30, [(0, 400), (500, 400)], cls: .residential)]
        let north = LimitSigns.roadAhead(roads, from: at(2, 100), course: 3)
        XCTAssertFalse(north.isEmpty)
        XCTAssertFalse(north.contains { $0.limit == 30 }, "поворот — не продолжение дороги")
        let change = try XCTUnwrap(marks(LimitSigns.ahead(north)).first)
        XCTAssertEqual(change.limit, 40)
        XCTAssertEqual(distance(change, at(0, 400)), 0, accuracy: AppConfig.limitSignProbeStepMeters)

        let south = LimitSigns.ahead(LimitSigns.roadAhead(roads, from: at(2, 100), course: 182))
        XCTAssertTrue(marks(south).isEmpty, "на юг дорога кончается — знаков не придумываем")
        XCTAssertTrue(LimitSigns.roadAhead(roads, from: at(2, 100), course: 90).isEmpty, "поперёк дороги — не она")
        XCTAssertTrue(LimitSigns.roadAhead(roads, from: at(80, 100), course: 0).isEmpty, "дорога далеко")
    }

    func testRoadAheadPrefersOwnCarriagewayOverTheCloserOncoming() throws {
        // Шум оси: машина ближе к западной (встречной) проезжей части.
        let roads = [road(60, [(10, 0), (10, 500)]), road(40, [(10, 500), (10, 1_500)]),
                     road(60, [(-10, 1_500), (-10, 300)]), road(40, [(-10, 300), (-10, 0)])]
        let change = try XCTUnwrap(marks(LimitSigns.ahead(LimitSigns.roadAhead(roads, from: at(-3, 100),
                                                                               course: 0))).first)
        XCTAssertEqual(change.limit, 40)
        XCTAssertGreaterThan(change.axisLongitude, origin.longitude, "своя проезжая часть — восточная")
        XCTAssertEqual(distance(change, at(10, 500)), 0, accuracy: AppConfig.limitSignProbeStepMeters)
    }

    func testVisibleCapsByScreenNotByFrame() {
        let frame = box(meters: 3_000)
        let screen = box(meters: 600)
        var signs: [LimitSigns.Sign] = []
        for i in 0 ..< 30 {
            signs.append(LimitSigns.sign(limit: 40, kind: .change, at: at(2_000, Double(i) * 50), facing: 0, cls: .primary))
        }
        signs.append(LimitSigns.sign(limit: 60, kind: .reminder, at: at(0, 100), facing: 0, cls: .primary))
        signs.append(LimitSigns.sign(limit: 60, kind: .reminder, at: at(0, -300), facing: 0, cls: .primary))
        XCTAssertEqual(LimitSigns.visible(signs, in: frame, maxCount: 5).count, 5)
        let shown = LimitSigns.visible(signs, in: screen, maxCount: 5)
        XCTAssertEqual(shown.count, 2, "смены за краем экрана не вытесняют повторы на нём")
        XCTAssertEqual(shown.first?.axisLatitude, at(0, 100).latitude, "ближе к центру — первым")
    }

    func testRoadAheadAgainstSegmentDirection() throws {
        // Сегменты лежат с севера на юг, едем на север.
        let roads = [road(60, [(0, 400), (0, 0)]), road(40, [(0, 900), (0, 400)])]
        let change = try XCTUnwrap(marks(LimitSigns.ahead(LimitSigns.roadAhead(roads, from: at(0, 100),
                                                                               course: 0))).first)
        XCTAssertEqual(change.limit, 40)
        XCTAssertLessThan(GeoMath.angleDifference(change.facing, 0), 5)
    }

    func testSliceStartsAtProgress() throws {
        let route = [at(0, 0), at(0, 1_000), at(0, 2_000)]
        let part = LimitSigns.slice(route, from: 300, meters: 500)
        let first = try XCTUnwrap(part.first)
        XCTAssertEqual(GeoMath.fastDistance(origin.latitude, origin.longitude, first.latitude, first.longitude),
                       300, accuracy: 1)
        XCTAssertTrue(LimitSigns.slice(route, from: 5_000).isEmpty, "маршрут пройден")
    }

    // MARK: - Индекс

    private func index(_ roads: [LimitSigns.Road]) throws -> LimitIndex {
        let segments: [[Any]] = roads.map { road in
            [road.limit, road.cls.stableCode, road.points.flatMap { [$0.latitude, $0.longitude] }]
        }
        let data = try JSONSerialization.data(withJSONObject: ["segments": segments])
        return try XCTUnwrap(LimitIndex.build(from: data))
    }

    func testIndexRoadsInBox() throws {
        let built = try index([road(60, [(0, 0), (0, 500)]), road(40, [(0, 500), (0, 1_000)]),
                               road(90, [(20_000, 0), (20_000, 500)])])
        let found = built.roads(in: box())
        XCTAssertEqual(found.map(\.limit), [60, 40])
        XCTAssertEqual(found.first?.cls, .primary)
    }

    func testRouteThroughIndexSignsTheChange() throws {
        let built = try index([road(60, [(0, 0), (0, 500)]), road(40, [(0, 500), (0, 1_200)])])
        let samples = LimitSigns.samples(along: [at(0, 50), at(0, 1_100)]) { point, bearing in
            built.matchHit(point, courseDegrees: bearing).map { (limit: $0.limit, cls: $0.cls) }
        }
        let change = try XCTUnwrap(marks(LimitSigns.ahead(samples)).first)
        XCTAssertEqual(change.limit, 40)
        XCTAssertEqual(change.kind, .change)
        XCTAssertEqual(distance(change, at(0, 500)), 0, accuracy: AppConfig.limitSignProbeStepMeters)
    }
}
