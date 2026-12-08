//
//  SettingsSearchTests.swift
//  RadarMapTests
//

import XCTest
@testable import RadarMap

final class SettingsSearchTests: XCTestCase {
    private let entries = [
        SettingsSearchEntry(title: "Подсказки поворотов", page: "Маршрут и погода", route: "route",
                            keywords: ["голос", "навигация"]),
        SettingsSearchEntry(title: "Голос диктора", page: "Камеры и звук", route: "alerts"),
        SettingsSearchEntry(title: "Голос о превышении", page: "Камеры и звук", route: "alerts"),
        SettingsSearchEntry(title: "Язык · Til", page: "Настройки", route: "language", keywords: ["Oʻzbekcha"]),
        SettingsSearchEntry(title: "Тёмная тема", page: "Карта и тема", route: "map"),
    ]

    func testEmptyQueryFindsNothing() {
        XCTAssertTrue(SettingsSearch.filter(entries, query: "  ").isEmpty)
    }

    func testTitleMatchesComeBeforeKeywords() {
        let titles = SettingsSearch.filter(entries, query: "Голос").map(\.title)
        XCTAssertEqual(titles, ["Голос диктора", "Голос о превышении", "Подсказки поворотов"])
    }

    func testEveryWordMustMatch() {
        XCTAssertEqual(SettingsSearch.filter(entries, query: "голос звук").map(\.title),
                       ["Голос диктора", "Голос о превышении"])
    }

    func testCaseYoAndApostrophesDoNotMatter() {
        XCTAssertEqual(SettingsSearch.filter(entries, query: "темная").map(\.route), ["map"])
        XCTAssertEqual(SettingsSearch.filter(entries, query: "o'zbek").map(\.route), ["language"])
        XCTAssertEqual(SettingsSearch.filter(entries, query: "ozbek").map(\.route), ["language"])
    }
}
