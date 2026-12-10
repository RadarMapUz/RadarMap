//
//  TripMenuSlots.swift
//  RadarMap
//
//  Меню «…» — строки с постоянными местами (этап 45, вариант A дизайнера,
//  выбор владельца 05.11; с каркаса 13 — строки 44, а не сетка плиток).
//
//  До 45 это был системный `Menu` до четырнадцати строк, пять из них
//  условные: пункт то был, то нет, и строки ниже съезжали — рука искала
//  «Поделиться» там, где минуту назад стояло «Рядом». Здесь у каждой плитки
//  своё место навсегда: неприменимая бледнеет, а не исчезает, и что она
//  делает, зависит от того, есть ли маршрут. На стоянке снизу добавляются
//  ещё три строки — первые шесть не двигаются.
//
//  Чистая логика — TripMenuSlotsTests.
//

import Foundation

nonisolated enum TripMenuSlots {

    /// Место плитки — по порядку на экране, слева направо, сверху вниз.
    enum Slot: Int, CaseIterable, Sendable {
        // На ходу — шесть строк, «Слои» первой (каркас 13): круг «Слои» из
        // колонки ушёл сюда, в колонке остались «…», ориентация и звук.
        case layers, search, myPlaces, along, cameras, share
        // Стоя — ещё: запасной старт поездки (только без поездки) и экраны на
        // минуту чтения.
        case startTrip, stats, addCamera, settings
    }

    /// Что делает плитка сейчас.
    enum Action: Equatable, Sendable {
        /// Лист «Слои».
        case layers
        /// Запасной ручной старт: автостарт мог не сработать, а без поездки
        /// нет оповещений в фоне.
        case startTrip
        case search
        case myPlaces
        /// Заправки, гостиницы, кафе впереди по маршруту.
        case alongRoute
        /// Без маршрута — свой вид топлива рядом (поиск по плитке).
        case nearbyStops
        /// Камеры на маршруте.
        case routeCameras
        /// Без маршрута — ближайшие камеры (бывшее «Рядом»).
        case nearbyCameras
        case shareArrival
        case stopSharing
        /// И маршрут (прибытие), и «Еду домой» уместны — короткий выбор из
        /// двух прямо в панели: ни один пункт прежнего меню не теряется.
        /// `watching` — близкие уже видят: вторая строка — их пауза.
        case shareChoice(arrivalEnabled: Bool, sharing: Bool, watching: Bool = false)
        /// Назад из выбора «Поделиться» к плиткам (только внутри панели).
        case back
        /// Без маршрута — «Еду домой» близким (22.1).
        case goingHome
        /// Близкие видят прибытие — пауза на эту поездку (10.12: с панели
        /// поездки капсула «Видят: …» ушла, на панели остался значок-глаз).
        case pauseFamily
        case stats
        case addCamera
        case settings
    }

    struct Tile: Equatable, Identifiable, Sendable {
        let slot: Slot
        let action: Action
        /// Неприменимая плитка бледнеет, но стоит на своём месте.
        let enabled: Bool
        /// Почему бледная — подписью под строкой: без неё бледность читается
        /// как «не работает».
        var hint: Hint? = nil
        var id: Slot { slot }
    }

    enum Hint: Equatable, Sendable {
        /// Ссылка прибытия — только с маршрутом.
        case needsRoute
        /// Маршрут есть, но ссылки сейчас нет (выключены пультом).
        case unavailable
    }

    struct Situation: Equatable, Sendable {
        var hasRoute = false
        /// Ссылка прибытия уже живёт.
        var isSharingArrival = false
        /// Ссылку прибытия можно начать (маршрут и сервер).
        var canShareArrival = false
        /// «Еду домой» уместно (круг семьи, режим «когда еду домой»).
        var offersGoingHome = false
        /// Стоим (< 20 км/ч, TripScreenLayout.tripMenuShowsParkedItems) —
        /// третий ряд с экранами на минуту чтения.
        var parked = false
        /// Поле «Куда едем?» уже на экране (док в простое или строка панели
        /// поездки на стоянке, 09.12): вторая плитка —
        /// «Настройки», а не второй поиск.
        var searchOnScreen = false
        /// «Мои места» уже на экране (строка панели поездки на стоянке):
        /// на её месте «Итоги», а не второй вход в те же места.
        var placesOnScreen = false
        /// Поездки нет — строка «Начать поездку» (в любом режиме старта).
        var canStartTrip = false
        /// Близкие сейчас видят прибытие (FamilyShareService.liveNames).
        var familyWatching = false
    }

    /// Расстановка плиток на момент открытия меню: третий ряд и строка
    /// «Куда едем?». Пока меню открыто, строка не переставляет плитки под
    /// пальцем; док и маршрут — живые, а третий ряд гаснет, если поехали
    /// быстрее `leave` (на ходу «Итоги» и «Настройки» не показываем).
    struct Opened: Equatable, Sendable {
        var parked: Bool
        /// Строка «Куда едем?» была на экране.
        var row: Bool
    }

    /// `dockSearch` — поле поиска дока на экране сейчас (не от строки).
    static func situation(_ live: Situation, dockSearch: Bool, opened: Opened?, speedKmh: Double,
                          leave: Double = AppConfig.speakSpeedThresholdKmh) -> Situation {
        guard let opened else { return live }
        var s = live
        s.parked = opened.parked && speedKmh < leave
        s.placesOnScreen = opened.row
        s.searchOnScreen = dockSearch || opened.row
        return s
    }

    /// Третий ряд с гистерезисом: появляется ниже `enter`, уходит от `leave`.
    /// Без него у 20 км/ч ряд мигал, и первые два ряда прыгали под пальцем
    /// (панель прижата низом к стопке).
    static func parked(speedKmh: Double, wasParked: Bool,
                       enter: Double = AppConfig.tripMenuParkedEnterKmh,
                       leave: Double = AppConfig.speakSpeedThresholdKmh) -> Bool {
        wasParked ? speedKmh < leave : speedKmh < enter
    }

    static func tiles(_ situation: Situation) -> [Tile] {
        let slots = Slot.allCases.filter { situation.parked || $0.rawValue < Slot.startTrip.rawValue }
            .filter { $0 != .startTrip || situation.canStartTrip }
        // «Настройки» и «Итоги» уже наверху — вторых в третьем ряду не нужно.
        return slots.filter { !(situation.searchOnScreen && $0 == .settings) }
            .filter { !(placesMoved(situation) && $0 == .stats) }
            .map { tile($0, situation) }
    }

    /// «Мои места» на экране — её строку занимают «Итоги» (только стоя:
    /// «Итоги» на ходу не показываем).
    private static func placesMoved(_ s: Situation) -> Bool { s.placesOnScreen && s.parked }

    private static func tile(_ slot: Slot, _ s: Situation) -> Tile {
        switch slot {
        case .layers:    return Tile(slot: slot, action: .layers, enabled: true)
        case .startTrip: return Tile(slot: slot, action: .startTrip, enabled: true)
        case .search:    return Tile(slot: slot, action: s.searchOnScreen ? .settings : .search, enabled: true)
        case .myPlaces:  return Tile(slot: slot, action: placesMoved(s) ? .stats : .myPlaces, enabled: true)
        case .along:     return Tile(slot: slot, action: s.hasRoute ? .alongRoute : .nearbyStops, enabled: true)
        case .cameras:   return Tile(slot: slot, action: s.hasRoute ? .routeCameras : .nearbyCameras, enabled: true)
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
                            hint: s.canShareArrival ? nil : .unavailable)
            }
            if let family { return Tile(slot: slot, action: family, enabled: true) }
            return Tile(slot: slot, action: .shareArrival, enabled: false, hint: .needsRoute)
        case .stats:     return Tile(slot: slot, action: .stats, enabled: true)
        case .addCamera: return Tile(slot: slot, action: .addCamera, enabled: true)
        case .settings:  return Tile(slot: slot, action: .settings, enabled: true)
        }
    }
}
