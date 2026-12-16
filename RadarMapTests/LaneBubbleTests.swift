//
//  LaneBubbleTests.swift
//  RadarMapTests
//
//  Пузырь полос у перекрёстка (этап Б плана 16.12). Что проверяется: в
//  пузыре — все стрелки полосы, подсвечена та, что по манёвру; в машине нет
//  метров, и без полос пузыря нет вовсе; ряд появляется в окне подъезда,
//  держится до манёвра и снимается после него; размер в машине растёт с
//  окном, но не без предела; место — внутри кадра машины, мимо дока, плашки
//  улицы, значка «я» и камеры; хвостик — на точке манёвра.
//

import CoreGraphics
import XCTest
@testable import RadarMap

final class LaneBubbleTests: XCTestCase {

    private func step(_ kind: ManeuverKind?, lanes: [LaneHint] = [], at along: Double = 500) -> RouteStep {
        RouteStep(distanceAlong: along, text: "поверните", icon: "arrow.turn.up.right", kind: kind, lanes: lanes)
    }

    /// Налево-с-разворотом, прямо, прямо-и-направо (наша).
    private let lanes = [LaneHint(arrows: [.left, .uturn], isValid: false),
                         LaneHint(arrows: [.straight], isValid: false),
                         LaneHint(arrows: [.straight, .right], isValid: true)]

    // MARK: - Какие полосы

    func testCodesCarryEveryArrowAndLightTheManeuver() throws {
        let content = try XCTUnwrap(ManeuverCallout.content(step: step(.right, lanes: lanes)))
        let codes = ManeuverCallout.laneCodes(content)
        XCTAssertEqual(codes.count, 3)
        XCTAssertEqual(codes[0].arrows, [.left, .uturn])
        XCTAssertNil(codes[0].lit, "полоса не по маршруту — без подсветки")
        XCTAssertNil(codes[1].lit)
        // «Прямо и направо» на правом повороте: подсвечено «направо», а не «прямо».
        XCTAssertEqual(codes[2].arrows, [.straight, .right])
        XCTAssertEqual(codes[2].lit, .right)
    }

    // MARK: - Когда

    func testCarShowsLanesOnlyInTheApproachWindowAndNeverMeters() throws {
        var gate = ManeuverCallout.Gate()
        let content = try XCTUnwrap(ManeuverCallout.content(step: step(.right, lanes: lanes)))
        // 60 км/ч: окно подъезда 250 м. Дальше — пусто (на телефоне здесь уже были бы метры).
        var shown = gate.update(content: content, distance: 280, speedKmh: 60, surface: .car)
        XCTAssertTrue(shown.isEmpty)
        shown = gate.update(content: content, distance: 240, speedKmh: 60, surface: .car)
        XCTAssertTrue(shown.lanes)
        XCTAssertNil(shown.meters, "метры в машине — в карточке манёвра")
        // Торможение сужает окно до 150 м — ряд держится до манёвра.
        shown = gate.update(content: content, distance: 190, speedKmh: 15, surface: .car)
        XCTAssertTrue(shown.lanes)
        // Проехали манёвр — пузыря нет.
        shown = gate.update(content: content, distance: AppConfig.maneuverCalloutGoneMeters - 1, speedKmh: 15,
                            surface: .car)
        XCTAssertTrue(shown.isEmpty)
        // Следующий манёвр начинает с чистого листа: до окна — ничего.
        let next = try XCTUnwrap(ManeuverCallout.content(step: step(.right, lanes: lanes, at: 900)))
        shown = gate.update(content: next, distance: 200, speedKmh: 15, surface: .car)
        XCTAssertTrue(shown.isEmpty)
    }

    func testCarHasNoBubbleWithoutLanes() throws {
        var gate = ManeuverCallout.Gate()
        let plain = try XCTUnwrap(ManeuverCallout.content(step: step(.left)))
        XCTAssertTrue(gate.update(content: plain, distance: 100, speedKmh: 30, surface: .car).isEmpty)
        // Годятся все полосы — выбирать нечего, ряда нет и в машине.
        let all = [LaneHint(arrows: [.right], isValid: true), LaneHint(arrows: [.right], isValid: true)]
        let useless = try XCTUnwrap(ManeuverCallout.content(step: step(.right, lanes: all)))
        XCTAssertTrue(gate.update(content: useless, distance: 100, speedKmh: 30, surface: .car).isEmpty)
    }

    func testPhoneKeepsMetersBesideTheLanes() throws {
        var gate = ManeuverCallout.Gate()
        let content = try XCTUnwrap(ManeuverCallout.content(step: step(.right, lanes: lanes)))
        let shown = gate.update(content: content, distance: 240, speedKmh: 60)
        XCTAssertTrue(shown.lanes)
        XCTAssertEqual(shown.meters, 240)
        var plainGate = ManeuverCallout.Gate()
        let plain = try XCTUnwrap(ManeuverCallout.content(step: step(.left)))
        XCTAssertEqual(plainGate.update(content: plain, distance: 100, speedKmh: 30).meters, 100,
                       "без полос телефон показывает стрелку и метры, как прежде")
    }

    // MARK: - Размер

    func testPhoneSizeIsTheOldCallout() {
        let phone = ManeuverCallout.Metrics.phone
        XCTAssertEqual(phone.bodySize(lanes: 5, textWidth: 0), CGSize(width: 158, height: 40))
        XCTAssertEqual(phone.bodySize(lanes: 5, textWidth: 50), CGSize(width: 158, height: 62))
        XCTAssertEqual(phone.bodySize(lanes: 0, textWidth: 50), CGSize(width: 22 + 8 + 50 + 20, height: 40))
    }

