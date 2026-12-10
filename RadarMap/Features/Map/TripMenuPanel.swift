//
//  TripMenuPanel.swift
//  RadarMap
//
//  Меню «…» — панель «Ещё» над нижними панелями, в слое меню над картой
//  (MapScreen+Popovers). Строки текстом, без плиток (docs/design_language.md,
//  4.4): девять цветных квадратов подряд ничего не различали.
//
//  Не системный `Menu` и не лист: те живут в своём окне поверх всего и
//  накрыли бы карточку камеры. Слой меню лежит ПОД предупреждением о камере,
//  а подъехали к камере — меню закрывается само (MapPopover.Event.cameraAlert).
//  Какие строки — TripMenuSlots.
//

import SwiftUI
import UIKit

struct TripMenuPanel: View {
    let tiles: [TripMenuSlots.Tile]
    /// Не выше зазора до верхней стопки; не влезли строки — прокрутка.
    var maxHeight: CGFloat = .infinity
    let onPick: (TripMenuSlots.Action) -> Void
    let onClose: () -> Void

    /// Открыт короткий выбор «Поделиться»: прибытием или «Еду домой».
    @State private var shareChoice: (arrivalEnabled: Bool, sharing: Bool, watching: Bool)?
    /// «Я пассажир» на ходу взведён — ждёт второго касания (PassengerTap).
    @State private var passengerArmedAt: Date?
    @State private var disarmTask: Task<Void, Never>?

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        VStack(alignment: .leading, spacing: 0) {
            MapPopoverHeader(title: shareChoice == nil ? "Ещё" : "Поделиться", onClose: onClose)
                .padding(.leading, RowMetrics.horizontal)
                .padding(.trailing, Theme.Space.tight)
            ViewThatFits(in: .vertical) {
                rows
                ScrollView { rows }
                    .scrollBounceBehavior(.basedOnSize)
            }
        }
        .padding(.top, Theme.Space.tight)
        .padding(.bottom, Theme.Space.tight)
        // Сплошная, как все панели над живой картой: стекло пересчитывало бы
        // размытие каждый кадр.
        .mapSurface(shape)
        .mapPopoverCard(activity: ActivityKey(tiles: tiles.count, choosing: shareChoice != nil,
                                              armed: passengerArmedAt != nil), onClose: onClose)
        .onDisappear { disarmTask?.cancel() }
        // Предел снаружи подложки: панель облегает строки и стоит низом над
        // нижними панелями (рамка внутри растягивала подложку до предела).
        .frame(maxHeight: maxHeight, alignment: .bottom)
    }

    private var rows: some View {
        VStack(spacing: 0) {
            ForEach(Array(shownTiles.enumerated()), id: \.offset) { index, tile in
                if index > 0 {
                    Divider().overlay(Theme.stroke)
                        .padding(.horizontal, RowMetrics.horizontal)
                }
                row(tile)
            }
        }
    }

    private struct ActivityKey: Equatable {
        let tiles: Int
        let choosing: Bool
        let armed: Bool
    }

    /// Строки на экране: строки меню или короткий выбор «Поделиться» —
    /// прибытием (или «Не делиться»), «Еду домой» (или пауза для близких) и «Назад».
    private var shownTiles: [TripMenuSlots.Tile] {
        guard let choice = shareChoice else { return tiles }
        let arrival: TripMenuSlots.Action = choice.sharing ? .stopSharing : .shareArrival
        return [.init(slot: .layers, action: .back, enabled: true),
                .init(slot: .along, action: arrival, enabled: choice.arrivalEnabled,
                      note: choice.arrivalEnabled ? nil : .unavailable),
                .init(slot: .share, action: choice.watching ? .pauseFamily : .goingHome, enabled: true)]
    }

    private func row(_ tile: TripMenuSlots.Tile) -> some View {
        let armed = tile.action == .passenger && passengerArmedAt != nil
        let title = armed ? Text("Точно? Нажмите ещё раз") : Self.title(tile.action)
        let note = armed ? Text("Оповещения выключатся, поездка не сохранится") : tile.note.map(Self.noteText)
        return Button { pick(tile) } label: {
            VStack(alignment: .leading, spacing: 0) {
                title
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                if let note {
                    note
                        .font(.dense(15))
                        .foregroundStyle(Theme.textSecondary)
                }
            }
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, minHeight: Theme.controlSize, alignment: .leading)
            .padding(.horizontal, RowMetrics.horizontal)
            .padding(.vertical, note == nil ? 0 : Theme.Space.tight)
            .contentShape(Rectangle())
        }
        // Бледнеет стилем (PressableStyle) — своей прозрачности не добавлять.
        .buttonStyle(PressableStyle(.row))
        .disabled(!tile.enabled)
        .accessibilityElement(children: .combine)
    }

    private func pick(_ tile: TripMenuSlots.Tile) {
        let action = tile.action
        if action == .passenger {
            switch PassengerTap.decide(twoStep: tile.twoStep, armedAt: passengerArmedAt, now: Date()) {
            case .arm:
                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                withMotion(Motion.quick) { passengerArmedAt = Date() }
                disarmTask?.cancel()
                disarmTask = Task {
                    await Task.pause(seconds: AppConfig.passengerConfirmSeconds)
                    guard !Task.isCancelled else { return }
                    withMotion(Motion.quick) { passengerArmedAt = nil }
                }
            case .confirm:
                disarmTask?.cancel()
                passengerArmedAt = nil
                onPick(.passenger)
            }
            return
        }
        switch action {
        case .shareChoice(let arrivalEnabled, let sharing, let watching):
            withMotion(Motion.standard) { shareChoice = (arrivalEnabled, sharing, watching) }
        case .back:
            withMotion(Motion.standard) { shareChoice = nil }
        default:
            onPick(action)
        }
    }

    static func noteText(_ note: TripMenuSlots.Note) -> Text {
        switch note {
        case .places:       return Text("Дом, работа, избранное")
        case .startsItself: return Text("Обычно начинается сама")
        case .unavailable:  return Text("Сейчас недоступно")
        case .notSaved:     return Text("Поездка не сохранится")
        }
    }

    /// Подпись строки по её действию. Text с ключом каталога, а не готовая
    /// строка: превью и экран идут за языком окружения.
    static func title(_ action: TripMenuSlots.Action) -> Text {
        switch action {
        case .layers:        return Text("Слои")
        case .startTrip:     return Text("Начать поездку")
        case .myPlaces:      return Text("Мои места")
        case .alongRoute:    return Text("По пути")
        case .routeOverview: return Text("Весь маршрут")
        case .soundToggles:  return Text("Звук и сигнал")
        case .passenger:     return Text("Я пассажир")
        case .shareArrival:  return Text("Поделиться прибытием")
        case .shareChoice:   return Text("Поделиться")
        case .back:          return Text("Назад")
        case .stopSharing:   return Text("Не делиться")
        case .goingHome:     return Text("Еду домой")
        case .pauseFamily:   return Text("Пауза для близких")
        case .addCamera:     return Text("Добавить камеру")
        case .settings:      return Text("Настройки")
        }
    }
}

