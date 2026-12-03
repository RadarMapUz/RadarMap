//
//  SearchIndexStore.swift
//  RadarMap
//
//  Индекс своего поиска живёт между открытиями листа (план 03.12, 7.11).
//  Раньше SearchView собирал его заново при каждом показе, и первые буквы
//  уходили в старый поиск без опечаток. Ключ — клетка и sha её файлов по
//  подписанному индексу: новый файл — новый индекс, тот же — готовый.
//

import CoreLocation
import Foundation

@MainActor
final class SearchIndexStore {

    /// Снос без прыжка на актор — обход бага рантайма (см. SearchModel).
    nonisolated deinit {}

    struct Cell: Sendable {
        let key: String
        let venues: VenueBook?
        let index: SearchIndex
    }

    private var cached: Cell?
    private var building: (key: String, task: Task<Cell?, Never>)?

    /// Индекс клетки точки: готовый — сразу; иначе одна сборка на клетку,
    /// сколько бы экранов её ни ждали. nil — файлов клетки нет (не
    /// опубликована, нет сети): не запоминаем, следующий показ спросит снова.
    func cell(for coordinate: CLLocationCoordinate2D, roads: RoadNetworkService) async -> Cell? {
        let key = AddressBook.key(for: coordinate) + "|" + roads.searchFilesVersion(for: coordinate)
        if let cached, cached.key == key { return cached }
        if let building, building.key == key { return await building.task.value }
        let task = Task { () -> Cell? in
            let book = await roads.addressBook(for: coordinate)
            let venues = await roads.venueBook(for: coordinate)
            guard book != nil || venues != nil else { return nil }
            return Cell(key: key, venues: venues, index: await SearchIndex.make(book: book, venues: venues))
        }
        building = (key, task)
        let cell = await task.value
        if building?.key == key { building = nil }
        // Одна клетка: соседний город ищут редко, а память не бесплатна.
        if let cell { cached = cell }
        return cell
    }
}
