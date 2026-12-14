//
//  VenueBook.swift
//  RadarMap
//
//  Заведения для поиска — АЗС, парковки, мойки — из своего подписанного
//  файла клетки (набор «v», server/build_roads.py VENUE_KINDS).
//
//  «АЗС рядом» — первый вопрос водителя к поиску, а Apple в Узбекистане на
//  него почти не отвечает. Свой индекс отвечает всегда и без сети; Apple
//  остаётся запасным, пока клетка не опубликована.
//
//  Чистая логика — VenueBookTests.
//

import CoreLocation
import Foundation
import MapKit

nonisolated struct Venue: Sendable, Equatable, Identifiable {
    /// Коды — контракт с сервером (VENUE_KINDS). Незнакомый код пропускается:
    /// сервер вправе завести новый вид раньше, чем выйдет сборка.
    enum Kind: Int, Sendable, CaseIterable {
        case fuel = 1, parking, carWash, carRepair, tyres, charging, food, pharmacy, atm, supermarket
        /// Гостиницы — для междугородних (OSM + сертифицированные с портала
        /// открытых данных). Метан (АГНКС) и пропан (АГЗС) — отдельно от
        /// бензина (13.10): большинство машин на газу, и «АЗС» в поиске
        /// отвечала всеми заправками подряд. Коды — контракт с build_roads.py.
        case hotel = 11, cng = 12, lpg = 13
        /// Станции метро и населённые пункты/районы города (40G): «метро
        /// хамза», «Чорсу», «Юнусабад». Только для поиска — на карту и в
        /// плитки не идут.
        case metro = 14, place = 15
        /// Крупные ориентиры (7.3): ТЦ, базары, больницы и поликлиники, вузы,
        /// госучреждения, вокзалы и автовокзалы, аэропорты, мечети и храмы.
        case mall = 16, market = 17, hospital = 18, university = 19, government = 20, station = 21, airport = 22
        case mosque = 23

        var title: String {
            switch self {
            case .fuel:        return String(localized: "АЗС")
            case .parking:     return String(localized: "Парковка")
            case .carWash:     return String(localized: "Мойка")
            case .carRepair:   return String(localized: "Автосервис")
            case .tyres:       return String(localized: "Шиномонтаж")
            case .charging:    return String(localized: "Зарядка")
            case .food:        return String(localized: "Еда")
            case .pharmacy:    return String(localized: "Аптека")
            case .atm:         return String(localized: "Банкомат")
            case .supermarket: return String(localized: "Супермаркет")
            case .hotel:       return String(localized: "Гостиница")
            case .cng:         return String(localized: "Метан")
            case .lpg:         return String(localized: "Пропан")
            case .metro:       return String(localized: "Метро")
            case .place:       return String(localized: "Местность")
            case .mall:        return String(localized: "ТЦ")
            case .market:      return String(localized: "Базар")
            case .hospital:    return String(localized: "Больница")
            case .university:  return String(localized: "Вуз")
            case .government:  return String(localized: "Госучреждение")
            case .station:     return String(localized: "Вокзал")
            case .airport:     return String(localized: "Аэропорт")
            case .mosque:      return String(localized: "Мечеть")
            }
        }

        var symbol: String {
            switch self {
            case .fuel:        return "fuelpump.fill"
            case .parking:     return "parkingsign"
            // Пена, а не машина с «!»: та читалась как поломка.
            case .carWash:     return "bubbles.and.sparkles.fill"
            case .carRepair:   return "wrench.and.screwdriver.fill"
            // Колесо, а не мишень.
            case .tyres:       return "tirepressure"
            case .charging:    return "bolt.car.fill"
            case .food:        return "fork.knife"
            case .pharmacy:    return "cross.case.fill"
            case .atm:         return "banknote.fill"
            case .supermarket: return "cart.fill"
            case .hotel:       return "bed.double.fill"
            case .cng:         return "flame.fill"
            case .lpg:         return "flame"
            case .metro:       return "tram.fill.tunnel"
            case .place:       return "mappin.and.ellipse"
            case .mall:        return "bag.fill"
            case .market:      return "basket.fill"
            case .hospital:    return "cross.fill"
            case .university:  return "graduationcap.fill"
            case .government:  return "building.columns.fill"
            case .station:     return "train.side.front.car"
            case .airport:     return "airplane"
            case .mosque:      return "moon.stars.fill"
            }
        }

        /// Слова, которыми этот вид ищут («заправка», «yoqilg'i»): запрос
        /// словом вида отвечает ближайшими такого вида, а не заведениями,
        /// в чьём имени это слово случайно есть.
        var searchWords: [String] {
            switch self {
            case .fuel:        return ["азс", "заправка", "бензин", "zapravka", "benzin", "yoqilg'i", "azs",
                                       "айокш", "ayoqsh", "дизель", "dizel", "солярка"]
            case .hotel:       return ["гостиница", "отель", "хостел", "mehmonxona", "hotel", "otel"]
            case .cng:         return ["метан", "агнкс", "metan", "agnks", "gaz", "газ"]
            case .lpg:         return ["пропан", "агзс", "propan", "agzs", "suyultirilgan"]
            case .parking:     return ["парковка", "стоянка", "parking", "avtoturargoh", "to'xtash"]
            case .carWash:     return ["мойка", "автомойка", "moyka", "avtomoyka", "химчистка", "детейлинг"]
            case .carRepair:   return ["автосервис", "сервис", "ремонт", "сто", "servis", "ta'mirlash", "устахона", "ustaxona"]
            case .tyres:       return ["шиномонтаж", "вулканизация", "shinomontaj", "vulkanizatsiya"]
            case .charging:    return ["зарядка", "электрозарядка", "zaryadka", "quvvatlash"]
            case .food:        return ["кафе", "ресторан", "еда", "kafe", "restoran", "ovqat", "oshxona",
                                       "чайхана", "choyxona", "плов", "ош", "osh", "шашлык", "shashlik",
                                       "самса", "somsa", "столовая", "кофе", "кофейня", "kofe", "пицца", "бургер", "фастфуд", "fastfud"]
            case .pharmacy:    return ["аптека", "dorixona", "дорихона", "apteka", "дори", "dori"]
            case .atm:         return ["банкомат", "банк", "bankomat", "bank"]
            case .supermarket: return ["супермаркет", "магазин", "supermarket", "do'kon"]
            case .metro:       return ["метро", "metro", "metrosi", "м", "станция", "stansiya", "stantsiya",
                                       "bekat", "bekati", "station", "subway"]
            case .place:       return ["город", "shahar", "shahri", "шахар", "район", "rayon", "tuman", "махалля", "mahalla", "mahallasi", "mfy", "мфй",
                                       "квартал", "kvartal", "massiv", "массив", "mavze", "mavzesi", "микрорайон", "mikrorayon",
                                       "посёлок", "поселок", "кишлак", "qishloq"]
            case .mall:        return ["тц", "трц", "молл", "mall", "торговый", "савдо", "savdo"]
            case .market:      return ["базар", "рынок", "bozor", "bozori", "bazar", "dehqon", "ярмарка", "бозор"]
            case .hospital:    return ["больница", "поликлиника", "клиника", "госпиталь", "травмпункт",
                                       "kasalxona", "shifoxona", "poliklinika", "klinika"]
            case .university:  return ["вуз", "университет", "институт", "колледж", "техникум", "академия",
                                       "universitet", "institut", "kollej", "texnikum", "akademiya", "oliygoh"]
            case .government:  return ["хокимият", "hokimiyat", "администрация", "министерство", "vazirlik",
                                       "госуслуги", "загс", "prokuratura", "прокуратура"]
            case .station:     return ["вокзал", "автовокзал", "автостанция", "vokzal", "avtovokzal",
                                       "avtostansiya", "poezd", "поезд"]
            case .airport:     return ["аэропорт", "aeroport", "airport", "aeroporti", "аэровокзал"]
            case .mosque:      return ["мечеть", "масжид", "masjid", "mosque", "jom'e", "jome", "жоме",
                                       "храм", "церковь", "собор", "cherkov"]
            }
        }

        /// Ищется ли вид по НАЧАЛУ слова («запр» — заправка). У метро и
        /// местности — только целым словом: «мах» — начало «Махтумкули», а
        /// «шах» — «Шахристана», и список махаллей вместо улицы был бы ошибкой.
        /// Новые виды (16+) — тоже только целым словом: «уни» — начало
        /// «Универсама», «пол» — «Полторацкого», и вид перехватывал бы имя (7.8).
        var matchesPrefix: Bool { rawValue <= Self.lpg.rawValue }

        /// Плитки на пустом экране поиска — то, что ищут из машины.
        static let quick: [Kind] = [.fuel, .cng, .lpg, .parking, .carWash, .tyres, .charging, .pharmacy, .atm, .food]
    }

    let kind: Kind
    let name: String
    let point: CLLocationCoordinate2D
    /// Другие нынешние имена и старые («Хамза» у «Новзы») — для поиска
    /// (SearchIndex). Пятый и шестой элемент записи клетки, у старых файлов нет.
    var aliases: [String] = []
    var oldNames: [String] = []

    /// Безымянная парковка подписывается видом, а не пустой строкой; сеть
    /// заправок — одним именем, как бы её ни записали (FuelBrand).
    var title: String {
        guard !name.isEmpty else { return kind.title }
        guard kind == .fuel || kind == .cng || kind == .lpg else { return name }
        return FuelBrand.canonical(name) ?? name
    }

    var id: String {
        String(format: "%d|%@|%.5f|%.5f", kind.rawValue, name, point.latitude, point.longitude)
    }

    static func == (lhs: Self, rhs: Self) -> Bool { lhs.id == rhs.id }
}

