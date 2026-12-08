//
//  CarPlayMoments.swift
//  RadarMap
//
//  Что доступно водителю в каждом состоянии экрана машины и за сколько
//  касаний (план 03.12, 9.2; владелец 08.12: «каждый момент тестируй —
//  удобно ли при езде, всё ли интуитивно»).
//
//  Таблица не пишется руками: она собрана из тех же чистых раскладок, что
//  рисуют экран, — бар (`CarPlaySearchEntry.bar`), кнопки карты
//  (`CarPlayMapButtons.layout`), сетка «Куда» (`CarPlaySearchEntry.grid`) и
//  панель «…» плашки прибытия. Поэтому отстать от экрана она не может, а
//  CarPlayMomentsTests держат три правила: одно действие — одно место, нет
//  тупиков, частое — не дальше двух касаний.
//

import Foundation

enum CarPlayMoments {

    struct State: Hashable, Sendable {
        var tripActive = false
        var routeActive = false
        /// Карта едет за машиной.
        var following = true
        /// Осмотр карты (панорамирование).
        var panning = false
        /// Выбор варианта маршрута.
        var previewing = false
        /// Машина даёт панель «…» у плашки прибытия (iOS 27).
        var panel = false

        /// Ведение: только в нём есть сессия, а с ней и панель «…».
        var hasPanel: Bool { panel && tripActive && routeActive && !panning && !previewing }
    }

    enum Action: Hashable, Sendable {
        /// «Отметить» треногу, пост, ДТП.
        case report
        /// Начать или завершить поездку.
        case tripToggle
        case sound
        /// Задать цель: поиск, Дом, Работа, АЗС, недавние.
        case destination
        /// Снять маршрут, поездка и оповещения остаются.
        case endRoute
        case camerasAhead
        case overview
        case zoomIn
        case zoomOut
        /// Войти в осмотр карты.
        case pan
        case recenter
        /// «Готово» — выйти из осмотра.
        case leavePanning
        case cancelPreview
    }

    /// Где стоит действие: на карте сразу (бар, кнопки карты) или во втором
    /// экране (сетка «Куда», панель «…»).
    enum Place: Hashable, Sendable { case bar, map, grid, panel }

    struct Entry: Hashable, Sendable {
        let action: Action
        let place: Place
        /// Касаний от карты до действия.
        let taps: Int
    }

    /// Всё, что водитель может сделать из этого состояния.
    static func entries(_ state: State) -> Set<Entry> {
        var entries = Set<Entry>()
        let bar = CarPlaySearchEntry.bar(.init(tripActive: state.tripActive, routeActive: state.routeActive,
                                               panning: state.panning, previewing: state.previewing))
        var opensGrid = false
        for button in bar.leading + bar.trailing {
            switch button {
            case .trip(let active):
                let stop = active ? CarPlayTripToggle.stop(routeActive: state.routeActive) : nil
                entries.insert(Entry(action: stop == .endRoute ? .endRoute : .tripToggle, place: .bar, taps: 1))
            case .sound: entries.insert(Entry(action: .sound, place: .bar, taps: 1))
            case .destinations: opensGrid = true
            case .panDone: entries.insert(Entry(action: .leavePanning, place: .bar, taps: 1))
            case .cancelPreview: entries.insert(Entry(action: .cancelPreview, place: .bar, taps: 1))
            }
        }
        for button in CarPlayMapButtons.layout(following: state.following, panning: state.panning,
                                               previewing: state.previewing) {
            let action: Action
            switch button {
            case .report: action = .report
            case .zoomIn: action = .zoomIn
            case .zoomOut: action = .zoomOut
            case .pan: action = .pan
            case .recenter: action = .recenter
            }
            entries.insert(Entry(action: action, place: .map, taps: 1))
        }
        // Осмотр прячет ■: «Готово» возвращает бар, и маршрут снимает ■
        // (и лупа из осмотра открывает сетку, только закрыв его).
        if state.panning, state.tripActive, state.routeActive {
            entries.insert(Entry(action: .endRoute, place: .bar, taps: 2))
        }
        if opensGrid {
            let tiles = CarPlaySearchEntry.grid(routeActive: state.routeActive, routeMenuInPanel: state.hasPanel,
                                                stopEndsRoute: state.tripActive, slots: PlaceSlot.allCases.count, stops: 1, recents: 1,
                                                limit: AppConfig.carPlayGridLimit)
            for tile in tiles {
                let action: Action
                switch tile {
                case .search, .slot, .stop, .recent: action = .destination
                case .cancelRoute: action = .endRoute
                case .overview: action = .overview
                case .cameras: action = .camerasAhead
                }
                entries.insert(Entry(action: action, place: .grid, taps: 2))
            }
        }
        if state.hasPanel {
            // «…» открывает список камер сразу; «Весь маршрут» — кнопкой в нём.
            // Маршрут снимает ■ в баре.
            entries.insert(Entry(action: .camerasAhead, place: .panel, taps: 1))
            entries.insert(Entry(action: .overview, place: .panel, taps: 2))
        }
        return entries
    }

    /// За сколько касаний от карты доступно действие; nil — в этом состоянии его нет.
    static func taps(_ action: Action, in state: State) -> Int? {
        entries(state).filter { $0.action == action }.map(\.taps).min()
    }

    /// Действия, которые стоят больше чем в одном месте.
    static func duplicates(_ state: State) -> Set<Action> {
        let places = Dictionary(grouping: entries(state), by: \.action)
        return Set(places.filter { $0.value.count > 1 }.keys)
    }
}
