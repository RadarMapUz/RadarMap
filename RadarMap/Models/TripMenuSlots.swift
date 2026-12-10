//
//  TripMenuSlots.swift
//  RadarMap
//
//  Меню «…» — строки «Ещё» (docs/design_language.md, 4.4).
//
//  В покое (док на экране) — только то, чего на экране нет: Слои, Мои места,
//  Добавить камеру, «Начать поездку» (если её нет ни в доке, ни в подсказке
//  «Похоже, вы едете») и Настройки. «Еду домой» в покое не действует
//  (FamilyShare.offersGoingHome ждёт поездку) — строки нет. «Итоги» и поиск — в доке, «… рядом» — в поиске,
//  ближайшие камеры — на карте. В поездке — свой набор (этап 2 его ещё
//  переделает). Неприменимое скрывается, а не бледнеет: мёртвая строка
//  «Поделиться прибытием · нужен маршрут» в покое была всегда.
//
//  Чистая логика — TripMenuSlotsTests.
//

import Foundation

nonisolated enum TripMenuSlots {

    /// Место строки — по порядку на экране сверху вниз; оно же её id.
    enum Slot: Int, CaseIterable, Sendable {
        case layers, search, myPlaces, along, cameras, share
        case startTrip, stats, addCamera, settings
    }

    /// Что делает строка.
    enum Action: Equatable, Sendable {
        /// Лист «Слои».
        case layers
        /// Ручной старт: автостарт мог не сработать, а без поездки нет
        /// оповещений в фоне.
        case startTrip
        case search
        case myPlaces
        /// Заправки, гостиницы, кафе впереди по маршруту.
        case alongRoute
        /// Камеры на маршруте.
        case routeCameras
        case shareArrival
        case stopSharing
        /// И маршрут (прибытие), и «Еду домой» уместны — короткий выбор из
        /// двух прямо в панели. `watching` — близкие уже видят: вторая
        /// строка — их пауза.
        case shareChoice(arrivalEnabled: Bool, sharing: Bool, watching: Bool = false)
        /// Назад из выбора «Поделиться» (только внутри панели).
        case back
        /// Без маршрута — «Еду домой» близким (22.1).
        case goingHome
        /// Близкие видят прибытие — пауза на эту поездку.
        case pauseFamily
        case stats
        case addCamera
        case settings
    }

    struct Tile: Equatable, Identifiable, Sendable {
        let slot: Slot
        let action: Action
        /// Бледная строка — только «Поделиться прибытием» с маршрутом, когда
        /// ссылки сейчас нет (выключены пультом).
        let enabled: Bool
        /// Подпись под строкой — только если она меняет решение.
        var note: Note? = nil
        var id: Slot { slot }
    }

    enum Note: Equatable, Sendable {
        /// «Дом, работа, избранное» у «Мои места».
        case places
        /// «Обычно начинается сама» у запасного старта (автостарт, «умный»).
        case startsItself
        /// Маршрут есть, но ссылки прибытия сейчас нет.
        case unavailable
    }

    /// Док главного экрана на экране — меню в покое.
    struct Dock: Equatable, Sendable {
        /// «Начать поездку» стоит в доке (ручной старт): в «Ещё» её нет.
        var startButton = false
        /// Поездка начинается сама (автостарт, «умный»): строка старта —
        /// с подписью, что это запасной путь.
        var tripStartsItself = false
        /// Над доком подсказка «Похоже, вы едете» с кнопкой старта: второй
        /// вход в «Ещё» не нужен.
        var drivingHint = false
    }

    struct Situation: Equatable, Sendable {
        /// Док на экране — покой; nil — поездка, выбор маршрута, точка на карте.
        var dock: Dock? = nil
        var hasRoute = false
        /// Ссылка прибытия уже живёт.
        var isSharingArrival = false
        /// Ссылку прибытия можно начать (маршрут и сервер).
        var canShareArrival = false
        /// «Еду домой» уместно (круг семьи, режим «когда еду домой»).
        var offersGoingHome = false
        /// Стоим (< 20 км/ч, TripScreenLayout.tripMenuShowsParkedItems) —
        /// третий ряд с экранами на минуту чтения (только вне покоя).
        var parked = false
        /// Строка «Куда едем?» панели поездки на экране (стоя, 09.12): вторая
        /// плитка — «Настройки», а не второй поиск.
        var searchOnScreen = false
        /// «Мои места» той же строки на экране: на её месте «Итоги».
        var placesOnScreen = false
        /// Поездки нет.
        var canStartTrip = false
        /// Близкие сейчас видят прибытие (FamilyShareService.liveNames).
        var familyWatching = false
    }

    /// Расстановка на момент открытия меню: третий ряд и строка «Куда
    /// едем?». Пока меню открыто, строка не переставляет плитки под пальцем;
    /// док и маршрут — живые, а третий ряд гаснет, если поехали быстрее
    /// `leave` (на ходу «Итоги» и «Настройки» не показываем).
    struct Opened: Equatable, Sendable {
        var parked: Bool
        /// Строка «Куда едем?» была на экране.
        var row: Bool
    }

    static func situation(_ live: Situation, opened: Opened?, speedKmh: Double,
                          leave: Double = AppConfig.speakSpeedThresholdKmh) -> Situation {
        guard let opened else { return live }
        var s = live
        s.parked = opened.parked && speedKmh < leave
        s.placesOnScreen = opened.row
        s.searchOnScreen = opened.row
        return s
    }

    /// Третий ряд с гистерезисом: появляется ниже `enter`, уходит от `leave`.
    /// Без него у 20 км/ч ряд мигал, и первые строки прыгали под пальцем
    /// (панель прижата низом к стопке).
    static func parked(speedKmh: Double, wasParked: Bool,
                       enter: Double = AppConfig.tripMenuParkedEnterKmh,
                       leave: Double = AppConfig.speakSpeedThresholdKmh) -> Bool {
        wasParked ? speedKmh < leave : speedKmh < enter
    }

    static func tiles(_ situation: Situation) -> [Tile] {
        if let dock = situation.dock { return idleTiles(situation, dock: dock) }
        let slots = Slot.allCases.filter { situation.parked || $0.rawValue < Slot.startTrip.rawValue }
            .filter { $0 != .startTrip || situation.canStartTrip }
        // «Настройки» и «Итоги» уже наверху — вторых в третьем ряду не нужно.
        return slots.filter { !(situation.searchOnScreen && $0 == .settings) }
            .filter { !(placesMoved(situation) && $0 == .stats) }
            .compactMap { tile($0, situation) }
    }

    /// Покой: только то, чего нет на экране (4.4) — поиск и «Итоги» в доке,
    /// Дом и Работа чипами дока.
    private static func idleTiles(_ s: Situation, dock: Dock) -> [Tile] {
        var tiles = [Tile(slot: .layers, action: .layers, enabled: true),
                     Tile(slot: .myPlaces, action: .myPlaces, enabled: true, note: .places),
                     Tile(slot: .addCamera, action: .addCamera, enabled: true)]
        if s.canStartTrip, !dock.startButton, !dock.drivingHint {
            tiles.append(Tile(slot: .startTrip, action: .startTrip, enabled: true,
                              note: dock.tripStartsItself ? .startsItself : nil))
        }
        tiles.append(Tile(slot: .settings, action: .settings, enabled: true))
        return tiles
    }

    /// «Мои места» на экране — её строку занимают «Итоги» (только стоя:
    /// «Итоги» на ходу не показываем).
    private static func placesMoved(_ s: Situation) -> Bool { s.placesOnScreen && s.parked }

    private static func tile(_ slot: Slot, _ s: Situation) -> Tile? {
        switch slot {
        case .layers:    return Tile(slot: slot, action: .layers, enabled: true)
        case .startTrip: return Tile(slot: slot, action: .startTrip, enabled: true)
        case .search:    return Tile(slot: slot, action: s.searchOnScreen ? .settings : .search, enabled: true)
        case .myPlaces:  return Tile(slot: slot, action: placesMoved(s) ? .stats : .myPlaces, enabled: true)
        // Без маршрута «По пути» и «Камеры на маршруте» не значат ничего:
        // заправки рядом — в поиске, камеры рядом — на карте (4.11, дубли 5, 7).
        case .along:     return s.hasRoute ? Tile(slot: slot, action: .alongRoute, enabled: true) : nil
        case .cameras:   return s.hasRoute ? Tile(slot: slot, action: .routeCameras, enabled: true) : nil
        case .share:
            // Видят близкие — их пауза важнее «Еду домой»: поездка им уже видна.
            let family: Action? = s.familyWatching ? .pauseFamily : s.offersGoingHome ? .goingHome : nil
            if family != nil, s.hasRoute || s.isSharingArrival {
                return Tile(slot: slot, action: .shareChoice(arrivalEnabled: s.canShareArrival || s.isSharingArrival,
                                                             sharing: s.isSharingArrival,
                                                             watching: s.familyWatching),
                            enabled: true)
            }
            if s.isSharingArrival { return Tile(slot: slot, action: .stopSharing, enabled: true) }
            if s.hasRoute {
                return Tile(slot: slot, action: .shareArrival, enabled: s.canShareArrival,
                            note: s.canShareArrival ? nil : .unavailable)
            }
            // Без маршрута прибытием делиться нечем (дубль 8) — строки нет.
            return family.map { Tile(slot: slot, action: $0, enabled: true) }
        case .stats:     return Tile(slot: slot, action: .stats, enabled: true)
        case .addCamera: return Tile(slot: slot, action: .addCamera, enabled: true)
        case .settings:  return Tile(slot: slot, action: .settings, enabled: true)
        }
    }
}