nonisolated struct VenueBook: Sendable {
    let venues: [Venue]
    /// Сведённые имена — один раз при разборе, а не на каждую букву.
    private let tokens: [[String]]

    /// Вес записи справочника страны по её месту в файле (1 — первый город,
    /// 0 — последний кишлак; build_roads.country_directory пишет по важности).
    /// У мест самой клетки — 0. «Самарканд» из Ташкента — город, а не
    /// одноимённая улица рядом и не кишлак под Ташкентом.
    let importance: [Double]

    init(venues: [Venue]) {
        self.venues = venues
        tokens = venues.map { AddressBook.streetTokens($0.name) }
        importance = Array(repeating: 0, count: venues.count)
    }

    private init(venues: [Venue], tokens: [[String]], importance: [Double]) {
        self.venues = venues
        self.tokens = tokens
        self.importance = importance
    }

    /// Ключ справочника страны в подписанном индексе (build_roads.COUNTRY_KEY):
    /// города, посёлки, аэропорты, вокзалы, ТЦ — тем же форматом, что клетка.
    static let countryKey = "search_country"

    /// Клетка вместе со справочником страны (7.4): «Самарканд» находится из
    /// Ташкента и без сети. Записи справочника из уже загруженных клеток не
    /// дублируются.
    func adding(country: VenueBook?, cell: String) -> VenueBook {
        adding(country: country, cells: [cell])
    }

    func adding(country: VenueBook?, cells: Set<String>) -> VenueBook {
        guard let country, !country.venues.isEmpty else { return self }
        var venues = self.venues, tokens = self.tokens, importance = self.importance
        let count = Double(country.venues.count)
        for (index, venue) in country.venues.enumerated() where !cells.contains(Self.key(for: venue.point)) {
            venues.append(venue)
            tokens.append(country.tokens[index])
            // Круто вниз: города (начало файла) — около единицы, посёлки и
            // кишлаки — около нуля: кишлак «Мукими» не должен обгонять улицу.
            importance.append(pow(1 - Double(index) / count, AppConfig.searchImportanceCurve))
        }
        return VenueBook(venues: venues, tokens: tokens, importance: importance)
    }

    /// Склеить книги заведений нескольких соседних клеток (поиск у границы 0,5°).
    static func merged(_ books: [VenueBook]) -> VenueBook {
        if books.isEmpty { return VenueBook(venues: []) }
        if books.count == 1 { return books[0] }
        var venues: [Venue] = []
        var tokens: [[String]] = []
        var importance: [Double] = []
        var seen = Set<String>()
        for book in books {
            for (index, venue) in book.venues.enumerated() where seen.insert(venue.id).inserted {
                venues.append(venue)
                tokens.append(book.tokens[index])
                importance.append(book.importance[index])
            }
        }
        return VenueBook(venues: venues, tokens: tokens, importance: importance)
    }

    /// Ключ клетки — как у адресов, с буквой набора «v».
    static func key(for coordinate: CLLocationCoordinate2D) -> String {
        let row = Int(floor((coordinate.latitude + 90) / AddressBook.cellDegrees))
        let column = Int(floor((coordinate.longitude + 180) / AddressBook.cellDegrees))
        return "\(row)_\(column)_v"
    }

    /// Разобрать файл клетки: {"version":1,"venues":[[код, имя, lat, lon], …]}.
    /// nil — файл не наш; запись с незнакомым кодом или битыми числами —
    /// пропускается, а не роняет клетку.
    static func decode(_ data: Data) -> VenueBook? {
        // Не JSON — тот же ответ «файл не наш» (nil), что и при чужом формате.
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let rows = root["venues"] as? [[Any]] else { return nil }
        var out: [Venue] = []
        out.reserveCapacity(rows.count)
        for row in rows where row.count >= 4 {
            guard let code = (row[0] as? NSNumber)?.intValue, let kind = Venue.Kind(rawValue: code),
                  let name = row[1] as? String,
                  let lat = (row[2] as? NSNumber)?.doubleValue,
                  let lon = (row[3] as? NSNumber)?.doubleValue else { continue }
            out.append(Venue(kind: kind, name: name,
                             point: CLLocationCoordinate2D(latitude: lat / RoadTiles.scale,
                                                           longitude: lon / RoadTiles.scale),
                             aliases: row.count > 4 ? row[4] as? [String] ?? [] : [],
                             oldNames: row.count > 5 ? row[5] as? [String] ?? [] : []))
        }
        return VenueBook(venues: out)
    }

    /// Ближайшие заведения вида. Без позиции — первые по файлу (честнее, чем
    /// ничего: человек всё равно видит, что они есть).
    func nearest(_ kind: Venue.Kind, to near: CLLocationCoordinate2D?,
                 limit: Int = AppConfig.searchCategoryLimit) -> [Venue] {
        let ofKind = venues.filter { $0.kind == kind }
        guard let near else { return Array(ofKind.prefix(limit)) }
        return Array(ofKind.map { ($0, Self.distance(near, $0.point)) }
            .sorted { $0.1 < $1.1 }.prefix(limit).map(\.0))
    }

    /// Заведения вида ПО ПУТИ: не дальше `corridor` от линии маршрута и
    /// впереди текущего места, по порядку следования. С маршрутом «ближайшая
    /// АЗС» бывает позади или за рекой, а нужна та, что встретится на пути.
    func alongRoute(_ kind: Venue.Kind, points: [MKMapPoint], progress: Double,
                    corridor: Double = AppConfig.venueRouteCorridorMeters,
                    limit: Int = 8) -> [(venue: Venue, ahead: Double)] {
        guard points.count >= 2 else { return [] }
        var cum = [Double](repeating: 0, count: points.count)
        for i in 1..<points.count { cum[i] = cum[i - 1] + points[i - 1].distance(to: points[i]) }
        var rect = MKMapRect.null
        for point in points { rect = rect.union(MKMapRect(origin: point, size: MKMapSize(width: 0, height: 0))) }
        let pad = corridor * MKMapPointsPerMeterAtLatitude(points[0].coordinate.latitude)
        rect = rect.insetBy(dx: -pad, dy: -pad)
        var found: [(venue: Venue, ahead: Double)] = []
        for venue in venues where venue.kind == kind {
            let point = MKMapPoint(venue.point)
            guard rect.contains(point) else { continue }
            var hint = 0
            let (along, deviation) = RouteService.project(point, onto: points, cum: cum, hint: &hint)
            guard deviation <= corridor, along > progress else { continue }
            found.append((venue, along - progress))
        }
        return Array(found.sorted { $0.ahead < $1.ahead }.prefix(limit))
    }

    /// Вид, если запрос — слово вида («заправка», «мойка»).
    static func kind(for query: String) -> Venue.Kind? { kindMatch(for: query)?.kind }

    /// Вид по запросу и целым ли словом.
    ///
    /// Сначала точное слово во ВСЕХ видах, потом начало слова: «СТО» —
    /// автосервис, хотя оно же начало «стоянки», и первый по порядку вид
    /// (парковка) забирал его. Начало — с четырёх букв (план 03.12, 7.8):
    /// «сер» — это Сергели, а не автосервисы, «пар» — Паркент, а не парковки.
    /// Бренды («Корзинка») в слова вида не входят: их ищут по имени.
    static func kindMatch(for query: String) -> (kind: Venue.Kind, whole: Bool)? {
        let folded = AddressBook.fold(query)
        guard folded.count >= 3 else { return nil }
        if let exact = foldedKindWords.first(where: { $0.words.contains(folded) }) {
            return (exact.kind, true)
        }
        guard folded.count >= AppConfig.searchKindPrefixLetters else { return nil }
        return foldedKindWords.first { entry in
            entry.kind.matchesPrefix && entry.words.contains { $0.hasPrefix(folded) }
        }.map { ($0.kind, false) }
    }

    /// Слова видов, уже приведённые: раньше каждая буква запроса заново
    /// приводила все ~70 слов, до двух раз (аудит 11.10). Порядок видов —
    /// как в allCases: первый по порядку вид побеждает при равенстве.
    static let foldedKindWords: [(kind: Venue.Kind, words: [String])] =
        Venue.Kind.allCases.map { kind in (kind, kind.searchWords.map { AddressBook.fold($0) }) }

    /// Как спросить Apple о виде: категорией POI, где она есть (не зависит
    /// от языка — «AYOQSH» Apple не поймёт), иначе словом по-русски.
    static func appleQuery(_ kind: Venue.Kind) -> (categories: [MKPointOfInterestCategory], words: String) {
        switch kind {
        case .fuel:        return ([.gasStation], "АЗС")
        case .parking:     return ([.parking], "парковка")
        case .carWash:     return ([], "автомойка")
        case .carRepair:   return ([.automotiveRepair], "автосервис")
        case .tyres:       return ([], "шиномонтаж")
        case .charging:    return ([.evCharger], "зарядная станция")
        case .food:        return ([.restaurant, .cafe], "кафе")
        case .pharmacy:    return ([.pharmacy], "аптека")
        case .atm:         return ([.atm, .bank], "банкомат")
        case .supermarket: return ([.foodMarket], "супермаркет")
        case .hotel:       return ([.hotel], "гостиница")
        case .cng:         return ([.gasStation], "метан заправка")
        case .lpg:         return ([.gasStation], "пропан заправка")
        case .metro:       return ([.publicTransport], "метро")
        case .place:       return ([], "район")
        case .mall:        return ([.store], "торговый центр")
        case .market:      return ([.foodMarket], "базар")
        case .hospital:    return ([.hospital], "больница")
        case .university:  return ([.university], "университет")
        case .government:  return ([], "хокимият")
        case .station:     return ([.publicTransport], "вокзал")
        case .airport:     return ([.airport], "аэропорт")
        case .mosque:      return ([], "мечеть")
        }
    }

    /// Категория Apple Maps → наш вид заведения, чтобы строки Apple в поиске
    /// несли тот же значок и тон, что и свои.
    static func kind(forApple category: MKPointOfInterestCategory?) -> Venue.Kind? {
        guard let category else { return nil }
        switch category {
        case .gasStation: return .fuel
        case .evCharger: return .charging
        case .parking: return .parking
        case .automotiveRepair: return .carRepair
        case .restaurant, .cafe, .bakery, .brewery, .winery, .foodMarket: return category == .foodMarket ? .supermarket : .food
        case .pharmacy: return .pharmacy
        case .atm, .bank: return .atm
        case .hotel: return .hotel
        case .hospital: return .hospital
        case .university, .school: return .university
        case .publicTransport: return .station
        case .airport: return .airport
        case .store: return .mall
        default: return nil
        }
    }

    /// Поиск Apple по виду вокруг точки — общий для телефона и машины.
    static func apple(_ kind: Venue.Kind, near: CLLocationCoordinate2D?) async throws -> [Venue] {
        let (categories, words) = appleQuery(kind)
        let items: [MKMapItem]
        if let near, !categories.isEmpty {
            let request = MKLocalPointsOfInterestRequest(center: near, radius: AppConfig.appleCategoryRadiusMeters)
            request.pointOfInterestFilter = MKPointOfInterestFilter(including: categories)
            items = try await MKLocalSearch(request: request).start().mapItems
        } else {
            let request = MKLocalSearch.Request()
            request.naturalLanguageQuery = words
            request.resultTypes = .pointOfInterest
            if let near {
                request.region = MKCoordinateRegion(center: near, latitudinalMeters: AppConfig.searchRegionMeters,
                                                    longitudinalMeters: AppConfig.searchRegionMeters)
            }
            items = try await MKLocalSearch(request: request).start().mapItems
        }
        let found = items.map { Venue(kind: kind, name: $0.name ?? "", point: $0.placemark.coordinate) }
        guard let near else { return found }
        return found.sorted { distance(near, $0.point) < distance(near, $1.point) }
    }

    /// Поиск: слово вида — ближайшие этого вида; иначе — по имени (каждое
    /// слово запроса начинает какое-нибудь слово имени), ближние выше.
    func search(_ query: String, near: CLLocationCoordinate2D?, limit: Int = 8) -> [Venue] {
        if let kind = Self.kind(for: query) { return nearest(kind, to: near, limit: limit) }
        let want = AddressBook.tokens(query)
        guard !want.isEmpty, AddressBook.fold(query).count >= 2 else { return [] }
        var found: [(Venue, Double)] = []
        for (index, venue) in venues.enumerated() where !venue.name.isEmpty {
            let words = tokens[index]
            guard want.allSatisfy({ word in words.contains { $0.hasPrefix(word) } }) else { continue }
            found.append((venue, near.map { Self.distance($0, venue.point) } ?? 0))
        }
        return Array(found.sorted { $0.1 < $1.1 }.prefix(limit).map(\.0))
    }

    private static func distance(_ a: CLLocationCoordinate2D, _ b: CLLocationCoordinate2D) -> Double {
        GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude)
    }
}

