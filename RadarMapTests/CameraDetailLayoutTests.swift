//
//  CameraDetailLayoutTests.swift
//  RadarMapTests
//
//  Сдвиг карты под листом деталей камеры: двигаем только перекрытый значок,
//  минимально и не выше верхних панелей. Числа — из ТЗ 18.12: карта 390×844,
//  верх 100, лист от 560 до низа, значок ±16, зазор 24.
//

import XCTest
@testable import RadarMap

final class CameraDetailLayoutTests: XCTestCase {

    private let bounds = CGRect(x: 0, y: 0, width: 390, height: 844)
    private let sheet = CGRect(x: 0, y: 560, width: 390, height: 284)

    private func marker(y: CGFloat, x: CGFloat = 195) -> CGRect {
        CGRect(x: x - 16, y: y - 16, width: 32, height: 32)
    }

    private func lift(_ marker: CGRect, cover: CGRect? = nil, top: CGFloat = 100) -> CGFloat? {
        CameraDetailLayout.lift(marker: marker, cover: cover ?? sheet, top: top, bounds: bounds)
    }

    func testVisibleMarkerKeepsMapStill() {
        XCTAssertNil(lift(marker(y: 400)))
    }

    func testGapAloneIsNoReasonToMove() {
        XCTAssertNil(lift(marker(y: 540)), "низ 556 — над листом, зазор меньше 24, но значок виден")
    }

    func testTouchingEdgeIsNotOverlap() {
        XCTAssertNil(lift(marker(y: 544)), "низ ровно на кромке листа — площади пересечения нет")
    }

    func testOnePointUnderSheetLiftsByOnePlusGap() throws {
        let value = try XCTUnwrap(lift(marker(y: 545)))
        XCTAssertEqual(value, 25, accuracy: 1e-9)
        XCTAssertEqual(561 - value, 536, accuracy: 1e-9, "низ значка встаёт на 24 выше листа")
    }

    func testDeepMarkerLiftsToGap() throws {
        let value = try XCTUnwrap(lift(marker(y: 650)))
        XCTAssertEqual(value, 130, accuracy: 1e-9)
        XCTAssertEqual(650 - value, 520, accuracy: 1e-9)
    }

    func testNoHorizontalOverlapNoMove() {
        let narrow = CGRect(x: 0, y: 560, width: 150, height: 284)
        XCTAssertNil(lift(marker(y: 650, x: 300), cover: narrow))
    }

    /// Места мало — зазор уменьшается, но значок выходит из-под листа.
    func testGapShrinksWhenRoomIsShort() throws {
        // Лист с 150: значок 140…172, до верха 100 — 40 pt; открыть надо 22.
        let tall = CGRect(x: 0, y: 150, width: 390, height: 694)
        let value = try XCTUnwrap(lift(marker(y: 156), cover: tall))
        XCTAssertEqual(value, 40, accuracy: 1e-9)
        XCTAssertGreaterThan(value, 172 - 150)
    }

    /// Не помещается даже значок — карта стоит: под верхнюю панель не уводим.
    func testNoRoomForMarkerNoMove() {
        let almostFull = CGRect(x: 0, y: 110, width: 390, height: 734)
        XCTAssertNil(lift(marker(y: 300), cover: almostFull))
    }

    /// Значок увели за экран жестом — не возвращаем.
    func testOffscreenMarkerStaysOffscreen() {
        XCTAssertNil(lift(marker(y: 900)))
    }

    func testBrokenGeometryMeansNoCommand() {
        XCTAssertNil(CameraDetailLayout.lift(marker: marker(y: 650), cover: sheet, top: 100, bounds: .zero))
        XCTAssertNil(CameraDetailLayout.lift(marker: marker(y: 650), cover: sheet, top: .nan, bounds: bounds))
        XCTAssertNil(CameraDetailLayout.lift(marker: .null, cover: sheet, top: 100, bounds: bounds))
        XCTAssertNil(CameraDetailLayout.lift(marker: marker(y: 650), cover: .infinite, top: 100, bounds: bounds))
    }

    /// После сдвига на результат повторный расчёт даёт «не двигать»: одна
    /// команда на выбор, а не цепочка доводок.
    func testShiftIsFinal() throws {
        let start = marker(y: 650)
        let value = try XCTUnwrap(lift(start))
        XCTAssertNil(lift(start.offsetBy(dx: 0, dy: -value)))
    }

    // MARK: - Рамка значка

    func testPinFrameStandsOnItsTip() {
        let point = CGPoint(x: 100, y: 400)
        let frame = CameraDetailLayout.markerFrame(at: point, pinned: true, alert: false, zoom: 16)
        XCTAssertEqual(frame.maxY, 400, accuracy: 1e-9, "булавка стоит остриём на точке камеры")
        XCTAssertLessThan(frame.minY, 400 - CameraMarkerLook.pinSide)
        XCTAssertEqual(frame.midX, 100, accuracy: 1e-9)
    }

    func testAlertPinIsTaller() {
        let point = CGPoint(x: 100, y: 400)
        let calm = CameraDetailLayout.markerFrame(at: point, pinned: true, alert: false, zoom: 16)
        let alert = CameraDetailLayout.markerFrame(at: point, pinned: true, alert: true, zoom: 16)
        XCTAssertGreaterThan(alert.height, calm.height)
    }

    func testMarkersGrowNearby() {
        let point = CGPoint(x: 100, y: 400)
        let far = CameraDetailLayout.markerFrame(at: point, pinned: false, alert: false, zoom: 16)
        let near = CameraDetailLayout.markerFrame(at: point, pinned: false, alert: false, zoom: 19)
        XCTAssertEqual(near.width / far.width, AppConfig.cameraGrowScale, accuracy: 1e-9)
    }

    func testOverviewDotIsSmallAndCentred() {
        let frame = CameraDetailLayout.markerFrame(at: CGPoint(x: 50, y: 60), pinned: true, alert: true, zoom: 13)
        XCTAssertEqual(frame.midY, 60, accuracy: 1e-9, "ниже шва булавки нет — только точка")
        XCTAssertLessThanOrEqual(frame.height, 20)
    }

    // MARK: - Колонка

    func testColumnBottomTakesHighestEdge() {
        XCTAssertEqual(CameraDetailLayout.columnBottom(panel: 700, overlays: [nil, nil]), 700)
        XCTAssertEqual(CameraDetailLayout.columnBottom(panel: 700, overlays: [640, nil]), 640)
        XCTAssertEqual(CameraDetailLayout.columnBottom(panel: 700, overlays: [640, 500]), 500)
        XCTAssertEqual(CameraDetailLayout.columnBottom(panel: 700, overlays: [760]), 700)
    }

    /// Ноль у панели — «не мерили», а не «панель во весь экран».
    func testUnmeasuredPanelYieldsToOverlay() {
        XCTAssertEqual(CameraDetailLayout.columnBottom(panel: 0, overlays: [nil]), 0)
        XCTAssertEqual(CameraDetailLayout.columnBottom(panel: 0, overlays: [500]), 500)
        XCTAssertEqual(CameraDetailLayout.columnBottom(panel: 700, overlays: [0, .nan, .infinity]), 700)
    }
}
