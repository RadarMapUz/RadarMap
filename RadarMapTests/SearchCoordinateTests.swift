//
//  SearchCoordinateTests.swift
//  RadarMapTests
//
//  Умный поиск Узбекистана: локальный разбор координат и ссылок (без сети),
//  поиск по своим местам, границы клеток 0,5°, кварталы «Чиланзар 5-23»,
//  пространственный «категория + район/улица», мечети, синонимы и «По пути».
//

import CoreLocation
import MapKit
import XCTest
@testable import RadarMap

final class SearchCoordinateTests: XCTestCase {

    // MARK: - Координаты и ссылки

    func testParsesPlainDecimalAndDMSCoordinates() {
        let comma = SearchCoordinate.parse("41.3111, 69.2797")
        XCTAssertNotNil(comma)
        XCTAssertEqual(comma?.coordinate.latitude ?? 0, 41.3111, accuracy: 1e-5)
        XCTAssertEqual(comma?.coordinate.longitude ?? 0, 69.2797, accuracy: 1e-5)

        let space = SearchCoordinate.parse("41.31110 69.27970")
        XCTAssertEqual(space, comma)

        let ruComma = SearchCoordinate.parse("41,3111; 69,2797")
        XCTAssertEqual(ruComma, comma)

        let dms = SearchCoordinate.parse("41°18'40\"N 69°16'47\"E")
        XCTAssertNotNil(dms)
        XCTAssertEqual(dms?.coordinate.latitude ?? 0, 41.31111, accuracy: 1e-4)
        XCTAssertEqual(dms?.coordinate.longitude ?? 0, 69.27972, accuracy: 1e-4)

        let dmsRu = SearchCoordinate.parse("41°18′40″ с.ш. 69°16′47″ в.д.")
        XCTAssertEqual(dmsRu?.coordinate.latitude ?? 0, 41.31111, accuracy: 1e-4)
        XCTAssertEqual(dmsRu?.coordinate.longitude ?? 0, 69.27972, accuracy: 1e-4)
    }

    func testParsesGeoURIAndMapURLsLocallyWithoutNetwork() {
        let geo = SearchCoordinate.parse("geo:41.3111,69.2797?q=41.3111,69.2797(Tashkent)")
        XCTAssertEqual(geo?.coordinate.latitude ?? 0, 41.3111, accuracy: 1e-5)
        XCTAssertEqual(geo?.coordinate.longitude ?? 0, 69.2797, accuracy: 1e-5)

        // Формат с pt=lon,lat и percent-encoding.
        let ptUrl = SearchCoordinate.parse("https://example.org/maps/?ll=69.2000%2C41.2000&pt=69.2797%2C41.3111&z=16")
        XCTAssertEqual(ptUrl?.coordinate.latitude ?? 0, 41.3111, accuracy: 1e-5)
        XCTAssertEqual(ptUrl?.coordinate.longitude ?? 0, 69.2797, accuracy: 1e-5)

        // Формат /geo/lon,lat и /m=lon,lat.
        let geoPath = SearchCoordinate.parse("https://example.org/tashkent/geo/69.2797,41.3111?m=69.20,41.20/15")
        XCTAssertEqual(geoPath?.coordinate.latitude ?? 0, 41.3111, accuracy: 1e-5)
        XCTAssertEqual(geoPath?.coordinate.longitude ?? 0, 69.2797, accuracy: 1e-5)

        // Формат @lat,lon и !3dlat!4dlon (!3d/!4d точнее центра экрана @).
        let pinUrl = SearchCoordinate.parse("https://example.org/maps/place/@41.2000,69.2000,15z/data=!3d41.3111!4d69.2797")
        XCTAssertEqual(pinUrl?.coordinate.latitude ?? 0, 41.3111, accuracy: 1e-5)
        XCTAssertEqual(pinUrl?.coordinate.longitude ?? 0, 69.2797, accuracy: 1e-5)

        let queryUrl = SearchCoordinate.parse("https://example.org/maps?q=41.3111,69.2797")
        XCTAssertEqual(queryUrl?.coordinate.latitude ?? 0, 41.3111, accuracy: 1e-5)
        XCTAssertEqual(queryUrl?.coordinate.longitude ?? 0, 69.2797, accuracy: 1e-5)
    }

