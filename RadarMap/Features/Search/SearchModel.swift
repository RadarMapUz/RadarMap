//
//  SearchModel.swift
//  RadarMap
//
//  Состояние экрана поиска: свой индекс (вне главного потока, с отменой) и
//  Apple (после паузы ввода, с потолком времени) — в одном списке (план
//  03.12, 7.10–7.11).
//

import MapKit
import os
import SwiftUI

/// Строка одного списка: координата, своё место, свой адрес/место или ответ Apple.
enum SearchRow: Identifiable {
    case coordinate(CoordinateSearchItem)
    case personal(SearchPersonal.Item)
    case address(Address)
    case venue(Venue)
    case apple(AppleSearchItem)

    var id: String {
        switch self {
        case .coordinate(let item): return "c|" + item.id
        case .personal(let item): return "p|" + item.id
        case .address(let address): return "a|" + address.id
        case .venue(let venue): return "v|" + venue.id
        case .apple(let item): return "x|" + item.id
        }
    }

    var name: String {
        switch self {
        case .coordinate(let item): return item.title
        case .personal(let item): return item.title
        case .address(let address): return address.title
        case .venue(let venue): return venue.title
        case .apple(let item): return item.title
        }
    }

    var point: CLLocationCoordinate2D {
        switch self {
        case .coordinate(let item): return item.point
        case .personal(let item): return item.coordinate
        case .address(let address): return address.point
        case .venue(let venue): return venue.point
        case .apple(let item): return item.point
        }
    }
}

/// Координата, вытащенная из строки поиска (десятичная пара, DMS, geo:, URL).
struct CoordinateSearchItem: Identifiable, Sendable {
    let title: String
    let subtitle: String
    let point: CLLocationCoordinate2D

    var id: String { String(format: "%.5f|%.5f", point.latitude, point.longitude) }
}

/// Ответ Apple, уже с точкой: строку не надо разворачивать по тапу.
struct AppleSearchItem: Identifiable, Sendable {
    let title: String
    let subtitle: String
    let point: CLLocationCoordinate2D
    let kind: Venue.Kind?

    var id: String { String(format: "%@|%.5f|%.5f", title, point.latitude, point.longitude) }
}

@MainActor
@Observable
final class SearchModel {

    /// Снос — БЕЗ прыжка на актор, и это не стиль, а обход живого бага рантайма.
    ///
    /// SWIFT_DEFAULT_ACTOR_ISOLATION = MainActor синтезирует isolated deinit
    /// каждому @MainActor-классу, даже когда своего deinit нет. Такой deinit
    /// уходит в swift_task_deinitOnExecutor, тот в синхронном кадре главного
    /// потока (текущей Task нет) заводит TaskLocal::StopLookupScope, а
    /// MarkerItem::create в рантайме iOS 26 берёт память у task-аллокатора
    /// БЕЗУСЛОВНО — при task == nullptr это статический слэб внутри
    /// libswift_Concurrency. Item::destroy потом зовёт free() по этому
    /// указателю: «pointer being freed was not allocated» → SIGABRT.
    ///
    /// Условия сходятся ровно там, где SwiftUI сносит вью с @State-моделью
    /// внутри GraphHost.runTransaction: там жива task-local привязка. В ветке
    /// main рантайма баг уже исправлен; до выхода такой iOS помогает одно —
    /// не синтезировать isolated deinit вовсе.
    nonisolated deinit {}

    var query = "" {
        didSet {
            guard query != oldValue else { return }
            refreshOwn()
            refreshApple()
            if !isBlank, category != nil {
                cancelCategory()
                category = nil
            }
        }
    }

    /// Одни пробелы — ещё не запрос: экран остаётся с подсказками и недавними.
    var isBlank: Bool { Self.isBlank(query) }

    nonisolated static func isBlank(_ text: String) -> Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    /// Где стоит машина — подпись расстояния под строкой.
    var near: CLLocationCoordinate2D?
    /// Точка отсчёта близости в счёте (7.9): машина, а если карту сдвинули —
    /// центр карты; без GPS — клетка поиска.
    private var origin: CLLocationCoordinate2D?
    /// Клетка поиска 0,5° для «Сообщить, что адреса нет» (SearchMiss): город,
    /// а не точка. nil — точки отсчёта ещё нет.
    var missCoordinate: CLLocationCoordinate2D? { origin }
    /// «Мои места» и недавние цели — «своё» в счёте.
    private var personal: [SearchRank.Personal] = []
    /// Сохранённые места для прямого поиска по имени («дача», «дом», «работа»).
    private var savedPlaces: [SearchPersonal.Item] = []
    /// Код языка интерфейса для форматирования адреса под вставленной координатой.
    private var languageCode = "ru"
    private(set) var online = true

