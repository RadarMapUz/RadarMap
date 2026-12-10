//
//  WhereToLine.swift
//  RadarMap
//
//  «Куда едем?» в поездке без маршрута — одной строкой очереди под верхней
//  карточкой (docs/design_language.md, 4.2 и дубль 19; MapTopQueue.whereTo),
//  а не рядом в панели поездки: касание строки — поиск, справа догадка
//  «Домой · 25 мин» — маршрут туда. Тот же SearchView и buildRoute, что у
//  дока в покое. Когда видна — TripScreenLayout.showsWhereTo.
//

import CoreLocation
import SwiftUI

struct WhereToLine: View {
    @Environment(AppEnvironment.self) private var env
    let actions: Actions

    struct Actions {
        let onSearch: () -> Void
        /// Маршрут к месту — тот же путь, что у поиска.
        let onRoute: (CLLocationCoordinate2D, String) -> Void
    }

    var body: some View {
        let guess = Self.guess(env)
        NoticeLine(symbol: "magnifyingglass", title: String(localized: "Куда едем?"),
                   onTap: actions.onSearch, tapHint: String(localized: "Поиск адреса и мест"),
                   action: guess.map { guess in
                       NoticeLine.Action(
                           title: Self.guessTitle(kind: guess.kind, minutes: guess.minutes),
                           accessibilityHint: [guess.kind.suggestionTitle, guess.spokenUsualText, guess.placeTitle]
                               .compactMap { $0 }.joined(separator: ", "),
                           perform: { actions.onRoute(guess.coordinate, guess.placeTitle ?? guess.kind.title) })
                   })
            // «Сейчас ~44 мин» — свежий на момент показа, а не утренний.
            .task { env.refreshDepartureEstimates() }
    }

    /// «Домой · 25 мин»: минуты не отрываются от числа.
    static func guessTitle(kind: FrequentPlaces.Kind, minutes: Int?) -> String {
        [kind.suggestionTitle, minutes.map { Formatting.unbreakable(Formatting.duration(Double($0) * 60)) }]
            .compactMap { $0 }.joined(separator: " · ")
    }

    /// Догадка в поездке без маршрута — та же, что у дока и машины, но от
    /// начала поездки (AppEnvironment.destinationGuess).
    static func guess(_ env: AppEnvironment) -> DestinationGuess? {
        guard env.settings.destinationSuggestions,
              env.location.isTripActive, !env.route.isActive else { return nil }
        return env.destinationGuess(now: Date())
    }
}

/// «Стоим ли» на экране: «Настройки» в «…» поездки (гистерезис
/// TripMenuSlots.parked) и строка «Куда едем?» — по кадру поездки
/// (`map.frameParked`, единственный источник), уходит по гистерезису
/// (TripScreenLayout.whereToRow). Пишет только на смене; конец поездки и уход
/// с экрана — с чистого листа.
struct TripParkedDriver: View {
    @Environment(AppEnvironment.self) private var env
    let map: MapState

    var body: some View {
        let speed = env.location.speedKmh
        Color.clear
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .onChange(of: speed, initial: true) { _, now in update(now) }
            .onChange(of: map.frameParked) { update(env.location.speedKmh) }
            .onChange(of: env.location.isTripActive) { _, active in
                if !active { clear() }
                update(env.location.speedKmh)
            }
            .onDisappear { clear() }
    }

    private func update(_ speed: Double) {
        let next = TripMenuSlots.parked(speedKmh: speed,
                                        wasParked: map.tripParked
                                            ?? TripScreenLayout.tripMenuShowsParkedItems(speedKmh: speed))
        if next != map.tripParked { map.tripParked = next }
        guard env.location.isTripActive else { return }
        let row = TripScreenLayout.whereToRow(wasShown: map.whereToShown ?? false,
                                              frameParked: map.frameParked ?? false, speedKmh: speed)
        if row != map.whereToShown { map.whereToShown = row }
    }

    private func clear() {
        map.tripParked = nil
        map.whereToShown = nil
    }
}
