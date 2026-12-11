//
//  MapCardQueue.swift
//  RadarMap
//
//  Одна справочная карточка над картой в покое (11.12) — общая очередь для
//  верхней плашки (MapTopQueue) и нижних карточек вне вопросов: «Новые камеры
//  на ваших дорогах», «Машина · 350 м» и «Карта без интернета».
//
//  До 11.12 каждая очередь держала по одной карточке, но очереди не знали друг
//  о друге: над картой стояли пилюля камеры, погода сверху, «Карта без
//  интернета» снизу и док — четыре слоя, больше половины экрана. Теперь
//  справка одна, остальные ждут и встают по старшинству, когда текущую
//  закроют.
//
//  Порядок:
//    1. сломано главное (обновление, доступ, база камер) — всегда на экране;
//    2. ответ внизу — вопрос, своё касание, итог поездки, прибытие, «похоже,
//       вы едете»: справка ждёт целиком, ответ — не справка;
//    3. остальная верхняя очередь (сеть, сервер, погода, перегрев…);
//    4. новые камеры; 5. машина; 6. карта без интернета;
//    7. разовая подсказка — последней: она про жест, не про состояние.
//  Пока открыто меню на карте («Звук и сигнал», «Ещё»), нижняя справка не
//  выглядывает из-под него. В поездке очередь не вмешивается: верх — прибор и
//  манёвр, а нижней справки там нет.
//
//  Чистая логика — MapCardQueueTests.
//

import Foundation

nonisolated enum MapCardQueue {

    /// Справочная карточка в покое — по убыванию важности.
    enum Card: Int, Comparable, CaseIterable, Sendable {
        /// Верхняя плашка, кроме подсказки.
        case top
        case newCameras
        case parkedCar
        case offlineOffer
        /// Разовая подсказка сверху (MapTopQueue.Item.hint).
        case hint

        static func < (a: Card, b: Card) -> Bool { a.rawValue < b.rawValue }
    }

    /// Верхние плашки «сломано главное»: стоят при любом нижнем ответе.
    static let critical: Set<MapTopQueue.Item> = [.update, .access, .camerasFailed]

    /// Кто хочет на экран — независимо от того, видно ли его сейчас.
    struct Wants: Equatable, Sendable {
        /// Что выбрала верхняя очередь; nil — сверху нечего сказать.
        var top: MapTopQueue.Item?
        var newCameras = false
        var parkedCar = false
        var offlineOffer = false
        /// Карта качается или не скачалась — ответ на действие человека, а не
        /// справка: ждать очереди за плашкой «Всегда» он не должен.
        var offlineBusy = false
        /// Внизу ответ: вопрос, своё касание, итог поездки, прибытие,
        /// «Похоже, вы едете».
        var answer = false
        /// Открыто меню на карте.
        var menuOpen = false
        var inTrip = false
    }

    struct Visible: Equatable, Sendable {
        var top = false
        var newCameras = false
        var parkedCar = false
        var offlineOffer = false
    }

    static func visible(_ wants: Wants) -> Visible {
        // В поездке — как было: верх решает MapTopQueue, справки внизу нет.
        if wants.inTrip {
            return Visible(top: wants.top != nil, newCameras: wants.newCameras,
                           parkedCar: wants.parkedCar, offlineOffer: wants.offlineOffer)
        }
        if let top = wants.top, critical.contains(top) { return Visible(top: true) }
        if wants.answer { return Visible() }
        if wants.offlineOffer && wants.offlineBusy { return Visible(offlineOffer: !wants.menuOpen) }
        var wanted: [Card] = []
        if let top = wants.top { wanted.append(top == .hint ? .hint : .top) }
        if wants.newCameras { wanted.append(.newCameras) }
        if wants.parkedCar { wanted.append(.parkedCar) }
        if wants.offlineOffer { wanted.append(.offlineOffer) }
        var visible = Visible()
        switch wanted.min() {
        case .top?, .hint?:     visible.top = true
        case .newCameras?:      visible.newCameras = !wants.menuOpen
        case .parkedCar?:       visible.parkedCar = !wants.menuOpen
        case .offlineOffer?:    visible.offlineOffer = !wants.menuOpen
        case nil:               break
        }
        return visible
    }
}
