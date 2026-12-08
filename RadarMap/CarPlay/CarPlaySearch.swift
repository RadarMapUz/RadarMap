//
//  CarPlaySearch.swift
//  RadarMap
//
//  Поиск на экране машины.
//
//  До 10.10.2026 «Куда» в машине умело только Дом, Работу и недавние: адрес,
//  которого в них нет, можно было задать лишь на телефоне. Здесь тот же поиск,
//  что на телефоне: свой индекс (без сети) первым, Apple — вторым, одна выдача
//  по одному счёту (план 03.12, 7.9–7.10, 7.14). Индекс — общий с телефоном
//  (SearchIndexStore), запрос считается вне главного потока: до 08.12 машина
//  держала вторую копию файлов клетки, свой индекс и искала на главном потоке
//  на каждую букву — там же, где рисуется карта. Клавиатура — у системы: пока
//  машина её ограничивает, сюда не приходим (CarPlaySearchEntry, «Поиск на ходу»).
//

import CarPlay
import MapKit
import os

@MainActor
final class CarPlaySearch: NSObject, CPSearchTemplateDelegate {
    /// Снос без прыжка на актор — тот же обход бага рантайма, что у моделей.
    nonisolated deinit {}

    /// Выбранное место: название и точка.
    private let onPick: (SavedPlace) -> Void
    /// Показать шаблон поверх поиска (список по кнопке «Найти»). Ставит
    /// делегат сцены: у поиска своего контроллера интерфейса нет.
    var present: ((CPTemplate) -> Void)?
    /// Что нашлось на последний запрос — для полного списка по «Найти». Свои
    /// адреса пишутся сразу, не дожидаясь Apple.
    private var lastResults: [(SavedPlace, String)] = []
    /// Запрос ещё идёт: «Найти» ждёт ответа, а не говорит «ничего».
    private var searching = false
    /// Свои адреса на текущий запрос уже есть: раньше «Найти» показать нечего.
    private var ownReady = false
    private var listWanted = false
    private var listFallback: Task<Void, Never>?
    private var task: Task<Void, Never>?
    /// Ответ шаблону на текущий запрос. CarPlay требует ответить на каждый, и
    /// ровно один раз: заменённый запрос получает пустой список сразу.
    private var reply: CarPlaySearchReply<CPListItem>?

    private var env: AppEnvironment { .shared }

    /// Сколько строк покажет список машины: CarPlay сам режет лишнее молча,
    /// а на ходу многие машины держат всего 12 (Руководство CarPlay, стр. 19).
    private static var listLimit: Int {
        CarPlaySearchEntry.listLimit(own: AppConfig.carPlaySearchLimit,
                                     maximumItemCount: Int(CPListTemplate.maximumItemCount))
    }

    init(onPick: @escaping (SavedPlace) -> Void) {
        self.onPick = onPick
        super.init()
    }

    /// Клетка поиска — где машина сейчас (без позиции — дом или Ташкент).
    /// Считается на каждый запрос: подключение длится часами, выехали из
    /// Ташкента в Самарканд — хранилище отдаст клетку Самарканда, а не
    /// ташкентские АЗС «в 310 км».
    private func center(near: CLLocationCoordinate2D?) -> CLLocationCoordinate2D {
        near ?? env.settings.place(for: .home)?.coordinate ?? AppConfig.searchFallbackCenter
    }

    /// Заведения клетки — из общего хранилища: одна загрузка на клетку.
    private func venueBook(near: CLLocationCoordinate2D?) async -> VenueBook? {
        await env.searchIndexes.files(for: center(near: near), roads: env.roads)?.venues
    }