    func testCarSizeFollowsTheWindowWithACap() {
        let low = ManeuverCallout.Metrics.car(viewHeight: 382, cursorHalfHeight: 0)
        XCTAssertEqual(low.laneHeight, ManeuverCallout.Metrics.phone.laneHeight, "низкий экран — телефонный размер")
        let mid = ManeuverCallout.Metrics.car(viewHeight: 480, cursorHalfHeight: 0)
        XCTAssertGreaterThan(mid.laneHeight, low.laneHeight)
        let huge = ManeuverCallout.Metrics.car(viewHeight: 2000, cursorHalfHeight: 0)
        XCTAssertEqual(huge.laneHeight, (ManeuverCallout.Metrics.phone.laneHeight
                                         * CGFloat(AppConfig.laneBubbleCarMaxScale)).rounded())
        XCTAssertEqual(ManeuverCallout.Metrics.car(viewHeight: .nan, cursorHalfHeight: 0), low)
        // Поле «я» — не меньше выбранного значка.
        XCTAssertEqual(ManeuverCallout.Metrics.car(viewHeight: 480, cursorHalfHeight: 44).cursorRadius, 44)
        XCTAssertEqual(ManeuverCallout.Metrics.car(viewHeight: 480, cursorHalfHeight: 10).cursorRadius,
                       AppConfig.maneuverCalloutCursorRadius)
    }

    // MARK: - Где

    /// Экран машины 800×480: бар 40 сверху, док 200 справа и плашка улицы 180
    /// слева в нижней строке, кнопки карты справа.
    private func carFrame() -> ManeuverCallout.Frame {
        let clear = CarPlaySurface.carClear(width: 800, height: 480, safeTop: 40, safeBottom: 0,
                                            side: 60, dock: 200, street: 180)
        return ManeuverCallout.carFrame(clear, height: 480, leading: 0, trailing: 60)
    }

    func testCarFrameKeepsOffTheBarButtonsAndBottomPanels() {
        let frame = carFrame()
        XCTAssertGreaterThanOrEqual(frame.clear.minY, 40)
        XCTAssertLessThanOrEqual(frame.clear.maxX, 800 - 60)
        XCTAssertLessThanOrEqual(frame.clear.maxY, 480)
        XCTAssertEqual(frame.blocked.count, 2)
        // Док справа внизу и плашка улицы слева внизу закрыты.
        XCTAssertTrue(frame.blocked.contains { $0.contains(CGPoint(x: 700, y: 470)) })
        XCTAssertTrue(frame.blocked.contains { $0.contains(CGPoint(x: 90, y: 470)) })
        // Без угловых панелей закрытого нет.
        let bare = CarPlaySurface.carClear(width: 800, height: 480, safeTop: 40, safeBottom: 0, side: 60)
        XCTAssertTrue(ManeuverCallout.carFrame(bare, height: 480, leading: 0, trailing: 60).blocked.isEmpty)
    }

    func testCarBubbleNeverCoversTheCursorCameraOrPanels() throws {
        let frame = carFrame()
        let metrics = ManeuverCallout.Metrics.car(viewHeight: 480, cursorHalfHeight: 40)
        let size = metrics.bodySize(lanes: 4, textWidth: 0)
        let anchor = CGPoint(x: 400, y: 200)
        let cursor = ManeuverCallout.box(CGPoint(x: 400, y: 330), radius: metrics.cursorRadius)
        // Камера прямо над поворотом.
        let camera = ManeuverCallout.box(CGPoint(x: 400, y: 165), radius: AppConfig.maneuverCalloutCameraRadius)
        let avoid = frame.blocked + [cursor, camera]
        let place = try XCTUnwrap(ManeuverCallout.place(anchor: anchor, size: size, clear: frame.clear,
                                                        avoid: avoid, previous: nil, turn: .right))
        XCTAssertTrue(frame.clear.contains(place.frame))
        for blocked in avoid { XCTAssertFalse(place.frame.intersects(blocked)) }
        // Хвостик — на точке манёвра.
        XCTAssertEqual(place.tip, anchor)
        // Поворот у дока — места нет, пузыря нет: лучше без него, чем на доке.
        let byDock = CGPoint(x: 720, y: 440)
        XCTAssertNil(ManeuverCallout.place(anchor: byDock, size: size, clear: frame.clear,
                                           avoid: frame.blocked, previous: nil, turn: .right))
    }

    func testTailBaseStaysUnderTheTipInsideTheBody() {
        // Тело над точкой ровно — основание под кончиком.
        XCTAssertEqual(ManeuverCallout.tailBaseX(tipX: 100, bodyMinX: 40, bodyMaxX: 160, corner: 12, halfWidth: 7), 100)
        // Тело сдвинуто вбок — основание прижато к краю у скругления, хвостик идёт наискось к точке.
        XCTAssertEqual(ManeuverCallout.tailBaseX(tipX: 30, bodyMinX: 40, bodyMaxX: 160, corner: 12, halfWidth: 7), 59)
        XCTAssertEqual(ManeuverCallout.tailBaseX(tipX: 200, bodyMinX: 40, bodyMaxX: 160, corner: 12, halfWidth: 7), 141)
        // Тело уже хвостика со скруглениями — по середине.
        XCTAssertEqual(ManeuverCallout.tailBaseX(tipX: 0, bodyMinX: 0, bodyMaxX: 20, corner: 12, halfWidth: 7), 10)
    }
}
