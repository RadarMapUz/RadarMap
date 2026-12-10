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

    /// - `manual`: адреса, заданные рукой (Настройки → Мои места).
    /// - `learned`: места из распорядка (FrequentPlaces); пусто, если
    ///   «Приложение учится» выключено.
    /// - `guess`: уверенная догадка и её время в пути, секунды.
    /// - `here`: где мы сейчас; чипа места в `atRadius` от него нет. nil —
    ///   неизвестно (тогда показываются оба).
    static func make(manual: [FrequentPlaces.Kind: Place], learned: [FrequentPlaces.Place],
                     guess: (kind: FrequentPlaces.Kind, seconds: TimeInterval?)?,
                     here: (lat: Double, lon: Double)? = nil,
                     atRadius: Double = AppConfig.placeAtRadiusMeters) -> [Chip] {
        [FrequentPlaces.Kind.home, .work].compactMap { kind in
            let place = manual[kind]
                ?? learned.first { $0.kind == kind }.map { Place(lat: $0.lat, lon: $0.lon, title: nil) }
            let isHere = zip2(place, here).map {
                GeoMath.fastDistance($0.0.lat, $0.0.lon, $0.1.lat, $0.1.lon) <= atRadius
            } ?? false
            guard !isHere else { return nil }
            let guessed = guess?.kind == kind && place != nil
            let minutes = guessed ? guess?.seconds.map { max(1, Int(($0 / 60).rounded())) } : nil
            return Chip(kind: kind, place: place, guessed: guessed, minutes: minutes)
        }
    }

    private static func zip2<A, B>(_ a: A?, _ b: B?) -> (A, B)? {
        guard let a, let b else { return nil }
        return (a, b)
    }
}
