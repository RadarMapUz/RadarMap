//
//  CarPlaySearchEntry.swift
//  RadarMap
//
//  Вход в поиск адреса в машине: что стоит в баре, что в сетке «Куда», что
//  отвечает касание на стоянке и на ходу.
//
//  Владелец 09.11: «поиска в карплейе нет, кнопки там нету». Лупы не было в
//  осмотре и на выборе маршрута, а плитка «Поиск» гасла, пока машина
//  ограничивает клавиатуру, и на светофоре выглядела отсутствующей. Правило:
//  лупа есть везде, где можно выбрать цель, а запрещённое на ходу действие
//  отвечает причиной и альтернативой, а не серой кнопкой.
//
//  Чистая логика без CarPlay; покрыто CarPlaySearchEntryTests.
//

import Foundation

nonisolated enum CarPlaySearchEntry {

    // MARK: - Бар

    struct Screen: Equatable, Sendable {
        var tripActive: Bool
        var routeActive: Bool
        var panning: Bool
        var previewing: Bool
        /// Меню маршрута в панели «…» — от этого подпись лупы.
        var routeMenuInPanel = false
    }

    /// «Отметить» в баре нет: она одна, кнопкой карты (CarPlayMapButtons).
    enum Bar: Hashable, Sendable {
        case trip(active: Bool)
        case sound
        /// Лупа — всегда «Куда»: в ключе бара нет полей, которые ничего не
        /// меняют на экране (лишняя переотправка кнопок теряет касание).
        case destinations
        case panDone
        case cancelPreview
    }

    struct BarLayout: Equatable, Sendable {
        var leading: [Bar]
        var trailing: [Bar]
    }

    /// Сколько кнопок показывает каждая сторона бара (CPBarButtonProviding.h).
    static let barSideLimit = 2

    static func bar(_ screen: Screen) -> BarLayout {
        let search = Bar.destinations
        if screen.panning { return BarLayout(leading: [search], trailing: [.panDone]) }
        if screen.previewing { return BarLayout(leading: [.cancelPreview], trailing: [search]) }
        return BarLayout(leading: [.trip(active: screen.tripActive), .sound], trailing: [search])
    }

    /// Подпись лупы и заголовок сетки — всегда «Куда» (каркас C6): одна
    /// кнопка с двумя именами («Куда» ↔ «Маршрут») заставляла читать её заново.
    /// Плитки маршрута в сетке стоят последними и имени не меняют.
    static func destinationsTitle(routeActive: Bool, routeMenuInPanel: Bool) -> String {
        String(localized: "Куда")
    }

    /// Открыть «Куда» из осмотра — сначала закрыть осмотр: шаблон поверх его
    /// анимации CarPlay мог бы отклонить.
    enum Open: Equatable, Sendable { case now, afterClosingPanning }

    static func open(panning: Bool) -> Open { panning ? .afterClosingPanning : .now }

    /// Экран едет — второе касание пропускаем; ответа системы может не быть,
    /// поэтому замок отпускает и время.
    static func pushAllowed(startedAt: Date?, now: Date, guardSeconds: TimeInterval) -> Bool {
        guard let startedAt else { return true }
        return now.timeIntervalSince(startedAt) >= guardSeconds
    }

    // MARK: - Сетка «Куда»

    enum Tile: Hashable, Sendable {
        case search, cancelRoute, overview, cameras
        case slot(Int), stop(Int), recent(Int)
    }

    /// Порядок неизменный (каркас C6): Дом, Работа, топливо по «Машине»,
    /// «Поиск», недавние — и плитки маршрута ПОСЛЕДНИМИ. До 08.12 с маршрутом
    /// на втором месте вставала «Отменить маршрут», Дом съезжал на пятое, и
    /// касание «по памяти» снимало маршрут на ходу (аудит C6, крит).
    /// Место под плитки маршрута берётся у недавних, а не у Дома и Работы.
    /// `routeMenuInPanel` — у плашки прибытия есть панель «…» с камерами
    /// впереди и «Весь маршрут»: вторых таких же плиток здесь нет, сетка —
    /// только цели. `stopEndsRoute` — маршрут снимает ■ в баре (идёт поездка),
    /// и «Завершить маршрут» в сетке была бы вторым таким же местом.
    static func grid(routeActive: Bool, routeMenuInPanel: Bool = false, stopEndsRoute: Bool = false,
                     slots: Int, stops: Int, recents: Int, limit: Int) -> [Tile] {
        let head = (0..<slots).map(Tile.slot) + (0..<stops).map(Tile.stop) + [Tile.search]
        let route: [Tile] = routeActive && !routeMenuInPanel
            ? [.overview, .cameras] + (stopEndsRoute ? [] : [.cancelRoute]) : []
        let room = max(0, limit - head.count - route.count)
        let tiles = head + (0..<min(recents, room)).map(Tile.recent) + route
        return Array(tiles.prefix(limit))
    }

    // MARK: - Касание

    enum SearchTap: Equatable, Sendable { case keyboard, alternatives }

    static func searchTap(keyboardLimited: Bool) -> SearchTap {
        keyboardLimited ? .alternatives : .keyboard
    }

    enum SlotTap: Equatable, Sendable { case route, assign, explain }

    /// Дом/Работа: задано — маршрут; нет — задаём поиском, а без клавиатуры
    /// говорим почему.
    static func slotTap(hasPlace: Bool, keyboardLimited: Bool) -> SlotTap {
        if hasPlace { return .route }
        return keyboardLimited ? .explain : .assign
    }

    enum Pick: Equatable, Sendable { case route, askStopOrReplace }

    /// Найденное место: при идущем маршруте спрашиваем «заехать или новая
    /// цель». На выборе вариантов цель ещё не утверждена — просто заменяем.
    static func pick(routeActive: Bool, previewing: Bool) -> Pick {
        routeActive && !previewing ? .askStopOrReplace : .route
    }

    // MARK: - На ходу

    enum MovingRow: Hashable, Sendable {
        case typeAddress, voice
        case category(Int)
    }

    /// Строки списка «Поиск на ходу» — того, чего нет в сетке «Куда», откуда
    /// сюда пришли: виды мест сверх плиток (аптека, банкомат, парковка, еда) и
    /// подсказка Siri. До 08.12 список повторял Дом, Работу и недавние из той
    /// же сетки, а виды мест машина срезала (показывает первые
    /// `maximumItemCount` строк). «Сказать адрес» — последней: касание только
    /// произносит фразу для Siri. «Ввести адрес» — первой, когда машина
    /// вернула клавиатуру, пока список открыт.
    static func movingRows(keyboardLimited: Bool, categories: Int, limit: Int) -> [MovingRow] {
        guard limit > 0 else { return [] }
        let rows: [MovingRow] = (keyboardLimited ? [] : [.typeAddress]) + (0..<categories).map(MovingRow.category)
        return Array(rows.prefix(limit - 1)) + [.voice]
    }

    /// Цвета плитки строки «Поиска на ходу» — по теме машины, а пока она
    /// неизвестна — по дню/ночи карты, как у остальных картинок машины:
    /// светлый тинт в тёмном списке читается пятном.
    static func movingTile(_ tone: IconTone, carIsDark: Bool?, isDaylight: Bool) -> (plate: UInt32, glyph: UInt32) {
        let dark = carIsDark ?? !isDaylight
        return dark ? (tone.fillPair.dark, tone.glyphPair.dark) : (tone.fillPair.light, tone.glyphPair.light)
    }

    /// Виды мест для «Поиска на ходу»: без тех, что уже стоят плитками сетки.
    static func movingCategories(gridStops: [Venue.Kind], extra: [Venue.Kind]) -> [Venue.Kind] {
        var seen = Set(gridStops)
        return extra.filter { seen.insert($0).inserted }
    }

    /// Ответить шаблону своими строками сразу, не дожидаясь Apple: свой
    /// ответ уверенный (точное совпадение, начало слова, старое имя) или
    /// связи нет. Иначе — подождать Apple: догадка по опечатке хуже паузы.
    /// Ответ Apple в любом случае ляжет в полный список по «Найти».
    static func replyBeforeApple(ownStrong: Bool, ownCount: Int, online: Bool) -> Bool {
        !online || (ownStrong && ownCount > 0)
    }

    // MARK: - Запрос и ответ

    /// Сколько строк можно отдать списку: своя норма и предел шаблона (он на
    /// ходу меньше и режет молча).
    static func listLimit(own: Int, maximumItemCount: Int) -> Int { min(own, maximumItemCount) }

    /// Что отправлять в поиск: без краёв и не длиннее предела.
    static func normalized(_ text: String, maxLength: Int) -> String {
        String(text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(maxLength))
    }

    static func isSearchable(_ query: String) -> Bool { query.count >= 2 }

    /// Свои адреса выше, Apple — вторым, но своих не столько, чтобы Apple не
    /// осталось места: он знает то, чего нет в своей книге. Одно место дважды
    /// не показываем, остаётся своё.
    static func merged<Place>(own: [Place], apple: [Place], limit: Int, appleSlots: Int,
                              isSame: (Place, Place) -> Bool) -> [Place] {
        guard limit > 0 else { return [] }
        let others = apple.filter { candidate in !own.contains { isSame($0, candidate) } }
        let reserved = min(others.count, appleSlots, limit)
        let ownShown = own.prefix(max(limit - reserved, 0))
        return Array(ownShown) + others.prefix(limit - ownShown.count)
    }

    enum Empty: Equatable, Sendable { case retry, offline }

    static func empty(online: Bool) -> Empty { online ? .retry : .offline }

    enum ListRequest: Equatable, Sendable { case now, whenReady }

    /// «Найти», пока запрос ещё идёт: ждать ответа, иначе «ничего не нашлось»
    /// про ещё не законченный поиск.
    static func listRequest(searching: Bool) -> ListRequest { searching ? .whenReady : .now }
}

/// Ответ шаблону поиска: CarPlay требует ответить на каждый запрос ровно один раз.
nonisolated final class CarPlaySearchReply<Item> {
    private var send: (([Item]) -> Void)?

    init(_ send: @escaping ([Item]) -> Void) { self.send = send }

    func callAsFunction(_ items: [Item]) {
        send?(items)
        send = nil
    }
}
