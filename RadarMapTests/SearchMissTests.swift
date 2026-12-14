//
//  SearchMissTests.swift
//  RadarMapTests
//
//  «Сообщить, что адреса нет» (этап 4 плана панели): на сервер уходят ровно
//  два поля — текст запроса и клетка поиска 0,5°. Точка водителя, устройство
//  и время не попадают в отчёт; запрос вне 3–60 знаков или без единой буквы
//  не отправляется.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class SearchMissTests: XCTestCase {

    private let tashkent = CLLocationCoordinate2D(latitude: 41.3111, longitude: 69.2797)

    func testBodyHasExactlyQAndCell() throws {
        let body = try XCTUnwrap(SearchMiss.body(query: "  Навои   12 ", coordinate: tashkent))
        XCTAssertEqual(body.q, "Навои 12", "лишние пробелы схлопнуты")
        XCTAssertEqual(Set(body.json.keys), ["q", "cell"], "ничего сверх двух полей")
    }

    func testCellIsHalfDegreeRowColumn() {
        // (41.3111 + 90) / 0.5 = 262.6 → 262; (69.2797 + 180) / 0.5 = 498.56 → 498
        XCTAssertEqual(SearchMiss.cell(for: tashkent), "262_498")
        // Та же клетка, что у ключа файлов поиска: «row_col_a».
        XCTAssertEqual(AddressBook.key(for: tashkent), SearchMiss.cell(for: tashkent) + "_a")
    }

    func testCellDoesNotLeakThePoint() {
        let other = CLLocationCoordinate2D(latitude: 41.4999, longitude: 69.0001)
        XCTAssertEqual(SearchMiss.cell(for: other), SearchMiss.cell(for: tashkent),
                       "две точки одного города дают одну клетку: точка не восстанавливается")
        let json = String(data: try! JSONSerialization.data(withJSONObject:
            SearchMiss.body(query: "Навои 12", coordinate: tashkent)!.json), encoding: .utf8)!
        XCTAssertFalse(json.contains("41.31"))
        XCTAssertFalse(json.contains("69.27"))
        for key in ["lat", "lon", "device", "uuid", "time", "date", "coordinate"] {
            XCTAssertFalse(json.lowercased().contains("\"\(key)"), key)
        }
    }

    func testQueryLengthBounds() {
        XCTAssertNil(SearchMiss.cleaned("ab"), "короче 3")
        XCTAssertNil(SearchMiss.cleaned(" ab "), "пробелы не считаются")
        XCTAssertEqual(SearchMiss.cleaned("abc"), "abc")
        XCTAssertNotNil(SearchMiss.cleaned(String(repeating: "я", count: 60)))
        XCTAssertNil(SearchMiss.cleaned(String(repeating: "я", count: 61)), "длиннее 60 не режем, а не шлём")
    }

    func testDigitsOnlyIsNeverSent() {
        XCTAssertNil(SearchMiss.cleaned("12345"))
        XCTAssertNil(SearchMiss.cleaned("+998 90 123 45 67"), "телефон")
        XCTAssertNil(SearchMiss.cleaned("8600 1234 5678 9012"), "номер карты")
        XCTAssertNotNil(SearchMiss.cleaned("Навои 12"))
        XCTAssertNotNil(SearchMiss.cleaned("12 Навои"))
    }

    func testNoCoordinateNoReport() {
        XCTAssertNil(SearchMiss.body(query: "Навои 12", coordinate: nil))
        XCTAssertNil(SearchMiss.body(query: "ab", coordinate: tashkent))
    }

    // MARK: - Счётчик пустых выдач

    func testSearchEmptyCounterIsAPlainNumber() throws {
        var stats = UsageStats(day: "2026-12-14")
        stats.searchEmpty = 3
        let tree = try XCTUnwrap(JSONSerialization.jsonObject(
            with: JSONEncoder().encode(stats)) as? [String: Any])
        XCTAssertEqual(tree["searchEmpty"] as? Int, 3)
    }

    func testOldStatsFileWithoutSearchEmptyStillReads() throws {
        let old = #"{"day":"2026-12-13","trips":2}"#
        let stats = try JSONDecoder().decode(UsageStats.self, from: Data(old.utf8))
        XCTAssertEqual(stats.searchEmpty, 0)
        XCTAssertEqual(stats.trips, 2)
    }

    func testPhoneAndCardLookingQueriesAreNotSent() {
        XCTAssertNil(SearchMiss.cleaned("+998 90 123 45 67"), "телефон: цифр больше половины")
        XCTAssertNil(SearchMiss.cleaned("карта 8600 1234 5678 9012"), "серия цифр с пробелами")
        XCTAssertNil(SearchMiss.cleaned("тел 123-456 дом"), "серия через дефис")
        XCTAssertNil(SearchMiss.cleaned("а 12345 6"), "цифр больше половины")
        XCTAssertEqual(SearchMiss.cleaned("Навои 12"), "Навои 12")
        XCTAssertEqual(SearchMiss.cleaned("улица Амира Темура дом 105 кв 12"), "улица Амира Темура дом 105 кв 12",
                       "числа, разорванные словами, остаются адресом")
    }
}
