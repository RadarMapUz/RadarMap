//
//  TripMenuPanel.swift
//  RadarMap
//
//  Меню «…» строками 44 (каркас 13; на ходу шесть, стоя девять) — в слое
//  меню над картой (MapScreen+Popovers), над нижними панелями (этап 45).
//
//  Не системный `Menu` и не лист: те живут в своём окне поверх всего и
//  накрыли бы карточку камеры. Слой меню лежит ПОД предупреждением о камере,
//  а подъехали к камере — меню закрывается само (MapPopover.Event.cameraAlert).
//  Места строк — TripMenuSlots: неприменимая бледнеет, а не исчезает.
//

import SwiftUI

struct TripMenuPanel: View {
    let tiles: [TripMenuSlots.Tile]
    /// Не выше зазора до верхней стопки; не влезли строки — прокрутка.
    var maxHeight: CGFloat = .infinity
    /// Свой вид топлива для «… рядом» без маршрута (АЗС, Метан, Зарядка).
    var stopKind: Venue.Kind = .fuel
    /// Символ «По пути» по виду машины (заправка или зарядка) и его тон.
    var alongSymbol = "fuelpump.fill"
    var alongTone: IconTone = Venue.Kind.fuel.tone
    let onPick: (TripMenuSlots.Action) -> Void
    let onClose: () -> Void