// MARK: - Заплатка поиска (SearchPatch)

nonisolated extension VenueBook {

    /// Книга с правками мест. Правка находит место по отпечатку исходного
    /// файла (`SearchPatch.ref`), а не по тому, что с ним сделали раньше в
    /// этой же заплатке; нет такого места — правка пропускается.
    func patched(_ edits: [SearchPatch.VenueEdit]) -> VenueBook {
        guard !edits.isEmpty else { return self }
        var venues = self.venues, tokens = self.tokens, importance = self.importance
        // Отпечатки исходных мест: правка находит ближайшее место того же вида
        // в 40 м от точки отпечатка, а не строгое равенство.
        var anchors = venues.map { (kind: $0.kind.rawValue, lat: $0.point.latitude, lon: $0.point.longitude) }
        var removed = Set<Int>()
        func find(_ ref: String) -> Int? {
            guard let target = SearchPatch.parseRef(ref) else { return nil }
            var best: (index: Int, meters: Double)?
            for (i, a) in anchors.enumerated() where a.kind == target.kind && !removed.contains(i) {
                let d = GeoMath.fastDistance(target.lat, target.lon, a.lat, a.lon)
                if d <= SearchPatch.refRadiusMeters, d < (best?.meters ?? .infinity) { best = (i, d) }
            }
            return best?.index
        }
        for edit in edits {
            switch edit.op {
            case .add:
                guard let code = edit.kind, let kind = Venue.Kind(rawValue: code),
                      let name = edit.name, !name.isEmpty, let lat = edit.lat, let lon = edit.lon else { continue }
                let venue = Venue(kind: kind, name: name, point: CLLocationCoordinate2D(latitude: lat, longitude: lon),
                                  aliases: edit.alts ?? [], oldNames: edit.olds ?? [])
                let ref = edit.ref ?? SearchPatch.ref(of: venue)
                guard find(ref) == nil else { continue }
                anchors.append((code, lat, lon))
                venues.append(venue)
                tokens.append(AddressBook.streetTokens(name))
                importance.append(0)
            case .remove:
                if let ref = edit.ref, let i = find(ref) { removed.insert(i) }
            case .move, .rename, .kind:
                guard let ref = edit.ref, let i = find(ref), !removed.contains(i) else { continue }
                let old = venues[i]
                let name = edit.op == .rename ? (edit.name.flatMap { $0.isEmpty ? nil : $0 } ?? old.name) : old.name
                var kind = old.kind
                if edit.op == .kind, let code = edit.kind, let changed = Venue.Kind(rawValue: code) { kind = changed }
                var point = old.point
                if edit.op == .move, let lat = edit.lat, let lon = edit.lon {
                    point = CLLocationCoordinate2D(latitude: lat, longitude: lon)
                }
                var next = Venue(kind: kind, name: name, point: point, aliases: old.aliases, oldNames: old.oldNames)
                if edit.op == .rename {
                    if let alts = edit.alts { next.aliases = alts }
                    if let olds = edit.olds { next.oldNames = olds }
                }
                venues[i] = next
                if name != old.name { tokens[i] = AddressBook.streetTokens(name) }
            }
        }
        guard !removed.isEmpty else { return VenueBook(venues: venues, tokens: tokens, importance: importance) }
        let keep = venues.indices.filter { !removed.contains($0) }
        return VenueBook(venues: keep.map { venues[$0] }, tokens: keep.map { tokens[$0] },
                         importance: keep.map { importance[$0] })
    }
}
