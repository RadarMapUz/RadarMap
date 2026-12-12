//
//  SearchIndex.swift
//  RadarMap
//
//  Свой поиск по улицам и местам клетки — «как Elasticsearch», но на телефоне
//  и без сети (40G).
//
//  Жалоба владельца: «метро хамза» не находило ничего. Станция давно
//  называется «Новза», а прежний поиск знал одно имя на запись, требовал
//  каждое слово началом слова имени и ничего не знал о метро. Здесь:
//
//  — все имена записи: нынешнее, другие языки и `alt_name` (поля `a`), старые
//    (`o`) — найденное по старому имени подписывается «бывш. Хамза»;
//  — приведение `fold`: регистр, кириллица ↔ узбекская латиница ↔ русская
//    транслитерация, ё/е, все апострофы, «оʻ»/«ў», «гʻ»/«ғ», ҳ/х/h, қ/q/к;
//  — слова и начала слов, русское окончание («Амира» — «Amir»), нечёткое
//    совпадение (триграммы + Дамерау–Левенштейн, порог по длине слова);
//  — слова вида («метро», «bekati», «азс», «махалля») — подсказка, а не
//    часть имени; слова типа улицы («улица», «ko'chasi», «пр.») не обязательны;
//  — ранжирование — один счёт (SearchRank, 7.9): совпадение, поле имени,
//    близость, тип строки, своё, лишние слова; одна выдача мест и улиц;
//  — разбор строки до приведения — SearchQuery: сокращения, номера,
//    раскладка второй гипотезой (7.5–7.6).
//
//  Индекс строится один раз на клетку (`make`, @concurrent), запрос —
//  миллисекунды на файле Ташкента (бюджет — PerformanceBudgetTests).
//  Чистая логика — SearchIndexTests.
//

import CoreLocation
import Foundation

