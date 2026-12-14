//
//  SearchPatch.swift
//  RadarMap
//
//  Заплатка поиска (этап 4 плана панели, 14.12): подписанный файл правок
//  адресов и мест, который телефон берёт раз в сутки и накладывает ПОВЕРХ
//  своих файлов поиска (AddressBook, VenueBook). Полная сборка карты потом
//  вбирает те же правки, и заплатка очищается.
//
//  Контракт (docs/plan_admin_2026-12-14.md, «Контракты»):
//  {version, generated, houses:[{street, number, lat, lon, entrance}],
//   venues:[{op, ref, kind, name, lat, lon, alts, olds}],
//   aliases:[{street, alias, old}]}.
//
//  Всё необязательное, битая запись пропускается, а не роняет заплатку.
//  Дом с входом ведёт маршрут ко входу, а не к середине крыши.
//
//  Чистая логика; SearchPatchTests.
//

import CoreLocation
import Foundation

nonisolated struct SearchPatch: Decodable, Sendable, Equatable {

    /// Дом: новый или с уточнённой точкой. `entrance` — вход, `[lat, lon]`.
    struct House: Sendable, Equatable {
        let street: String
        let number: String
        let lat: Double
        let lon: Double
        let entrance: [Double]?

        /// Куда вести маршрут: вход, если он есть, иначе точка дома.
        var target: CLLocationCoordinate2D {
            if let entrance, entrance.count == 2 {
                return CLLocationCoordinate2D(latitude: entrance[0], longitude: entrance[1])
            }
            return CLLocationCoordinate2D(latitude: lat, longitude: lon)
        }
    }

    /// Правка места: добавить, сдвинуть, переименовать, сменить вид, убрать.
    struct VenueEdit: Sendable, Equatable {
        enum Op: String, Sendable { case add, move, rename, remove, kind }
        let op: Op
        /// Отпечаток места, которое правим; у `add` — свой, если сервер дал.
        let ref: String?
        let kind: Int?
        let name: String?
        let lat: Double?
        let lon: Double?
        let alts: [String]?
        let olds: [String]?
    }

    /// Другое или прежнее имя улицы (`old` — прежнее, «бывш.»).
    struct Alias: Sendable, Equatable {
        let street: String
        let alias: String
        let old: Bool
    }

    let version: Int
    let generated: String?
    let houses: [House]
    let venues: [VenueEdit]
    let aliases: [Alias]

    static let empty = SearchPatch(version: 0, generated: nil, houses: [], venues: [], aliases: [])

    /// Запасы сверху: заплатка — это правки модератора за дни, а не база.
    /// Больше — файл не наш, и не применяем ничего.
    static let maxRecords = 20_000

    var isEmpty: Bool { houses.isEmpty && venues.isEmpty && aliases.isEmpty }

    /// Годится ли заплатка к применению: не абсурдного размера.
    var isUsable: Bool {
        version >= 0 && houses.count <= Self.maxRecords && venues.count <= Self.maxRecords
            && aliases.count <= Self.maxRecords
    }

    init(version: Int, generated: String?, houses: [House], venues: [VenueEdit], aliases: [Alias]) {
        self.version = version
        self.generated = generated
        self.houses = houses
        self.venues = venues
        self.aliases = aliases
    }

    // MARK: - Отпечаток места

    /// Отпечаток места файла поиска — то, с чем сверяется `ref` правки:
    /// «вид:lat:lon» целыми 1e-5°, ровно числа строки файла `v`
    /// (build_roads.venue_ref).
    static func ref(of venue: Venue) -> String {
        "\(venue.kind.rawValue):\(Int((venue.point.latitude * 1e5).rounded())):\(Int((venue.point.longitude * 1e5).rounded()))"
    }

    /// «вид:lat:lon» → вид и точка; nil — не наш формат.
    static func parseRef(_ ref: String) -> (kind: Int, lat: Double, lon: Double)? {
        let parts = ref.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 3, let kind = Int(parts[0]), let lat = Int(parts[1]), let lon = Int(parts[2])
        else { return nil }
        return (kind, Double(lat) / 1e5, Double(lon) / 1e5)
    }

    /// Радиус совпадения места с отпечатком: так ищет сборка.
    static let refRadiusMeters = 40.0

    // MARK: - Разбор

    private enum CodingKeys: String, CodingKey { case version, generated, houses, venues, aliases }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        version = try c.decodeIfPresent(Int.self, forKey: .version) ?? 0
        generated = try? c.decodeIfPresent(String.self, forKey: .generated)
        houses = Self.lossy(House.self, in: c, key: .houses)
        venues = Self.lossy(VenueEdit.self, in: c, key: .venues)
        aliases = Self.lossy(Alias.self, in: c, key: .aliases)
    }

    /// Массив, где битая запись пропускается, а не роняет остальные.
    private static func lossy<T: Decodable>(_ type: T.Type, in c: KeyedDecodingContainer<CodingKeys>,
                                            key: CodingKeys) -> [T] {
        guard var list = try? c.nestedUnkeyedContainer(forKey: key) else { return [] }
        var out: [T] = []
        while !list.isAtEnd {
            if let value = try? list.decode(T.self) { out.append(value) } else { _ = try? list.decode(Skip.self) }
        }
        return out
    }

    private struct Skip: Decodable {}

    /// Широты и долготы Узбекистана с запасом: точка вне — не наша.
    static func plausible(lat: Double, lon: Double) -> Bool {
        lat.isFinite && lon.isFinite && (36.5...46.0).contains(lat) && (55.5...73.5).contains(lon)
    }

    // MARK: - Применение

    /// Заплатка для клеток `cells` (ключи `AddressBook.key`): дома — только
    /// своих клеток, остальное как есть.
    func applying(to book: AddressBook, cells: Set<String>) -> AddressBook {
        let own = houses.filter {
            cells.contains(AddressBook.key(for: CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon)))
        }
        return book.patched(houses: own, aliases: aliases)
    }

    func applying(to book: VenueBook) -> VenueBook { book.patched(venues) }
}

