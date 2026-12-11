//
//  VenueBookTests.swift
//  RadarMapTests
//
//  Заведения для поиска: формат клетки «v», ближайшие по виду, поиск словом
//  вида и по имени.
//

import CoreLocation
import MapKit
import XCTest
@testable import RadarMap

final class VenueBookTests: XCTestCase {

    /// Байты в том виде, в каком их пишет build_roads.venues_by_cell.
    private let golden = #"""
    {"version":1,"venues":[[1,"Lukoil",4130000,6925000],[1,"Узбекнефтегаз",4131000,6925000],\#
    [2,"",4130100,6925100],[99,"Новый вид",4130000,6925000],[1,"битая",null,6925000]]}
    """#

    private func book() -> VenueBook {
        guard let book = VenueBook.decode(Data(golden.utf8)) else {
            XCTFail("золотой файл не разобрался"); return VenueBook(venues: [])
        }
        return book
    }

    func testDecodeSkipsUnknownKindsAndBrokenRows() {
        let book = self.book()
        XCTAssertEqual(book.venues.count, 3, "незнакомый код и битая запись — пропущены, клетка цела")
        XCTAssertEqual(book.venues[0].point.latitude, 41.30, accuracy: 1e-6)
        XCTAssertNil(VenueBook.decode(Data("чушь".utf8)))
    }

    func testUnnamedParkingIsCalledByItsKind() {
        XCTAssertEqual(book().venues[2].title, Venue.Kind.parking.title)
    }

    func testNearestOfKindComesFirst() {
        let near = CLLocationCoordinate2D(latitude: 41.311, longitude: 69.25)
        XCTAssertEqual(book().nearest(.fuel, to: near).first?.name, "Узбекнефтегаз")
        XCTAssertEqual(book().nearest(.parking, to: near).count, 1)
    }

    func testKindWordAnswersWithNearestOfThatKind() {
        XCTAssertEqual(VenueBook.kind(for: "заправ"), .fuel)
        XCTAssertEqual(VenueBook.kind(for: "АЗС"), .fuel)
        XCTAssertEqual(VenueBook.kind(for: "парковка"), .parking)
        XCTAssertNil(VenueBook.kind(for: "Навои"))
        XCTAssertEqual(book().search("азс", near: nil).count, 2)
    }

    func testExactKindWordBeatsAPrefixOfAnotherKind() {
        // «СТО» — автосервис, хотя оно же начало «стоянки» (парковка раньше).
        XCTAssertEqual(VenueBook.kind(for: "СТО"), .carRepair)
        XCTAssertEqual(VenueBook.kind(for: "стоян"), .parking)
        // Бренд — это имя, а не вид: «Корзинка» не превращается в «все супермаркеты».
        XCTAssertNil(VenueBook.kind(for: "Корзинка"))
    }

    func testAppleIsAskedByCategoryWhereThereIsOne() {
        XCTAssertEqual(VenueBook.appleQuery(.fuel).categories, [.gasStation],
                       "категория не зависит от языка — «AYOQSH» Apple не поймёт")
        XCTAssertTrue(VenueBook.appleQuery(.tyres).categories.isEmpty)
        XCTAssertFalse(VenueBook.appleQuery(.tyres).words.isEmpty)
    }

    func testNameSearchAcrossAlphabets() {
        XCTAssertEqual(book().search("lukoil", near: nil).first?.name, "Lukoil")
        XCTAssertEqual(book().search("Uzbekneftegaz", near: nil).first?.name, "Узбекнефтегаз")
        XCTAssertTrue(book().search("Х", near: nil).isEmpty, "одна буква — не запрос")
    }

    func testAlongRouteKeepsOnlyWhatIsAheadAndNearTheLine() {
        // Маршрут на север: (41.30, 69.25) → (41.32, 69.25).
        let route = [MKMapPoint(CLLocationCoordinate2D(latitude: 41.30, longitude: 69.25)),
                     MKMapPoint(CLLocationCoordinate2D(latitude: 41.32, longitude: 69.25))]
        let book = VenueBook(venues: [
            Venue(kind: .fuel, name: "у дороги", point: CLLocationCoordinate2D(latitude: 41.305, longitude: 69.2505)),
            Venue(kind: .fuel, name: "позади", point: CLLocationCoordinate2D(latitude: 41.299, longitude: 69.25)),
            Venue(kind: .fuel, name: "за рекой", point: CLLocationCoordinate2D(latitude: 41.31, longitude: 69.26)),
            Venue(kind: .parking, name: "", point: CLLocationCoordinate2D(latitude: 41.306, longitude: 69.25)),
        ])
        let found = book.alongRoute(.fuel, points: route, progress: 0)
        XCTAssertEqual(found.map(\.venue.name), ["у дороги"])
        XCTAssertEqual(found.first?.ahead ?? 0, 556, accuracy: 15)
        XCTAssertTrue(book.alongRoute(.fuel, points: route, progress: 700).isEmpty, "проехали — уже позади")
    }

    func testCellKeyIsTheAddressCellWithItsOwnLetter() {
        let point = CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28)
        XCTAssertEqual(VenueBook.key(for: point), "262_498_v")
        XCTAssertEqual(AddressBook.key(for: point), "262_498_a")
    }

    // MARK: - Ориентиры, бренд и справочник страны (7.3, 7.4)

    func testNewKindsDecodeAndOldCodesStayTheSame() throws {
        let data = Data(#"""
        {"version":1,"venues":[[16,"Мега Планет",4136000,6924000,["Mega Planet"]],[17,"Чорсу базар",4132600,6923500],\#
        [18,"Поликлиника №36",4130000,6925000],[19,"ТУИТ",4134000,6928000],[20,"Хокимият",4130000,6925000],\#
        [21,"Ташкент-Пассажирский",4128900,6928600],[22,"Ташкент",4125700,6928100],[23,"Минор",4132600,6928300],\#
        [24,"Будущий вид",4130000,6925000]]}
        """#.utf8)
        let book = try XCTUnwrap(VenueBook.decode(data))
        XCTAssertEqual(book.venues.map(\.kind), [.mall, .market, .hospital, .university, .government, .station, .airport, .mosque])
        XCTAssertEqual(Venue.Kind.mall.rawValue, 16, "коды — контракт с build_roads.VENUE_KINDS")
        XCTAssertEqual(Venue.Kind.airport.rawValue, 22)
        XCTAssertEqual(Venue.Kind.mosque.rawValue, 23)
        for kind in Venue.Kind.allCases {
            XCTAssertFalse(kind.title.isEmpty)
            XCTAssertFalse(kind.symbol.isEmpty)
        }
    }

    func testBrandIsAnotherNameOfTheMall() throws {
        let data = Data(#"{"version":1,"venues":[[10,"Супермаркет №12",4130000,6925000,["Korzinka"]]]}"#.utf8)
        let book = try XCTUnwrap(VenueBook.decode(data))
        let near = CLLocationCoordinate2D(latitude: 41.30, longitude: 69.25)
        XCTAssertEqual(SearchIndex(book: nil, venues: book).search("корзинка", near: near).venues.first?.name,
                       "Супермаркет №12", "бренд из build_roads лежит в других именах и ищется")
    }

    func testNewKindIsFoundByWholeWordOnly() {
        XCTAssertEqual(VenueBook.kind(for: "вокзал"), .station)
        XCTAssertEqual(VenueBook.kind(for: "аэропорт"), .airport)
        XCTAssertEqual(VenueBook.kind(for: "больница"), .hospital)
        XCTAssertNil(VenueBook.kind(for: "уни"), "начало «Универсама» — не вид")
        XCTAssertEqual(VenueBook.kind(for: "запр"), .fuel, "старые виды по-прежнему по началу слова")
    }

    func testCountryDirectoryJoinsTheCellWithoutTwins() throws {
        let cell = try XCTUnwrap(VenueBook.decode(Data(#"""
        {"version":1,"venues":[[1,"Lukoil",4130000,6925000],[22,"Ташкент",4125700,6928100]]}
        """#.utf8)))
        let country = try XCTUnwrap(VenueBook.decode(Data(#"""
        {"version":1,"venues":[[15,"Самарканд",3965000,6697000,["Samarqand"]],[22,"Ташкент",4125700,6928100]]}
        """#.utf8)))
        let tashkent = CLLocationCoordinate2D(latitude: 41.30, longitude: 69.25)
        let merged = cell.adding(country: country, cell: VenueBook.key(for: tashkent))
        XCTAssertEqual(merged.venues.map(\.name), ["Lukoil", "Ташкент", "Самарканд"],
                       "запись справочника из своей клетки уже есть в её файле")
        XCTAssertEqual(SearchIndex(book: nil, venues: merged).search("самарканд", near: tashkent).venues.first?.name,
                       "Самарканд", "город другой клетки находится без сети")
        XCTAssertEqual(cell.adding(country: nil, cell: "262_498_v").venues.count, 2)
    }
}