    /// Ближайшие заведения вида — для плитки «АЗС» в «Куда». Свой индекс, а
    /// без него (клетка не опубликована) — Apple, если есть связь.
    /// `alongRoute` — найдено впереди по маршруту: такое место выбирают как
    /// остановку по пути, а не как новую цель.
    func nearest(_ kind: Venue.Kind) async -> [(place: SavedPlace, detail: String, alongRoute: Bool)] {
        let near = env.location.currentCoordinate
        let venues = await venueBook(near: near)
        // С маршрутом — то, что встретится по пути, а не ближайшее вообще.
        // Проекция на линию — не для main: маршрут бывает междугородним.
        let limit = Self.listLimit
        if let route = env.route.selected, let venues {
            let points = route.points, progress = env.route.progressAlong
            let along = await offMain {
                venues.alongRoute(kind, points: points, progress: progress, limit: limit)
            }
            if !along.isEmpty {
                // «Метан» по пути — тот же порядок по статусу, расстояние остаётся.
                let cngAlong = kind == .cng && env.cng.isActive
                let order = cngAlong ? CngRules.ranked(along.map(\.venue), stations: env.cng.stations)
                                     : along.map(\.venue)
                let ahead = Dictionary(along.map { ($0.venue.id, $0.ahead) }, uniquingKeysWith: { first, _ in first })
                return order.map { venue in
                    let distance = String(format: String(localized: "через %@ по пути"),
                                          Formatting.distance(ahead[venue.id] ?? 0))
                    let status = cngAlong ? env.cng.station(for: venue.point).flatMap(CngRules.caption) : nil
                    return (SavedPlace(title: venue.title, lat: venue.point.latitude, lon: venue.point.longitude),
                            status.map { "\($0) · \(distance)" } ?? distance, true)
                }
            }
        }
        var own = venues?.nearest(kind, to: near, limit: limit) ?? []
        // «Метан» в машине — сначала где газ есть, со строкой статуса (12б.4).
        let cng = kind == .cng && env.cng.isActive
        if cng { own = CngRules.ranked(own, stations: env.cng.stations) }
        if !own.isEmpty {
            return own.map { venue in
                let status = cng ? env.cng.station(for: venue.point).flatMap(CngRules.caption) : nil
                let detail = Self.distance(near: near, point: venue.point)
                // В машине расстояние не теряем: «Газ есть, 15 мин назад · 1,2 км».
                return (SavedPlace(title: venue.title, lat: venue.point.latitude, lon: venue.point.longitude),
                        status.map { "\($0) · \(detail)" } ?? detail, false)
            }
        }
        guard env.network.isOnline else { return [] }
        // Apple — категорией POI, а не словом: «AYOQSH» на узбекском Apple
        // не поймёт.
        do {
            return try await VenueBook.apple(kind, near: near).prefix(limit).map { venue in
                (SavedPlace(title: venue.title, lat: venue.point.latitude, lon: venue.point.longitude),
                 Self.distance(near: near, point: venue.point), false)
            }
        } catch {
            Log.carplay.error("категория у Apple в машине: \(error.localizedDescription, privacy: .public)")
            return []
        }
    }

    /// Машина отключилась: идущий запрос ни к чему, а ответ шаблону обязателен.
    func cancelAll() {
        task?.cancel()
        task = nil
        reply?([])
        reply = nil
        lastResults = []
        searching = false
        stopWaitingForList()
    }

    /// Лучшее совпадение для фразы Siri: тот же порядок источников.
    func firstPlace(for text: String) async -> SavedPlace? {
        let query = CarPlaySearchEntry.normalized(text, maxLength: AppConfig.carPlaySearchMaxQueryLength)
        guard CarPlaySearchEntry.isSearchable(query) else { return nil }
        let near = env.location.currentCoordinate
        // Фразе Siri подождать индекс можно: она одна, а ответ по началу слова
        // («проспект Амира Темура» без опечаток и старых имён) хуже паузы.
        if let own = await ownPlaces(query, near: near, waitForIndex: true).first { return own.0 }
        guard env.network.isOnline else { return nil }
        return await apple(query, near: near).first?.0
    }

    func makeTemplate() -> CPSearchTemplate {
        let template = CPSearchTemplate()
        template.delegate = self
        return template
    }

    // MARK: - CPSearchTemplateDelegate

    nonisolated func searchTemplate(_ searchTemplate: CPSearchTemplate, updatedSearchText searchText: String,
                                    completionHandler: @escaping ([CPListItem]) -> Void) {
        nonisolated(unsafe) let completion = completionHandler
        MainActor.assumeIsolated {   // CarPlay зовёт делегат на главном потоке
            self.search(searchText, completion: completion)
        }
    }

    nonisolated func searchTemplate(_ searchTemplate: CPSearchTemplate, selectedResult item: CPListItem,
                                    completionHandler: @escaping () -> Void) {
        nonisolated(unsafe) let completion = completionHandler
        MainActor.assumeIsolated {
            if let place = item.userInfo as? SavedPlace { self.onPick(place) }
            completion()
        }
    }

    /// «Найти» на клавиатуре машины. До 2.2.16 метод был пустым: нажатие
    /// ничего не делало (аудит CarPlay, 12.10). Теперь — полный список того,
    /// что нашлось, а пусто — честное «ничего не нашлось».
    nonisolated func searchTemplateSearchButtonPressed(_ searchTemplate: CPSearchTemplate) {
        MainActor.assumeIsolated { self.showAllResults() }
    }

    private func showAllResults() {
        guard CarPlaySearchEntry.listRequest(searching: searching) == .whenReady else { return presentList() }
        listWanted = true
        listFallback?.cancel()
        // Apple медлит — покажем то, что уже есть своего.
        listFallback = Task { [weak self] in
            await Task.pause(seconds: AppConfig.carPlaySearchListWaitSeconds)
            guard let self, !Task.isCancelled, self.listWanted, self.ownReady else { return }
            self.presentList()
        }
    }

