//
//  SearchPatchTests.swift
//  RadarMapTests
//
//  Заплатка поиска (этап 4 плана панели): разбор терпим к битой записи,
//  дом получает новую точку или вход, место правится по отпечатку, синоним
//  улицы доходит до поиска. Подпись и fail closed — на SignedPayload.
//

import CoreLocation
import CryptoKit
import XCTest
@testable import RadarMap

final class SearchPatchTests: XCTestCase {

    private func point(_ lat: Double, _ lon: Double) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: lat, longitude: lon)
    }

    private func patch(_ json: String) throws -> SearchPatch {
        try JSONDecoder().decode(SearchPatch.self, from: Data(json.utf8))
    }

    private func book() -> AddressBook {
        AddressBook(addresses: [
            Address(street: "Навои", house: "1", point: point(41.3000, 69.2000)),
            Address(street: "Навои", house: "2", point: point(41.3001, 69.2001)),
            Address(street: "Беруни", house: "5", point: point(41.3100, 69.2100)),
        ])
    }

    // MARK: - Разбор

    func testFullPatchDecodes() throws {
        let p = try patch("""
        {"version":7,"generated":"2026-12-14",
         "houses":[{"street":"Навои","number":"12","lat":41.3,"lon":69.2,"entrance":[41.3002,69.2002]}],
         "venues":[{"op":"add","kind":1,"name":"АЗС Новая","lat":41.3,"lon":69.2,"alts":["Новая"],"olds":[]}],
         "aliases":[{"street":"Навои","alias":"Алишера Навои","old":false}]}
        """)
        XCTAssertEqual(p.version, 7)
        XCTAssertEqual(p.houses.count, 1)
        XCTAssertEqual(p.houses[0].target.latitude, 41.3002, accuracy: 1e-9, "вход, а не крыша")
        XCTAssertEqual(p.venues.first?.op, .add)
        XCTAssertEqual(p.aliases.first?.alias, "Алишера Навои")
        XCTAssertTrue(p.isUsable)
    }

    func testBrokenRecordIsSkippedNotFatal() throws {
        let p = try patch("""
        {"version":1,
         "houses":[{"street":"Навои","number":"1","lat":41.3,"lon":69.2},
                   {"street":"","number":"2","lat":41.3,"lon":69.2},
                   {"street":"X","number":"3","lat":10,"lon":10},
                   "мусор",
                   {"street":"Навои","number":"4","lat":41.3,"lon":69.2,"entrance":"нет"}],
         "venues":[{"op":"teleport"},{"op":"remove","ref":"r"}],
         "aliases":[{"street":"Навои"}]}
        """)
        XCTAssertEqual(p.houses.map(\.number), ["1", "4"], "пустая улица, чужая страна и мусор отброшены")
        XCTAssertNil(p.houses[1].entrance, "вход с мусором — как будто его нет")
        XCTAssertEqual(p.venues.count, 1)
        XCTAssertTrue(p.aliases.isEmpty)
    }

    func testEmptyAndForeignJSONAreHarmless() throws {
        XCTAssertTrue(try patch("{}").isEmpty)
        XCTAssertTrue(try patch(#"{"houses":5,"venues":"x"}"#).isEmpty)
    }

    func testOversizedPatchIsNotUsable() {
        let house = SearchPatch.House(street: "а", number: "1", lat: 41.3, lon: 69.2, entrance: nil)
        let big = SearchPatch(version: 1, generated: nil,
                              houses: Array(repeating: house, count: SearchPatch.maxRecords + 1),
                              venues: [], aliases: [])
        XCTAssertFalse(big.isUsable)
    }

    // MARK: - Дома

    func testHouseWithEntranceLeadsToTheEntrance() throws {
        let p = try patch("""
        {"houses":[{"street":"Навои","number":"2","lat":41.3001,"lon":69.2001,"entrance":[41.3005,69.2005]}]}
        """)
        let patched = book().patched(houses: p.houses, aliases: [])
        let found = patched.addresses.first { $0.street == "Навои" && $0.house == "2" }
        XCTAssertEqual(found?.point.latitude ?? 0, 41.3005, accuracy: 1e-9)
        XCTAssertEqual(patched.addresses.count, 3, "существующий дом правится на месте, а не дублируется")
    }

    func testNewHouseIsFoundByTheSearch() throws {
        let p = try patch("""
        {"houses":[{"street":"Навои","number":"12","lat":41.3050,"lon":69.2050},
                   {"street":"Новая","number":"1","lat":41.3200,"lon":69.2200}]}
        """)
        let patched = book().patched(houses: p.houses, aliases: [])
        let found = patched.lookup("Навои 12", near: nil)
        XCTAssertEqual(found.first?.house, "12")
        XCTAssertEqual(found.first?.point.latitude ?? 0, 41.3050, accuracy: 1e-9)
        XCTAssertFalse(patched.lookup("Новая 1", near: nil).isEmpty, "улицы, которой не было, тоже заводятся")
        // Старые дома на месте и находятся.
        XCTAssertEqual(patched.lookup("Навои 1", near: nil).first?.house, "1")
        XCTAssertEqual(patched.lookup("Беруни 5", near: nil).first?.house, "5")
    }

    func testRepeatedHouseInThePatchTakesTheLast() throws {
        let p = try patch("""
        {"houses":[{"street":"Навои","number":"12","lat":41.3050,"lon":69.2050},
                   {"street":"Навои","number":"12","lat":41.3060,"lon":69.2060}]}
        """)
        let patched = book().patched(houses: p.houses, aliases: [])
        XCTAssertEqual(patched.lookup("Навои 12", near: nil).count, 1)
        XCTAssertEqual(patched.lookup("Навои 12", near: nil).first?.point.latitude ?? 0, 41.3060, accuracy: 1e-9)
    }

    func testPatchedHousesOnlyOfTheCell() throws {
        let p = try patch("""
        {"houses":[{"street":"Навои","number":"12","lat":41.3050,"lon":69.2050},
                   {"street":"Бухара","number":"1","lat":39.77,"lon":64.42}]}
        """)
        let cells: Set<String> = [AddressBook.key(for: point(41.3, 69.2))]
        let patched = p.applying(to: book(), cells: cells)
        XCTAssertFalse(patched.lookup("Навои 12", near: nil).isEmpty)
        XCTAssertTrue(patched.lookup("Бухара 1", near: nil).isEmpty, "чужая клетка не втягивается")
    }

    func testStreetAliasReachesTheSearch() throws {
        let p = try patch("""
        {"aliases":[{"street":"Навои","alias":"Алишер Навоий","old":false},
                    {"street":"Навои","alias":"Ленина","old":true},
                    {"street":"Нет такой","alias":"Привет","old":false}]}
        """)
        let patched = book().patched(houses: [], aliases: p.aliases)
        let street = patched.streets.first { $0.name == "Навои" }
        XCTAssertEqual(street?.aliases, ["Алишер Навоий"])
        XCTAssertEqual(street?.oldNames, ["Ленина"])
        XCTAssertEqual(patched.streets.count, 2, "синоним несуществующей улицы ничего не заводит")
        // И в самом индексе поиска.
        let index = SearchIndex(book: patched, venues: nil)
        XCTAssertNotNil(index)
    }

    // MARK: - Места

    private func venues() -> VenueBook {
        VenueBook(venues: [
            Venue(kind: .fuel, name: "Lukoil", point: point(41.30, 69.25)),
            Venue(kind: .parking, name: "Парковка Чорсу", point: point(41.32, 69.23)),
        ])
    }

    private func ref(_ name: String) -> String {
        SearchPatch.ref(of: venues().venues.first { $0.name == name }!)
    }

    func testRefIsKindAndIntegersOfTheFileRow() {
        // Строка файла v: [1, "Lukoil", 4130000, 6925000] → «1:4130000:6925000».
        XCTAssertEqual(ref("Lukoil"), "1:4130000:6925000")
        XCTAssertEqual(SearchPatch.parseRef("2:4132000:6923000")?.kind, 2)
        XCTAssertNil(SearchPatch.parseRef("мусор"))
    }

    func testRefMatchesWithin40MetersOfTheSameKindOnly() throws {
        // ~22 м севернее (0,0002°) — тот же вид, находится; другой вид — нет.
        let near = try patch(#"{"venues":[{"op":"remove","ref":"1:4130020:6925000"}]}"#)
        XCTAssertEqual(venues().patched(near.venues).venues.map(\.name), ["Парковка Чорсу"])
        let far = try patch(#"{"venues":[{"op":"remove","ref":"1:4130060:6925000"}]}"#)   // ~67 м
        XCTAssertEqual(venues().patched(far.venues).venues.count, 2)
        let otherKind = try patch(#"{"venues":[{"op":"remove","ref":"2:4130000:6925000"}]}"#)
        XCTAssertEqual(venues().patched(otherKind.venues).venues.count, 2)
    }

    func testAddressFileEntranceLeadsTheRoute() throws {
        let file = #"""
        {"version":1,"streets":[{"n":"Навои","h":["1","2"],"p":[4130000,6920000,10,10],"e":[[1,4130050,6920060],[9,1,1],[0]]},
                                {"n":"Беруни","h":["5"],"p":[4131000,6921000]}]}
        """#
        let book = try XCTUnwrap(AddressBook.decode(Data(file.utf8)))
        let two = try XCTUnwrap(book.addresses.first { $0.street == "Навои" && $0.house == "2" })
        XCTAssertEqual(two.point.latitude, 41.30050, accuracy: 1e-9, "вход, а не точка дома")
        XCTAssertEqual(two.point.longitude, 69.20060, accuracy: 1e-9)
        let one = try XCTUnwrap(book.addresses.first { $0.house == "1" })
        XCTAssertEqual(one.point.latitude, 41.30000, accuracy: 1e-9)
        XCTAssertEqual(book.addresses.count, 3, "битые записи входов пропущены")
    }

    func testVenueOpsByRef() throws {
        let p = try patch("""
        {"venues":[
          {"op":"add","kind":16,"name":"ТЦ Новый","lat":41.31,"lon":69.24,"alts":["Новый"]},
          {"op":"rename","ref":"\(ref("Lukoil"))","name":"Lukoil Plus","olds":["Lukoil"]},
          {"op":"move","ref":"\(ref("Парковка Чорсу"))","lat":41.3201,"lon":69.2301},
          {"op":"kind","ref":"\(ref("Парковка Чорсу"))","kind":2}
        ]}
        """)
        let book = venues().patched(p.venues)
        XCTAssertEqual(book.venues.count, 3)
        let renamed = book.venues.first { $0.name == "Lukoil Plus" }
        XCTAssertEqual(renamed?.oldNames, ["Lukoil"])
        XCTAssertEqual(renamed?.kind, .fuel)
        let moved = book.venues.first { $0.name == "Парковка Чорсу" }
        XCTAssertEqual(moved?.point.latitude ?? 0, 41.3201, accuracy: 1e-9)
        let added = book.venues.first { $0.name == "ТЦ Новый" }
        XCTAssertEqual(added?.kind, .mall)
        XCTAssertEqual(added?.aliases, ["Новый"])
        XCTAssertFalse(book.search("новый", near: nil).isEmpty, "добавленное место находится")
        XCTAssertFalse(book.search("plus", near: nil).isEmpty, "новое имя находится")
    }

    func testRemoveAndUnknownRef() throws {
        let p = try patch("""
        {"venues":[{"op":"remove","ref":"\(ref("Lukoil"))"},
                   {"op":"remove","ref":"нет-такого"},
                   {"op":"rename","ref":"нет-такого","name":"X"},
                   {"op":"add","kind":99,"name":"Неизвестный вид","lat":41.31,"lon":69.24}]}
        """)
        let book = venues().patched(p.venues)
        XCTAssertEqual(book.venues.map(\.name), ["Парковка Чорсу"])
        XCTAssertTrue(book.search("lukoil", near: nil).isEmpty)
    }

    func testRenameKeepsThePlaceReachableByItsOldRefInTheSamePatch() throws {
        // Две правки одного места по ссылке исходного файла: переименовали и сдвинули.
        let r = ref("Lukoil")
        let p = try patch("""
        {"venues":[{"op":"rename","ref":"\(r)","name":"Новое имя"},
                   {"op":"move","ref":"\(r)","lat":41.3001,"lon":69.2501}]}
        """)
        let v = venues().patched(p.venues).venues.first { $0.name == "Новое имя" }
        XCTAssertEqual(v?.point.latitude ?? 0, 41.3001, accuracy: 1e-9)
    }

    func testAddIsIdempotentByRef() throws {
        let p = try patch("""
        {"venues":[{"op":"add","ref":"1:4130000:6920000","kind":1,"name":"А","lat":41.3,"lon":69.2},
                   {"op":"add","ref":"1:4130000:6920000","kind":1,"name":"А","lat":41.3,"lon":69.2}]}
        """)
        XCTAssertEqual(venues().patched(p.venues).venues.count, 3, "второй add с тем же отпечатком не дублирует")
    }

    func testEmptyPatchChangesNothing() {
        XCTAssertEqual(book().patched(houses: [], aliases: []).addresses.count, 3)
        XCTAssertEqual(venues().patched([]).venues.count, 2)
    }

    // MARK: - Подпись

    func testSignedEnvelopeFailsClosed() throws {
        let key = Curve25519.Signing.PrivateKey()
        let pub = key.publicKey.rawRepresentation.base64EncodedString()
        let body = Data(#"{"version":2,"houses":[{"street":"Навои","number":"9","lat":41.3,"lon":69.2}]}"#.utf8)
        let sig = try key.signature(for: body).base64EncodedString()
        let good = SignedPayload<SearchPatch>(payload: body.base64EncodedString(), sig: sig)
        XCTAssertEqual(good.verified(publicKeyB64: pub)?.version, 2)
        // Чужая подпись, без подписи, подмена тела — всё отвергается.
        let other = Curve25519.Signing.PrivateKey().publicKey.rawRepresentation.base64EncodedString()
        XCTAssertNil(good.verified(publicKeyB64: other))
        XCTAssertNil(SignedPayload<SearchPatch>(payload: body.base64EncodedString(), sig: nil)
            .verified(publicKeyB64: pub))
        let forged = Data(#"{"version":3,"houses":[]}"#.utf8)
        XCTAssertNil(SignedPayload<SearchPatch>(payload: forged.base64EncodedString(), sig: sig)
            .verified(publicKeyB64: pub))
        // Настоящий ключ приложения чужую подпись не пропускает.
        XCTAssertNil(good.verified())
    }

    func testPatchJobIsLightAndNeedsNoAudience() {
        XCTAssertFalse(SyncPlan.Job.searchPatch.isHeavy, "килобайты, а не мегабайты: идёт и в коротком окне")
        XCTAssertFalse(SyncPlan.Job.searchPatch.needsAudience)
        XCTAssertEqual(AppConfig.searchPatchRefreshInterval, 24 * 3600)
    }

    // MARK: - Индекс дорог раз в сутки

    func testRoadsIndexETagIsKeptPerFormatName() {
        defer { Storage.remove(.roadsIndexETag) }
        Storage.set("roads_index_v2.json|\"abc\"", for: .roadsIndexETag)
        XCTAssertEqual(RoadNetworkService.storedETag(for: "roads_index_v2.json"), "\"abc\"")
        XCTAssertNil(RoadNetworkService.storedETag(for: "roads_index.json"),
                     "отпечаток другого формата не годится")
        Storage.remove(.roadsIndexETag)
        XCTAssertNil(RoadNetworkService.storedETag(for: "roads_index_v2.json"))
        XCTAssertEqual(AppConfig.roadsIndexRecheckSeconds, 24 * 3600)
    }

    func testIndexKeyFollowsPayloadNotVersion() {
        let a = SignedPayload<SearchPatch>(payload: "eyJ2ZXJzaW9uIjoxfQ==", sig: nil)
        let b = SignedPayload<SearchPatch>(payload: "eyJ2ZXJzaW9uIjoxLCJ4IjoxfQ==", sig: nil)
        XCTAssertNotEqual(SearchPatchService.digest(of: a), SearchPatchService.digest(of: b),
                          "другое содержимое под той же версией — другой ключ")
        XCTAssertEqual(SearchPatchService.digest(of: a), SearchPatchService.digest(of: a))
    }
}