nonisolated extension SearchPatch.House: Decodable {
    private enum CodingKeys: String, CodingKey { case street, number, lat, lon, entrance }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let street = try c.decode(String.self, forKey: .street).trimmingCharacters(in: .whitespaces)
        let number = try c.decode(String.self, forKey: .number).trimmingCharacters(in: .whitespaces)
        let lat = try c.decode(Double.self, forKey: .lat)
        let lon = try c.decode(Double.self, forKey: .lon)
        guard !street.isEmpty, !number.isEmpty, SearchPatch.plausible(lat: lat, lon: lon) else {
            throw DecodingError.dataCorruptedError(forKey: .street, in: c, debugDescription: "дом")
        }
        self.street = street
        self.number = number
        self.lat = lat
        self.lon = lon
        // Вход с мусором — как будто его нет: ведём к дому.
        let raw = (try? c.decodeIfPresent([Double].self, forKey: .entrance)) ?? nil
        entrance = raw.flatMap { $0.count == 2 && SearchPatch.plausible(lat: $0[0], lon: $0[1]) ? $0 : nil }
    }
}

nonisolated extension SearchPatch.VenueEdit: Decodable {
    private enum CodingKeys: String, CodingKey { case op, ref, kind, name, lat, lon, alts, olds }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        guard let op = Op(rawValue: try c.decode(String.self, forKey: .op)) else {
            throw DecodingError.dataCorruptedError(forKey: .op, in: c, debugDescription: "op")
        }
        self.op = op
        ref = (try? c.decodeIfPresent(String.self, forKey: .ref)) ?? nil
        kind = (try? c.decodeIfPresent(Int.self, forKey: .kind)) ?? nil
        name = (try? c.decodeIfPresent(String.self, forKey: .name)) ?? nil
        let lat = (try? c.decodeIfPresent(Double.self, forKey: .lat)) ?? nil
        let lon = (try? c.decodeIfPresent(Double.self, forKey: .lon)) ?? nil
        if let lat, let lon, SearchPatch.plausible(lat: lat, lon: lon) {
            self.lat = lat; self.lon = lon
        } else {
            self.lat = nil; self.lon = nil
        }
        alts = (try? c.decodeIfPresent([String].self, forKey: .alts)) ?? nil
        olds = (try? c.decodeIfPresent([String].self, forKey: .olds)) ?? nil
    }
}

nonisolated extension SearchPatch.Alias: Decodable {
    private enum CodingKeys: String, CodingKey { case street, alias, old }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let street = try c.decode(String.self, forKey: .street).trimmingCharacters(in: .whitespaces)
        let alias = try c.decode(String.self, forKey: .alias).trimmingCharacters(in: .whitespaces)
        guard !street.isEmpty, !alias.isEmpty else {
            throw DecodingError.dataCorruptedError(forKey: .alias, in: c, debugDescription: "синоним")
        }
        self.street = street
        self.alias = alias
        old = (try? c.decodeIfPresent(Bool.self, forKey: .old)) ?? false
    }
}