    /// Открыт короткий выбор «Поделиться»: прибытием или «Еду домой».
    @State private var shareChoice: (arrivalEnabled: Bool, sharing: Bool, watching: Bool)?

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        VStack(alignment: .leading, spacing: 2) {
            MapPopoverHeader(title: shareChoice == nil ? "Ещё" : "Поделиться", onClose: onClose)
                .padding(.leading, 16)
                .padding(.trailing, 6)
            // Строки 44 с подписью 15, а не сетка плиток (каркас 13): десять
            // равных плиток с подписью 12 за три секунды на светофоре не прочесть.
            ViewThatFits(in: .vertical) {
                rows
                ScrollView { rows }
                    .scrollBounceBehavior(.basedOnSize)
            }
        }
        .padding(.top, 4)
        .padding(.bottom, 6)
        // Сплошная, как все панели над живой картой: стекло пересчитывало бы
        // размытие каждый кадр.
        .mapSurface(shape)
        .mapPopoverCard(activity: ActivityKey(tiles: tiles.count, choosing: shareChoice != nil), onClose: onClose)
        // Предел снаружи подложки: панель облегает строки и стоит низом над
        // нижними панелями (рамка внутри растягивала подложку до предела).
        .frame(maxHeight: maxHeight, alignment: .bottom)
    }

    private var rows: some View {
        VStack(spacing: 0) {
            ForEach(Array(shownTiles.enumerated()), id: \.offset) { index, tile in
                if index > 0 {
                    Divider().overlay(Theme.stroke)
                        .padding(.leading, RowMetrics.dividerLeading)
                        .padding(.trailing, RowMetrics.horizontal)
                }
                row(tile)
            }
        }
    }

    private struct ActivityKey: Equatable {
        let tiles: Int
        let choosing: Bool
    }

    /// Строки на экране: плитки меню или короткий выбор «Поделиться» —
    /// прибытием (или «Не делиться»), «Еду домой» (или пауза для близких) и «Назад».
    private var shownTiles: [TripMenuSlots.Tile] {
        guard let choice = shareChoice else { return tiles }
        let arrival: TripMenuSlots.Action = choice.sharing ? .stopSharing : .shareArrival
        return [.init(slot: .search, action: .back, enabled: true),
                .init(slot: .myPlaces, action: arrival, enabled: choice.arrivalEnabled),
                .init(slot: .along, action: choice.watching ? .pauseFamily : .goingHome, enabled: true)]
    }

    private func row(_ tile: TripMenuSlots.Tile) -> some View {
        let face = Self.face(tile.action, stopKind: stopKind, alongSymbol: alongSymbol)
        return Button { pick(tile.action) } label: {
            HStack(spacing: RowMetrics.gap) {
                IconBadge(symbol: face.symbol, size: RowMetrics.badge,
                          tone: Self.tone(tile.action, stopKind: stopKind, alongTone: alongTone))
                VStack(alignment: .leading, spacing: 0) {
                    face.title
                        .font(.dense(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                    if !tile.enabled, let hint = tile.hint {
                        Self.hintText(hint)
                            .font(.dense(12))
                            .foregroundStyle(Theme.textSecondary)
                            .lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, RowMetrics.horizontal)
            .frame(minHeight: Theme.controlSize)
            .contentShape(Rectangle())
        }
        // Бледнеет стилем (PressableStyle) — своей прозрачности не добавлять.
        .buttonStyle(PressableStyle(.row))
        .disabled(!tile.enabled)
        .accessibilityLabel(face.title)
        .accessibilityHint(!tile.enabled ? (tile.hint.map(Self.hintText) ?? Text(verbatim: "")) : Text(verbatim: ""))
    }

    private func pick(_ action: TripMenuSlots.Action) {
        switch action {
        case .shareChoice(let arrivalEnabled, let sharing, let watching):
            withMotion(Motion.standard) { shareChoice = (arrivalEnabled, sharing, watching) }
        case .back:
            withMotion(Motion.standard) { shareChoice = nil }
        default:
            onPick(action)
        }
    }

    static func hintText(_ hint: TripMenuSlots.Hint) -> Text {
        switch hint {
        case .needsRoute:  return Text("Нужен маршрут")
        case .unavailable: return Text("Сейчас недоступно")
        }
    }

    /// Тон плитки по смыслу действия (IconTone): камеры красные, поездка и
    /// «Итоги» зелёные, места синие, слои — карта, «Мои места» — избранное.
    static func tone(_ action: TripMenuSlots.Action, stopKind: Venue.Kind,
                     alongTone: IconTone = Venue.Kind.fuel.tone) -> IconTone {
        switch action {
        case .layers:                       return .map
        case .startTrip, .stats:            return .trip
        case .search, .shareArrival, .shareChoice, .goingHome: return .route
        case .myPlaces:                     return .money
        case .alongRoute:                   return alongTone
        case .nearbyStops:                  return stopKind.tone
        case .routeCameras, .nearbyCameras, .addCamera: return .camera
        case .back, .stopSharing, .settings, .pauseFamily: return .system
        }
    }

    /// Значок и подпись плитки по её действию.
    static func face(_ action: TripMenuSlots.Action, stopKind: Venue.Kind,
                     alongSymbol: String) -> (symbol: String, title: Text) {
        // Text с ключом каталога, а не готовая строка: превью и экран идут
        // за языком окружения.
        switch action {
        case .layers:        return (Icon.layers, Text("Слои"))
        case .startTrip:     return ("play.fill", Text("Начать поездку"))
        case .search:        return ("magnifyingglass", Text("Поиск"))
        case .myPlaces:      return (Icon.myPlaces, Text("Мои места"))
        case .alongRoute:    return (alongSymbol, Text("По пути"))
        case .nearbyStops:   return (stopKind.symbol, Text("\(stopKind.title) рядом"))
        case .routeCameras:  return (Icon.cameras, Text("Камеры на маршруте"))
        case .nearbyCameras: return (Icon.cameras, Text("Ближайшие камеры"))
        case .shareArrival:  return ("square.and.arrow.up", Text("Поделиться прибытием"))
        case .shareChoice:   return ("square.and.arrow.up", Text("Поделиться"))
        case .back:          return ("chevron.backward", Text("Назад"))
        case .stopSharing:   return ("person.crop.circle.badge.xmark", Text("Не делиться"))
        case .goingHome:     return ("house.fill", Text("Еду домой"))
        case .pauseFamily:   return ("eye.slash.fill", Text("Пауза для близких"))
        case .stats:         return ("chart.bar.fill", Text("Итоги"))
        case .addCamera:     return (Icon.ownCamera, Text("Добавить камеру"))
        case .settings:      return ("gearshape.fill", Text("Настройки"))
        }
    }
}

/// Плитки «Ещё» по состоянию приложения. Отдельной вью: «стоим ли» читает
/// скорость, которая пишется каждым фиксом (ARCHITECTURE.md, правило 13).
struct TripMenuHost: View {
    @Environment(AppEnvironment.self) private var env
    /// Док с полем поиска сейчас на экране (простой без маршрута).
    var dockSearchOnScreen = false
    /// Строка «Куда едем?» с полем и «Мои места» в панели поездки на экране.
    var rowOnScreen = false
    /// Третий ряд — с гистерезисом (TripMenuSlots.parked), один на экран:
    /// пишет TripParkedDriver; nil — ещё не решено.
    var parked: Bool?
    var maxHeight: CGFloat = .infinity
    let onPick: (TripMenuSlots.Action) -> Void
    let onClose: () -> Void
    /// Ряд и строка на момент открытия (TripMenuSlots.Opened).
    @State private var opened: TripMenuSlots.Opened?

    var body: some View {
        let live = situation
        let shown = TripMenuSlots.situation(live, dockSearch: dockSearchOnScreen, opened: opened,
                                            speedKmh: env.location.speedKmh)
        TripMenuPanel(tiles: TripMenuSlots.tiles(shown),
                      maxHeight: maxHeight,
                      stopKind: env.settings.vehicleEnergy.stops.first ?? .fuel,
                      alongSymbol: AlongRouteText.symbol(env.settings.vehicleEnergy),
                      alongTone: AlongRouteText.tone(env.settings.vehicleEnergy),
                      onPick: onPick, onClose: onClose)
            .onAppear { if opened == nil { opened = .init(parked: live.parked, row: rowOnScreen) } }
    }

    private var situation: TripMenuSlots.Situation {
        let sharing = env.etaShare.isSharing
        let location = env.location
        return TripMenuSlots.Situation(
            hasRoute: env.route.isActive,
            isSharingArrival: sharing,
            canShareArrival: !sharing && env.etaShare.isAvailable,
            offersGoingHome: FamilyShare.offersGoingHome(env.family.circle,
                                                         isTripActive: location.isTripActive,
                                                         isPassenger: location.isPassengerSession,
                                                         pausedThisTrip: env.family.pausedThisTrip,
                                                         headingHome: env.family.isHeadingHome, now: Date()),
            parked: parked ?? TripScreenLayout.tripMenuShowsParkedItems(speedKmh: location.speedKmh),
            searchOnScreen: dockSearchOnScreen || rowOnScreen,
            placesOnScreen: rowOnScreen,
            canStartTrip: !location.isTripActive,
            familyWatching: location.isTripActive && !env.family.liveNames.isEmpty)
    }
}

// MARK: - Превью: SE (375 pt), ru/uz, день/ночь

private struct TripMenuPanelPreview: View {
    let locale: String
    let scheme: ColorScheme

    var body: some View {
        VStack(spacing: 16) {
            TripMenuPanel(tiles: TripMenuSlots.tiles(.init(hasRoute: true, canShareArrival: true)),
                          onPick: { _ in }, onClose: {})
            TripMenuPanel(tiles: TripMenuSlots.tiles(.init(parked: true)),
                          onPick: { _ in }, onClose: {})
        }
        .padding(16)
        .frame(width: 375)
        .background(Theme.background)
        .environment(\.locale, Locale(identifier: locale))
        .environment(\.colorScheme, scheme)
    }
}

#Preview("SE · ru · день") { TripMenuPanelPreview(locale: "ru", scheme: .light) }
#Preview("SE · ru · ночь") { TripMenuPanelPreview(locale: "ru", scheme: .dark) }
#Preview("SE · uz · день") { TripMenuPanelPreview(locale: "uz", scheme: .light) }
#Preview("SE · uz · ночь") { TripMenuPanelPreview(locale: "uz", scheme: .dark) }
