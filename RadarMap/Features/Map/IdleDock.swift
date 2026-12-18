//
//  IdleDock.swift
//  RadarMap
//
//  Низ главного экрана без поездки (docs/design_language.md, 4.1): поле
//  «Куда едем?» и плитка «Итоги» с подписью, под ними чипы мест «Домой ·
//  54 мин» / «Работа». «Итоги» открывают каждый день — им место в доке;
//  «Мои места» правят раз в месяц — они в «…». Место, у которого стоим,
//  чипом не показывается. При ручном старте ниже — «Начать поездку».
//
//  Маршрута на догадку здесь нет: время по дорогам требует сходить в сеть за
//  маршрутом, которого человек не просил. Минуты — медиана своих поездок
//  (Commute), без своей истории — по водителям; дом и работа на сервер не уходят.
//

import CoreLocation
import SwiftUI

struct IdleDock: View {
    @Environment(AppEnvironment.self) private var env
    let onSearch: () -> Void
    let onStats: () -> Void
    /// Маршрут к месту — тот же путь, что у поиска.
    let onRoute: (CLLocationCoordinate2D, String) -> Void
    /// Места нет ни заданного, ни выученного — чип ведёт его задать.
    let onMyPlaces: () -> Void
    /// Ручной старт: без нажатия поездки не будет — кнопка в доке; nil —
    /// поездка начнётся сама, запасной старт в «…».
    var onStartTrip: (() -> Void)? = nil
    /// У каких мест стоим — прошлое решение для гистерезиса (DestinationChips.hereKinds).
    @State private var hereKinds: Set<FrequentPlaces.Kind> = []

    var body: some View {
        let _ = Perf.event(Perf.Name.idleDock)
        let guess = Self.guess(env)
        let built = Self.chips(env, guess: guess, wasHere: hereKinds)
        IdleDockContent(chips: built.chips,
                        guessSpoken: guess.map { guess in
                            [guess.kind.suggestionTitle, guess.spokenCommuteText, guess.placeTitle]
                                .compactMap { $0 }.joined(separator: ", ")
                        },
                        onSearch: onSearch, onStats: onStats,
                        onChip: { chip in
                            if let place = chip.place {
                                onRoute(CLLocationCoordinate2D(latitude: place.lat, longitude: place.lon),
                                        place.title ?? chip.kind.title)
                            } else {
                                onMyPlaces()
                            }
                        },
                        onStartTrip: onStartTrip,
                        onStopSuggesting: { env.settings.destinationSuggestions = false },
                        readiness: AlertReadiness.resolve(
                            authorized: env.location.isAuthorized, always: env.location.isAlwaysAuthorized,
                            hasLocation: env.location.hasLocation, muted: env.settings.isMuted,
                            camerasLoaded: env.cameras.loadError == nil,
                            idleNotifications: env.settings.backgroundAlerts != .off && env.notifications.canNotify),
                        muted: env.settings.isMuted,
                        onToggleSound: { env.settings.setMuted(!env.settings.isMuted) })
            .onChange(of: built.here, initial: true) { _, now in hereKinds = now }
    }

    /// Чипы мест — одни на док и «Мои места»: минуты у Дома и Работы в обоих
    /// местах — `commuteSeconds` одной догадки. `wasHere` — прошлое «стоим
    /// здесь» (гистерезис держит своё `@State` у каждого экрана).
    static func chips(_ env: AppEnvironment, guess: DestinationGuess?,
                      wasHere: Set<FrequentPlaces.Kind>)
        -> (chips: [DestinationChips.Chip], here: Set<FrequentPlaces.Kind>) {
        DestinationChips.build(places: places(env), guess: guess.map { ($0.kind, $0.commuteSeconds) },
                               here: env.location.coarseCoordinate.map { ($0.latitude, $0.longitude) },
                               wasHere: wasHere)
    }

