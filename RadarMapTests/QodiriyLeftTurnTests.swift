//
//  QodiriyLeftTurnTests.swift
//  RadarMapTests
//
//  Случай Кадыри (план 03.12, М2): Яндекс сказал «налево через 600 м» на
//  Абдуллы Кадыри перед Абая, у нас на экране было «держитесь левее, 2,1 км».
//  Фикстуры — настоящие ответы нашего OSRM (16.12.2026), запрос тот же, что
//  строит OSRMQuery.items: overview=full, geometries=geojson, alternatives=3,
//  steps=true, bearings=<курс>,60, radiuses=35, approaches=unrestricted;curb,
//  annotations=duration,distance.
//    * west — на запад от 69.2625,41.32455 (курс 275) к Алмазару: налево на
//      Абая, на юг;
//    * east — на восток от 69.2490,41.3277 (курс 115) к 69.2558,41.3285:
//      налево на Абая, на север.
//  Оба ответа объявляют левый за ~600 м: правило манёвров его не глушит.
//  Карточка владельца называла следующим манёвром развилку на «Абдулла
//  Кодири» — то есть наш путь шёл дальше по Кадыри, а не через Абая.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class QodiriyLeftTurnTests: XCTestCase {

    private func fixture(_ name: String) throws -> Data {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("Fixtures/\(name).json")
        return try Data(contentsOf: url)
    }

    private func steps(_ name: String, names: StreetNameBook? = nil) async throws -> [RouteStep] {
        let data = try fixture(name)
        let variants = await RouteService.parseOSRM(data, language: "ru", stopName: nil, names: names)
        let unwrapped = try XCTUnwrap(variants)
        XCTAssertEqual(unwrapped.count, 1, "у этого места сервер дал один вариант")
        return try XCTUnwrap(unwrapped.first).steps
    }

    /// Книга клетки с одной улицей Абая — как в файле поиска: основное имя и
    /// другие нынешние по рангу.
    private var abayBook: StreetNameBook {
        let book = AddressBook(
            addresses: [Address(street: "Abay ko'chasi", house: "1",
                                point: CLLocationCoordinate2D(latitude: 41.3240, longitude: 69.2549))],
            names: ["Abay ko'chasi": (aliases: ["Абая улица", "Abay street", "Абай улица"], old: [])])
        return StreetNameBook([book])
    }

    func testLeftOntoAbayIsTheFirstManeuverAboutSixHundredMetersAhead() async throws {
        for name in ["osrm_qodiriy_abay_west", "osrm_qodiriy_abay_east"] {
            let built = try await steps(name)
            let first = try XCTUnwrap(built.first, name)
            XCTAssertEqual(first.kind, .left, name)
            XCTAssertTrue(first.text.hasPrefix(String(localized: "поверните налево")), "\(name): \(first.text)")
            XCTAssertEqual(first.street, "Abay ko'chasi", name)
            XCTAssertEqual(first.distanceAlong, 615, accuracy: 25, name)
            XCTAssertEqual(RouteService.firstStepAhead(built, along: 0), 0, "\(name): на старте карточка — этот левый")
            XCTAssertFalse(built.contains { $0.isFork || $0.kind == .slightLeft }, "\(name): «держитесь левее» здесь нет")
        }
    }

    /// Голос: с места старта левый уже в окне дальней фразы — «Через 600
    /// метров — поверните налево…», то же число, что у Яндекса.
    func testLeftIsVoicedFromTheStart() async throws {
        for name in ["osrm_qodiriy_abay_west", "osrm_qodiriy_abay_east"] {
            let built = try await steps(name)
            let first = try XCTUnwrap(built.first, name)
            let earlyCall = try XCTUnwrap(first.kind).deservesEarlyCall
            XCTAssertEqual(RouteService.voiceStage(distance: first.distanceAlong, spoken: 3, earlyCall: earlyCall), 2, name)
            XCTAssertEqual(RouteService.spokenMeters(first.distanceAlong, far: true), 600, name)
        }
    }

    /// Имя улицы во фразе — из словаря (name:ru, как на карте), а не
    /// транслитерация «улица Абай».
    func testStreetNameComesFromTheBook() async throws {
        let turn = String(localized: "поверните налево")
        let plainSteps = try await steps("osrm_qodiriy_abay_west")
        let plain = try XCTUnwrap(plainSteps.first)
        XCTAssertEqual(plain.text, turn + String(format: String(localized: " на %@"), "улицу Абай"))
        let namedSteps = try await steps("osrm_qodiriy_abay_west", names: abayBook)
        let named = try XCTUnwrap(namedSteps.first)
        XCTAssertEqual(named.text, turn + String(format: String(localized: " на %@"), "улицу Абая"))
        XCTAssertEqual(named.shortText, turn)
        XCTAssertEqual(named.street, "Abay ko'chasi", "сырое имя OSM — для подписи карты в машине")
    }
}
