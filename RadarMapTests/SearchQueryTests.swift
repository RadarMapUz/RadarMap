//
//  SearchQueryTests.swift
//  RadarMapTests
//
//  Разбор строки поиска (план 03.12, 7.5–7.6): сокращения, номера в любом
//  месте, граница буква/цифра, раскладка второй гипотезой.
//

import XCTest
@testable import RadarMap

final class SearchQueryTests: XCTestCase {

    /// Квартира, подъезд, район и «город» — не часть имени улицы: раньше
    /// каждое такое слово было обязательным, и выдача была пустой.
    func testApartmentDistrictAndCityWordsAreDropped() {
        let flat = SearchQuery.parse("Навои 30 кв 5")
        XCTAssertEqual(flat.words, ["навои"])
        XCTAssertEqual(flat.house, AddressBook.houseKey("30"))
        XCTAssertEqual(SearchQuery.parse("Навои 30, квартира 12, подъезд 2, этаж 4").house, AddressBook.houseKey("30"))
        let pasted = SearchQuery.parse("г. Ташкент, Мирабадский район, ул. Шота Руставели, д. 12")
        XCTAssertEqual(pasted.words, ["ташкент", "улица", "шота", "руставели"])
        XCTAssertEqual(pasted.house, AddressBook.houseKey("12"))
        XCTAssertEqual(SearchQuery.parse("Yunusobod tumani, Amir Temur 107").words, ["amir", "temur"])
        // «кв» без номера дома перед ним — квартал, а не квартира.
        XCTAssertEqual(SearchQuery.parse("Юнусабад 4 кв ").words.first, "юнусабад")
        XCTAssertTrue(SearchQuery.parse("Юнусабад 4 кв ").words.contains("квартал"))
    }

    /// Случайный пробел в пустом поле прятал подсказки и недавние за
    /// «Ничего не найдено».
    func testWhitespaceOnlyQueryIsBlank() {
        XCTAssertTrue(SearchModel.isBlank(""))
        XCTAssertTrue(SearchModel.isBlank(" "))
        XCTAssertTrue(SearchModel.isBlank(" \n\t"))
        XCTAssertFalse(SearchModel.isBlank(" б"))
    }

    func testAbbreviationsBecomeWholeWords() {
        XCTAssertEqual(SearchQuery.parse("пр-т Амира Темура").words, ["проспект", "амира", "темура"])
        XCTAssertEqual(SearchQuery.parse("просп Навои").words, ["проспект", "навои"])
        XCTAssertEqual(SearchQuery.parse("ул.Навои").words, ["улица", "навои"])
        XCTAssertEqual(SearchQuery.parse("мкр Юнусабад").words, ["микрорайон", "юнусабад"])
        XCTAssertEqual(SearchQuery.parse("кв-л Ц-1").words.first, "квартал")
        XCTAssertEqual(SearchQuery.parse("Shota Rustaveli ko'ch.").words, ["shota", "rustaveli", "ko'chasi"])
    }

    func testAbbreviationBeingTypedStaysAPrefix() {
        // «пр» без точки и последним — начало «Пролетарской», а не «проспект».
        XCTAssertEqual(SearchQuery.parse("пр").words, ["пр"])
        XCTAssertEqual(SearchQuery.parse("пр ").words, ["проспект"])
        XCTAssertEqual(SearchQuery.parse("пр.").words, ["проспект"])
    }

    func testLetterDigitBoundarySplitsTheWord() {
        XCTAssertEqual(SearchQuery.parse("Ц13").all, ["ц", "13"])
        XCTAssertEqual(SearchQuery.parse("C-13").all, ["ц", "13"], "одиночная латинская «c» — это «Ц»")
        XCTAssertEqual(SearchQuery.parse("Юнусабад4").all, ["юнусабад", "4"])
    }

    func testHouseNumberAnywhereAndInAnyShape() {
        XCTAssertEqual(SearchQuery.parse("Навои 12а").house, "12a")
        XCTAssertEqual(SearchQuery.parse("Навои 12 А").house, "12a")
        XCTAssertEqual(SearchQuery.parse("Навои 5/2").house, "5/2")
        XCTAssertEqual(SearchQuery.parse("Навои 5 / 2").house, "5/2")
        XCTAssertEqual(SearchQuery.parse("Навои 12-1").house, "12/1")
        XCTAssertEqual(SearchQuery.parse("Навои 12 к.2").house, "12/2")
        let first = SearchQuery.parse("12 Навои")
        XCTAssertEqual(first.house, "12")
        XCTAssertEqual(first.words, ["навои"])
        XCTAssertTrue(first.typing, "последнее слово ещё набирается")
        XCTAssertEqual(SearchQuery.parse("Навои д.12").house, "12")
        XCTAssertEqual(SearchQuery.parse("Навои д.12").words, ["навои"])
    }

    func testNumbersThatAreNotAHouse() {
        XCTAssertNil(SearchQuery.parse("12").house, "одни цифры — это улица, а не номер")
        let ordinal = SearchQuery.parse("1-й проезд")
        XCTAssertNil(ordinal.house, "«1-й» — порядковое в имени")
        XCTAssertEqual(ordinal.words, ["1", "проезд"])
        XCTAssertEqual(SearchQuery.parse("Navoiy 1-tor 12").house, "12")
    }

    func testKeyboardLayoutIsASecondGuess() {
        XCTAssertEqual(SearchQuery.layoutSwapped("ghjcgtrn Yfdjb"), "проспект навои")
        XCTAssertEqual(SearchQuery.layoutSwapped("Фьшк Еуьгк"), "amir temur")
        XCTAssertEqual(SearchQuery.layoutSwapped(",j,eh"), "бобур")
        XCTAssertNil(SearchQuery.layoutSwapped("Tashkent Сити"), "смесь письменностей — не раскладка")
        XCTAssertNil(SearchQuery.layoutSwapped("ab"))
    }
}