    private func stopWaitingForList() {
        listWanted = false
        listFallback?.cancel()
        listFallback = nil
    }

    private func presentList() {
        stopWaitingForList()
        let items: [CPListItem] = lastResults.map { place, detail in
            let item = CPListItem(text: place.title, detailText: detail.isEmpty ? nil : detail)
            item.handler = { [weak self] _, completion in
                self?.onPick(place)
                completion()
            }
            return item
        }
        let section = CPListSection(items: items.isEmpty ? [emptyRow()] : items)
        Log.carplay.notice("поиск: «Найти», результатов \(items.count, privacy: .public)")
        present?(CPListTemplate(title: String(localized: "Найдено"), sections: [section]))
    }

    /// Строка «ничего не нашлось»: пустой экран за рулём читается как поломка.
    private func emptyRow() -> CPListItem {
        let detail = CarPlaySearchEntry.empty(online: env.network.isOnline) == .offline
            ? String(localized: "Без сети ищу только по своей карте.")
            : String(localized: "Попробуйте адрес или название иначе")
        let item = CPListItem(text: String(localized: "Ничего не нашлось"), detailText: detail)
        item.isEnabled = false
        return item
    }

    // MARK: - Поиск

    private func search(_ text: String, completion: @escaping ([CPListItem]) -> Void) {
        task?.cancel()
        reply?([])
        stopWaitingForList()
        let reply = CarPlaySearchReply(completion)
        self.reply = reply
        let query = CarPlaySearchEntry.normalized(text, maxLength: AppConfig.carPlaySearchMaxQueryLength)
        guard CarPlaySearchEntry.isSearchable(query) else {
            lastResults = []
            searching = false
            return reply([])
        }
        let near = env.location.currentCoordinate
        searching = true
        ownReady = false
        task = Task { [weak self] in
            guard let self else { return reply([]) }
            let (own, strong) = await self.ownAnswer(query, near: near)
            guard !Task.isCancelled else { return }
            let limit = Self.listLimit
            self.lastResults = Array(own.prefix(limit))
            self.ownReady = true
            let online = self.env.network.isOnline
            // Свой ответ уверенный — шаблону сразу (до 08.12 свои строки ждали
            // Apple: 0,35 с паузы и до 3 с запроса на каждую паузу в наборе).
            // Apple дальше дополняет полный список по «Найти».
            if CarPlaySearchEntry.replyBeforeApple(ownStrong: strong, ownCount: own.count, online: online) {
                reply(own.isEmpty ? [self.emptyRow()] : self.items(own.prefix(limit)))
            }
            // Apple — вторым и только со связью: без неё запрос лишь задержит
            // ответ, а свои адреса уже готовы.
            var apple: [(SavedPlace, String)] = []
            if online {
                await Task.pause(seconds: AppConfig.carPlaySearchAppleDebounceSeconds)
                guard !Task.isCancelled else { return }
                apple = await self.apple(query, near: near)
            }
            guard !Task.isCancelled else { return }
            let places = CarPlaySearchEntry.merged(own: own, apple: apple, limit: limit,
                                                   appleSlots: AppConfig.carPlaySearchAppleSlots,
                                                   isSame: { SearchRank.isSamePlace(($0.0.title, $0.0.coordinate),
                                                                                    ($1.0.title, $1.0.coordinate)) })
            self.lastResults = places
            self.searching = false
            reply(places.isEmpty ? [self.emptyRow()] : self.items(places))
            if self.listWanted { self.presentList() }
        }
    }

    /// Строки шаблону поиска; выбор строки — `userInfo`.
    private func items<S: Sequence>(_ places: S) -> [CPListItem] where S.Element == (SavedPlace, String) {
        places.map { place, detail in
            let item = CPListItem(text: place.title, detailText: detail.isEmpty ? nil : detail)
            item.userInfo = place
            return item
        }
    }

    /// Свои адреса и места по запросу — одной выдачей по счёту, как на
    /// телефоне: совпадение, близость, тип, «своё» (Мои места и недавние цели).
    private func ownPlaces(_ query: String, near: CLLocationCoordinate2D?,
                           waitForIndex: Bool = false) async -> [(SavedPlace, String)] {
        await ownAnswer(query, near: near, waitForIndex: waitForIndex).places
    }

