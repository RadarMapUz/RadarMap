//
//  MapViewStateTests.swift
//  RadarMapTests
//
//  Вид карты — общий для карты Apple и движка: масштаб кнопками, компас,
//  «моё местоположение». Кнопки на карте обязаны значить одно и то же на
//  любой подложке; здесь — правила, на которых это держится.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class MapViewStateTests: XCTestCase {

    func testZoomButtonsShiftAutoZoomWithinBounds() {
        let map = MapState()
        for _ in 0..<10 { map.zoomStep(1) }
        XCTAssertEqual(map.zoomBias, 3, "приближение ограничено: автозум не теряется совсем")
        for _ in 0..<20 { map.zoomStep(-1) }
        XCTAssertEqual(map.zoomBias, -3)
        XCTAssertEqual(map.lastZoomDelta, -1)
        XCTAssertEqual(map.zoomCommand, 30, "каждое нажатие доходит до движка")
    }

    /// Ревью 10.12: «север», нажатый на стоянке, следующую поездку не держит;
    /// выбор в поездке держится до её конца, потом сбрасывается.
    func testParkingNorthDoesNotHoldTheNextTrip() {
        let map = MapState()
        map.showNorth(coordinate: nil, inTrip: false)
        XCTAssertTrue(map.orientationChosenByHand)
        XCTAssertEqual(map.orientationForTripChange(active: true), .heading)
        XCTAssertFalse(map.orientationChosenByHand, "выбор со стоянки снят на старте")
        map.showNorth(coordinate: nil, inTrip: true)
        XCTAssertNil(map.orientationForTripChange(active: false), "выбор в поездке держится на стопе")
        XCTAssertFalse(map.tripHandChoice, "и снят после стопа")
        XCTAssertEqual(map.orientationForTripChange(active: true), .heading)
    }

    func testCompassAppearsOnlyWhenRotated() {
        let map = MapState()
        map.noteMapDirection(0)
        XCTAssertFalse(map.isRotated)
        map.noteMapDirection(1.5)
        XCTAssertFalse(map.isRotated, "дрожание у севера — не поворот")
        map.noteMapDirection(358.5)
        XCTAssertFalse(map.isRotated, "359° — тоже север")
        map.noteMapDirection(37)
        XCTAssertTrue(map.isRotated)
        XCTAssertEqual(map.displayedDirection, 40, "стрелка — шагом 10°")
    }

    func testDeviceCompassFollowCountsAsRotated() {
        let map = MapState()
        map.setMapHeading(nil)
        XCTAssertTrue(map.isRotated, "карту крутит компас телефона — компас нужен")
        map.setMapHeading(0)
        XCTAssertFalse(map.isRotated)
    }

    func testLocationButtonReturnsFromFreeThenTogglesHeading() {
        let map = MapState()
        map.releaseToFree()
        XCTAssertEqual(map.orientation, .free)
        map.cycleOrientation(coordinate: nil, course: -1, inTrip: false)
        XCTAssertEqual(map.orientation, .following, "1-й тап — к машине, север вверху")
        map.cycleOrientation(coordinate: nil, course: -1, inTrip: false)
        XCTAssertEqual(map.orientation, .heading, "2-й тап — по ходу движения")
    }

    func testCompassTapShowsNorthAndFollows() {
        let map = MapState()
        map.releaseToFree()
        map.showNorth(coordinate: nil, inTrip: true)
        XCTAssertEqual(map.orientation, .following)
        XCTAssertFalse(map.isRotated)
    }

    /// «К машине» из свободной карты в поездке — «по ходу», а не север, и
    /// это не ручной выбор: следующая поездка повернёт карту сама.
    func testRecenterInTripGoesHeadingUp() {
        XCTAssertEqual(MapState.recenterOrientation(lastTracking: .following, inTrip: true,
                                                    chosenByHand: false), .heading)
        XCTAssertEqual(MapState.recenterOrientation(lastTracking: .following, inTrip: false,
                                                    chosenByHand: false), .following)
        XCTAssertEqual(MapState.recenterOrientation(lastTracking: .following, inTrip: true,
                                                    chosenByHand: true), .following,
                       "север, выбранный рукой, — выбор человека")
    }

    func testRecenterDoesNotCountAsHandChoice() {
        let map = MapState()
        map.releaseToFree()
        map.cycleOrientation(coordinate: nil, course: -1, inTrip: true)
        XCTAssertEqual(map.orientation, .heading)
        XCTAssertFalse(map.orientationChosenByHand)
    }

    /// Выбранное место (поиск, «Мои места», список камер) — командой движку:
    /// регион MapKit движок не читает, и карта молча оставалась на «я».
    func testMoveToPlaceCommandsEngineAndReleasesFollow() {
        let map = MapState()
        let place = CLLocationCoordinate2D(latitude: 41.35, longitude: 69.29)
        let before = map.centerCommand
        map.move(to: place)
        XCTAssertEqual(map.centerCommand, before + 1)
        XCTAssertEqual(map.centerTarget?.latitude, place.latitude)
        XCTAssertEqual(map.centerTarget?.longitude, place.longitude)
        XCTAssertEqual(map.orientation, .free, "слежение снято, иначе следующий фикс вернёт карту к машине")
    }

    func testFocusOnCameraCommandsEngine() {
        let map = MapState()
        let camera = Camera(id: 1_000_002, region: "", city: "", location: "", lat: 41.3,
                            lon: 69.2, type: "Стационар радар", violations: [], needsReview: nil)
        let before = map.centerCommand
        map.focus(on: camera)
        XCTAssertEqual(map.centerCommand, before + 1)
        XCTAssertEqual(map.centerTarget?.latitude, 41.3)
        XCTAssertEqual(map.highlightedID, camera.id)
        XCTAssertEqual(map.orientation, .free)
    }

    /// Кольцо на карте — у камеры в листе деталей; камера из списка
    /// держит его, пока не открыли другую или не вернули карту к машине.
    func testRingFollowsDetailThenList() {
        let map = MapState()
        let listed = Camera(id: 1_000_010, region: "", city: "", location: "", lat: 41.3,
                            lon: 69.2, type: "Стационар радар", violations: [], needsReview: nil)
        let tapped = Camera(id: 1_000_011, region: "", city: "", location: "", lat: 41.31,
                            lon: 69.2, type: "Стационар радар", violations: [], needsReview: nil)
        map.focus(on: listed)
        XCTAssertEqual(map.ringedCameraID, listed.id)
        map.select(tapped)
        XCTAssertEqual(map.ringedCameraID, tapped.id)
        XCTAssertTrue(map.cameraSelection.isPresented)
        map.closeCameraDetail()
        XCTAssertNil(map.ringedCameraID, "после листа не всплывает старое кольцо из списка")
        map.focus(on: listed)
        map.cycleOrientation(coordinate: nil, course: -1, inTrip: false)
        XCTAssertNil(map.ringedCameraID, "к машине — кольцо из списка снято")
    }

    /// Отложенное закрытие от прежней камеры не закрывает лист новой.
    func testStaleCloseKeepsNewCameraOpen() {
        let map = MapState()
        let first = Camera(id: 1_000_012, region: "", city: "", location: "", lat: 41.3,
                           lon: 69.2, type: "Стационар радар", violations: [], needsReview: nil)
        let second = Camera(id: 1_000_013, region: "", city: "", location: "", lat: 41.31,
                            lon: 69.2, type: "Стационар радар", violations: [], needsReview: nil)
        map.select(first)
        let stale = map.cameraSelection.generation
        map.select(second)
        map.closeCameraDetail(generation: stale)
        XCTAssertEqual(map.selectedCamera?.id, second.id)
        XCTAssertTrue(map.cameraSelection.isPresented)
    }

    /// Верх листа камеры живёт, только пока лист показан: закрытие и уход
    /// листа стирают его, а запоздалый замер уехавшего листа не записывается.
    func testCoverTopLivesWithSheet() {
        let map = MapState()
        let camera = Camera(id: 1_000_014, region: "", city: "", location: "", lat: 41.3,
                            lon: 69.2, type: "Стационар радар", violations: [], needsReview: nil)
        map.setCameraCoverTop(500)
        XCTAssertNil(map.cameraCoverTop, "без листа верха листа нет")
        map.select(camera)
        map.setCameraCoverTop(500.4)
        XCTAssertEqual(map.cameraCoverTop, 500)
        map.setCameraCoverTop(.nan)
        XCTAssertNil(map.cameraCoverTop)
        map.setCameraCoverTop(480)
        map.closeCameraDetail()
        XCTAssertNil(map.cameraCoverTop)
        map.setCameraCoverTop(470)
        XCTAssertNil(map.cameraCoverTop, "замер уезжающего листа не возвращает его верх")
        map.cameraDetailDidDismiss()
        XCTAssertNil(map.cameraCoverTop)
    }

    /// Касание мимо камеры при открытом листе закрывает лист, а не открывает
    /// второй поверх; без листа — своё действие.
    func testTapOutsideClosesCameraSheet() {
        let map = MapState()
        let camera = Camera(id: 1_000_015, region: "", city: "", location: "", lat: 41.3,
                            lon: 69.2, type: "Стационар радар", violations: [], needsReview: nil)
        var opened = 0
        map.closeCameraDetailOr { opened += 1 }
        XCTAssertEqual(opened, 1)
        map.select(camera)
        map.closeCameraDetailOr { opened += 1 }
        XCTAssertEqual(opened, 1)
        XCTAssertFalse(map.cameraSelection.isPresented)
    }

    /// В поездке камера из списка снимает слежение не навсегда: через
    /// `phoneFollowReturnSeconds` без касаний карта возвращается к «я»;
    /// касание отодвигает срок, «к себе» и новая команда отменяют.
    func testFollowReturnCountsFromLastTouch() {
        let map = MapState()
        let t0 = Date(timeIntervalSince1970: 1_000)
        map.focus(on: Camera(id: 1_000_003, region: "", city: "", location: "", lat: 41.3, lon: 69.2,
                             type: "Стационар радар", violations: [], needsReview: nil))
        let token = map.armFollowReturn(now: t0)
        XCTAssertEqual(map.followReturnWait(token: token, now: t0, after: 20), 20)
        XCTAssertEqual(map.followReturnWait(token: token, now: t0.addingTimeInterval(25), after: 20), 0)
        map.noteMapTouch(now: t0.addingTimeInterval(15))
        XCTAssertEqual(map.followReturnWait(token: token, now: t0.addingTimeInterval(25), after: 20), 10,
                       "трогали карту — отсчёт заново")
        map.move(to: CLLocationCoordinate2D(latitude: 41.31, longitude: 69.21))
        XCTAssertNil(map.followReturnWait(token: token, now: t0.addingTimeInterval(60), after: 20),
                     "новая команда отменяет прежний возврат")
    }

    func testFollowReturnCancelledWhenAlreadyFollowing() {
        let map = MapState()
        map.releaseToFree()
        let token = map.armFollowReturn(now: Date(timeIntervalSince1970: 0))
        map.cycleOrientation(coordinate: nil, course: -1, inTrip: true)
        XCTAssertNil(map.followReturnWait(token: token, now: Date(timeIntervalSince1970: 100), after: 20))
    }
}