    func testRejectsNormalAddressesAndInvalidNumbersAsCoordinates() {
        XCTAssertNil(SearchCoordinate.parse("Навои 12"))
        XCTAssertNil(SearchCoordinate.parse("Чиланзар 5-23"))
        XCTAssertNil(SearchCoordinate.parse("12 34"))
        XCTAssertNil(SearchCoordinate.parse("95.123, 200.456"))
        XCTAssertNil(SearchCoordinate.parse("0.0, 0.0"))
    }

    // MARK: - Сохранённые места

    func testPersonalSavedPlacesSearchMatchesFavoritesHomeWork() {
        let items = [
            SearchPersonal.Item(id: "home", kind: .home, title: "Дом", subtitle: "ул. Навои, 12",
                                coordinate: CLLocationCoordinate2D(latitude: 41.32, longitude: 69.26),
                                aliases: ["дом", "домой", "uy", "ул. Навои, 12"]),
            SearchPersonal.Item(id: "fav1", kind: .favorite, title: "Дача Чарвак", subtitle: "Избранное",
                                coordinate: CLLocationCoordinate2D(latitude: 41.62, longitude: 69.98),
                                aliases: []),
        ]
        XCTAssertEqual(SearchPersonal.match("дача", in: items).map(\.id), ["fav1"])
        XCTAssertEqual(SearchPersonal.match("dacha", in: items).map(\.id), ["fav1"])
        XCTAssertEqual(SearchPersonal.match("домой", in: items).map(\.id), ["home"])
        XCTAssertEqual(SearchPersonal.match("uy", in: items).map(\.id), ["home"])
        XCTAssertTrue(SearchPersonal.match("аэропорт", in: items).isEmpty)
    }

    // MARK: - Границы клеток 0,5°

    func testBorderCoordinatesExpandNearCellEdgesOnly() {
        // Середина клетки Ташкента (41.0..41.5, 69.0..69.5) — ровно 1 клетка.
        let center = AddressBook.borderCoordinates(around: CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28))
        XCTAssertEqual(center.count, 1)

        // Наманган рядом с 41.0° N — обе стороны границы.
        let namangan = AddressBook.borderCoordinates(around: CLLocationCoordinate2D(latitude: 40.998, longitude: 71.672))
        XCTAssertEqual(Set(namangan.map { AddressBook.key(for: $0) }).count, 2)

        // Самарканд рядом с 67.0° E — обе стороны границы.
        let samarkand = AddressBook.borderCoordinates(around: CLLocationCoordinate2D(latitude: 39.654, longitude: 66.960))
        XCTAssertEqual(Set(samarkand.map { AddressBook.key(for: $0) }).count, 2)