    private static func places(_ env: AppEnvironment) -> [FrequentPlaces.Kind: DestinationChips.Place] {
        let settings = env.settings
        var manual: [FrequentPlaces.Kind: DestinationChips.Place] = [:]
        for (kind, slot) in [(FrequentPlaces.Kind.home, PlaceSlot.home), (.work, .work)] {
            if let place = settings.place(for: slot) {
                manual[kind] = DestinationChips.Place(lat: place.lat, lon: place.lon, title: place.title)
            }
        }
        return DestinationChips.places(manual: manual,
                                       learned: settings.destinationSuggestions ? env.learnedPlaces : [])
    }

    /// Уверенная догадка «куда сейчас» — общая с машиной (DestinationGuess):
    /// ручные места старше выученных. Её же спрашивает предложение карты
    /// без интернета, чтобы не встать третьей карточкой (5.9).
    static func guess(_ env: AppEnvironment) -> DestinationGuess? {
        guard env.settings.destinationSuggestions,
              !env.location.isTripActive, !env.route.isActive else { return nil }
        return env.destinationGuess(now: Date())
    }
}

/// Сам док — без окружения приложения (превью на 375 pt).
struct IdleDockContent: View {
    let chips: [DestinationChips.Chip]
    /// Догадка словами для VoiceOver; nil — догадки нет.
    var guessSpoken: String? = nil
    let onSearch: () -> Void
    let onStats: () -> Void
    let onChip: (DestinationChips.Chip) -> Void
    var onStartTrip: (() -> Void)? = nil
    let onStopSuggesting: () -> Void
    /// Строка готовности сверху (AlertReadiness); nil — её место у плашки сверху.
    var readiness: AlertReadiness? = nil
    var muted = false
    var onToggleSound: () -> Void = {}

    /// Высота поля и плитки: по ним бьют не глядя.
    static let fieldHeight: CGFloat = 56
    /// Ширина плитки «Итоги» (4.1); длинная подпись её раздвигает.
    static let statsWidth: CGFloat = 64
    /// Мини-плитка тона места в чипе.
    static let chipTile: CGFloat = 22

    var body: some View {
        VStack(spacing: Theme.Space.gap) {
            if let readiness {
                ReadinessLine(readiness: readiness, muted: muted, onToggleSound: onToggleSound)
            }
            HStack(spacing: Theme.Space.gap) {
                searchField
                statsTile
            }
            if !chips.isEmpty {
                // Не влезли в строку (SE, крупный шрифт) — столбиком, без обрезки.
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: Theme.Space.gap) {
                        chipRow
                        Spacer(minLength: 0)
                    }
                    VStack(alignment: .leading, spacing: Theme.Space.gap) { chipRow }
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            if let onStartTrip {
                // Ручной старт: без нажатия поездки не будет — это главное
                // действие дока («Кобальт», вариант 1), кобальтовое.
                PrimaryButton(title: "Начать поездку", systemImage: "play.fill", action: onStartTrip)
                    .typeDensity(.dense)
            }
        }
        .padding(Theme.Space.gap)
        // Сплошная панель, а не стекло (решение 13.10): карта под доком в
        // покое всё равно живёт, и стекло пересчитывало бы размытие на
        // каждом её кадре.
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
    }

    // MARK: - Поле и «Итоги»

    private var searchField: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
        return Button(action: onSearch) {
            HStack(spacing: Theme.Space.gap) {
                Image(systemName: "magnifyingglass")
                    .font(.dense(19, .semibold))
                    .foregroundStyle(Theme.accent)
                    .tapMotion(.bounce)
                Text("Куда едем?")
                    .font(.dense(19, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, Theme.Space.inset)
            .frame(maxWidth: .infinity, minHeight: Self.fieldHeight)
            .background(Theme.quietFill, in: shape)
            .contentShape(shape)
        }
        .buttonStyle(PressableStyle())
        .accessibilityHint(Text("Поиск адреса и мест"))
    }

    /// «Итоги» — нейтральная плитка с подписью: столбики без слова угадать нельзя.
    private var statsTile: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
        return Button(action: onStats) {
            VStack(spacing: Theme.Space.tight) {
                Image(systemName: "chart.bar.fill")
                    .font(.dense(19, .semibold))
                    .foregroundStyle(IconTone.neutral.ink)
                    .tapMotion(.bounce)
                    .accessibilityHidden(true)
                Text("Итоги")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize()
            }
            .padding(.horizontal, Theme.Space.gap)
            .frame(minWidth: Self.statsWidth, minHeight: Self.fieldHeight)
            .background(Theme.quietFill, in: shape)
            .contentShape(shape)
        }
        .buttonStyle(PressableStyle())
    }

