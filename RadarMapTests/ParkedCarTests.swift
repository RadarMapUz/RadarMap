//
//  ParkedCarTests.swift
//  RadarMapTests
//
//  «Где машина» (12б.1): паркует только точный конец поездки за рулём и не
//  у Дома/Работы, показ — отойдя и выждав, сброс — вернувшись к машине,
//  уехав на ней или через трое суток.
//

import XCTest
import CoreLocation
@testable import RadarMap

final class ParkedCarTests: XCTestCase {
    private let car = CLLocationCoordinate2D(latitude: 41.3111, longitude: 69.2797)
    private let t0 = Date(timeIntervalSince1970: 1_800_000_000)

    /// Точка в `meters` к северу от машины.
    private func north(_ meters: Double) -> CLLocationCoordinate2D {
        GeoMath.destination(from: car, bearing: 0, distanceMeters: meters)
    }

    private func fix(accuracy: Double, at seconds: TimeInterval = 0, north meters: Double = 0) -> ParkedCar.Fix {
        let point = north(meters)
        return ParkedCar.Fix(lat: point.latitude, lon: point.longitude, accuracy: accuracy,
                             at: t0.addingTimeInterval(seconds))
    }

    private func parked() -> ParkedCar {
        ParkedCar.park(lastDriven: fix(accuracy: 8), asPassenger: false, now: t0)!
    }

    func testOnlyPreciseDriverEndParks() {
        XCTAssertNotNil(ParkedCar.park(lastDriven: fix(accuracy: 30), asPassenger: false, now: t0))
        XCTAssertNil(ParkedCar.park(lastDriven: fix(accuracy: 31), asPassenger: false, now: t0),
                     "плохая точность не паркует")
        XCTAssertNil(ParkedCar.park(lastDriven: fix(accuracy: 8), asPassenger: true, now: t0),
                     "пассажир машину не ставил")
        XCTAssertNil(ParkedCar.park(lastDriven: nil, asPassenger: false, now: t0),
                     "в поездке ни разу не ехали — машины нет")
        XCTAssertNil(ParkedCar.park(lastDriven: fix(accuracy: -1), asPassenger: false, now: t0),
                     "неизвестная точность — не точная")
    }

    /// «Стоп» на ходу — не парковка: машина едет дальше с человеком внутри,
    /// и точка нажатия через две минуты стала бы «Машина · 1,5 км» за спиной
    /// (ревью 14.1). Автостоп приходит на стоянке — спидометр там ноль.
    func testStopWhileDrivingDoesNotPark() {
        XCTAssertNil(ParkedCar.park(lastDriven: fix(accuracy: 8), asPassenger: false, speedKmh: 45, now: t0))
        XCTAssertNotNil(ParkedCar.park(lastDriven: fix(accuracy: 8), asPassenger: false, speedKmh: 0, now: t0),
                        "автостоп через три минуты стоянки")
        XCTAssertNotNil(ParkedCar.park(lastDriven: fix(accuracy: 8), asPassenger: false, speedKmh: 5, now: t0),
                        "«Стоп» рукой, уже отходя от машины")
    }

    func testWalkingIsNotDriving() {
        XCTAssertFalse(ParkedCar.isDriving(speedKmh: 6), "пешком от машины — не точка машины")
        XCTAssertFalse(ParkedCar.isDriving(speedKmh: 11), "бег — тоже")
        XCTAssertTrue(ParkedCar.isDriving(speedKmh: 15))
    }

    func testShownOnlyAwayAndAfterWait() {
        var spot = parked()
        XCTAssertEqual(spot.update(here: north(20), now: t0.addingTimeInterval(600)), .hidden(recheckIn: nil),
                       "у машины — не показываем")
        let early = spot.update(here: north(400), now: t0.addingTimeInterval(60))
        XCTAssertEqual(early, .hidden(recheckIn: 60), "отошли, но двух минут нет — перепроверить через минуту")
        guard case .shown(let meters, let bearing) = spot.update(here: north(400), now: t0.addingTimeInterval(130)) else {
            return XCTFail("отошли и выждали — показываем")
        }
        XCTAssertEqual(meters, 400, accuracy: 3)
        XCTAssertEqual(bearing, 180, accuracy: 1, "машина к югу от нас")
        XCTAssertEqual(spot.update(here: north(100), now: t0.addingTimeInterval(200)), .hidden(recheckIn: nil),
                       "ближе 150 м — машину видно глазами")
    }