    /// Координата, разобранная из строки запроса локально (без сети).
    private(set) var coordinateRow: CoordinateSearchItem?
    /// Совпавшие сохранённые места (Дом, Работа, Избранное).
    private(set) var personalMatches: [SearchPersonal.Item] = []
    /// Свой ответ по индексу клетки: адреса, места, подписи «бывш.», строка вида.
    private(set) var own = SearchIndex.Answer.empty
    /// Ответ Apple на текущий запрос, уже с точками.
    private(set) var apple: [AppleSearchItem] = []
    /// Apple ответил (или не спрашивали — нет сети) на текущий запрос. Без
    /// флага пустой список нельзя назвать «ничего не найдено»: так же он
    /// выглядит, пока ответа ещё нет, и надпись мигала бы на каждой букве.
    private(set) var answered = false

    private var cell: SearchIndexStore.Cell?
    /// Файлы клетки, пока индекс ещё строится: быстрый поиск по началу слова.
    private var files: SearchIndexStore.Files?
    private var ownTask: Task<Void, Never>?
    private var appleTask: Task<Void, Never>?
    /// Поколение запроса (правило 12): ответ старого запроса не применяем.
    private var generation = 0

    /// Один список (7.10): вставленная координата и свои сохранённые места —
    /// первыми, затем свои по счёту, Apple — следом; одно место дважды не
    /// показываем, остаётся своё.
    var rows: [SearchRow] {
        var top: [SearchRow] = []
        if let coordinateRow { top.append(.coordinate(coordinateRow)) }
        top += personalMatches.map(SearchRow.personal)
        let mine: [SearchRow] = top + own.rows.map { row in
            switch row {
            case .address(let address): return .address(address)
            case .venue(let venue): return .venue(venue)
            }
        }
        return CarPlaySearchEntry.merged(own: mine, apple: apple.map(SearchRow.apple),
                                         limit: AppConfig.searchListLimit, appleSlots: AppConfig.searchAppleSlots,
                                         isSame: { SearchRank.isSamePlace(($0.name, $0.point), ($1.name, $1.point)) })
    }

    /// Выбранная плитка категории и её ответ: свой индекс, а пока клетка не
    /// опубликована или пуста — Apple (`categoryFromApple`).
    private(set) var category: Venue.Kind?
    private(set) var categoryResults: [Venue] = []
    private(set) var categoryFromApple = false
    private(set) var categoryLoading = false
    /// Ответ «по пути»: сколько ехать до заведения вдоль маршрута (по id).
    private(set) var categoryAhead: [String: Double] = [:]
    private var categoryTask: Task<Void, Never>?
    private var loadAsked = false

    /// Расстояние от машины — подпись строки результата.
    func distance(to point: CLLocationCoordinate2D) -> CLLocationDistance? {
        near.map { GeoMath.fastDistance($0.latitude, $0.longitude, point.latitude, point.longitude) }
    }

    /// Индекс клетки — из общего хранилища: собран один раз за сессию.
    ///
    /// Без GPS — клетка дома, а без дома — Ташкента: свой поиск обязан
    /// работать и в подвале парковки, где спутников нет.
    func load(store: SearchIndexStore, roads: RoadNetworkService, car: CLLocationCoordinate2D?,
              mapCenter: CLLocationCoordinate2D?, fallback: CLLocationCoordinate2D?,
              personal: [SearchRank.Personal], savedPlaces: [SearchPersonal.Item] = [],
              languageCode: String = "ru", online: Bool) async {
        guard !loadAsked else { return }
        loadAsked = true
        near = car
        let center = mapCenter ?? car ?? fallback ?? AppConfig.searchFallbackCenter
        origin = center
        self.personal = personal
        self.savedPlaces = savedPlaces
        self.languageCode = languageCode
        self.online = online
        // Прогрев обычно успевает; не успел — сначала прежний быстрый поиск
        // по файлам, потом индекс.
        files = await store.files(for: center, roads: roads)
        refreshOwn()
        cell = await store.cell(for: center, roads: roads)
        refreshOwn()
    }

