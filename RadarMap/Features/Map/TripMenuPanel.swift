//
//  TripMenuPanel.swift
//  RadarMap
//
//  Меню «…» — панель «Ещё» над нижними панелями, в слое меню над картой
//  (MapScreen+Popovers). 4.2 «Сочная» (11.12): «Начать поездку» жёлтой во
//  всю ширину, остальное — круги со значком цвета смысла и подписью, три в
//  ряд; круги появляются лесенкой, панель закрывается свайпом вниз.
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
    /// Круги появляются лесенкой после того, как панель выросла.
    @State private var shown = false

    private let columns = [GridItem(.flexible(), spacing: Theme.Space.gap, alignment: .top),
                           GridItem(.flexible(), spacing: Theme.Space.gap, alignment: .top),
                           GridItem(.flexible(), spacing: Theme.Space.gap, alignment: .top)]

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        let all = shownTiles
        let primary = all.first { $0.action == .startTrip }
        let grid = all.filter { $0.action != .startTrip }
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            handle
            if let primary {
                primaryButton(primary)
            }
            ViewThatFits(in: .vertical) {
                circles(grid)
                ScrollView { circles(grid) }
                    .scrollBounceBehavior(.basedOnSize)
            }
            // Последствие — словами во всю ширину: под кругом оно не помещалось.
            if passengerArmedAt != nil {
                Text("Оповещения выключатся, поездка не сохранится")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.danger)
                    .frame(maxWidth: .infinity)
                    .multilineTextAlignment(.center)
                    .transition(.opacity)
            }
        }
        .padding(.horizontal, Theme.Space.inset)
        .padding(.bottom, Theme.Space.inset)
        // Сплошная, как все панели над живой картой: стекло пересчитывало бы
        // размытие каждый кадр.
        .mapSurface(shape)
        .mapPopoverCard(activity: ActivityKey(tiles: tiles.count, choosing: shareChoice != nil,
                                              armed: passengerArmedAt != nil), onClose: onClose)
        .onAppear { withMotion(Motion.standard) { shown = true } }
        .onDisappear { disarmTask?.cancel() }
        // Предел снаружи подложки: панель облегает круги и стоит низом над
        // нижними панелями (рамка внутри растягивала подложку до предела).
        .frame(maxHeight: maxHeight, alignment: .bottom)
    }

    /// Ручка сверху: свайп вниз закрывает. Жест — только на ней: на всей
    /// панели он спорил бы с прокруткой кругов на маленьком экране. В выборе
    /// «Поделиться» рядом — его название, иначе три круга без контекста.
    private var handle: some View {
        VStack(spacing: Theme.Space.gap) {
            RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
                .fill(Theme.stroke)
                .frame(width: Theme.controlSize - Theme.Space.gap, height: Theme.Space.tight)
            if shareChoice != nil {
                Text("Поделиться")
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                    .accessibilityAddTraits(.isHeader)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.top, Theme.Space.gap)
        .contentShape(Rectangle())
        .gesture(DragGesture(minimumDistance: AppConfig.mapPopoverDragSlop).onEnded { value in
            if value.translation.height > Theme.Space.section { onClose() }
        })
    }

    /// «Начать поездку» — кобальтовой во всю ширину: главное действие покоя.
    private func primaryButton(_ tile: TripMenuSlots.Tile) -> some View {
        Button { pick(tile) } label: {
            VStack(spacing: 0) {
                Label { Self.title(tile.action) } icon: { Image(systemName: "play.fill").tapMotion(.bounce) }
                    .font(.dense(19, .bold))
                if let note = tile.note {
                    Self.noteText(note)
                        .font(.dense(12))
                        .opacity(0.8)
                }
            }
            .foregroundStyle(Theme.onAction)
            .frame(maxWidth: .infinity, minHeight: Theme.controlSize + Theme.Space.inset)
            .background(Theme.action, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.primary))
        .disabled(!tile.enabled)
        .accessibilityElement(children: .combine)
        .opacity(shown ? (tile.enabled ? 1 : 0.4) : 0)
        .offset(y: shown ? 0 : Theme.Space.edge)
    }

    private func circles(_ items: [TripMenuSlots.Tile]) -> some View {
        LazyVGrid(columns: columns, spacing: Theme.Space.inset) {
            ForEach(Array(items.enumerated()), id: \.element.id) { index, tile in
                circle(tile)
                    .opacity(shown ? 1 : 0)
                    .scaleEffect(shown ? 1 : 0.6)
                    .motionAnimation(Motion.release.delay(Double(index) * 0.03), value: shown)
            }
        }
        .motionAnimation(Motion.standard, value: items.map(\.id))
    }

    private func circle(_ tile: TripMenuSlots.Tile) -> some View {
        let armed = tile.action == .passenger && passengerArmedAt != nil
        let title = armed ? Text("Точно? Нажмите ещё раз") : Self.title(tile.action)
        let look = Self.look(tile.action, armed: armed)
        return Button { IconMotion.perform(look.symbol) { pick(tile) } } label: {
            VStack(spacing: Theme.Space.gap) {
                Image(systemName: look.symbol)
                    .font(.dense(19, .bold))
                    .foregroundStyle(look.glyph)
                    .tapMotion(look.symbol)
                    .frame(width: Theme.controlSize + Theme.Space.inset,
                           height: Theme.controlSize + Theme.Space.inset)
                    .background(look.fill, in: Circle())
                    .contentTransition(.symbolEffect(.replace))
                VStack(spacing: 0) {
                    title
                        .font(.dense(12, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                    if let note = tile.note, !armed, tile.action != .startTrip {
                        Self.noteText(note)
                            .font(.dense(12))
                            .foregroundStyle(Theme.textSecondary)
                    }
                }
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .minimumScaleFactor(0.85)
                .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.regular))
        .disabled(!tile.enabled)
        .opacity(tile.enabled ? 1 : 0.4)
        .accessibilityElement(children: .combine)
    }

    /// Значок и цвет круга по действию: цвет — смысл (синий — карта, зелёный —
    /// свои места, красный — камера), серый — служебное. С «Кобальтом» (18.12)
    /// синий — только у главного действия («Начать поездку»): карта, обзор и
    /// «Поделиться» — сине-графитовые, иначе главная плитка терялась среди синих.
    static func look(_ action: TripMenuSlots.Action, armed: Bool = false)
        -> (symbol: String, fill: Color, glyph: Color) {
        let white = Theme.onAccentFill
        switch action {
        case .layers:        return (Icon.layers, Theme.Band.settings, white)
        case .myPlaces:      return (Icon.myPlaces, Theme.successFill, white)
        case .addCamera:     return (Icon.ownCamera, Theme.dangerFill, white)
        case .startTrip:     return ("play.fill", Theme.action, Theme.onAction)
        case .alongRoute:    return (Icon.fuel, Theme.Band.warningFill, white)
        case .routeOverview: return ("point.topleft.down.to.point.bottomright.curvepath", Theme.Band.settings, white)
        case .soundToggles:  return ("speaker.wave.2.fill", Theme.Band.settings, white)
        case .shareArrival, .shareChoice: return (Icon.export, Theme.Band.settings, white)
        case .stopSharing:   return ("location.slash.fill", Theme.dangerFill, white)
        case .goingHome:     return ("house.fill", Theme.successFill, white)
        case .pauseFamily:   return ("pause.fill", Theme.Band.settings, white)
        case .back:          return ("chevron.left", Theme.quietFill, Theme.textPrimary)
        case .settings:      return ("gearshape.fill", Theme.quietFill, Theme.textPrimary)
        case .passenger:
            return armed ? ("exclamationmark", Theme.dangerFill, white)
                         : (Icon.community, Theme.Band.settings, white)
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
