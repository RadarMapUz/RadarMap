//
//  SearchBenchTests.swift
//  RadarMapTests
//
//  Эталон поиска (план 03.12, 7.12 — заготовка): «запрос → ожидаемый первый
//  ответ» на синтетической клетке, повторяющей настоящие жалобы. Полный набор
//  на файлах Ташкента — следующий шаг; метрика та же — цель на первом месте.
//

import CoreLocation
import XCTest
@testable import RadarMap

nonisolated enum SearchBench {

    struct Case: Sendable {
        let query: String
        /// Address.title или Venue.name первого ответа.
        let expected: String
        /// Вид места, если имя одно у разных видов («Юнусабад» — метро и район).
        var kind: Venue.Kind? = nil
    }

    static let near = CLLocationCoordinate2D(latitude: 41.3111, longitude: 69.2797)

    static let addressCell = #"""
    {"version":1,"streets":[\#
    {"n":"Amir Temur shoh ko'chasi","h":["1","5","12","108"],"p":[4131500,6928000,60,10,80,10,90,10],\#
    "a":["Амира Темура проспект","Amir Temur Avenue"],"o":["Московская улица"]},\#
    {"n":"Alisher Navoiy ko'chasi","h":["1","5","5/2","12","12А","30"],"p":[4132000,6925000,20,30,5,5,20,30,3,3,40,60],\#
    "a":["проспект Навои","Navoi Avenue"]},\#
    {"n":"Navoiy 1-tor ko'chasi","h":["1","12"],"p":[4133000,6924000,20,20]},\#
    {"n":"Navoiyshunoslar ko'chasi","h":["3"],"p":[4128000,6929000]},\#
    {"n":"Shota Rustaveli ko'chasi","h":["1","10","45"],"p":[4129000,6926500,50,20,90,40],\#
    "a":["улица Шота Руставели"]},\#
    {"n":"Shotlik ko'chasi","h":["2"],"p":[4129500,6927000]},\#
    {"n":"Parkent ko'chasi","h":["1","2"],"p":[4132500,6933000,30,30],"a":["Паркентская улица"]},\#
    {"n":"Sergeli 1-tor ko'chasi","h":["7"],"p":[4122000,6923000]},\#
    {"n":"Eski Yunusobod ko'chasi","h":["4","11"],"p":[4136000,6928500,40,20]},\#
    {"n":"Tsitrus ko'chasi","h":["13"],"p":[4128500,6921000]},\#
    {"n":"Buyuk Ipak yo'li ko'chasi","h":["1"],"p":[4132700,6932000]},\#
    {"n":"Bobur ko'chasi","h":["12A","14"],"p":[4129700,6925700,20,20]},\#
    {"n":"Samarqand Darvoza ko'chasi","h":["2"],"p":[4131800,6921800]}]}
    """#

    /// Файл улиц клетки (набор «u»): улица без домов и перекрёсток.
    static let streetsCell = #"""
    {"version":1,"streets":[{"n":"Abay ko'chasi","p":[4132300,6924700],"a":["улица Абая"],"c":4}],\#
    "crossings":{"names":[["Alisher Navoiy ko'chasi","улица Навои"],["Abay ko'chasi","улица Абая"]],\#
    "at":[[0,1,4132100,6925100]]}}
    """#

    /// Справочник страны: город другой клетки.
    static let countryCell = #"""
    {"version":1,"venues":[[15,"Самарканд",3965400,6696000,["Samarqand"]],[22,"Аэропорт Самарканд",3970000,6699000]]}
    """#

    static let venueCell = #"""
    {"version":1,"venues":[\#
    [14,"Чорсу",4132586,6923682,["Chorsu"]],\#
    [14,"Новза",4129187,6922362,["Novza"],["Хамза"]],\#
    [14,"Юнусабад",4136500,6928700,["Yunusobod"]],\#
    [15,"Юнусабад",4136200,6929000,["Yunusobod"]],\#
    [15,"Юнусабад-4",4135800,6928200],\#
    [15,"Юнусабад-11",4137000,6928000],\#
    [15,"Ц-13",4128000,6921500],\#
    [15,"Ц-1",4128900,6922100],\#
    [15,"Чиланзар-9",4127500,6920500],\#
    [15,"Сергели",4122500,6922800,["Sergeli"]],\#
    [4,"Avto Servis",4131000,6928500],\#
    [4,"Servis Plyus",4130500,6927500],\#
    [4,"Sergeli Avtoservis",4123000,6923300],\#
    [2,"Parking Park City",4131200,6928100],\#
    [2,"",4131000,6927900],\#
    [16,"Mega Planet",4134500,6928900],\#
    [7,"Mega Burger",4131300,6928300],\#
    [7,"Oqtepa Lavash - Chorsu 2",4132256,6923855],\#
    [1,"Lukoil",4130000,6925000],\#
    [12,"Metan AGNKS",4130300,6926000],\#
    [9,"Kapitalbank",4131050,6927850]]}
    """#

    static let cases: [Case] = [
        Case(query: "пр-т Амира Темура", expected: "Amir Temur shoh ko'chasi"),
        Case(query: "просп Навои", expected: "Alisher Navoiy ko'chasi"),
        Case(query: "пр. Навои 30", expected: "Alisher Navoiy ko'chasi, 30"),
        Case(query: "мкр Юнусабад", expected: "Юнусабад", kind: .place),
        Case(query: "мкр-н Сергели", expected: "Сергели", kind: .place),
        Case(query: "Ц13", expected: "Ц-13"),
        Case(query: "C-13", expected: "Ц-13"),
        Case(query: "Ц-13", expected: "Ц-13"),
        Case(query: "Ц1", expected: "Ц-1"),
        Case(query: "Юнусабад 4", expected: "Юнусабад-4"),
        Case(query: "Чилонзор 9", expected: "Чиланзар-9"),
        Case(query: "Навои 12а", expected: "Alisher Navoiy ko'chasi, 12А"),
        Case(query: "Навои 5/2", expected: "Alisher Navoiy ko'chasi, 5/2"),
        Case(query: "12 Навои", expected: "Alisher Navoiy ko'chasi, 12"),
        Case(query: "Навои д.12", expected: "Alisher Navoiy ko'chasi, 12"),
        Case(query: "Бобур 12а", expected: "Bobur ko'chasi, 12A"),
        Case(query: "амира темура 108", expected: "Amir Temur shoh ko'chasi, 108"),
        Case(query: "Сергели", expected: "Сергели", kind: .place),
        Case(query: "серг", expected: "Сергели", kind: .place),
        Case(query: "Паркент", expected: "Parkent ko'chasi"),
        Case(query: "Чрсу", expected: "Чорсу", kind: .metro),
        Case(query: "метро чорсу", expected: "Чорсу", kind: .metro),
        Case(query: "Шота", expected: "Shota Rustaveli ko'chasi"),
        Case(query: "Руставелли", expected: "Shota Rustaveli ko'chasi"),
        Case(query: "ул. Шота Руставели 10", expected: "Shota Rustaveli ko'chasi, 10"),
        Case(query: "Shota Rustaveli ko'ch.", expected: "Shota Rustaveli ko'chasi"),
        Case(query: "Amir Temur shoh ko'chasi", expected: "Amir Temur shoh ko'chasi"),
        Case(query: "Мега Планет", expected: "Mega Planet", kind: .mall),
        Case(query: "mega planet", expected: "Mega Planet", kind: .mall),
        Case(query: "Навои", expected: "Alisher Navoiy ko'chasi"),
        Case(query: "Навои Абая", expected: "Alisher Navoiy ko'chasi × Abay ko'chasi"),
        Case(query: "Самарканд", expected: "Самарканд", kind: .place),
        Case(query: "хамза метро", expected: "Новза"),
        Case(query: "ghjcgtrn Yfdjb", expected: "Alisher Navoiy ko'chasi"),
        Case(query: "cthutkb", expected: "Сергели", kind: .place),
        Case(query: "Фьшк Еуьгк", expected: "Amir Temur shoh ko'chasi"),
    ]

    static func index() -> SearchIndex {
        let extras = AddressBook.decodeExtras(Data(streetsCell.utf8)) ?? []
        let country = VenueBook.decode(Data(countryCell.utf8))
        return SearchIndex(book: AddressBook.decode(Data(addressCell.utf8))?.adding(extras),
                           venues: VenueBook.decode(Data(venueCell.utf8))?
                               .adding(country: country, cell: VenueBook.key(for: near)))
    }

    /// Первая строка выдачи: имя и вид (для улицы и дома — nil).
    static func top(_ answer: SearchIndex.Answer) -> (title: String, kind: Venue.Kind?)? {
        switch answer.rows.first {
        case .address(let address)?: return (address.title, nil)
        case .venue(let venue)?: return (venue.name, venue.kind)
        case nil: return nil
        }
    }

    /// Сколько запросов дали цель первой; промахи — «запрос → что вышло».
    static func firstPlace(_ index: SearchIndex) -> (hits: Int, misses: [String]) {
        var hits = 0
        var misses: [String] = []
        for item in cases {
            let found = top(index.search(item.query, near: near))
            if let found, found.title == item.expected, item.kind == nil || found.kind == item.kind {
                hits += 1
            } else {
                misses.append("«\(item.query)» → \(found.map { "\($0.title) \($0.kind.map { "\($0)" } ?? "")" } ?? "пусто")")
            }
        }
        return (hits, misses)
    }
}

final class SearchBenchTests: XCTestCase {

    func testTargetIsFirst() {
        let (hits, misses) = SearchBench.firstPlace(SearchBench.index())
        // Готово для этапа — ≥ 80 % на настоящем наборе; на заготовке держим всё.
        XCTAssertEqual(hits, SearchBench.cases.count, "первое место \(hits) из \(SearchBench.cases.count): \(misses)")
    }
}