    /// Свой ответ на текущий запрос — вне главного потока; новая буква
    /// отменяет ожидание прежнего ответа.
    private func refreshOwn() {
        generation += 1
        let current = generation
        ownTask?.cancel()
        let text = query
        if let parsed = SearchCoordinate.parse(text) {
            let book = cell?.files.book ?? files?.book
            let found = book?.nearest(to: parsed.coordinate, within: AppConfig.placePickerAddressMeters)
            let resolved: String? = found.map { address in
                let street = StreetName.display(address.street, language: languageCode)
                return address.house.isEmpty ? street : "\(street), \(address.house)"
            }
            coordinateRow = CoordinateSearchItem(
                title: resolved ?? parsed.formatted,
                subtitle: resolved != nil ? parsed.formatted : String(localized: "Координаты"),
                point: parsed.coordinate)
            personalMatches = []
            own = .empty
            return
        }
        coordinateRow = nil
        personalMatches = SearchPersonal.match(text, in: savedPlaces)
        guard SearchIndex.fold(text).count >= 2, cell != nil || files != nil else {
            own = .empty
            return
        }
        let index = cell?.index, files = files, origin = origin, personal = personal
        ownTask = Task { [weak self] in
            let answer: SearchIndex.Answer
            if let index {
                answer = await SearchIndex.find(index, text, near: origin, personal: personal)
            } else {
                answer = await offMain { files?.quickAnswer(text, near: origin) ?? .empty }
            }
            guard let self, !Task.isCancelled, current == self.generation else { return }
            self.own = answer
        }
    }

    /// Apple — после паузы ввода и не дольше потолка: каждая буква в сеть
    /// упиралась в ограничение частоты, а свои ответы готовы сразу.
    private func refreshApple() {
        appleTask?.cancel()
        answered = false
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard SearchCoordinate.parse(text) == nil, text.count >= 2, online else {
            apple = []
            answered = true
            return
        }
        let region = origin.map {
            MKCoordinateRegion(center: $0, latitudinalMeters: AppConfig.searchRegionMeters,
                               longitudinalMeters: AppConfig.searchRegionMeters)
        }
        appleTask = Task { [weak self] in
            await Task.pause(seconds: AppConfig.searchAppleDebounceSeconds)
            guard !Task.isCancelled else { return }
            let items = await Self.appleSearch(text, region: region)
            guard let self, !Task.isCancelled, self.query.trimmingCharacters(in: .whitespacesAndNewlines) == text
            else { return }
            self.apple = items
            self.answered = true
        }
    }

    private static func appleSearch(_ text: String, region: MKCoordinateRegion?) async -> [AppleSearchItem] {
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = text
        request.resultTypes = [.address, .pointOfInterest]
        // Apple без региона ищет по всему миру: «Навои» находился бы в
        // Самарканде раньше, чем в Ташкенте.
        if let region { request.region = region }
        let search = MKLocalSearch(request: request)
        let items = await withTaskCancellationHandler {
            await withCheckedContinuation { (continuation: CheckedContinuation<[MKMapItem], Never>) in
                let reply = CarPlaySearchReply<MKMapItem> { continuation.resume(returning: $0) }
                search.start { response, error in
                    if let error {
                        Log.app.error("поиск Apple: \(error.localizedDescription, privacy: .public)")
                    }
                    reply(response?.mapItems ?? [])
                }
                Task {
                    await Task.pause(seconds: AppConfig.searchAppleTimeoutSeconds)
                    search.cancel()
                    reply([])
                }
            }
        } onCancel: {
            search.cancel()
        }
        return items.compactMap { item in
            let point = item.placemark.coordinate
            guard CLLocationCoordinate2DIsValid(point) else { return nil }
            let title = item.name ?? text
            let address = item.placemark.title ?? ""
            return AppleSearchItem(title: title, subtitle: address == title ? "" : address, point: point,
                                   kind: VenueBook.kind(forApple: item.pointOfInterestCategory))
        }
    }