    /// То же и уверен ли свой ответ (`SearchIndex.Answer.strong`).
    private func ownAnswer(_ query: String, near: CLLocationCoordinate2D?,
                           waitForIndex: Bool = false) async -> (places: [(SavedPlace, String)], strong: Bool) {
        let center = center(near: near)
        let store = env.searchIndexes, roads = env.roads
        let answer: SearchIndex.Answer
        let ready = waitForIndex ? await Self.cell(store: store, roads: roads, center: center)
                                 : store.readyCell(for: center, roads: roads)
        if let cell = ready {
            let personal = SearchRank.personal(
                pinned: PlaceSlot.allCases.compactMap { env.settings.place(for: $0)?.coordinate },
                recents: env.settings.recentPlaces.map { ($0.coordinate, $0.visitedAt) }, now: .now)
            answer = await SearchIndex.find(cell.index, query, near: center, personal: personal)
        } else {
            // Индекс ещё строится (машину подключили раньше, чем открыли
            // телефон; клетка другого города): сборку запускаем, а отвечаем
            // сразу — по началу слова. Первый запрос сборку не ждёт.
            store.warm(at: center, roads: roads)
            let files = await store.files(for: center, roads: roads)
            answer = await offMain { files?.quickAnswer(query, near: center) ?? .empty }
        }
        let language = env.settings.appLanguage.mapCode
        let places: [(SavedPlace, String)] = answer.rows.prefix(Self.listLimit).map { row in
            switch row {
            case .venue(let venue):
                let caption = SearchCaption.text(kind: venue.kind, former: answer.formerNames[venue.id],
                                                 meters: Self.meters(near: near, point: venue.point))
                return (SavedPlace(title: venue.title, lat: venue.point.latitude, lon: venue.point.longitude),
                        caption ?? "")
            case .address(let address):
                let street = StreetName.display(address.street, language: language)
                let title = address.house.isEmpty ? street : "\(street), \(address.house)"
                let caption = SearchCaption.text(kind: nil, address: address, former: answer.formerNames[address.id],
                                                 missingHouse: answer.missingHouse,
                                                 meters: Self.meters(near: near, point: address.point))
                return (SavedPlace(title: title, lat: address.point.latitude, lon: address.point.longitude),
                        caption ?? "")
            }
        }
        // Быстрый ответ по началу слова (индекс строится) уверенным не считаем.
        return (places, answer.strong)
    }

    /// Индекс клетки — но не дольше `carPlaySiriIndexWaitSeconds`: сборка идёт
    /// своей задачей и доедет в хранилище, а фраза не ждёт её до тайм-аута Siri.
    private static func cell(store: SearchIndexStore, roads: RoadNetworkService,
                             center: CLLocationCoordinate2D) async -> SearchIndexStore.Cell? {
        if let ready = store.readyCell(for: center, roads: roads) { return ready }
        return await withCheckedContinuation { (continuation: CheckedContinuation<SearchIndexStore.Cell?, Never>) in
            let reply = CarPlaySearchReply<SearchIndexStore.Cell> { continuation.resume(returning: $0.first) }
            Task {
                let cell = await store.cell(for: center, roads: roads)
                reply(cell.map { [$0] } ?? [])
            }
            Task {
                await Task.pause(seconds: AppConfig.carPlaySiriIndexWaitSeconds)
                reply([])
            }
        }
    }

    private func apple(_ query: String, near: CLLocationCoordinate2D?) async -> [(SavedPlace, String)] {
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = query
        if let near {
            request.region = MKCoordinateRegion(center: near, latitudinalMeters: AppConfig.searchRegionMeters,
                                                longitudinalMeters: AppConfig.searchRegionMeters)
        }
        let items = await Self.mapItems(MKLocalSearch(request: request))
        return items.prefix(Self.listLimit).compactMap { item in
            let point = item.placemark.coordinate
            guard CLLocationCoordinate2DIsValid(point) else { return nil }
            let title = item.name ?? query
            return (SavedPlace(title: title, lat: point.latitude, lon: point.longitude),
                    Self.distance(near: near, point: point))
        }
    }

    /// Запрос к Apple с потолком времени: при плохой связи ответ мог не прийти
    /// вовсе, и шаблон ждал бы, не показывая готовые свои адреса.
    private static func mapItems(_ search: MKLocalSearch) async -> [MKMapItem] {
        await withCheckedContinuation { (continuation: CheckedContinuation<[MKMapItem], Never>) in
            let reply = CarPlaySearchReply<MKMapItem> { continuation.resume(returning: $0) }
            search.start { response, error in
                if let error {
                    Log.carplay.error("поиск Apple в машине: \(error.localizedDescription, privacy: .public)")
                }
                reply(response?.mapItems ?? [])
            }
            Task {
                await Task.pause(seconds: AppConfig.carPlaySearchAppleTimeoutSeconds)
                search.cancel()
                reply([])
            }
        }
    }

    private static func meters(near: CLLocationCoordinate2D?, point: CLLocationCoordinate2D) -> CLLocationDistance? {
        near.map { GeoMath.fastDistance($0.latitude, $0.longitude, point.latitude, point.longitude) }
    }

    /// Расстояние от машины строкой; без позиции — пусто.
    private static func distance(near: CLLocationCoordinate2D?, point: CLLocationCoordinate2D) -> String {
        meters(near: near, point: point).map { Formatting.distance($0) } ?? ""
    }
}
