//
//  SearchIndexStore.swift
//  RadarMap
//
//  Индекс своего поиска живёт между открытиями листа (план 03.12, 7.11).
//  Раньше SearchView собирал его заново при каждом показе, и первые буквы
//  уходили в старый поиск без опечаток. Ключ — клетка и sha её файлов по
//  подписанному индексу: новый файл — новый индекс, тот же — готовый.
//  Прогрев — на активации сцены, с низким приоритетом: к первому открытию
//  листа индекс обычно уже собран. Машина ищет по этому же индексу
//  (CarPlaySearch): до 08.12 она держала вторую копию файлов и свой индекс.
//

import CoreLocation
import Foundation

@MainActor
final class SearchIndexStore {

    /// Снос без прыжка на актор — обход бага рантайма (см. SearchModel).
    nonisolated deinit {}

    init() {
        // Индекс и файлы клетки — мегабайты, а нужны только пока ищут: на
        // предупреждении о памяти отдаём (план 2.20), следующий поиск соберёт
        // заново. Открытый экран поиска держит свою клетку сам.
        MemoryPressure.onWarning(self) { store in
            store.cached = nil
            store.loading = nil
        }
    }

    /// Файлы клетки: на них и индекс, и быстрый поиск, пока индекс строится.
    struct Files: Sendable {
        let book: AddressBook?
        let venues: VenueBook?

        /// Пока индекс строится — поиск по началу слова, места первыми: ответ
        /// сразу, а не пустой список.
        nonisolated func quickAnswer(_ text: String, near: CLLocationCoordinate2D?) -> SearchIndex.Answer {
            let addresses = book?.lookup(text, near: near) ?? []
            let venues = venues?.search(text, near: near) ?? []
            return SearchIndex.Answer(addresses: addresses, venues: venues, venuesFirst: true,
                                      rows: venues.map(SearchIndex.Row.venue) + addresses.map(SearchIndex.Row.address))
        }
    }

    struct Cell: Sendable {
        let key: String
        let files: Files
        let index: SearchIndex
    }

    /// Заплатка поиска из панели (адреса, места, синонимы): накладывается
    /// на файлы клетки при сборке, версия входит в ключ индекса.
    weak var patches: SearchPatchService?

    private var cached: Cell?
    private var building: (key: String, task: Task<Cell?, Never>)?
    private var loading: (key: String, task: Task<Files?, Never>)?
    /// Ждём первый фикс для прогрева — одна задача, а не проверка на каждом тике.
    private var waitingForFix: Task<Void, Never>?

    private func key(_ coordinate: CLLocationCoordinate2D, _ roads: RoadNetworkService) -> String {
        let cells = AddressBook.borderCoordinates(around: coordinate)
            .map { AddressBook.key(for: $0) }
            .joined(separator: ",")
        return cells + "|" + roads.searchFilesVersion(for: coordinate) + "|" + (patches?.version ?? "p-")
    }

