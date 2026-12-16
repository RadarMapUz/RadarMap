//
//  LiveActivityGuidanceTests.swift
//  RadarMapTests
//
//  Плашка навигатора (этап Д плана 16.12): состояние влезает в 4 КБ
//  ActivityKit при любом наполнении, старая плашка читается новой сборкой,
//  полоса маршрута не врёт «свободно» без данных, а плашку будят только
//  смена шага, ~250 м пути и новая минута прибытия — время само по себе
//  и стоянка не повод.
//

import CoreLocation
import MapKit
import SwiftUI
import UIKit
import XCTest
@testable import RadarMap

final class LiveActivityGuidanceTests: XCTestCase {

    private typealias State = CameraActivityAttributes.ContentState
    private typealias Guidance = CameraActivityAttributes.Guidance

    private let t0 = Date(timeIntervalSince1970: 1_765_900_000)

    private func guidance(left: Double = 3_400, turn: Int? = 6, street: String? = "улица Дурмон йули",
                          eta: Date? = nil) -> Guidance {
        Guidance(turn: turn, turnMeters: 3_000, street: street, lanes: [1 << 2, 1 << 0 | (1 << 10)],
                 routeMeters: 10_000, leftMeters: left, done: 660, eta: eta ?? t0.addingTimeInterval(420),
                 since: t0, jams: nil, cameras: nil)
    }

    // MARK: - Контракт

    /// Самое толстое состояние, какое может собрать приложение: длинные
    /// адрес и подпись, все пределы полос, пробок и камер.
    func testFullStateFitsActivityKitBudget() throws {
        let long = String(repeating: "Ш", count: 160)
        var full = guidance(street: ActivityGuidance.street(long))
        full.lanes = Array(repeating: LaneGlyph.Code(arrows: Set(LaneGlyph.Direction.allCases), lit: .uturn).raw,
                           count: Guidance.maxLanes)
        full.jams = (0..<Guidance.maxJams).map { Guidance.Jam(from: $0 * 41, level: 1 + $0 % 3) }
        full.cameras = (0..<Guidance.maxCameras).map { 999 - $0 * 7 }
        full.turnMeters = 123_456.789
        let state = State(nearestTitle: long, nearestSymbol: "exclamationmark.triangle.fill",
                          distanceMeters: 123_456.789, arrivesAt: t0.addingTimeInterval(33.3), since: t0,
                          etaClock: t0.addingTimeInterval(4_000), etaCaption: long, etaAlert: true,
                          limitKmh: 100, alertLevel: 3, muted: true, reportFlash: true, reportUndo: true,
                          finish: CameraActivityAttributes.TripFinish(tripID: 1.5e9, distanceMeters: 1e6, minutes: 999,
                                                                      cameras: 999, score: 100, overPasses: 99,
                                                                      judgedPasses: 99),
                          liveActive: true, guidance: full)
        let bytes = try JSONEncoder().encode(state).count
        XCTAssertLessThanOrEqual(bytes, 4096, "состояние плашки \(bytes) байт — больше лимита ActivityKit")
        XCTAssertEqual(full.street?.count, Guidance.maxStreet, "улица обрезана до предела")
    }

    /// Плашка прошлой сборки (без ведения) читается новой: поля необязательные.
    func testOldStateWithoutGuidanceDecodes() throws {
        let old = #"{"nearestTitle":"Камера","nearestSymbol":"camera.fill","distanceMeters":300,"limitKmh":60}"#
        let state = try JSONDecoder().decode(State.self, from: Data(old.utf8))
        XCTAssertNil(state.guidance)
        XCTAssertEqual(state.distanceMeters, 300)
        let roundTrip = try JSONDecoder().decode(State.self, from: JSONEncoder().encode(
            State(nearestTitle: nil, nearestSymbol: "checkmark.shield.fill", guidance: guidance())))
        XCTAssertEqual(roundTrip.guidance, guidance())
    }

    // MARK: - Полоса маршрута

    /// Нет данных о пробках — nil (серая полоса), а не «свободно».
    func testUnknownTrafficIsNotGreen() {
        let layout = RouteProgressBar.layout(length: 10_000, pieces: [], cameras: [], minGap: 0)
        XCTAssertNil(ActivityGuidance.jams(layout.segments, limit: Guidance.maxJams))
        let jammed = RouteProgressBar.layout(length: 10_000,
                                             pieces: [RouteTraffic.Piece(level: 3, coordinates: [], from: 2_000, to: 3_000)],
                                             cameras: [], minGap: 0)
        let jams = ActivityGuidance.jams(jammed.segments, limit: Guidance.maxJams)
        XCTAssertEqual(jams, [Guidance.Jam(from: 0, level: 0), Guidance.Jam(from: 200, level: 3),
                              Guidance.Jam(from: 300, level: 0)])
    }