    func testReturnToCarExpiresOnlyAfterLeaving() {
        var spot = parked()
        XCTAssertNotEqual(spot.update(here: north(10), now: t0.addingTimeInterval(300)), .expired,
                          "сразу после парковки человек стоит рядом — это не возвращение")
        XCTAssertFalse(spot.hasLeft)
        _ = spot.update(here: north(300), now: t0.addingTimeInterval(400))
        XCTAssertTrue(spot.hasLeft)
        XCTAssertEqual(spot.update(here: north(25), now: t0.addingTimeInterval(1800)), .expired,
                       "вернулись к машине — точку забыть")
    }

    func testExpiresAfterThreeDays() {
        var spot = parked()
        XCTAssertEqual(spot.update(here: nil, now: t0.addingTimeInterval(3 * 24 * 3600)), .expired)
        var fresh = parked()
        XCTAssertEqual(fresh.update(here: nil, now: t0.addingTimeInterval(3600)), .hidden(recheckIn: nil),
                       "без позиции — молчим, но точку храним")
    }

    func testHintStepsAndArrow() {
        XCTAssertEqual(ParkedCar.Hint(meters: 347, bearing: 93).meters, 350)
        XCTAssertEqual(ParkedCar.Hint(meters: 1_249, bearing: 93).meters, 1_200)
        XCTAssertEqual(ParkedCar.Hint(meters: 347, bearing: 93).bearing, 90)
        XCTAssertEqual(ParkedCar.Hint(meters: 347, bearing: 357).bearing, 0, "360 — это север")
        XCTAssertEqual(ParkedCar.arrowRotation(bearing: 90, mapDirection: 0), 90)
        XCTAssertEqual(ParkedCar.arrowRotation(bearing: 10, mapDirection: 40), 330,
                       "карта повёрнута — стрелка туда же, где метка машины")
    }

    /// Въезд в паркинг: последние метры GPS грубеет (40–60 м), и раньше
    /// такой фикс затирал точный — метки не было вовсе.
    func testCoarseFixRightAfterPreciseKeepsPrecise() {
        let street = fix(accuracy: 8, at: 0)
        let ramp = fix(accuracy: 55, at: 20, north: 120)
        let kept = ParkedCar.driven(previous: street, next: ramp)
        XCTAssertEqual(kept, street, "грубый фикс на въезде — держим точку с улицы")
        XCTAssertNotNil(ParkedCar.park(lastDriven: kept, asPassenger: false, now: t0))
    }

    func testLongCoarseDrivingForgetsPrecise() {
        let street = fix(accuracy: 8, at: 0)
        let later = fix(accuracy: 55, at: 31, north: 300)
        XCTAssertEqual(ParkedCar.driven(previous: street, next: later), later,
                       "полминуты грубой езды — где машина, уже неизвестно")
        XCTAssertNil(ParkedCar.park(lastDriven: later, asPassenger: false, now: t0))
    }

    func testPreciseFixAlwaysReplaces() {
        let a = fix(accuracy: 8, at: 0)
        let b = fix(accuracy: 12, at: 5, north: 40)
        XCTAssertEqual(ParkedCar.driven(previous: a, next: b), b)
        let coarse = fix(accuracy: 55, at: 0)
        XCTAssertEqual(ParkedCar.driven(previous: coarse, next: b), b)
        XCTAssertEqual(ParkedCar.driven(previous: nil, next: coarse), coarse,
                       "без точного держать нечего")
    }