/// Строки «Ещё» по состоянию приложения. Отдельной вью: «стоим ли» читает
/// скорость, которая пишется каждым фиксом (ARCHITECTURE.md, правило 13).
struct TripMenuHost: View {
    @Environment(AppEnvironment.self) private var env
    /// Док на экране (покой) и что в нём; nil — дока нет.
    var dock: TripMenuSlots.Dock?
    /// «Стоим» — с гистерезисом (TripMenuSlots.parked), один на экран:
    /// пишет TripParkedDriver; nil — ещё не решено.
    var parked: Bool?
    var maxHeight: CGFloat = .infinity
    let onPick: (TripMenuSlots.Action) -> Void
    let onClose: () -> Void
    /// «Стоим» на момент открытия (TripMenuSlots.Opened).
    @State private var opened: TripMenuSlots.Opened?

    var body: some View {
        let live = situation
        let shown = TripMenuSlots.situation(live, opened: opened, speedKmh: env.location.speedKmh)
        TripMenuPanel(tiles: TripMenuSlots.tiles(shown), maxHeight: maxHeight,
                      onPick: onPick, onClose: onClose)
            .onAppear { if opened == nil { opened = .init(parked: live.parked) } }
    }

    private var situation: TripMenuSlots.Situation {
        let sharing = env.etaShare.isSharing
        let location = env.location
        return TripMenuSlots.Situation(
            dock: dock,
            isTripActive: location.isTripActive,
            hasRoute: env.route.isActive,
            isSharingArrival: sharing,
            canShareArrival: !sharing && env.etaShare.isAvailable,
            offersGoingHome: FamilyShare.offersGoingHome(env.family.circle,
                                                         isTripActive: location.isTripActive,
                                                         isPassenger: location.isPassengerSession,
                                                         pausedThisTrip: env.family.pausedThisTrip,
                                                         headingHome: env.family.isHeadingHome, now: Date()),
            parked: parked ?? TripScreenLayout.tripMenuShowsParkedItems(speedKmh: location.speedKmh),
            canStartTrip: !location.isTripActive,
            familyWatching: location.isTripActive && !env.family.liveNames.isEmpty)
    }
}

// MARK: - Превью: SE (375 pt), ru/uz, день/ночь

private struct TripMenuPanelPreview: View {
    let locale: String
    let scheme: ColorScheme

    var body: some View {
        VStack(spacing: Theme.Space.edge) {
            TripMenuPanel(tiles: TripMenuSlots.tiles(.init(dock: .init(tripStartsItself: true), canStartTrip: true)),
                          onPick: { _ in }, onClose: {})
            TripMenuPanel(tiles: TripMenuSlots.tiles(.init(hasRoute: true, canShareArrival: true, parked: true)),
                          onPick: { _ in }, onClose: {})
        }
        .padding(Theme.Space.edge)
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
