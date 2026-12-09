//
//  TripDestinationRow.swift
//  RadarMap
//
//  «Куда едем?» в панели поездки без маршрута (09.12, владелец: «сел в
//  машину — поиска нет, и в рекомендации нет»): поле поиска, догадка
//  «Домой · 25 мин» и «Мои места» одной строкой над строкой поездки. Тот же
//  SearchView, MyPlacesSheet и buildRoute, что у дока в покое (IdleDock).
//  Когда видна — TripScreenLayout.showsTripDestinations.
//

import CoreLocation
import SwiftUI

struct TripDestinationRow: View {
    @Environment(AppEnvironment.self) private var env
    let actions: Actions

    struct Actions {
        let onSearch: () -> Void
        /// Маршрут к месту — тот же путь, что у поиска.
        let onRoute: (CLLocationCoordinate2D, String) -> Void
        let onMyPlaces: () -> Void
    }

    var body: some View {
        let guess = Self.guess(env)
        TripDestinationRowContent(
            guess: guess.map { .init(kind: $0.kind, minutes: $0.minutes,
                                     spoken: [$0.kind.suggestionTitle, $0.spokenUsualText, $0.placeTitle]
                                        .compactMap { $0 }.joined(separator: ", ")) },
            onSearch: actions.onSearch,
            onGuess: {
                guard let guess else { return }
                actions.onRoute(guess.coordinate, guess.placeTitle ?? guess.kind.title)
            },
            onMyPlaces: actions.onMyPlaces)
            // «Сейчас ~44 мин» — свежий на момент показа, а не утренний.
            .task { env.refreshDepartureEstimates() }
    }

    /// Догадка в поездке без маршрута — та же, что у дока и машины, но от
    /// начала поездки (AppEnvironment.destinationGuess).
    static func guess(_ env: AppEnvironment) -> DestinationGuess? {
        guard env.settings.destinationSuggestions,
              env.location.isTripActive, !env.route.isActive else { return nil }
        return env.destinationGuess(now: Date())
    }
}

/// Строка без окружения приложения (превью на 375 pt).
struct TripDestinationRowContent: View {
    struct Guess: Equatable {
        let kind: FrequentPlaces.Kind
        let minutes: Int?
        /// Для VoiceOver: «Домой, обычно 39 минут».
        let spoken: String
    }

    let guess: Guess?
    let onSearch: () -> Void
    let onGuess: () -> Void
    let onMyPlaces: () -> Void

    var body: some View {
        // Не влезает с минутами (SE, крупный шрифт) — чип без минут.
        ViewThatFits(in: .horizontal) {
            row(withMinutes: true)
            row(withMinutes: false)
        }
    }

    private func row(withMinutes: Bool) -> some View {
        HStack(spacing: 8) {
            searchField
            if let guess { guessChip(guess, withMinutes: withMinutes) }
            Button(action: onMyPlaces) {
                Image(systemName: Icon.myPlaces)
                    .font(.dense(15, .bold))
                    .foregroundStyle(IconTone.money.ink)
                    .frame(width: Theme.controlSize, height: Theme.controlSize)
                    .background(Theme.quietFill, in: Circle())
                    .contentShape(Circle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel(Text("Мои места"))
        }
    }

    private var searchField: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerControl, style: .continuous)
        return Button(action: onSearch) {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.accent)
                Text("Куда едем?")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                    .lineLimit(1)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 12)
            .frame(maxWidth: .infinity, minHeight: Theme.controlSize)
            .background(Theme.quietFill, in: shape)
            .contentShape(shape)
        }
        .buttonStyle(PressableStyle())
        .accessibilityHint(Text("Поиск адреса и мест"))
    }

    private func guessChip(_ guess: Guess, withMinutes: Bool) -> some View {
        let title = [guess.kind.suggestionTitle,
                     withMinutes ? guess.minutes.map { Formatting.unbreakable(Formatting.duration(Double($0) * 60)) } : nil]
            .compactMap { $0 }.joined(separator: " · ")
        return Button(action: onGuess) {
            HStack(spacing: 6) {
                Image(systemName: guess.kind.symbol)
                    .font(.dense(12, .bold))
                    .foregroundStyle(guess.kind.tone.ink)
                    .accessibilityHidden(true)
                Text(verbatim: title)
                    .font(.dense(15, .semibold))
                    .lineLimit(1)
            }
            .foregroundStyle(Theme.textPrimary)
            .padding(.horizontal, 14)
            .frame(minHeight: Theme.controlSize)
            .background(Theme.quietFill, in: Capsule())
            .contentShape(Capsule())
            .fixedSize()
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(Text(verbatim: guess.spoken))
        .accessibilityHint(Text("Маршрут сюда"))
    }
}

/// «Стоим ли» — одно место на экран: третий ряд «…» (гистерезис
/// TripMenuSlots.parked) и строка «Куда едем?» (правило кадра
/// DriveCamera.Parking — то же, что замораживает кадр поездки). Пишет
/// `map.tripParked`/`map.tripStanding` только на смене; конец поездки и уход
/// с экрана — с чистого листа.
struct TripParkedDriver: View {
    @Environment(AppEnvironment.self) private var env
    let map: MapState
    @State private var parking = DriveCamera.Parking()

    var body: some View {
        let speed = env.location.speedKmh
        Color.clear
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .onChange(of: speed, initial: true) { _, now in update(now) }
            // Стоя скорость не меняется, а «стоим» кадра ждёт секунду — фиксы
            // идут и стоя.
            .onChange(of: env.location.locationTick) { update(env.location.speedKmh) }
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
        // Поворот здесь не нужен — только «стоим».
        parking.update(speedKmh: speed, course: -1, at: Date())
        if parking.parked != map.tripStanding { map.tripStanding = parking.parked }
    }

    private func clear() {
        map.tripParked = nil
        map.tripStanding = nil
        parking = DriveCamera.Parking()
    }
}

// MARK: - Превью: SE (375 pt), ru/uz, день/ночь

private struct TripDestinationRowPreview: View {
    let locale: String
    let scheme: ColorScheme

    var body: some View {
        VStack(spacing: 16) {
            Spacer()
            TripDestinationRowContent(guess: .init(kind: .home, minutes: 25, spoken: "Домой"),
                                      onSearch: {}, onGuess: {}, onMyPlaces: {})
            TripDestinationRowContent(guess: nil, onSearch: {}, onGuess: {}, onMyPlaces: {})
        }
        .padding(16)
        .frame(width: 375, height: 240)
        .background(Theme.background)
        .environment(\.locale, Locale(identifier: locale))
        .environment(\.colorScheme, scheme)
    }
}

#Preview("SE · ru · день") { TripDestinationRowPreview(locale: "ru", scheme: .light) }
#Preview("SE · ru · ночь") { TripDestinationRowPreview(locale: "ru", scheme: .dark) }
#Preview("SE · uz · день") { TripDestinationRowPreview(locale: "uz", scheme: .light) }
#Preview("SE · uz · ночь") { TripDestinationRowPreview(locale: "uz", scheme: .dark) }
