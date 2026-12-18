//
//  CameraSelectionTests.swift
//  RadarMapTests
//
//  Сессия листа деталей камеры: один лист на серию выборов, поколение на
//  каждую новую камеру, отложенное закрытие не трогает чужую камеру, выбор
//  во время закрытия открывается после него.
//

import XCTest
@testable import RadarMap

final class CameraSelectionTests: XCTestCase {

    private let t0 = Date(timeIntervalSince1970: 1_000_000)

    private func camera(_ id: Int) -> Camera {
        Camera(id: id, region: "", city: "", location: "ул. \(id)", lat: 41.3 + Double(id) * 0.001,
               lon: 69.27, type: "Стационар радар", violations: [], needsReview: nil)
    }

    func testFirstSelectPresentsOnce() {
        var selection = CameraSelection()
        XCTAssertTrue(selection.select(camera(1), now: t0))
        XCTAssertTrue(selection.isPresented)
        XCTAssertEqual(selection.camera?.id, 1)
        XCTAssertEqual(selection.generation, 1)
    }

    func testSameCameraIsNotANewSession() {
        var selection = CameraSelection()
        selection.select(camera(1), now: t0)
        XCTAssertFalse(selection.select(camera(1), now: t0))
        XCTAssertEqual(selection.generation, 1, "повторное касание не сбрасывает форму и размер")
    }

    func testSwitchKeepsSheetAndBumpsGeneration() {
        var selection = CameraSelection()
        selection.select(camera(1), now: t0)
        selection.select(camera(2), now: t0)
        XCTAssertTrue(selection.isPresented)
        XCTAssertNil(selection.dismissingSince, "лист не уезжает при смене камеры")
        XCTAssertEqual(selection.camera?.id, 2)
        XCTAssertEqual(selection.generation, 2)
    }

    /// A → B → A: первая A и вторая — разные поколения.
    func testReturnToSameCameraIsNewGeneration() {
        var selection = CameraSelection()
        selection.select(camera(1), now: t0)
        let first = selection.generation
        selection.select(camera(2), now: t0)
        selection.select(camera(1), now: t0)
        XCTAssertFalse(selection.isCurrent(first), "ответ от первой A не должен трогать вторую")
        XCTAssertTrue(selection.isCurrent(selection.generation))
    }

    /// Отложенное закрытие от A не закрывает B.
    func testStaleCloseIsIgnored() {
        var selection = CameraSelection()
        selection.select(camera(1), now: t0)
        let stale = selection.generation
        selection.select(camera(2), now: t0)
        XCTAssertFalse(selection.close(generation: stale, now: t0))
        XCTAssertTrue(selection.isPresented)
        XCTAssertEqual(selection.camera?.id, 2)
    }

    func testCloseThenDismissEndsSession() {
        var selection = CameraSelection()
        selection.select(camera(1), now: t0)
        XCTAssertTrue(selection.close(generation: selection.generation, now: t0))
        XCTAssertFalse(selection.isPresented)
        XCTAssertNil(selection.camera)
        selection.didDismiss()
        XCTAssertFalse(selection.isPresented, "закрытый лист сам не возвращается")
    }

    /// Выбор, пока лист уезжает, открывается после onDismiss, а не теряется.
    func testSelectDuringDismissalOpensAfterIt() {
        var selection = CameraSelection()
        selection.select(camera(1), now: t0)
        selection.close(now: t0)
        selection.select(camera(2), now: t0.addingTimeInterval(0.2))
        XCTAssertFalse(selection.isPresented, "второй лист поверх уезжающего не показать")
        XCTAssertEqual(selection.camera?.id, 2, "выбор уже есть — подсветка идёт сразу")
        selection.didDismiss()
        XCTAssertTrue(selection.isPresented)
        XCTAssertEqual(selection.camera?.id, 2)
    }

    /// Закрытие A не очищает выбранную во время закрытия B.
    func testLateCloseOfFirstDoesNotClearSecond() {
        var selection = CameraSelection()
        selection.select(camera(1), now: t0)
        let first = selection.generation
        selection.close(generation: first, now: t0)
        selection.select(camera(2), now: t0)
        XCTAssertFalse(selection.close(generation: first, now: t0))
        XCTAssertEqual(selection.camera?.id, 2)
    }

    /// onDismiss не пришёл — следующий выбор всё равно откроет лист.
    func testLostDismissDoesNotLockSelection() {
        var selection = CameraSelection()
        selection.select(camera(1), now: t0)
        selection.close(now: t0)
        selection.select(camera(2), now: t0.addingTimeInterval(CameraSelection.dismissTimeout + 1))
        XCTAssertTrue(selection.isPresented)
    }

    func testCloseWithoutSheetIsNoop() {
        var selection = CameraSelection()
        XCTAssertFalse(selection.close(now: t0))
        XCTAssertNil(selection.dismissingSince)
    }
}