    // MARK: - Чипы «Домой» / «Работа»

    private var chipRow: some View {
        ForEach(chips) { chip in chipButton(chip) }
    }

    static func chipTitle(_ chip: DestinationChips.Chip) -> String {
        let name = chip.kind == .home ? String(localized: "Домой") : String(localized: "Работа")
        return [name, chip.minutes.map { Formatting.unbreakable(Formatting.duration(Double($0) * 60)) }]
            .compactMap { $0 }.joined(separator: " · ")
    }

    private func chipButton(_ chip: DestinationChips.Chip) -> some View {
        let title = Self.chipTitle(chip)
        return Button { onChip(chip) } label: {
            HStack(spacing: Theme.Space.gap) {
                IconTile(symbol: chip.kind.symbol, tone: chip.kind.tone, size: Self.chipTile)
                    .tapMotion(.bounce)
                    .accessibilityHidden(true)
                Text(verbatim: title)
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize()
            }
            .padding(.leading, Theme.Space.gap)
            .padding(.trailing, Theme.Space.inset)
            .frame(minHeight: Theme.controlSize)
            .background(Theme.quietFill, in: Capsule())  // lint:allow чип выбора
            .contentShape(Capsule())  // lint:allow чип выбора
        }
        .buttonStyle(PressableStyle())
        // Голосом — словами: «Домой, обычно 39 минут», а не «39 мин».
        .accessibilityLabel(Text(verbatim: chip.guessed ? (guessSpoken ?? title) : title))
        .accessibilityHint(chip.place == nil ? Text("Задать место") : Text("Маршрут сюда"))
        .modifier(GuessMenu(isGuess: chip.guessed, onStopSuggesting: onStopSuggesting))
    }
}

/// «Не предлагать» у чипа догадки — долгим нажатием и действием VoiceOver;
/// вернуть можно в Настройках, там же объяснено, откуда приложение это знает.
private struct GuessMenu: ViewModifier {
    let isGuess: Bool
    let onStopSuggesting: () -> Void

    func body(content: Content) -> some View {
        if isGuess {
            content
                .accessibilityAction(named: Text("Не предлагать"), onStopSuggesting)
                .contextMenu {
                    Button(action: onStopSuggesting) {
                        Label("Не предлагать", systemImage: "bell.slash")
                    }
                }
        } else {
            content
        }
    }
}

// MARK: - Превью: SE (375 pt), ru/uz, день/ночь

private struct IdleDockPreview: View {
    let locale: String
    let scheme: ColorScheme

    var body: some View {
        let place = DestinationChips.Place(lat: 41.3, lon: 69.2, title: nil)
        VStack(spacing: Theme.Space.edge) {
            Spacer()
            IdleDockContent(chips: [.init(kind: .home, place: place, guessed: true, minutes: 54),
                                    .init(kind: .work, place: place, guessed: false, minutes: nil)],
                            onSearch: {}, onStats: {}, onChip: { _ in },
                            onStartTrip: {}, onStopSuggesting: {})
            IdleDockContent(chips: [.init(kind: .home, place: place, guessed: true, minutes: 54)],
                            onSearch: {}, onStats: {}, onChip: { _ in }, onStopSuggesting: {})
        }
        .padding(Theme.Space.edge)
        .frame(width: 375, height: 420)
        .background(Theme.background)
        .environment(\.locale, Locale(identifier: locale))
        .environment(\.colorScheme, scheme)
    }
}

#Preview("SE · ru · день") { IdleDockPreview(locale: "ru", scheme: .light) }
#Preview("SE · ru · ночь") { IdleDockPreview(locale: "ru", scheme: .dark) }
#Preview("SE · uz · день") { IdleDockPreview(locale: "uz", scheme: .light) }
#Preview("SE · uz · ночь") { IdleDockPreview(locale: "uz", scheme: .dark) }