    /// Пробок больше предела — короткие отдаются соседям, а покрытие пути
    /// остаётся сплошным от старта.
    func testJamsAreCappedWithoutGaps() {
        let segments = (0..<100).map {
            RouteProgressBar.Segment(from: Double($0) / 100, to: Double($0 + 1) / 100,
                                     tone: RouteProgressBar.Tone(level: 1 + $0 % 3))
        }
        let jams = ActivityGuidance.jams(segments, limit: Guidance.maxJams) ?? []
        XCTAssertLessThanOrEqual(jams.count, Guidance.maxJams)
        XCTAssertEqual(jams.first?.from, 0)
        XCTAssertEqual(jams.map(\.from), jams.map(\.from).sorted())
        for pair in zip(jams, jams.dropFirst()) {
            XCTAssertNotEqual(pair.0.level, pair.1.level, "соседи одного уровня — один отрезок")
            XCTAssertLessThan(pair.0.from, pair.1.from)
        }
    }

    /// На полосе — камеры впереди «я», не больше предела, первыми по ходу.
    func testCamerasAheadOnly() {
        let marks = (0..<30).map { RouteProgressBar.CameraMark(id: $0, fraction: Double($0) / 30, kind: .stationaryCamera) }
        let cams = ActivityGuidance.cameras(marks, done: 0.5, minGap: 0, limit: Guidance.maxCameras) ?? []
        XCTAssertEqual(cams.count, Guidance.maxCameras)
        XCTAssertTrue(cams.allSatisfy { $0 >= 500 })
        XCTAssertEqual(cams.first, 500)
        XCTAssertNil(ActivityGuidance.cameras(marks, done: 1, minGap: 0, limit: Guidance.maxCameras))
    }

    /// Стрелка манёвра — тем же кодом, что полоса; кольцо и финиш — свои.
    func testTurnCodes() {
        XCTAssertEqual(ActivityGuidance.turn(.right), LaneGlyph.Direction.right.rawValue)
        XCTAssertEqual(ActivityGuidance.turn(.uturn), LaneGlyph.Direction.uturn.rawValue)
        XCTAssertEqual(ActivityGuidance.turn(.roundabout), CameraActivityAttributes.Turn.roundabout.rawValue)
        XCTAssertEqual(ActivityGuidance.turn(.arrive), CameraActivityAttributes.Turn.arrive.rawValue)
        XCTAssertNil(ActivityGuidance.turn(nil))
        for kind in ManeuverKind.allCases where kind != .roundabout && kind != .arrive {
            XCTAssertNotNil(ActivityGuidance.turn(kind).flatMap(LaneGlyph.Direction.init(rawValue:)), "\(kind)")
        }
    }

    /// «Я» едет сам от отправки к прибытию, на отрезке до следующего
    /// обновления; стоим без прибытия — не едет.
    func testMeRidesOnItsOwnUntilTheNextUpdate() throws {
        let g = guidance(left: 3_400, eta: t0.addingTimeInterval(340))
        let span = try XCTUnwrap(g.liveSpan)
        XCTAssertEqual(span.from, 0.66, accuracy: 1e-9)
        XCTAssertEqual(span.to, 0.76, accuracy: 1e-9, "1 км из 10")
        XCTAssertEqual(span.until.timeIntervalSince(t0), 100, accuracy: 1e-6, "1 км из 3,4 за 340 с")
        XCTAssertGreaterThanOrEqual(Guidance.liveSpanMeters, 2 * AppConfig.liveActivityRouteStepMeters,
                                    "отметка не должна вставать раньше следующей ступени")
        var stopped = g
        stopped.eta = nil
        XCTAssertNil(stopped.liveSpan)
        XCTAssertEqual(g.minutesLeft, 6)
    }

    // MARK: - Когда будить плашку