        // Угол сетки (41.01, 69.01) — все 4 клетки.
        let corner = AddressBook.borderCoordinates(around: CLLocationCoordinate2D(latitude: 41.01, longitude: 69.01))
        XCTAssertEqual(Set(corner.map { AddressBook.key(for: $0) }).count, 4)
    }

    func testMergedAddressAndVenueBooksSearchAcrossBorder() {
        let south = AddressBook(addresses: [
            Address(street: "Наманган юг", house: "10", point: CLLocationCoordinate2D(latitude: 40.99, longitude: 71.67)),
        ])
        let north = AddressBook(addresses: [
            Address(street: "Наманган север", house: "20", point: CLLocationCoordinate2D(latitude: 41.01, longitude: 71.67)),
        ])
        let mergedBook = AddressBook.merged([south, north])
        let v1 = Venue(kind: .pharmacy, name: "Аптека Юг", point: CLLocationCoordinate2D(latitude: 40.99, longitude: 71.67))
        let v2 = Venue(kind: .pharmacy, name: "Аптека Север", point: CLLocationCoordinate2D(latitude: 41.01, longitude: 71.67))
        let mergedVenues = VenueBook.merged([VenueBook(venues: [v1]), VenueBook(venues: [v1, v2])])
        XCTAssertEqual(mergedVenues.venues.count, 2, "дубль на стыке клеток убирается")

        let index = SearchIndex(book: mergedBook, venues: mergedVenues)
        let answer = index.search("Наманган север 20", near: CLLocationCoordinate2D(latitude: 40.99, longitude: 71.67))
        XCTAssertEqual(answer.addresses.first?.title, "Наманган север, 20")
    }

    // MARK: - Кварталы и пространственный поиск

    func testTashkentQuarterHouseFormats() {
        // «Чиланзар 5 квартал 23» не выбрасывает «23» как квартиру.
        let explicit = SearchQuery.parse("Чиланзар 5 квартал 23")
        XCTAssertEqual(explicit.house, "23")
        XCTAssertTrue(explicit.words.contains("5"))
        // А «Навои 30 кв 5» по-прежнему отбрасывает квартиру 5.
        let apt = SearchQuery.parse("Навои 30 кв 5")
        XCTAssertEqual(apt.house, "30")
        XCTAssertEqual(apt.words, ["навои"])

        let book = AddressBook(addresses: [
            Address(street: "Chilonzor 5-mavze", house: "23", point: CLLocationCoordinate2D(latitude: 41.285, longitude: 69.215)),
            Address(street: "Навои", house: "12/1", point: CLLocationCoordinate2D(latitude: 41.321, longitude: 69.260)),
        ])
        let index = SearchIndex(book: book, venues: nil)

        let dash = index.search("Чиланзар 5-23", near: CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28))
        XCTAssertEqual(dash.addresses.first?.street, "Chilonzor 5-mavze")
        XCTAssertEqual(dash.addresses.first?.house, "23")
        XCTAssertNil(dash.missingHouse)

        let explicitSearch = index.search("Чиланзар 5 квартал 23", near: CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28))
        XCTAssertEqual(explicitSearch.addresses.first?.house, "23")

        // Обычный дом с дробью «Навои 12-1» продолжает находиться напрямую.
        let regular = index.search("Навои 12-1", near: CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28))
        XCTAssertEqual(regular.addresses.first?.title, "Навои, 12/1")
    }

    func testSpatialCategoryPlusLocationFindsNearbyVenues() {
        let chilonzor = CLLocationCoordinate2D(latitude: 41.275, longitude: 69.205)
        let venues = VenueBook(venues: [
            Venue(kind: .place, name: "Чиланзар", point: chilonzor),
            Venue(kind: .pharmacy, name: "OxyMed", point: CLLocationCoordinate2D(latitude: 41.277, longitude: 69.207)),
            Venue(kind: .pharmacy, name: "Далёкая аптека", point: CLLocationCoordinate2D(latitude: 41.380, longitude: 69.360)),
            Venue(kind: .mosque, name: "Мечеть Минор", point: CLLocationCoordinate2D(latitude: 41.335, longitude: 69.276)),
        ])
        let index = SearchIndex(book: nil, venues: venues)

        let res = index.search("аптека чиланзар", near: CLLocationCoordinate2D(latitude: 41.311, longitude: 69.279))
        XCTAssertTrue(res.strong)
        XCTAssertEqual(res.venues.first?.name, "OxyMed", "аптека рядом с Чиланзаром должна быть первой")
        XCTAssertFalse(res.venues.contains { $0.name == "Далёкая аптека" })

        let mosque = index.search("мечеть минор", near: CLLocationCoordinate2D(latitude: 41.311, longitude: 69.279))
        XCTAssertEqual(mosque.venues.first?.kind, .mosque)
        XCTAssertEqual(mosque.venues.first?.name, "Мечеть Минор")
    }

    func testMosqueSynonymsAppleKindAndExpandedCorridor() {
        XCTAssertEqual(Venue.Kind.mosque.rawValue, 23)
        XCTAssertEqual(VenueBook.kind(for: "мечеть"), .mosque)
        XCTAssertEqual(VenueBook.kind(for: "масжид"), .mosque)
        XCTAssertEqual(VenueBook.kind(for: "чайхана"), .food)
        XCTAssertEqual(VenueBook.kind(for: "айокш"), .fuel)
        XCTAssertEqual(VenueBook.kind(forApple: .pharmacy), .pharmacy)
        XCTAssertEqual(VenueBook.kind(forApple: .gasStation), .fuel)

        let sheetKinds = CorridorVenues.alongSheetKinds(fuel: [.cng, .fuel])
        XCTAssertTrue(sheetKinds.contains(.pharmacy))
        XCTAssertTrue(sheetKinds.contains(.atm))
        XCTAssertTrue(sheetKinds.contains(.carWash))
        XCTAssertTrue(sheetKinds.contains(.tyres))
        XCTAssertEqual(CorridorVenues.group(of: .pharmacy), .pharmacy)
        XCTAssertEqual(CorridorVenues.group(of: .atm), .atm)
        XCTAssertEqual(CorridorVenues.group(of: .tyres), .auto)
    }
}
