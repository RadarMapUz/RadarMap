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
    }

    /// «Отметить» в баре нет: она одна, кнопкой карты (CarPlayMapButtons).
    enum Bar: Hashable, Sendable {
        case trip(active: Bool)
        case sound
        /// Лупа — «Куда».
        case destinations(routeActive: Bool)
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
        let search = Bar.destinations(routeActive: screen.routeActive)
        if screen.panning { return BarLayout(leading: [search], trailing: [.panDone]) }
        if screen.previewing { return BarLayout(leading: [.cancelPreview], trailing: [search]) }
        return BarLayout(leading: [.trip(active: screen.tripActive), .sound], trailing: [search])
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

    /// «Поиск» — всегда первая: одно место в любом состоянии находится вслепую.
    /// `routeMenuInPanel` — у плашки прибытия есть панель «…» с камерами
    /// впереди и «Завершить маршрут»: вторых таких же плиток здесь нет.
    static func grid(routeActive: Bool, routeMenuInPanel: Bool = false,
                     slots: Int, stops: Int, recents: Int, limit: Int) -> [Tile] {
        var tiles: [Tile] = [.search]
        if routeActive { tiles += routeMenuInPanel ? [.overview] : [.cancelRoute, .overview, .cameras] }
        tiles += (0..<slots).map(Tile.slot) + (0..<stops).map(Tile.stop) + (0..<recents).map(Tile.recent)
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
        case slot(Int), recent(Int), category(Int)
    }

    /// Строки списка «Поиск на ходу». Машина показывает первые
    /// `maximumItemCount` строк и молча режет остальное, поэтому сверху — то,
    /// что едет одним касанием: Дом/Работа, недавние (не больше
    /// `recentsMax` — до 08.12 восемь недавних выталкивали все виды, кроме
    /// первого), виды мест. «Сказать адрес» — последней: касание только
    /// произносит подсказку для Siri. «Ввести адрес» — первой, когда машина
    /// вернула клавиатуру, пока список открыт.
    static func movingRows(keyboardLimited: Bool, slots: Int, recents: Int,
                           categories: Int, limit: Int,
                           recentsMax: Int = AppConfig.carPlayMovingRecentsMax) -> [MovingRow] {
        var rows: [MovingRow] = keyboardLimited ? [] : [.typeAddress]
        rows += (0..<slots).map(MovingRow.slot)
            + (0..<min(recents, max(0, recentsMax))).map(MovingRow.recent)
            + (0..<categories).map(MovingRow.category)
        let cut = Array(rows.prefix(max(0, limit - 1)))
        return limit > 0 ? cut + [.voice] : []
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