    func testGuidanceWakesOnlyOnStepDistanceOrEta() {
        let sent = guidance()
        var tick = sent
        tick.since = t0.addingTimeInterval(20)
        tick.leftMeters -= 120
        tick.turnMeters = 2_880
        XCTAssertFalse(ActivityGuidance.differs(tick, from: sent), "120 м и бегущие метры — не повод")
        var moved = tick
        moved.leftMeters = sent.leftMeters - AppConfig.liveActivityRouteStepMeters
        XCTAssertTrue(ActivityGuidance.differs(moved, from: sent), "250 м пути")
        var nextStep = tick
        nextStep.turn = LaneGlyph.Direction.left.rawValue
        XCTAssertTrue(ActivityGuidance.stepChanged(nextStep, from: sent), "новый манёвр — сразу")
        var later = tick
        later.eta = sent.eta?.addingTimeInterval(AppConfig.liveActivityEtaStepSeconds)
        XCTAssertTrue(ActivityGuidance.differs(later, from: sent), "прибытие на минуту позже")
        XCTAssertTrue(ActivityGuidance.differs(nil, from: sent), "маршрут сняли")
        XCTAssertTrue(ActivityGuidance.differs(sent, from: nil), "маршрут построили")
    }

    /// Стоим: время идёт, а ведение плашку не будит.
    func testStandingStillSendsNothing() {
        let sent = State(nearestTitle: nil, nearestSymbol: "checkmark.shield.fill", guidance: guidance())
        var later = sent
        later.guidance?.since = t0.addingTimeInterval(120)
        XCTAssertFalse(LiveActivityService.differs(later, from: sent, now: t0.addingTimeInterval(120)))
    }

    /// Пробки на плашке — те же числа, что у слоя пробок ночью (плашка
    /// всегда тёмная); «нет данных» — серый, не зелёный.
    func testWidgetTrafficTonesAreTheAppPalette() {
        XCTAssertEqual(WidgetPalette.trafficFree, TrafficPalette.active.free.night)
        XCTAssertEqual(WidgetPalette.trafficSlow, TrafficPalette.active.slow.night)
        XCTAssertEqual(WidgetPalette.trafficJam, TrafficPalette.active.jam.night)
        let ui = UIColor(Theme.trafficUnknown).resolvedColor(with: UITraitCollection(userInterfaceStyle: .dark))
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        ui.getRed(&r, green: &g, blue: &b, alpha: &a)
        func byte(_ v: CGFloat) -> UInt32 { UInt32((v * 255).rounded()) }
        XCTAssertEqual(WidgetPalette.trafficUnknown, byte(r) << 16 | byte(g) << 8 | byte(b))
    }

    // MARK: - Имя улицы

    /// Ревью 17.12: в плашку уходило сырое имя OSM («Abdulla Qodiriy
    /// ko'chasi»), а карточка, голос и карта говорят «улица Абдулла Кадыри».
    func testStreetIsTheSameNameAsTheCardAndTheMap() {
        let qodiriy = CLLocationCoordinate2D(latitude: 41.3245, longitude: 69.2600)
        let book = StreetNameBook([AddressBook(
            addresses: [Address(street: "Abdulla Qodiriy ko'chasi", house: "1", point: qodiriy)],
            names: ["Abdulla Qodiriy ko'chasi": (["Абдулла Кадыри улица"], [])])])
        let line = [CLLocationCoordinate2D(latitude: 41.3200, longitude: 69.2600), qodiriy].map(MKMapPoint.init)
        let cumulative = RouteService.cumulative(of: line)
        var step = RouteStep(distanceAlong: cumulative[1], text: "Поверните направо на улицу Абдулла Кадыри",
                             icon: "arrow.turn.up.right", kind: .right)
        step.street = "Abdulla Qodiriy ko'chasi"

        let name = RouteService.streetName(of: step, points: line, cumulative: cumulative, book: book, language: "ru")
        XCTAssertEqual(name, "улица Абдулла Кадыри")
        let state = ActivityGuidance.make(step: step, street: name, stepMeters: 300, layout: .empty, progress: 0,
                                          routeMeters: 1_000, leftMeters: 1_000, eta: nil, now: t0)
        XCTAssertEqual(state.street, "улица Абдулла Кадыри", "плашка — тем же именем, что карточка")

        XCTAssertEqual(RouteService.streetName(of: step, points: line, cumulative: cumulative, book: nil,
                                               language: "ru"),
                       StreetName.display("Abdulla Qodiriy ko'chasi", language: "ru"),
                       "словаря нет — транслитерация, как во фразе, а не сырое имя OSM")
        step.street = nil
        XCTAssertNil(RouteService.streetName(of: step, points: line, cumulative: cumulative, book: book,
                                             language: "ru"))
    }
}
