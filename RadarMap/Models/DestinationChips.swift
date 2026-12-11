//
//  DestinationChips.swift
//  RadarMap
//
//  Чипы «Домой · 54 мин» и «Работа» под полем «Куда едем?» главного экрана
//  (docs/design_language.md, 4.1). Порядок постоянный: Дом, потом Работа.
//  Места, у которого стоим, чипом нет (дубль 15): маршрут «из дома в дом» не
//  строится, а нажимаемый на вид чип «Вы дома» не нажимался. С минутами —
//  только уверенная догадка (DestinationGuess). Места нет ни заданного, ни
//  выученного — чип ведёт в «Мои места». Заданный рукой адрес старше выученного.
//
//  Чистая логика — DestinationChipsTests.
//

import Foundation

nonisolated enum DestinationChips {

    /// Известное место: координата и, если задано рукой, адрес.
    struct Place: Equatable, Sendable {
        let lat: Double
        let lon: Double
        let title: String?
    }

    struct Chip: Equatable, Sendable, Identifiable {
        let kind: FrequentPlaces.Kind
        /// nil — места нет: касание ведёт в «Мои места».
        let place: Place?
        /// Уверенная догадка «сейчас туда» — с минутами и меню «не предлагать».
        let guessed: Bool
        /// «· 25 мин» — только у догадки и только когда время известно.
        let minutes: Int?
        var id: String { kind.rawValue }
    }

    /// Место по виду: заданное рукой старше выученного.
    static func places(manual: [FrequentPlaces.Kind: Place],
                       learned: [FrequentPlaces.Place]) -> [FrequentPlaces.Kind: Place] {
        var result: [FrequentPlaces.Kind: Place] = [:]
        for kind in [FrequentPlaces.Kind.home, .work] {
            result[kind] = manual[kind]
                ?? learned.first { $0.kind == kind }.map { Place(lat: $0.lat, lon: $0.lon, title: nil) }
        }
        return result
    }

    /// У каких мест стоим — с гистерезисом: входим в `atRadius`, выходим за
    /// `leaveRadius`. Без него чип у границы мигал, и соседний прыгал на
    /// его место. `here` nil — неизвестно, «здесь» не бывает.
    static func hereKinds(places: [FrequentPlaces.Kind: Place], here: (lat: Double, lon: Double)?,
                          wasHere: Set<FrequentPlaces.Kind> = [],
                          atRadius: Double = AppConfig.placeAtRadiusMeters,
                          leaveRadius: Double = AppConfig.placeChipLeaveMeters) -> Set<FrequentPlaces.Kind> {
        guard let here else { return [] }
        return Set(places.compactMap { kind, place in
            let distance = GeoMath.fastDistance(place.lat, place.lon, here.lat, here.lon)
            return distance <= (wasHere.contains(kind) ? leaveRadius : atRadius) ? kind : nil
        })
    }

    /// Чипы целиком — одни на док и «Мои места», чтобы минуты у Дома и Работы
    /// в обоих местах совпадали: «стоим здесь» с гистерезисом, потом чипы.
    /// `here` в ответе — новое «стоим здесь», его хранят до следующего раза.
    static func build(places: [FrequentPlaces.Kind: Place],
                      guess: (kind: FrequentPlaces.Kind, seconds: TimeInterval?)?,
                      here: (lat: Double, lon: Double)?,
                      wasHere: Set<FrequentPlaces.Kind> = [],
                      atRadius: Double = AppConfig.placeAtRadiusMeters,
                      leaveRadius: Double = AppConfig.placeChipLeaveMeters)
        -> (chips: [Chip], here: Set<FrequentPlaces.Kind>) {
        let standing = hereKinds(places: places, here: here, wasHere: wasHere,
                                 atRadius: atRadius, leaveRadius: leaveRadius)
        return (make(places: places, guess: guess, hidden: standing), standing)
    }

    /// - `places`: места по виду (`places(manual:learned:)`).
    /// - `guess`: уверенная догадка и её время в пути, секунды.
    /// - `hidden`: места, у которых стоим (`hereKinds`) — их чипов нет.
    static func make(places: [FrequentPlaces.Kind: Place],
                     guess: (kind: FrequentPlaces.Kind, seconds: TimeInterval?)?,
                     hidden: Set<FrequentPlaces.Kind> = []) -> [Chip] {
        [FrequentPlaces.Kind.home, .work].compactMap { kind in
            guard !hidden.contains(kind) else { return nil }
            let place = places[kind]
            let guessed = guess?.kind == kind && place != nil
            let minutes = guessed ? guess?.seconds.map { max(1, Int(($0 / 60).rounded())) } : nil
            return Chip(kind: kind, place: place, guessed: guessed, minutes: minutes)
        }
    }
}