nonisolated struct SearchIndex: Sendable {

    /// Строка выдачи: дом или улица — или место.
    enum Row: Sendable {
        case address(Address)
        case venue(Venue)
    }

    /// Ответ экрану поиска: одна выдача по счёту (`rows`); `addresses` и
    /// `venues` — те же строки по видам, в том же порядке.
    struct Answer: Sendable {
        var addresses: [Address] = []
        var venues: [Venue] = []
        /// id строки (Address.id / Venue.id) → старое имя, по которому она
        /// нашлась: подпись «бывш. Хамза».
        var formerNames: [String: String] = [:]
        /// Первая строка выдачи — место (метро, махалля, заведение), а не улица.
        var venuesFirst = true
        var rows: [Row] = []
        /// Запрос — слово вида или его начало: строка «<Вид> рядом» отдельно.
        var category: Venue.Kind?
        /// Нашлось по запросу в другой раскладке («ghjcgtrn» — «проспект»).
        var layoutQuery: String?
        /// Есть ответ не по догадке (точное, начало, старое имя).
        var strong = false
        /// Номер дома из запроса, которого в данных нет: показаны улицы.
        var missingHouse: String?

        static let empty = Answer()
    }

    // MARK: - Данные индекса

    private let book: AddressBook?
    private let venueBook: VenueBook?
    private let streetCount: Int

    /// Одно имя одной записи. Документ — улица (`doc < streetCount`) или
    /// заведение (`doc - streetCount`).
    private struct Name: Sendable {
        let doc: Int32
        let old: Bool
        /// Основное имя записи, а не другое из `a`: при равном совпадении
        /// улица, которая так и называется, выше той, у чьего куска в OSM
        /// это имя записано вторым («Botkin ko'chasi» с int_name «Mirzo
        /// Ulugbek Avenue»).
        let primary: Bool
        /// Значимых слов в имени (без слов типа улицы): «точное» — когда
        /// запрос покрыл их все.
        let core: Int
        let text: String
    }

    private let names: [Name]
    /// Уникальные приведённые слова — байтами (ASCII после fold).
    private let tokens: [[UInt8]]
    private let tokenIDs: [String: Int32]
    /// Слово → имена, где оно есть.
    private let postings: [[Int32]]
    /// Слово — тип улицы («kuchasi», «ulitsa»): началом или нечётко им не совпадаем.
    private let streetToken: [Bool]
    /// id слов по алфавиту (байтами) — для поиска по началу слова.
    private let sortedTokens: [Int32]
    /// Триграмма (с меткой начала слова) → слова — кандидаты нечёткого.
    private let trigrams: [UInt32: [Int32]]
    /// Номера домов (houseKey, байтами) по алфавиту и дома с каждым: «ka 1»
    /// берёт дом 1 сразу у всех подходящих улиц, не перебирая их дома.
    private let houseKeys: [[UInt8]]
    private let housesByKey: [[Int32]]
    /// Дом (индекс в `addresses`) → его улица.
    private let houseStreet: [Int32]
    /// Клетки с городской плотностью домов: d₀ близости 5 км, иначе 30.
    private let urbanCells: Set<Int64>

    // MARK: - Сборка

    init(book: AddressBook?, venues: VenueBook?) {
        self.book = book
        self.venueBook = venues
        let streets = book?.streets ?? []
        streetCount = streets.count

        var names: [Name] = []
        var tokens: [[UInt8]] = []
        var tokenIDs: [String: Int32] = [:]
        var postings: [[Int32]] = []

        func add(_ text: String, doc: Int, old: Bool, primary: Bool = false) {
            let variants = Self.variants(text)
            guard let main = variants.first, !main.isEmpty else { return }
            let id = Int32(names.count)
            let core = Set(main.filter { !Self.streetWords.contains($0) }).count
            names.append(Name(doc: Int32(doc), old: old, primary: primary, core: max(core, 1), text: text))
            var seen = Set<Int32>()
            for word in variants.joined() {
                let token: Int32
                if let known = tokenIDs[word] {
                    token = known
                } else {
                    token = Int32(tokens.count)
                    tokenIDs[word] = token
                    tokens.append(Array(word.utf8))
                    postings.append([])
                }
                if seen.insert(token).inserted { postings[Int(token)].append(id) }
            }
        }

        for (index, street) in streets.enumerated() {
            add(street.name, doc: index, old: false, primary: true)
            for alias in street.aliases { add(alias, doc: index, old: false) }
            for old in street.oldNames { add(old, doc: index, old: true) }
        }
        for (index, venue) in (venues?.venues ?? []).enumerated() where !venue.name.isEmpty {
            let doc = streets.count + index
            add(venue.name, doc: doc, old: false, primary: true)
            for alias in venue.aliases { add(alias, doc: doc, old: false) }
            for old in venue.oldNames { add(old, doc: doc, old: true) }
        }

        var trigrams: [UInt32: [Int32]] = [:]
        for (id, bytes) in tokens.enumerated() where bytes.count >= 3 {
            var seen = Set<UInt32>()
            for gram in Self.trigrams(of: bytes) where seen.insert(gram).inserted {
                trigrams[gram, default: []].append(Int32(id))
            }
        }

        var byKey: [String: [Int32]] = [:]
        var houseStreet = [Int32](repeating: 0, count: book?.addresses.count ?? 0)
        for (index, street) in streets.enumerated() {
            for (offset, key) in street.houseKeys.enumerated() {
                let address = street.houses.lowerBound + offset
                houseStreet[address] = Int32(index)
                byKey[key, default: []].append(Int32(address))
            }
        }
        let keyed = byKey.map { (Array($0.key.utf8), $0.value) }.sorted { Self.less($0.0, $1.0) }
        self.houseKeys = keyed.map(\.0)
        self.housesByKey = keyed.map(\.1)
        self.houseStreet = houseStreet
        var perCell: [Int64: Int] = [:]
        for address in book?.addresses ?? [] { perCell[Self.urbanKey(address.point), default: 0] += 1 }
        self.urbanCells = Set(perCell.filter { $0.value >= AppConfig.searchUrbanCellHouses }.keys)

        self.names = names
        self.tokens = tokens
        self.tokenIDs = tokenIDs
        self.streetToken = tokens.map { Self.streetWords.contains(String(decoding: $0, as: UTF8.self)) }
        self.postings = postings
        self.sortedTokens = (0..<Int32(tokens.count)).sorted {
            Self.less(tokens[Int($0)], tokens[Int($1)])
        }
        self.trigrams = trigrams
    }

    // MARK: - Приведение

    /// Приведение имени и запроса к одной «слабой латинице» — `AddressBook.fold`
    /// плюс то, чего ему не хватало для поиска: «о'»/«г'» кириллицей с
    /// апострофом (так пишут без ў/ғ на клавиатуре), «дж»/«dj» = «j»
    /// («Алимджан» — «Olimjon»), «kh» = «h» («Khamza» — «Хамза»).
    static func fold(_ text: String, uzbekU: Bool = true) -> String {
        var prepared = ""
        prepared.reserveCapacity(text.count)
        var previous: Character?
        for character in text.lowercased() {
            if apostrophes.contains(character), let last = previous {
                if last == "о" { prepared.removeLast(); prepared.append("ў"); previous = nil; continue }
                if last == "г" { prepared.removeLast(); prepared.append("ғ"); previous = nil; continue }
            }
            prepared.append(character)
            previous = character
        }
        var folded = AddressBook.fold(prepared, uzbekU: uzbekU)
        if folded.contains("dj") { folded = folded.replacingOccurrences(of: "dj", with: "j") }
        if folded.contains("kh") { folded = folded.replacingOccurrences(of: "kh", with: "h") }
        return folded
    }

    private static let apostrophes: Set<Character> = ["'", "\u{2018}", "\u{2019}", "\u{02BB}",
                                                      "\u{02BC}", "`", "\u{00B4}", "\u{02B9}"]

    static func words(_ text: String, uzbekU: Bool = true) -> [String] {
        fold(text, uzbekU: uzbekU).split(separator: " ").map(String.init)
    }

    /// Все виды слов имени: «оʻ» как «у» и как «о» («Kokcha» без апострофа),
    /// и «ё» как «е» — русский пишет «Бунедкор» без точек.
    private static func variants(_ text: String) -> [[String]] {
        var out = [words(text)]
        let plainO = words(text, uzbekU: false)
        if plainO != out[0] { out.append(plainO) }
        if text.contains("ё") || text.contains("Ё") {
            let plainE = words(text.replacingOccurrences(of: "ё", with: "е")
                .replacingOccurrences(of: "Ё", with: "Е"))
            if !out.contains(plainE) { out.append(plainE) }
        }
        return out
    }

    // MARK: - Словари запроса

    /// Слова типа улицы: не обязательны и не значимы («улица Навои» находит
    /// «Alisher Navoiy ko'chasi»), но говорят «ищу улицу».
    static let streetWords: Set<String> = AddressBook.noise
        .subtracting(softWords)
        .union(["ulitsasi", "avenue", "prospekt", "prospekti", "shassesi", "berk", "atish",
                "tor", "kuchasi", "proezd", "bulvar", "bulvari"].map { fold($0) })

    /// Слова, которые обычно ничего не сужают («Ташкент», «шахри») — но если
    /// кроме них в запросе нет ничего, ищем по ним: «Тошкент шахри» — это
    /// сам город.
    static let softWords: Set<String> = Set(["ташкент", "toshkent", "tashkent", "dam", "uy"]
        .map { fold($0) })

    /// Слово вида → вид («метро» → .metro). Только целые слова: начало слова
    /// решает `VenueBook.kind` для запроса из одного слова, как раньше.
    private static let kindWords: [String: Venue.Kind] = {
        var out: [String: Venue.Kind] = [:]
        for (kind, words) in VenueBook.foldedKindWords {
            for word in words where out[word] == nil { out[word] = kind }
        }
        return out
    }()

    // MARK: - Запрос

    /// Слово запроса, разобранное: обязательное, вид, тип улицы или мягкое.
    private struct Query {
        var required: [String] = []
        var optional: [String] = []
        var kinds: Set<Venue.Kind> = []
        var wantsStreet = false
        var house: String?
        /// Последнее слово ещё набирается — ищем и по его началу нечётко.
        var typing = true
        /// В запросе инициал с точкой («K.G‘ofurov»): однобуквенное слово
        /// ищется и началом слова, как у старого поиска.
        var initials = false
    }

    /// `splitHouse: false` — число остаётся словом имени: «Юнусабад 11» для
    /// мест — это квартал «Юнусабад-11», а не дом 11.
    private static func parse(_ parsed: SearchQuery.Parsed, text: String, splitHouse: Bool = true) -> Query {
        var query = Query()
        query.house = splitHouse ? parsed.house : nil
        query.typing = parsed.typing
        query.initials = text.range(of: #"(^|[\s.])\p{L}\."#, options: .regularExpression) != nil
        var soft: [String] = []
        for raw in splitHouse ? parsed.words : parsed.all {
            for word in words(raw) {
                if let kind = kindWords[word] {
                    query.kinds.insert(kind)
                    query.optional.append(word)
                } else if streetWords.contains(word) {
                    query.wantsStreet = true
                    query.optional.append(word)
                } else if softWords.contains(word) {
                    soft.append(word)
                } else {
                    query.required.append(word)
                }
            }
        }
        if query.required.isEmpty {
            query.required = soft
        } else {
            query.optional += soft
        }
        return query
    }

    /// Найти улицы, дома и места по строке, как её набрали. `near` — точка
    /// отсчёта близости (машина или центр сдвинутой карты), `personal` —
    /// свои места и недавние цели.
    func search(_ text: String, near: CLLocationCoordinate2D?, personal: [SearchRank.Personal] = [],
                streetLimit: Int = 12, venueLimit: Int = 8) -> Answer {
        let first = answer(text, near: near, personal: personal, streetLimit: streetLimit, venueLimit: venueLimit)
        // Вторая гипотеза — другая раскладка, только если первая ничего
        // надёжного не дала: «ghjcgtrn yfdjb» — это «проспект навои».
        guard !first.strong, let swapped = SearchQuery.layoutSwapped(text) else { return first }
        var second = answer(swapped, near: near, personal: personal, streetLimit: streetLimit, venueLimit: venueLimit)
        guard second.strong else { return first }
        second.layoutQuery = swapped
        return second
    }

    /// Поиск вне главного потока (правило 11): запрос идёт на каждую букву.
    @concurrent static func find(_ index: SearchIndex, _ text: String, near: CLLocationCoordinate2D?,
                                 personal: [SearchRank.Personal]) async -> Answer {
        index.search(text, near: near, personal: personal)
    }

    private func answer(_ text: String, near: CLLocationCoordinate2D?, personal: [SearchRank.Personal],
                        streetLimit: Int, venueLimit: Int) -> Answer {
        guard Self.fold(text).count >= 2 else { return .empty }
        var answer = Answer()
        let category = VenueBook.kindMatch(for: text)
        let parsed = SearchQuery.parse(text)
        let query = Self.parse(parsed, text: text)
        // Места — с числом как словом имени: номер дома бывает только у улицы.
        // Инициал с точкой («K.G‘») — тоже только улицы: «k» и «g» началом
        // слова — это полгорода мест, и они вставали первыми.
        var placeQuery = query.house == nil ? query : Self.parse(parsed, text: text, splitHouse: false)
        placeQuery.initials = false
        guard !query.required.isEmpty || !placeQuery.required.isEmpty else {
            // Запрос — слово вида целиком («азс», «метро»): ближайшие этого вида.
            if let category, category.whole, let venueBook {
                answer.venues = venueBook.nearest(category.kind, to: near, limit: venueLimit)
                answer.rows = answer.venues.map(Row.venue)
                answer.category = category.kind
                answer.strong = !answer.venues.isEmpty
            }
            answer.venuesFirst = true
            return answer
        }
        let streetDocs = candidates(query)
        let placeDocs = query.house == nil && !query.initials ? streetDocs : candidates(placeQuery)

        var streets: [(Int, Candidate)] = []
        var venues: [(Int, Candidate)] = []
        for (doc, candidate) in streetDocs where Int(doc) < streetCount {
            streets.append((Int(doc), candidate))
        }
        for (doc, candidate) in placeDocs where Int(doc) >= streetCount {
            venues.append((Int(doc) - streetCount, candidate))
        }
        // Есть хоть один ответ не по догадке — догадки не показываем: «лукойл»
        // нашёл АЗС, и девять улиц «Suhayl ko'chasi» под ней — шум, который
        // ещё и сдвигает ответы Apple вниз.
        let strong = streets.contains { !$0.1.weak } || venues.contains { !$0.1.weak }
        if strong {
            streets.removeAll { $0.1.weak }
            venues.removeAll { $0.1.weak }
        }
        answer.strong = strong
        // Категория не перехватывает имя (7.8): целое слово вида — всегда
        // отдельной строкой, начало слова — только если имени не нашлось.
        if let category, category.whole || !strong { answer.category = category.kind }
        return finish(answer, streets: streets, venues: venues, query: query, placeQuery: placeQuery,
                      near: near, personal: personal, streetLimit: streetLimit, venueLimit: venueLimit)
    }

    /// Документы, где есть все обязательные слова запроса, с лучшим совпадением.
    private func candidates(_ query: Query) -> [Int32: Candidate] {
        let found = intersect(query)
        guard found.isEmpty else { return found }
        // «амир темур шо», «буюк ипак йу» — начало слова типа улицы посреди
        // набора («shoh», «yo'li»): само оно с «shah…» не совпадает (так «ka 1»
        // не значит «все улицы»), и пустой ответ мигал на каждой второй букве.
        // Такое слово необязательно — кроме единственного слова запроса и
        // одной-двух букв перед номером дома.
        var relaxed = query
        relaxed.required = query.required.enumerated().filter { position, word in
            let isLast = position == query.required.count - 1
            let shortBeforeHouse = query.house != nil && word.count <= 2
            return !(isLast && query.required.count > 1 && !shortBeforeHouse && Self.isStreetWordStart(word))
        }.map(\.element)
        guard relaxed.required.count < query.required.count else { return [:] }
        relaxed.optional.append(query.required[query.required.count - 1])
        relaxed.wantsStreet = true
        return intersect(relaxed)
    }

    /// Слово — начало слова типа улицы («sha» — «shah», «yu» — «yuli»).
    private static func isStreetWordStart(_ word: String) -> Bool {
        streetWords.contains { $0.hasPrefix(word) }
    }

    private func intersect(_ query: Query) -> [Int32: Candidate] {
        guard !query.required.isEmpty else { return [:] }
        // Совпадения каждого обязательного слова: имя → сила (1 — слово
        // целиком, 0,9 — начало или окончание, меньше — догадка).
        var perWord: [[Int32: Float]] = []
        for (position, word) in query.required.enumerated() {
            let last = position == query.required.count - 1 && query.typing
            let found = matches(word, typing: last, initial: query.initials)
            if found.isEmpty { return [:] }
            perWord.append(found)
        }
        // Имена, где есть необязательные слова запроса: множества — один раз
        // на запрос, а не проверка списка на каждое имя-кандидат.
        let optionalNames = query.optional.map { word in
            prefixTokens(word).reduce(into: Set<Int32>()) { set, token in set.formUnion(postings[Int(token)]) }
        }

        // Пересечение — от самого узкого слова.
        let order = perWord.indices.sorted { perWord[$0].count < perWord[$1].count }
        var best: [Int32: Candidate] = [:]
        for (nameID, first) in perWord[order[0]] {
            var sum = first
            var weakest = first
            var all = true
            for index in order.dropFirst() {
                guard let strength = perWord[index][nameID] else { all = false; break }
                sum += strength
                weakest = min(weakest, strength)
            }
            guard all else { continue }
            let name = names[Int(nameID)]
            let weak = weakest < Self.strongMatch
            let optional = optionalNames.reduce(0) { $0 + ($1.contains(nameID) ? 1 : 0) }
            let field: SearchRank.Field = name.old ? .old : (name.primary ? .primary : .alias)
            let score = SearchRank.text(match: Double(sum) / Double(perWord.count), field: field,
                                        extraWords: name.core - query.required.count, optionalWords: optional)
            // «бывш.» — только когда нашлось именно по старому имени, а не
            // догадкой рядом с ним: иначе подпись выдаёт догадку за объяснение.
            let candidate = Candidate(score: score, weak: weak, former: name.old && !weak ? name.text : nil)
            if let current = best[name.doc], !candidate.better(than: current) { continue }
            best[name.doc] = candidate
        }
        return best
    }

    /// Сила совпадения слова, с которой ответ — не догадка (начало слова).
    private static let strongMatch: Float = 0.9

    private struct Candidate {
        /// Текстовая часть счёта (SearchRank.text).
        let score: Double
        /// Хоть одно слово совпало догадкой (нечётко или серединой слова).
        let weak: Bool
        let former: String?

        func better(than other: Candidate) -> Bool {
            if weak != other.weak { return !weak }
            return score > other.score
        }
    }

    // MARK: - Выдача

    private struct Scored<Item> {
        let item: Item
        let score: Double
        let distance: Double
        let order: Int

        static func less(_ left: Self, _ right: Self) -> Bool {
            if left.score != right.score { return left.score > right.score }
            if left.distance != right.distance { return left.distance < right.distance }
            return left.order < right.order
        }
    }

    /// Умный пространственный поиск «категория + район/улица» («аптека
    /// чиланзар», «метан сергели», «кафе навои»): какие виды ищем вокруг
    /// найденного ориентира, если человек указал и вид, и место.
    private static let spatialServiceKinds: Set<Venue.Kind> = [
        .fuel, .parking, .carWash, .carRepair, .tyres, .charging, .food,
        .pharmacy, .atm, .supermarket, .hotel, .cng, .lpg, .hospital, .mosque,
    ]
    private static let spatialAnchorKinds: Set<Venue.Kind> = [
        .place, .metro, .mall, .market, .university, .station, .airport,
    ]

    /// Разбить «5/23» (из «Чиланзар 5-23») на номер квартала и номер дома.
    private static func splitQuarterHouse(_ house: String) -> (quarter: String, house: String)? {
        guard let slash = house.firstIndex(of: "/") else { return nil }
        let quarter = String(house[..<slash])
        let rest = String(house[house.index(after: slash)...])
        guard !quarter.isEmpty, !rest.isEmpty,
              quarter.allSatisfy(\.isNumber),
              let number = Int(quarter), number >= 1, number <= AppConfig.searchQuarterMax else { return nil }
        return (quarter, rest)
    }

    private func finish(_ start: Answer, streets: [(Int, Candidate)], venues: [(Int, Candidate)],
                        query: Query, placeQuery: Query, near: CLLocationCoordinate2D?,
                        personal: [SearchRank.Personal], streetLimit: Int, venueLimit: Int) -> Answer {
        var answer = start
        let urban = near.map(isUrban) ?? true
        func place(_ point: CLLocationCoordinate2D, type: SearchRank.RowType, hinted: Bool) -> (Double, Double) {
            let distance = near.map { Self.distance($0, point) }
            return (SearchRank.place(distance: distance, urban: urban, type: type,
                                     own: SearchRank.own(point, personal), hinted: hinted), distance ?? 0)
        }

        // Места.
        var venueRows: [(Venue, Double)] = []
        var seenVenues = Set<String>()
        if let venueBook, !venues.isEmpty {
            let distances = venues.map { index, _ in near.map { Self.distance($0, venueBook.venues[index].point) } }
            let nearPlaceText = SearchRank.nearPlaceText(zip(venues, distances).map { item, distance in
                (text: item.1.score, distance: distance, type: SearchRank.RowType.venue(venueBook.venues[item.0].kind))
            })
            let rows = zip(venues, distances).map { item, distance -> Scored<(Int, Candidate)> in
                let (index, candidate) = item
                let venue = venueBook.venues[index]
                let (extra, shown) = place(venue.point, type: .venue(venue.kind),
                                           hinted: placeQuery.kinds.contains(venue.kind))
                let importance = venueBook.importance[index]
                let score = candidate.score + extra + AppConfig.searchWeightImportance * importance
                    - SearchRank.otherRegion(distance: distance, text: candidate.score,
                                             nearPlaceText: nearPlaceText, importance: importance)
                return Scored(item: (index, candidate), score: score, distance: shown, order: index)
            }
            var ranked = Ranked(rows, by: Scored.less)
            while venueRows.count < venueLimit, let row = ranked.next() {
                let venue = venueBook.venues[row.item.0]
                guard seenVenues.insert(venue.id).inserted else { continue }
                venueRows.append((venue, row.score))
                if let former = row.item.1.former { answer.formerNames[venue.id] = former }
            }
        }

        // «Категория + место/улица» («аптека чиланзар», «метан сергели»,
        // «кафе навои»): ищем заведения нужного вида вокруг найденного района,
        // метро, ТЦ или улицы. Прямое совпадение по имени остаётся выше.
        let spatialKinds = placeQuery.kinds.intersection(Self.spatialServiceKinds)
        if let venueBook, !spatialKinds.isEmpty, !placeQuery.required.isEmpty {
            let directOfKind = venueRows.filter { spatialKinds.contains($0.0.kind) }.count
            if directOfKind < venueLimit,
               let anchor = spatialAnchor(streets: streets, venues: venues, venueBook: venueBook, near: near) {
                var nearby: [(venue: Venue, distance: Double, index: Int)] = []
                for (index, venue) in venueBook.venues.enumerated() where spatialKinds.contains(venue.kind) {
                    guard !seenVenues.contains(venue.id) else { continue }
                    let distance = anchor.distance(to: venue.point)
                    guard distance <= anchor.radius else { continue }
                    nearby.append((venue, distance, index))
                }
                if !nearby.isEmpty {
                    nearby.sort { ($0.distance, $0.index) < ($1.distance, $1.index) }
                    let base = AppConfig.searchWeightMatch
                        + AppConfig.searchWeightField * SearchRank.Field.alias.weight
                        - AppConfig.searchSpatialPenalty
                        + AppConfig.searchWeightHint
                    for item in nearby.prefix(venueLimit - directOfKind) where seenVenues.insert(item.venue.id).inserted {
                        let prox = AppConfig.searchWeightProximity * exp(-item.distance / max(anchor.radius, 1))
                        let typeWeight = AppConfig.searchWeightType * SearchRank.RowType.venue(item.venue.kind).weight
                        let ownWeight = AppConfig.searchWeightOwn * SearchRank.own(item.venue.point, personal)
                        venueRows.append((item.venue, base + prox + typeWeight + ownWeight))
                    }
                    venueRows.sort { $0.1 > $1.1 }
                    if venueRows.count > venueLimit { venueRows = Array(venueRows.prefix(venueLimit)) }
                    answer.strong = true
                }
            }
        }

        // Улицы и дома.
        var addressRows: [(Address, Double)] = []
        if let book, !streets.isEmpty {
            func lookupHouses(_ house: String, on matchedStreets: [(Int, Candidate)]) {
                // Сначала точный номер (он всегда выше начала номера) — из
                // индекса номеров, без перебора домов каждой улицы; начало
                // номера («1» — «12», «1а») — только если точных не хватило.
                var position = [Int32](repeating: -1, count: streetCount)
                for (slot, street) in matchedStreets.enumerated() { position[street.0] = Int32(slot) }
                let key = Array(house.utf8)
                let keys = houseKeyRange(key)
                let exactKey = keys.first.flatMap { houseKeys[$0] == key ? $0 : nil }
                func row(_ address: Int32, penalty: Double) -> Scored<(Int, Candidate)>? {
                    let slot = position[Int(houseStreet[Int(address)])]
                    guard slot >= 0 else { return nil }
                    let candidate = matchedStreets[Int(slot)].1
                    let (extra, distance) = place(book.addresses[Int(address)].point, type: .house,
                                                  hinted: query.wantsStreet)
                    return Scored(item: (Int(address), candidate), score: candidate.score + extra - penalty,
                                  distance: distance, order: Int(address))
                }
                func show(_ rows: [Scored<(Int, Candidate)>]) {
                    var ranked = Ranked(rows, by: Scored.less)
                    while addressRows.count < streetLimit, let row = ranked.next() {
                        let address = book.addresses[row.item.0]
                        let twin = addressRows.contains { other, _ in
                            other.house == address.house
                                && Self.sameStreet(other.street, address.street)
                                && Self.distance(other.point, address.point) < AppConfig.addressDuplicateMeters
                        }
                        if twin { continue }
                        addressRows.append((address, row.score))
                        if let former = row.item.1.former { answer.formerNames[address.id] = former }
                    }
                }
                let prefixPenalty = AppConfig.searchWeightMatch * Double(1 - Self.strongMatch)
                if let exactKey { show(housesByKey[exactKey].compactMap { row($0, penalty: 0) }) }
                if addressRows.count < streetLimit {
                    let longer = keys.filter { $0 != exactKey }
                    let indexed = longer.reduce(0) { $0 + housesByKey[$1].count }
                    let scanned = matchedStreets.reduce(0) { $0 + book.streets[$1.0].houses.count }
                    var rows: [Scored<(Int, Candidate)>] = []
                    if indexed <= scanned {
                        for slot in longer { rows += housesByKey[slot].compactMap { row($0, penalty: prefixPenalty) } }
                    } else {
                        for (index, _) in matchedStreets {
                            let street = book.streets[index]
                            for (offset, houseKey) in street.houseKeys.enumerated()
                            where houseKey.utf8.count > key.count && houseKey.utf8.starts(with: key) {
                                if let scored = row(Int32(street.houses.lowerBound + offset), penalty: prefixPenalty) {
                                    rows.append(scored)
                                }
                            }
                        }
                    }
                    show(rows)
                }
            }
            if let house = query.house {
                lookupHouses(house, on: streets)
                // Ташкентская запись квартала: «Чиланзар 5-23», «Юнусабад 11-14».
                // Если дома «5/23» на «Чиланзаре» нет — пробуем «Чиланзар 5» + дом «23».
                if addressRows.isEmpty, let split = Self.splitQuarterHouse(house) {
                    var quarterQuery = query
                    quarterQuery.required.append(split.quarter)
                    quarterQuery.house = split.house
                    let quarterStreets = candidates(quarterQuery).compactMap { doc, cand -> (Int, Candidate)? in
                        Int(doc) < streetCount && !cand.weak ? (Int(doc), cand) : nil
                    }
                    if !quarterStreets.isEmpty {
                        lookupHouses(split.house, on: quarterStreets)
                    }
                }
                // Такого дома в данных нет (у OSM адрес есть у трети домов) —
                // улица, а не пустой экран; подпись говорит, что номер не найден.
                if addressRows.isEmpty {
                    addStreetRows()
                    if !addressRows.isEmpty { answer.missingHouse = house }
                }
            } else {
                addStreetRows()
            }
            func addStreetRows() {
                var rows: [Scored<(Int, Int, Candidate)>] = []
                rows.reserveCapacity(streets.count)
                for (index, candidate) in streets {
                    let street = book.streets[index]
                    guard !street.houses.isEmpty else { continue }
                    var pick = street.houses.lowerBound + street.houses.count / 2
                    if let near {
                        var pickDistance = Double.infinity
                        for house in street.houses {
                            let distance = Self.distance(near, book.addresses[house].point)
                            if distance < pickDistance { pick = house; pickDistance = distance }
                        }
                    }
                    let (extra, distance) = place(book.addresses[pick].point, type: .street, hinted: query.wantsStreet)
                    // Размер улицы по числу домов: проспект Навои (183 дома) —
                    // не одноимённый переулок и не город за 350 км. Класса
                    // дороги в файле адресов нет — дома лучший его заменитель.
                    let size = AppConfig.searchWeightStreetSize
                        * min(1, Double(street.houses.count) / AppConfig.searchStreetSizeHouses)
                    // Перекрёсток — ответ на два имени («Навои Абая»); на одно
                    // («Навои») первыми идут сами улицы.
                    let crossing = street.kind == .crossing && query.required.count < 2
                        ? AppConfig.searchCrossingSingleNamePenalty : 0
                    rows.append(Scored(item: (index, pick, candidate), score: candidate.score + extra + size - crossing,
                                       distance: distance, order: index))
                }
                var ranked = Ranked(rows, by: Scored.less)
                while addressRows.count < streetLimit, let row = ranked.next() {
                    let address = Address(street: book.streets[row.item.0].name, house: "",
                                          point: book.addresses[row.item.1].point)
                    // Одна улица — одна строка: в OSM она лежит кусками с
                    // разными апострофами и словами типа, и тройка ответов
                    // бывала тремя записями одного проспекта.
                    let twin = addressRows.contains { other, _ in
                        Self.sameStreet(other.street, address.street)
                            && Self.distance(other.point, address.point) < AppConfig.searchStreetDuplicateMeters
                    }
                    if twin { continue }
                    addressRows.append((address, row.score))
                    if let former = row.item.2.former { answer.formerNames[address.id] = former }
                }
            }
        }

        // Одна выдача: слияние двух упорядоченных списков по счёту — порядок
        // внутри каждого (точный номер выше начала номера) сохраняется.
        var a = 0, v = 0
        while a < addressRows.count || v < venueRows.count {
            let takeVenue = a == addressRows.count
                || (v < venueRows.count && venueRows[v].1 >= addressRows[a].1)
            if takeVenue {
                answer.rows.append(.venue(venueRows[v].0)); v += 1
            } else {
                answer.rows.append(.address(addressRows[a].0)); a += 1
            }
        }
        answer.addresses = addressRows.map(\.0)
        answer.venues = venueRows.map(\.0)
        if case .address? = answer.rows.first { answer.venuesFirst = false } else { answer.venuesFirst = true }
        return answer
    }

    /// Одна ли это улица по имени: без апострофов, регистра и слов типа
    /// («ko'chasi», «shoh», «улица», «проспект»).
    static func sameStreet(_ left: String, _ right: String) -> Bool {
        left == right || streetBase(left) == streetBase(right)
    }

    /// Основа имени для склейки записей: без слов типа и без конечной гласной
    /// длинных слов — «Проспект Амира Темура» и «Amir Temur shoh ko'chasi»,
    /// «улица Бабура» и «Bobur ko'chasi» — одна улица. Только для склейки
    /// соседних записей (searchStreetDuplicateMeters), не для поиска.
    static func streetBase(_ name: String) -> String {
        fold(name).split(separator: " ").map(String.init).filter { !streetWords.contains($0) }.map { word in
            guard word.count > 4, let last = word.last, "aeiouy".contains(last) else { return word }
            return String(word.dropLast())
        }.joined(separator: " ")
    }

    /// Строки по порядку `less` без полной сортировки: в ответ идут 8–12
    /// из тысяч, и сортировка всех была главной ценой запроса. Берёт первые
    /// `take`, при нехватке (дубли пропущены) — вдвое больше. `less` —
    /// строгий полный порядок, иначе добор сдвинет уже выданные строки.
    private struct Ranked<Row>: IteratorProtocol {
        private let rows: [Row]
        private let less: (Row, Row) -> Bool
        private var take: Int
        private var top: [Row] = []
        private var position = 0
        private var started = false

        init(_ rows: [Row], take: Int = 16, by less: @escaping (Row, Row) -> Bool) {
            self.rows = rows
            self.less = less
            self.take = take
        }

        mutating func next() -> Row? {
            if position == top.count {
                if started, top.count == rows.count { return nil }
                if started { take *= 2 }
                started = true
                top = SearchIndex.leading(rows, take, by: less)
                guard position < top.count else { return nil }
            }
            defer { position += 1 }
            return top[position]
        }
    }

    /// Первые `count` строк по порядку `less`, отсортированные.
    private static func leading<Row>(_ rows: [Row], _ count: Int, by less: (Row, Row) -> Bool) -> [Row] {
        if count >= rows.count { return rows.sorted(by: less) }
        var top: [Row] = []
        top.reserveCapacity(count + 1)
        for row in rows {
            if top.count == count, let last = top.last, !less(row, last) { continue }
            var low = 0, high = top.count
            while low < high {
                let mid = (low + high) / 2
                if less(top[mid], row) { low = mid + 1 } else { high = mid }
            }
            top.insert(row, at: low)
            if top.count > count { top.removeLast() }
        }
        return top
    }

    /// Номера домов, начинающиеся с `prefix` (включая равный), — индексы в `houseKeys`.
    private func houseKeyRange(_ prefix: [UInt8]) -> Range<Int> {
        var low = 0, high = houseKeys.count
        while low < high {
            let mid = (low + high) / 2
            if Self.less(houseKeys[mid], prefix) { low = mid + 1 } else { high = mid }
        }
        var end = low
        while end < houseKeys.count, houseKeys[end].starts(with: prefix) { end += 1 }
        return low..<end
    }

    private static func urbanKey(_ point: CLLocationCoordinate2D) -> Int64 {
        let step = AppConfig.searchUrbanCellDegrees
        return Int64(floor(point.latitude / step)) << 32 | Int64(Int32(truncatingIfNeeded: Int(floor(point.longitude / step))))
            & 0xFFFF_FFFF
    }

    /// Точка отсчёта в городе: рядом с ней клетка, плотно застроенная
    /// домами. Файла адресов нет — считаем городом (d₀ меньше — честнее).
    private func isUrban(_ point: CLLocationCoordinate2D) -> Bool {
        guard book != nil else { return true }
        return urbanCells.contains(Self.urbanKey(point))
    }

    private static func distance(_ a: CLLocationCoordinate2D, _ b: CLLocationCoordinate2D) -> Double {
        GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude)
    }

    private struct SpatialAnchor {
        let points: [CLLocationCoordinate2D]
        let radius: Double

        func distance(to point: CLLocationCoordinate2D) -> Double {
            var best = Double.infinity
            for anchor in points {
                let d = SearchIndex.distance(anchor, point)
                if d < best { best = d }
            }
            return best
        }
    }

    /// Опора для «категория + район/улица»: сначала сильный район/метро/ТЦ,
    /// иначе лучшая улица (до 16 равномерных точек вдоль её домов).
    private func spatialAnchor(streets: [(Int, Candidate)], venues: [(Int, Candidate)],
                               venueBook: VenueBook, near: CLLocationCoordinate2D?) -> SpatialAnchor? {
        let placeCandidates = venues.filter { index, candidate in
            !candidate.weak && Self.spatialAnchorKinds.contains(venueBook.venues[index].kind)
        }
        if let best = placeCandidates.max(by: { a, b in
            let sa = a.1.score + AppConfig.searchWeightImportance * venueBook.importance[a.0]
            let sb = b.1.score + AppConfig.searchWeightImportance * venueBook.importance[b.0]
            return sa < sb
        }) {
            return SpatialAnchor(points: [venueBook.venues[best.0].point],
                                 radius: AppConfig.searchSpatialPlaceRadiusMeters)
        }
        guard let book else { return nil }
        let streetCandidates = streets.filter { !$0.1.weak && !book.streets[$0.0].houses.isEmpty }
        guard let bestStreet = streetCandidates.max(by: { a, b in
            let sa = a.1.score + AppConfig.searchWeightStreetSize
                * min(1, Double(book.streets[a.0].houses.count) / AppConfig.searchStreetSizeHouses)
            let sb = b.1.score + AppConfig.searchWeightStreetSize
                * min(1, Double(book.streets[b.0].houses.count) / AppConfig.searchStreetSizeHouses)
            return sa < sb
        }) else { return nil }
        let range = book.streets[bestStreet.0].houses
        let step = max(1, range.count / 16)
        var points: [CLLocationCoordinate2D] = []
        var idx = range.lowerBound
        while idx < range.upperBound {
            points.append(book.addresses[idx].point)
            idx += step
        }
        if points.isEmpty, let first = range.first { points.append(book.addresses[first].point) }
        return SpatialAnchor(points: points, radius: AppConfig.searchSpatialStreetRadiusMeters)
    }

    // MARK: - Совпадения слова

    /// Имена, где есть слово запроса, и сила совпадения: целиком (1), началом
    /// или без русского окончания (0,9), догадкой — нечётко (до 0,85) или
    /// серединой слова (0,6).
    private func matches(_ word: String, typing: Bool, initial: Bool = false) -> [Int32: Float] {
        var out: [Int32: Float] = [:]
        func mark(_ token: Int32, _ strength: Float) {
            // Обязательное слово не бывает словом типа улицы: «ka» — не
            // «ko'chasi», иначе «ka 1» — это все улицы города (ревью 03.11).
            if strength < 1, streetToken[Int(token)] { return }
            for name in postings[Int(token)] {
                if let known = out[name], known >= strength { continue }
                out[name] = strength
            }
        }
        let bytes = Array(word.utf8)
        if let exact = tokenIDs[word] { mark(exact, 1) }
        // Начало слова — с двух букв: одна буква — это полгорода. Кроме
        // инициала с точкой («K.G‘…») и числа.
        if bytes.count >= 2 || word.first?.isNumber == true || initial {
            for token in prefixRange(bytes) where tokens[Int(token)].count != bytes.count {
                mark(token, Self.strongMatch)
            }
        }
        // «Амира», «Навои», «Улугбека» — русский падеж: слово без окончания.
        if bytes.count >= 5, let last = bytes.last, Self.endings.contains(last) {
            let stem = String(decoding: bytes.dropLast(), as: UTF8.self)
            if let token = tokenIDs[stem] { mark(token, Self.strongMatch) }
        }
        guard word.first?.isNumber != true else { return out }
        let edits = Self.maxEdits(bytes.count)
        if edits > 0 {
            for token in fuzzyCandidates(bytes, edits: edits, typing: typing) {
                let target = tokens[Int(token)]
                var distance = Self.osa(bytes, target, limit: edits)
                if typing, distance > 0 {
                    distance = min(distance, Self.prefixOSA(bytes, target, limit: edits))
                }
                if distance > 0, distance <= edits {
                    mark(token, min(0.85, 1 - Float(distance) / Float(bytes.count)))
                }
            }
        } else if bytes.count >= 3 {
            // Короткое слово (7.7): Джаро–Винклер вместо «0 или 1 правка».
            let threshold = AppConfig.searchShortWordJaroWinkler
            for token in fuzzyCandidates(bytes, edits: 2, typing: typing) {
                let target = tokens[Int(token)]
                guard target != bytes else { continue }
                var similarity = SearchRank.jaroWinkler(bytes, target)
                if typing, target.count > bytes.count {
                    similarity = max(similarity, SearchRank.jaroWinkler(bytes, Array(target.prefix(bytes.count))))
                }
                if similarity >= threshold { mark(token, min(0.85, Float(similarity) - 0.1)) }
            }
        }
        // Середина слова (7.7): «абад» в «Юнусабад» — с трёх букв, весом ниже догадки.
        if bytes.count >= 3 {
            for token in substringCandidates(bytes) { mark(token, 0.6) }
        }
        return out
    }

    /// Окончания русского падежа после fold: а, я (ya → a), у, е. Без «и»:
    /// у «Навои» она своя, и «Навои 12» находило «Ново-Ульяновскую».
    private static let endings: Set<UInt8> = [UInt8(ascii: "a"), UInt8(ascii: "u"), UInt8(ascii: "e")]

    /// Порог правок по длине слова: короче шести букв правки не считаем —
    /// там Джаро–Винклер (7.7; раньше «уч» находило пол-алфавита, а «темр»
    /// с одной правкой — то через раз), длиннее — две.
    static func maxEdits(_ length: Int) -> Int {
        length < 6 ? 0 : 2
    }

    private func prefixTokens(_ word: String) -> Set<Int32> {
        var out = Set(prefixRange(Array(word.utf8)))
        if let exact = tokenIDs[word] { out.insert(exact) }
        return out
    }

    /// Слова, начинающиеся с `prefix` (включая равное), — бинарный поиск по алфавиту.
    private func prefixRange(_ prefix: [UInt8]) -> ArraySlice<Int32> {
        var low = 0, high = sortedTokens.count
        while low < high {
            let mid = (low + high) / 2
            if Self.less(tokens[Int(sortedTokens[mid])], prefix) { low = mid + 1 } else { high = mid }
        }
        var end = low
        while end < sortedTokens.count, tokens[Int(sortedTokens[end])].starts(with: prefix) { end += 1 }
        return sortedTokens[low..<end]
    }

    /// Кандидаты нечёткого: общие триграммы и подходящая длина.
    private func fuzzyCandidates(_ word: [UInt8], edits: Int, typing: Bool) -> [Int32] {
        let grams = Set(Self.trigrams(of: word))
        guard !grams.isEmpty else { return [] }
        var counts: [Int32: Int] = [:]
        for gram in grams {
            for token in trigrams[gram] ?? [] { counts[token, default: 0] += 1 }
        }
        // Каждая правка рушит не больше трёх триграмм.
        let need = max(1, grams.count - 3 * edits)
        return counts.compactMap { token, shared in
            guard shared >= need else { return nil }
            let length = tokens[Int(token)].count
            if typing { return length + edits >= word.count ? token : nil }
            return abs(length - word.count) <= edits ? token : nil
        }
    }

    /// Слова, где запрос стоит в середине (не началом): по самой редкой
    /// внутренней триграмме, затем проверка подстроки.
    private func substringCandidates(_ word: [UInt8]) -> [Int32] {
        let inner = Self.trigrams(of: word).dropFirst()
        guard let rarest = inner.min(by: { (trigrams[$0]?.count ?? 0) < (trigrams[$1]?.count ?? 0) }),
              let list = trigrams[rarest] else { return [] }
        return list.filter { token in
            let target = tokens[Int(token)]
            guard target.count > word.count else { return false }
            var start = 1
            while start + word.count <= target.count {
                if target[start..<start + word.count].elementsEqual(word) { return true }
                start += 1
            }
            return false
        }
    }

    // MARK: - Строки

    private static func less(_ a: [UInt8], _ b: [UInt8]) -> Bool {
        a.lexicographicallyPrecedes(b)
    }

    /// Триграммы слова с меткой начала (`\u{1}`): начало слова весомее
    /// середины — «hamza» и «hamid» делят «^ha», а «amza» нет.
    static func trigrams(of word: [UInt8]) -> [UInt32] {
        let padded = [UInt8(1)] + word
        guard padded.count >= 3 else { return [] }
        return (0...(padded.count - 3)).map { index in
            UInt32(padded[index]) << 16 | UInt32(padded[index + 1]) << 8 | UInt32(padded[index + 2])
        }
    }

    /// Расстояние Дамерау–Левенштейна (оптимальное выравнивание строк):
    /// вставка, удаление, замена и перестановка соседних. Больше `limit` —
    /// `limit + 1` (дальше считать незачем).
    static func osa(_ a: [UInt8], _ b: [UInt8], limit: Int) -> Int {
        if abs(a.count - b.count) > limit { return limit + 1 }
        return table(a, b, limit: limit).full
    }

    /// То же, но до начала `b` не короче `a`: «hamzq» до «hamza…» — одна
    /// правка. Слово запроса, которое ещё набирают. Короче нельзя: иначе
    /// «novza» находила бы «nava…» (Навои), выбросив последнюю букву.
    static func prefixOSA(_ a: [UInt8], _ b: [UInt8], limit: Int) -> Int {
        table(a, b, limit: limit).prefix
    }

    private static func table(_ a: [UInt8], _ b: [UInt8], limit: Int) -> (full: Int, prefix: Int) {
        let n = a.count, m = b.count
        if n == 0 { return (m, 0) }
        if m == 0 { return (n, n) }
        var previous2 = [Int](repeating: 0, count: m + 1)
        var previous = Array(0...m)
        var current = [Int](repeating: 0, count: m + 1)
        for i in 1...n {
            current[0] = i
            var rowMin = current[0]
            for j in 1...m {
                let cost = a[i - 1] == b[j - 1] ? 0 : 1
                var value = min(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                if i > 1, j > 1, a[i - 1] == b[j - 2], a[i - 2] == b[j - 1] {
                    value = min(value, previous2[j - 2] + 1)
                }
                current[j] = value
                rowMin = min(rowMin, value)
            }
            if rowMin > limit { return (limit + 1, limit + 1) }
            swap(&previous2, &previous)
            swap(&previous, &current)
        }
        // `previous` — последняя строка; начало `b` не короче `a`.
        let tail = n <= m ? previous[n...m].min() ?? limit + 1 : previous[m]
        return (min(previous[m], limit + 1), min(tail, limit + 1))
    }
}