    /// Файлы клетки точки (и соседних, если точка у границы 0,5° — Наманган,
    /// Самарканд, Нукус, Чирчик, запад Ташкента) — одна загрузка на набор.
    /// nil — файлов нет (не опубликована, нет сети): не запоминаем, следующий
    /// вызов спросит снова.
    func files(for coordinate: CLLocationCoordinate2D, roads: RoadNetworkService) async -> Files? {
        let key = key(coordinate, roads)
        if let cached, cached.key == key { return cached.files }
        if let loading, loading.key == key { return await loading.task.value }
        let patch = patches?.patch
        let task = Task { () -> Files? in
            let points = AddressBook.borderCoordinates(around: coordinate)
            var books: [AddressBook] = []
            var venueBooks: [VenueBook] = []
            var coveredVenueCells = Set<String>()
            for point in points {
                if let book = await roads.addressBook(for: point) { books.append(book) }
                if let venues = await roads.venueBook(for: point, includeCountry: false) {
                    venueBooks.append(venues)
                    coveredVenueCells.insert(VenueBook.key(for: point))
                }
            }
            let country = await roads.countryBook()
            let cells = Set(points.map { AddressBook.key(for: $0) })
            let hasPatchedHouses = patch.map { !$0.houses.isEmpty } ?? false
            let mergedBook: AddressBook? = books.isEmpty && !hasPatchedHouses ? nil : await Task.detached(priority: .utility) {
                let merged = books.isEmpty ? AddressBook(addresses: []) : AddressBook.merged(books)
                let patched = patch?.applying(to: merged, cells: cells) ?? merged
                return patched.addresses.isEmpty ? nil : patched
            }.value
            var mergedVenues: VenueBook?
            if venueBooks.isEmpty {
                mergedVenues = country
            } else {
                let raw = venueBooks, covered = coveredVenueCells
                mergedVenues = await Task.detached(priority: .utility) {
                    VenueBook.merged(raw).adding(country: country, cells: covered)
                }.value
            }
            if let patch, !patch.venues.isEmpty, let base = mergedVenues {
                mergedVenues = await Task.detached(priority: .utility) { patch.applying(to: base) }.value
            }
            return mergedBook == nil && mergedVenues == nil ? nil : Files(book: mergedBook, venues: mergedVenues)
        }
        loading = (key, task)
        let files = await task.value
        if files == nil, loading?.key == key { loading = nil }
        return files
    }

    /// Готовый индекс клетки точки, не дожидаясь сборки: nil — ещё строится
    /// или не начинали. Запросу на каждую букву ждать сборку нельзя.
    func readyCell(for coordinate: CLLocationCoordinate2D, roads: RoadNetworkService) -> Cell? {
        guard let cached, cached.key == key(coordinate, roads) else { return nil }
        return cached
    }

    /// Индекс клетки точки: готовый — сразу; иначе одна сборка на клетку,
    /// сколько бы экранов её ни ждали. Ожидание поднимает приоритет прогрева.
    func cell(for coordinate: CLLocationCoordinate2D, roads: RoadNetworkService,
              priority: TaskPriority = .userInitiated) async -> Cell? {
        let key = key(coordinate, roads)
        if let cached, cached.key == key { return cached }
        if let building, building.key == key { return await building.task.value }
        let task = Task { [weak self] () -> Cell? in
            guard let self, let files = await self.files(for: coordinate, roads: roads) else { return nil }
            let index = await Task.detached(priority: priority) {
                SearchIndex(book: files.book, venues: files.venues)
            }.value
            return Cell(key: key, files: files, index: index)
        }
        building = (key, task)
        let cell = await task.value
        if building?.key == key { building = nil }
        // Одна клетка: соседний город ищут редко, а память не бесплатна.
        if let cell {
            cached = cell
            if loading?.key == key { loading = nil }
        }
        return cell
    }

    /// Собрать индекс заранее, вне главного потока и с низким приоритетом.
    /// Точки ещё нет (холодный старт без фикса и без «Дома») — ждём первый
    /// фикс, но недолго и одной задачей.
    func prewarm(roads: RoadNetworkService, locate: @escaping @MainActor () -> CLLocationCoordinate2D?) {
        if let point = locate() {
            warm(at: point, roads: roads)
            return
        }
        guard waitingForFix == nil else { return }
        waitingForFix = Task { [weak self] in
            for _ in 0..<AppConfig.searchPrewarmFixChecks {
                await Task.pause(seconds: AppConfig.searchPrewarmFixIntervalSeconds)
                guard let self, !Task.isCancelled else { return }
                if let point = locate() {
                    self.warm(at: point, roads: roads)
                    break
                }
            }
            self?.waitingForFix = nil
        }
    }

    /// Начать сборку индекса клетки точки, если его нет и он не строится.
    func warm(at point: CLLocationCoordinate2D, roads: RoadNetworkService) {
        let key = key(point, roads)
        guard cached?.key != key, building?.key != key else { return }
        Task { _ = await self.cell(for: point, roads: roads, priority: .utility) }
    }
}
