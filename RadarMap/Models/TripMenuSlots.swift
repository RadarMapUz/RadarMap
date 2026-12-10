//
//  TripMenuSlots.swift
//  RadarMap
//
//  Меню «…» — строки «Ещё» (docs/design_language.md, 4.4).
//
//  В покое (док на экране) — только то, чего на экране нет: Слои, Мои места,
//  Добавить камеру, «Начать поездку» (если её нет ни в доке, ни в подсказке
//  «Похоже, вы едете»), Звук и сигнал и Настройки. В поездке — По пути,
//  Поделиться прибытием, Весь маршрут, Звук и сигнал, Настройки (стоя) и
//  Я пассажир (на ходу — двумя касаниями).
//  Строка не меняет смысл по ситуации: неприменимое скрывается, а не
//  бледнеет и не подменяется другим пунктом.
//
//  Чистая логика — TripMenuSlotsTests.
//

import Foundation

nonisolated enum TripMenuSlots {

    /// Место строки — её id (порядок на экране задают наборы ниже).
    enum Slot: Int, CaseIterable, Sendable {
        case layers, along, share, overview, sound, settings, passenger
        case myPlaces, addCamera, startTrip
    }

    /// Что делает строка.
    enum Action: Equatable, Sendable {
        /// Лист «Слои».
        case layers
        /// Ручной старт: автостарт мог не сработать, а без поездки нет
        /// оповещений в фоне.
        case startTrip
        case myPlaces
        /// Заправки, гостиницы, кафе впереди по маршруту.
        case alongRoute
        /// Весь маршрут целиком на карте.
        case routeOverview
        /// «Звук и сигнал» — быстрые тумблеры (дубль 11: единственный вход).
        case soundToggles
        /// «Я пассажир» — поездка кончается без записи.
        case passenger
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
        /// Двумя касаниями, как «Стоп»: первое спрашивает (PassengerTap).
        var twoStep = false
        var id: Slot { slot }
    }

    enum Note: Equatable, Sendable {
        /// «Дом, работа, избранное» у «Мои места».
        case places
        /// «Обычно начинается сама» у запасного старта (автостарт, «умный»).
        case startsItself
        /// Маршрут есть, но ссылки прибытия сейчас нет.
        case unavailable
        /// «Поездка не сохранится» у «Я пассажир».
        case notSaved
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
        /// Поездка идёт: набор поездки. Без поездки и без дока — выбор
        /// маршрута или точка на карте.
        var isTripActive = true
        var hasRoute = false
        /// Ссылка прибытия уже живёт.
        var isSharingArrival = false
        /// Ссылку прибытия можно начать (маршрут и сервер).
        var canShareArrival = false
        /// «Еду домой» уместно (круг семьи, режим «когда еду домой»).
        var offersGoingHome = false
        /// Стоим (< 20 км/ч, TripScreenLayout.tripMenuShowsParkedItems):
        /// «Настройки» в поездке — только стоя.
        var parked = false
        /// Поездки нет.
        var canStartTrip = false
        /// Близкие сейчас видят прибытие (FamilyShareService.liveNames).
        var familyWatching = false
    }

    /// «Стоим ли» на момент открытия меню. Пока меню открыто, строки не
    /// переставляются под пальцем; «Настройки» гаснут, только если поехали
    /// быстрее `leave` (на ходу их не показываем).
    struct Opened: Equatable, Sendable {
        var parked: Bool
    }

    static func situation(_ live: Situation, opened: Opened?, speedKmh: Double,
                          leave: Double = AppConfig.speakSpeedThresholdKmh) -> Situation {
        guard let opened else { return live }
        var s = live
        s.parked = opened.parked && speedKmh < leave
        return s
    }

    /// «Стоим» с гистерезисом: появляется ниже `enter`, уходит от `leave`.
    /// Без него у 20 км/ч «Настройки» мигали бы под пальцем.
    static func parked(speedKmh: Double, wasParked: Bool,
                       enter: Double = AppConfig.tripMenuParkedEnterKmh,
                       leave: Double = AppConfig.speakSpeedThresholdKmh) -> Bool {
        wasParked ? speedKmh < leave : speedKmh < enter
    }

    static func tiles(_ situation: Situation) -> [Tile] {
        if let dock = situation.dock { return idleTiles(situation, dock: dock) }
        if !situation.isTripActive { return choosingTiles(situation) }
        return tripTiles(situation)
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
        // Вне поездки тумблеры звука иначе только через Настройки.
        tiles.append(Tile(slot: .sound, action: .soundToggles, enabled: true))
        tiles.append(Tile(slot: .settings, action: .settings, enabled: true))
        return tiles
    }

    /// Без поездки и без дока — выбор маршрута (у панели свой «Поехали»)
    /// или точка на карте: набор покоя и строки маршрута.
    private static func choosingTiles(_ s: Situation) -> [Tile] {
        var tiles = [Tile(slot: .layers, action: .layers, enabled: true)]
        if s.hasRoute { tiles.append(Tile(slot: .along, action: .alongRoute, enabled: true)) }
        if let share = shareTile(s) { tiles.append(share) }
        tiles.append(Tile(slot: .myPlaces, action: .myPlaces, enabled: true, note: .places))
        tiles.append(Tile(slot: .addCamera, action: .addCamera, enabled: true))
        if s.canStartTrip, !s.hasRoute { tiles.append(Tile(slot: .startTrip, action: .startTrip, enabled: true)) }
        tiles.append(Tile(slot: .sound, action: .soundToggles, enabled: true))
        tiles.append(Tile(slot: .settings, action: .settings, enabled: true))
        return tiles
    }

    /// Поездка (4.4): По пути, Поделиться прибытием, Весь маршрут, Звук и
    /// сигнал, Настройки (стоя), Я пассажир — всегда последней. Это
    /// единственный вход для пассажира в едущей машине, но он глушит
    /// оповещения и обрывает запись: на ходу — двумя касаниями, как «Стоп»
    /// (PassengerTap), чтобы промах мимо «Звук и сигнал» не стоил молчания у камер.
    private static func tripTiles(_ s: Situation) -> [Tile] {
        var tiles: [Tile] = []
        // Без маршрута «По пути» и «Весь маршрут» не значат ничего:
        // заправки рядом — в поиске, камеры рядом — на карте (4.11, дубли 5, 7).
        if s.hasRoute { tiles.append(Tile(slot: .along, action: .alongRoute, enabled: true)) }
        if let share = shareTile(s) { tiles.append(share) }
        if s.hasRoute { tiles.append(Tile(slot: .overview, action: .routeOverview, enabled: true)) }
        tiles.append(Tile(slot: .sound, action: .soundToggles, enabled: true))
        if s.parked { tiles.append(Tile(slot: .settings, action: .settings, enabled: true)) }
        tiles.append(Tile(slot: .passenger, action: .passenger, enabled: true, note: .notSaved,
                          twoStep: !s.parked))
        return tiles
    }

    private static func shareTile(_ s: Situation) -> Tile? {
        // Видят близкие — их пауза важнее «Еду домой»: поездка им уже видна.
        let family: Action? = s.familyWatching ? .pauseFamily : s.offersGoingHome ? .goingHome : nil
        if family != nil, s.hasRoute || s.isSharingArrival {
            return Tile(slot: .share, action: .shareChoice(arrivalEnabled: s.canShareArrival || s.isSharingArrival,
                                                           sharing: s.isSharingArrival,
                                                           watching: s.familyWatching),
                        enabled: true)
        }
        if s.isSharingArrival { return Tile(slot: .share, action: .stopSharing, enabled: true) }
        if s.hasRoute {
            return Tile(slot: .share, action: .shareArrival, enabled: s.canShareArrival,
                        note: s.canShareArrival ? nil : .unavailable)
        }
        // Без маршрута прибытием делиться нечем (дубль 8) — строки нет.
        return family.map { Tile(slot: .share, action: $0, enabled: true) }
    }
}

/// «Я пассажир» на ходу — двумя касаниями, как «Стоп»: первое касание
/// спрашивает «Точно? Оповещения выключатся, поездка не сохранится», второе в
/// течение `window` — выполняет. Опоздал — снова вопрос. Стоя — сразу.
/// Чистая логика — TripMenuSlotsTests.
nonisolated enum PassengerTap: Equatable, Sendable {
    /// Спросить подтверждение.
    case arm
    /// Выполнить (markPassenger).
    case confirm

    static func decide(twoStep: Bool, armedAt: Date?, now: Date,
                       window: TimeInterval = AppConfig.passengerConfirmSeconds) -> PassengerTap {
        guard twoStep else { return .confirm }
        if let armedAt, now >= armedAt, now.timeIntervalSince(armedAt) <= window { return .confirm }
        return .arm
    }
}