    /// У дома и работы машина на своём месте — «Машина · 400 м» по дороге
    /// в магазин была бы шумом.
    func testNoMarkAtOwnPlaces() {
        let home = north(150)
        XCTAssertNil(ParkedCar.park(lastDriven: fix(accuracy: 8), asPassenger: false,
                                    ownPlaces: [home], now: t0), "стоянка во дворе — 150 м от адреса")
        XCTAssertNotNil(ParkedCar.park(lastDriven: fix(accuracy: 8), asPassenger: false,
                                       ownPlaces: [north(600)], now: t0), "через квартал — уже чужое место")
    }

    /// Ручной режим: подошли к машине (в паркинге GPS не дотягивает до 30 м)
    /// и поехали без поездки — метка не должна ехать с нами.
    func testDrivingOffFromCarExpires() {
        var spot = parked()
        _ = spot.update(here: north(500), now: t0.addingTimeInterval(600))
        XCTAssertTrue(spot.hasLeft)
        XCTAssertNotEqual(spot.update(here: north(70), speedKmh: 4, now: t0.addingTimeInterval(3600)), .expired,
                          "подходим пешком в паркинге — 70 м, ещё не «вернулись»")
        XCTAssertEqual(spot.update(here: north(250), speedKmh: 30, now: t0.addingTimeInterval(3780)), .expired,
                       "через три минуты на скорости машины — уехали на ней")
    }

    func testDrivingRightAfterParkingExpires() {
        var spot = parked()
        XCTAssertEqual(spot.update(here: north(200), speedKmh: 25, now: t0.addingTimeInterval(120)), .expired,
                       "автостоп в пробке, тронулись — человек в машине")
    }

    func testTaxiLongAfterLeavingKeepsMark() {
        var spot = parked()
        _ = spot.update(here: north(500), now: t0.addingTimeInterval(600))
        XCTAssertNotEqual(spot.update(here: north(900), speedKmh: 40, now: t0.addingTimeInterval(3600)), .expired,
                          "час спустя едем вдали от машины — такси, машина стоит")
        XCTAssertNotEqual(spot.update(here: north(60), speedKmh: 9, now: t0.addingTimeInterval(3700)), .expired,
                          "рядом с машиной пешком или бегом — не съезд")
    }

    /// Такси или автобус проезжает в 60 м от машины час спустя — метка жива.
    func testTaxiPassingRightByTheCarKeepsMark() {
        var spot = parked()
        _ = spot.update(here: north(500), now: t0.addingTimeInterval(600))
        XCTAssertNotEqual(spot.update(here: north(60), speedKmh: 40, now: t0.addingTimeInterval(3600)), .expired,
                          "проезд мимо машины на скорости — не съезд на ней")
        XCTAssertNotEqual(spot.update(here: north(40), speedKmh: 40, now: t0.addingTimeInterval(3610)), .expired,
                          "и следующий фикс того же проезда — тоже")
    }

    func testCoarsePositionDecidesNothing() {
        var spot = parked()
        XCTAssertEqual(spot.update(here: nil, speedKmh: 40, now: t0.addingTimeInterval(60)), .hidden(recheckIn: nil),
                       "без точной позиции скорость не повод снимать метку")
    }

    func testOldStoredPointDecodes() throws {
        let old = #"{"lat":41.3111,"lon":69.2797,"parkedAt":0,"hasLeft":true}"#
        let spot = try JSONDecoder().decode(ParkedCar.self, from: Data(old.utf8))
        XCTAssertTrue(spot.hasLeft)
        XCTAssertNil(spot.nearAt, "точка прошлой сборки без отметки «были рядом»")
    }

    func testSurvivesStorageRoundTrip() throws {
        var spot = parked()
        _ = spot.update(here: north(500), now: t0.addingTimeInterval(200))
        _ = spot.update(here: north(50), now: t0.addingTimeInterval(900))
        XCTAssertNotNil(spot.nearAt)
        let data = try JSONEncoder().encode(spot)
        XCTAssertEqual(try JSONDecoder().decode(ParkedCar.self, from: data), spot)
    }
}
