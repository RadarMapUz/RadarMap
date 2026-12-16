//
//  StreetNameBookTests.swift
//  RadarMapTests
//
//  Имя улицы в манёвре — из файлов поиска (name:ru, как подпись карты), а не
//  своей транслитерацией: снимок 03.12, карточка «Абдулла Кодири» под
//  подписью карты «Абдулла Кадыри». Имена записей — из настоящей клетки
//  Ташкента (road2_262_498_a/_u, сборка 11.12).
//

import CoreLocation
import XCTest
@testable import RadarMap

final class StreetNameBookTests: XCTestCase {

    private typealias Book = StreetNameBook

    private let qodiriyNames = ["Abdulla Qodiriy ko'chasi", "Abdulla Qodiriy Street", "Абдулла Кадыри улица",
                                "Абдулла Кадыри улицаа", "Абдуллы Кодырий улица"]

    private func point(_ lat: Double, _ lon: Double) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: lat, longitude: lon)
    }

    /// Книга адресов: улица → (дом, другие имена).
    private func book(_ streets: [(name: String, at: CLLocationCoordinate2D, aliases: [String])]) -> AddressBook {
        var names: [String: (aliases: [String], old: [String])] = [:]
        for street in streets { names[street.name] = (street.aliases, []) }
        return AddressBook(addresses: streets.map { Address(street: $0.name, house: "1", point: $0.at) },
                           names: names)
    }

    private var tashkent: Book {
        Book([book([(name: "Abdulla Qodiriy ko'chasi", at: point(41.3245, 69.2600),
                     aliases: Array(qodiriyNames.dropFirst()))])])
    }

    // MARK: - Какое имя русское

    func testRussianIsTheFirstRankedCyrillicAlias() {
        XCTAssertEqual(Book.russian(qodiriyNames), "Абдулла Кадыри улица")
        XCTAssertEqual(Book.russian(["Abay ko'chasi", "Абая улица", "Abay street", "Абай улица"]), "Абая улица")
        XCTAssertEqual(Book.russian(["Навои улица", "Navoiy ko'chasi", "Navoi Street"]), "Навои улица",
                       "русское основное имя — когда других русских нет")
        XCTAssertNil(Book.russian(["Beruniy 1-berk koʻchasi"]))
    }

    func testUzbekCyrillicListsAndLatinAreNotRussian() {
        XCTAssertFalse(Book.isRussian("Абдулла Қодирий кўчаси"))
        XCTAssertFalse(Book.isRussian("Навои кучаси"))
        XCTAssertFalse(Book.isRussian("Abdulla Qodiriy Street"))
        XCTAssertFalse(Book.isRussian("Выставочная улица, Университетская улица"))
        XCTAssertFalse(Book.isRussian("Фуркат улица (дублёр)"))
        XCTAssertTrue(Book.isRussian("улица Алишер Навои"))
    }

    func testUzbekIsLatinWithUzbekType() {
        XCTAssertEqual(Book.uzbek(["Навои улица", "Navoiy Street", "Navoiy ko'chasi"]), "Navoiy ko'chasi")
        XCTAssertTrue(Book.isUzbekLatin("Shota Rustaveli 1-berk koʻchasi"))
        XCTAssertFalse(Book.isUzbekLatin("Abdulla Qodiriy Street"))
        XCTAssertFalse(Book.isUzbekLatin("Beruniy shoh"))
    }

    // MARK: - Русское имя во фразе

    func testRussianTypeGoesFirst() {
        XCTAssertEqual(Book.russianDisplay("Абдулла Кадыри улица"), "улица Абдулла Кадыри")
        XCTAssertEqual(Book.russianDisplay("Абдулла Кадыри улица", grammaticalCase: .accusative),
                       "улицу Абдулла Кадыри")
        XCTAssertEqual(Book.russianDisplay("Навои проспект"), "проспект Навои")
        XCTAssertEqual(Book.russianDisplay("Проспект Алишера Навои"), "проспект Алишера Навои")
        XCTAssertEqual(Book.russianDisplay("улица Беруни", grammaticalCase: .accusative), "улицу Беруни")
        XCTAssertEqual(Book.russianDisplay("Фуркат 1-й проезд"), "1-й проезд Фуркат")
        XCTAssertEqual(Book.russianDisplay("Пахтакор-79 улица"), "улица Пахтакор-79")
        XCTAssertEqual(Book.russianDisplay("Московский проспект"), "Московский проспект")
        XCTAssertEqual(Book.russianDisplay("Каракалпакская улица", grammaticalCase: .accusative),
                       "Каракалпакскую улицу")
        XCTAssertEqual(Book.russianDisplay("Малая кольцевая дорога", grammaticalCase: .accusative),
                       "Малую кольцевую дорогу")
        XCTAssertEqual(Book.russianDisplay("Абдулла Кадыри"), "Абдулла Кадыри", "без типа — как есть")
        XCTAssertEqual(Book.russianDisplay("улица"), "улица")
    }

    // MARK: - Словарь

    /// Случай 03.12: та же улица, что подписана на карте, а не «Кодири».
    func testQodiriyMatchesTheMap() {
        XCTAssertEqual(StreetName.display("Abdulla Qodiriy ko'chasi", language: "ru"), "улица Абдулла Кодири",
                       "транслитерация расходится с name:ru — потому и словарь")
        XCTAssertEqual(Book.display("Abdulla Qodiriy ko'chasi", book: tashkent, near: nil, language: "ru"),
                       "улица Абдулла Кадыри")
        XCTAssertEqual(Book.display("Abdulla Qodiriy koʻchasi", book: tashkent, near: point(41.3253, 69.2551),
                                    language: "ru", grammaticalCase: .accusative),
                       "улицу Абдулла Кадыри", "апостроф OSM любого вида")
    }

    func testUnknownStreetFallsBackToTransliteration() {
        XCTAssertEqual(Book.display("Beruniy shoh ko'chasi", book: tashkent, near: nil, language: "ru"),
                       StreetName.display("Beruniy shoh ko'chasi", language: "ru"))
        XCTAssertEqual(Book.display("Abdulla Qodiriy ko'chasi", book: nil, near: nil, language: "ru"),
                       "улица Абдулла Кодири", "файлов поиска нет — как раньше")
        XCTAssertTrue(Book([]).isEmpty)
    }

    func testUzbekKeepsLatinAndReplacesCyrillic() {
        let navoi = Book([book([(name: "Навои улица", at: point(41.31, 69.25),
                                 aliases: ["Navoiy ko'chasi", "Navoi Street"])])])
        XCTAssertEqual(Book.display("Abdulla Qodiriy ko'chasi", book: tashkent, near: nil, language: "uz"),
                       "Abdulla Qodiriy ko'chasi")
        XCTAssertEqual(Book.display("Навои улица", book: navoi, near: nil, language: "uz"), "Navoiy ko'chasi")
        XCTAssertEqual(Book.display("Navoiy ko'chasi", book: navoi, near: nil, language: "ru"), "улица Навои")
    }

    /// Одноимённые улицы двух районов: имя — у ближайшей к манёвру.
    func testNearestStreetWinsAmongNamesakes() {
        let names = Book([
            book([(name: "Navoiy ko'chasi", at: point(41.33, 69.25), aliases: ["Навои проспект"])]),
            book([(name: "Navoiy ko'chasi", at: point(41.20, 69.20), aliases: ["Навои улица"])]),
        ])
        XCTAssertEqual(Book.display("Navoiy ko'chasi", book: names, near: point(41.329, 69.251), language: "ru"),
                       "проспект Навои")
        XCTAssertEqual(Book.display("Navoiy ko'chasi", book: names, near: point(41.201, 69.199), language: "ru"),
                       "улица Навои")
    }

    /// Ближайшая запись без русского имени не прячет русское у соседней.
    func testNearestWithoutRussianDoesNotHideIt() {
        let names = Book([
            book([(name: "Abay ko'chasi", at: point(41.33, 69.25), aliases: ["Abay street"])]),
            book([(name: "Abay ko'chasi", at: point(41.20, 69.20), aliases: ["Абая улица"])]),
        ])
        XCTAssertEqual(Book.display("Abay ko'chasi", book: names, near: point(41.33, 69.25), language: "ru"),
                       "улица Абая")
    }

    /// Файл улиц клетки (`_u`) — тем же словарём; перекрёстки — не улицы.
    func testStreetsFileFeedsTheBookButCrossingsDoNot() throws {
        let json = """
        {"version": 1,
         "streets": [{"n": "Abay ko'chasi", "p": [4132500, 6925500], "c": 4, "a": ["Абай улица", "Абая улица"]}],
         "crossings": {"names": [["Abay", "Абай"], ["Abdulla Qodiriy", "Абдулла Кадыри"]],
                       "at": [[0, 1, 4132520, 6925510]]}}
        """
        let extras = try XCTUnwrap(AddressBook.decodeExtras(Data(json.utf8)))
        let names = Book([AddressBook(addresses: []).adding(extras)])
        XCTAssertEqual(Book.display("Abay ko'chasi", book: names, near: nil, language: "ru"), "улица Абай")
        XCTAssertNil(names.name(for: "Abay × Abdulla Qodiriy", near: nil, language: "ru"))
    }

    // MARK: - Кэш словаря

    /// Ревью 17.12: файл поиска клетки, которого при первой сборке словаря
    /// не было на диске, после скачивания поиском обязан попасть в словарь, а
    /// не ждать смены индекса.
    func testNameBookVersionChangesWhenACellFileLandsOnDisk() {
        let keys = ["road2_262_498_a", "road2_262_498_u"]
        let sha: (String) -> String? = { "sha-\($0)" }
        let saved = Date(timeIntervalSince1970: 1_800_000_000)
        let streetsOnly = RoadNetworkService.nameBookVersion(keys: keys, sha: sha) { $0.hasSuffix("_u") ? saved : nil }
        let both = RoadNetworkService.nameBookVersion(keys: keys, sha: sha) { _ in saved }
        XCTAssertNotEqual(streetsOnly, both, "адреса легли на диск — словарь собирается заново")
        XCTAssertEqual(both, RoadNetworkService.nameBookVersion(keys: keys, sha: sha) { _ in saved },
                       "ничего не изменилось — тот же ключ, файлы заново не читаются")
        let rewritten = RoadNetworkService.nameBookVersion(keys: keys, sha: sha) { _ in saved.addingTimeInterval(60) }
        XCTAssertNotEqual(both, rewritten, "файл перезаписан (битый заменён скачанным) — тоже новая сборка")
    }
}