    /// Подпись под строкой своего ответа: вид места, по какому старому имени
    /// нашлось, расстояние — «Метро · бывш. Хамза · 2,1 км». Вид — у мест,
    /// которые по имени не узнать (метро, местность, ТЦ, вокзал…), и у улицы
    /// с перекрёстком; у АЗС и аптек имя говорит само.
    func caption(id: String, kind: Venue.Kind?, address: Address? = nil, point: CLLocationCoordinate2D) -> String? {
        SearchCaption.text(kind: kind, address: address, former: own.formerNames[id],
                          missingHouse: own.missingHouse, meters: distance(to: point))
    }

    /// Вид места: ближайшие такого вида, а с маршрутом — сначала по пути,
    /// следом остальные ближайшие (у них подпись «не по пути»).
    func pick(_ kind: Venue.Kind, route: (points: [MKMapPoint], progress: Double)? = nil) {
        cancelCategory()
        category = kind
        categoryResults = []
        categoryLoading = true
        let venues = cell?.files.venues ?? files?.venues, near = near ?? origin
        categoryTask = Task { [weak self] in
            // «По пути» — проекция каждого заведения на линию маршрута: на
            // междугороднем маршруте это десятки миллионов операций, не для main.
            var along: [(venue: Venue, ahead: Double)] = []
            if let route, let venues {
                along = await offMain {
                    venues.alongRoute(kind, points: route.points, progress: route.progress)
                }
            }
            guard let self, !Task.isCancelled, self.category == kind else { return }
            defer { self.categoryLoading = false }
            if !along.isEmpty {
                let onWay = Set(along.map(\.venue.id))
                let rest = (venues?.nearest(kind, to: near) ?? []).filter { !onWay.contains($0.id) }
                self.categoryResults = along.map(\.venue) + rest
                self.categoryAhead = Dictionary(uniqueKeysWithValues: along.map { ($0.venue.id, $0.ahead) })
                self.categoryFromApple = false
                return
            }
            let own = venues?.nearest(kind, to: near) ?? []
            if !own.isEmpty {
                self.categoryResults = own
                self.categoryFromApple = false
                return
            }
            // Своего ответа нет (клетка ещё не опубликована) — Apple, и честно
            // подписано, откуда ответ.
            let found: [Venue]
            do {
                found = try await VenueBook.apple(kind, near: near)
            } catch {
                Log.app.error("категория у Apple: \(error.localizedDescription, privacy: .public)")
                found = []
            }
            guard !Task.isCancelled, self.category == kind else { return }
            self.categoryResults = found
            self.categoryFromApple = true
        }
    }

    /// Вышли из списка вида — ответ больше не нужен.
    func clearCategory() {
        cancelCategory()
        category = nil
        categoryResults = []
        categoryFromApple = false
    }

    /// «Искать дальше»: своя карта не нашла — спросить Apple (только в сети).
    var canSearchFurther: Bool { online && category != nil && !categoryFromApple && !categoryLoading }

    func searchFurther() {
        guard let kind = category, canSearchFurther else { return }
        categoryTask?.cancel()
        categoryLoading = true
        let near = near ?? origin
        categoryTask = Task { [weak self] in
            let found: [Venue]
            do {
                found = try await VenueBook.apple(kind, near: near)
            } catch {
                Log.app.error("категория у Apple: \(error.localizedDescription, privacy: .public)")
                found = []
            }
            guard let self, !Task.isCancelled, self.category == kind else { return }
            let known = self.categoryResults
            let fresh = found.filter { venue in
                !known.contains { SearchRank.isSamePlace(($0.title, $0.point), (venue.title, venue.point)) }
            }
            // Одним списком по расстоянию: Apple в хвосте за лимитом строк
            // не был бы виден вовсе. «По пути» остаётся первым, в своём порядке.
            let ahead = (known + fresh).filter { self.categoryAhead[$0.id] != nil }
            let rest = (known + fresh).filter { self.categoryAhead[$0.id] == nil }
                .sorted { (self.distance(to: $0.point) ?? 0) < (self.distance(to: $1.point) ?? 0) }
            self.categoryResults = ahead + rest
            self.categoryFromApple = true
            self.categoryLoading = false
        }
    }

    /// Отменить ответ плитки. Индикатор гасится здесь же: отменённая задача
    /// до своего конца не доходит, и раньше он оставался крутиться вместо
    /// ответа следующей плитки.
    private func cancelCategory() {
        categoryTask?.cancel()
        categoryTask = nil
        categoryLoading = false
        categoryAhead = [:]
    }
}
