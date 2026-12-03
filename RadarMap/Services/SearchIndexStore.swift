//
//  SearchIndexStore.swift
//  RadarMap
//
//  Индекс своего поиска живёт между открытиями листа (план 03.12, 7.11).
//  Раньше SearchView собирал его заново при каждом показе, и первые буквы
//  уходили в старый поиск без опечаток. Ключ — клетка и sha её файлов по
//  подписанному индексу: новый файл — новый индекс, тот же — готовый.
//  Прогрев — на активации сцены, с низким приоритетом: к первому открытию
//  листа индекс обычно уже собран.
//

import CoreLocation
import Foundation

@MainActor
final class SearchIndexStore {

    /// Снос без прыжка на актор — обход бага рантайма (см. SearchModel).
    nonisolated deinit {}

    /// Файлы клетки: на них и индекс, и быстрый поиск, пока индекс строится.
    struct Files: Sendable {
        let book: AddressBook?
        let venues: VenueBook?
    }

    struct Cell: Sendable {
        let key: String
        let files: Files
        let index: SearchIndex
    }

    private var cached: Cell?
    private var building: (key: String, task: Task<Cell?, Never>)?
    private var loading: (key: String, task: Task<Files?, Never>)?
    /// Ждём первый фикс для прогрева — одна задача, а не проверка на каждом тике.
    private var waitingForFix: Task<Void, Never>?

    private func key(_ coordinate: CLLocationCoordinate2D, _ roads: RoadNetworkService) -> String {
        AddressBook.key(for: coordinate) + "|" + roads.searchFilesVersion(for: coordinate)
    }

    /// Файлы клетки точки — одна загрузка на клетку. nil — файлов нет (не
    /// опубликована, нет сети): не запоминаем, следующий вызов спросит снова.
    func files(for coordinate: CLLocationCoordinate2D, roads: RoadNetworkService) async -> Files? {
        let key = key(coordinate, roads)
        if let cached, cached.key == key { return cached.files }
        if let loading, loading.key == key { return await loading.task.value }
        let task = Task { () -> Files? in
            let book = await roads.addressBook(for: coordinate)
            // Клетка не опубликована — хотя бы справочник страны (7.4).
            var venues = await roads.venueBook(for: coordinate)
            if venues == nil { venues = await roads.countryBook() }
            return book == nil && venues == nil ? nil : Files(book: book, venues: venues)
        }
        loading = (key, task)
        let files = await task.value
        if files == nil, loading?.key == key { loading = nil }
        return files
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
            start(at: point, roads: roads)
            return
        }
        guard waitingForFix == nil else { return }
        waitingForFix = Task { [weak self] in
            for _ in 0..<AppConfig.searchPrewarmFixChecks {
                await Task.pause(seconds: AppConfig.searchPrewarmFixIntervalSeconds)
                guard let self, !Task.isCancelled else { return }
                if let point = locate() {
                    self.start(at: point, roads: roads)
                    break
                }
            }
            self?.waitingForFix = nil
        }
    }

    private func start(at point: CLLocationCoordinate2D, roads: RoadNetworkService) {
        let key = key(point, roads)
        guard cached?.key != key, building?.key != key else { return }
        Task { _ = await self.cell(for: point, roads: roads, priority: .utility) }
    }
}
