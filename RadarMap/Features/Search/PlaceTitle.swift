//
//  PlaceTitle.swift
//  RadarMap
//
//  Одно правило названия места для Дома, Работы и Избранного — в поиске, на
//  карте выбора, в «Моих местах» и Настройках: адрес из своего адресника на
//  языке приложения → геокодер Apple (только в сети) → «Точка на карте».
//  Порядок и запрет координат — `PlaceName` (SearchPlacesTests).
//

import CoreLocation
import Foundation
import os

enum PlaceTitle {
    /// Адрес точки или nil, если его нет ни в своей карте, ни у Apple.
    static func lookup(_ point: CLLocationCoordinate2D, env: AppEnvironment) async -> String? {
        if let own = await ownAddress(point, env: env) {
            return PlaceName.choose(own: own, geocoded: nil)
        }
        guard env.network.isOnline, !Task.isCancelled else { return nil }
        return PlaceName.choose(own: nil, geocoded: await geocoded(point))
    }

    /// Дом из своего адресника рядом с точкой — без сети и мгновенно.
    static func ownAddress(_ point: CLLocationCoordinate2D, env: AppEnvironment) async -> String? {
        guard let book = await env.roads.addressBook(for: point) else { return nil }
        return ownAddress(point, in: book, env: env)
    }

    static func ownAddress(_ point: CLLocationCoordinate2D, in book: AddressBook, env: AppEnvironment) -> String? {
        guard let address = book.nearest(to: point, within: AppConfig.placePickerAddressMeters) else { return nil }
        let street = StreetName.display(address.street, language: env.settings.appLanguage.mapCode)
        return address.house.isEmpty ? street : "\(street), \(address.house)"
    }

    /// Ответ геокодера Apple; сбой или отмена — nil.
    static func geocoded(_ point: CLLocationCoordinate2D, geocoder: CLGeocoder = CLGeocoder()) async -> String? {
        do {
            let marks = try await geocoder.reverseGeocodeLocation(
                CLLocation(latitude: point.latitude, longitude: point.longitude))
            guard let mark = marks.first else { return nil }
            return PlaceName.geocoded(name: mark.name, street: mark.thoroughfare, house: mark.subThoroughfare)
        } catch {
            Log.app.debug("геокодер места: \(error.localizedDescription, privacy: .public)")
            return nil
        }
    }

    /// Имя, которое успело прийти за `seconds`; nil — не успело (поиск
    /// продолжается в `lookup`, его результат можно дописать позже).
    static func early(_ lookup: Task<String?, Never>,
                      within seconds: Double = AppConfig.placeNameWaitSeconds) async -> String? {
        await withCheckedContinuation { continuation in
            let reply = CarPlaySearchReply<String> { continuation.resume(returning: $0.first) }
            Task { reply(await lookup.value.map { [$0] } ?? []) }
            Task {
                await Task.pause(seconds: seconds)
                reply([])
            }
        }
    }

    /// Сохранить Дом или Работу. Известное имя — сразу; иначе ждём адрес до
    /// секунды, потом заглушку (пустое имя, `PlaceName.stored`) и дописываем
    /// имя, когда оно придёт. Место поменяли, пока ждали, — ничего не пишем и
    /// возвращаем nil: чужой выбор не перетираем.
    @discardableResult
    static func assign(_ slot: PlaceSlot, point: CLLocationCoordinate2D, env: AppEnvironment,
                       known: String? = nil) async -> SavedPlace? {
        if let known = PlaceName.choose(own: known, geocoded: nil) {
            let place = SavedPlace(title: known, lat: point.latitude, lon: point.longitude)
            env.settings.setPlace(place, for: slot)
            return place
        }
        let before = env.settings.place(for: slot)
        let search = Task { await lookup(point, env: env) }
        let title = await early(search)
        guard env.settings.place(for: slot) == before else { return nil }
        let place = SavedPlace(title: PlaceName.stored(title), lat: point.latitude, lon: point.longitude)
        env.settings.setPlace(place, for: slot)
        if title == nil {
            Task {
                guard let late = await search.value, env.settings.place(for: slot) == place else { return }
                env.settings.setPlace(SavedPlace(title: late, lat: point.latitude, lon: point.longitude),
                                      for: slot)
            }
        }
        return place
    }

    /// Имя для точки, которую сразу покажут человеку (Избранное, «Здесь, где я
    /// сейчас»): адрес, если успел за секунду, иначе «Точка на карте».
    static func resolve(_ point: CLLocationCoordinate2D, env: AppEnvironment) async -> String {
        await early(Task { await lookup(point, env: env) }) ?? PlaceName.placeholder
    }

    /// «Текущее место» для Дом/Работа — одно на «Мои места» и Настройки.
    /// Положение читается в момент нажатия, а не при сборке меню: чтение
    /// `currentCoordinate` в body пересобирало лист на каждом фиксе.
    /// `saved` — прежнее и новое место, для тоста «Отменить».
    @MainActor
    static func currentAssigner(_ slot: PlaceSlot, env: AppEnvironment,
                                saved: ((SavedPlace?, SavedPlace) -> Void)? = nil) -> (() -> Void)? {
        guard env.location.hasLocation else { return nil }
        return {
            guard let point = env.location.currentCoordinate else { return }
            let previous = env.settings.place(for: slot)
            Task {
                if let place = await assign(slot, point: point, env: env) {
                    saved?(previous, place)
                }
            }
        }
    }
}
