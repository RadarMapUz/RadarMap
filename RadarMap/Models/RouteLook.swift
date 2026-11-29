//
//  RouteLook.swift
//  RadarMap
//
//  Линия маршрута или лента «Вождения 3D» на карте телефона (план 29.11,
//  этап 2.3). Правило: пока маршрут активен, в каждом кадре есть линия или
//  лента. До 29.11 линия гасла в тот же вызов, где ленте только писали
//  источник, а тайлы ленты строятся на воркерах — кадры без маршрута; у конца
//  прощупанного лента мигала без гистерезиса; на перестроении лента
//  очищалась раньше, чем возвращалась линия.
//
//  Три вида: линия; «подъём» — лента записана и видна, линия ещё горит, пока
//  движок не подтвердит, что ленту рисует (без подтверждения — обе, сколько
//  угодно: лишняя линия поверх ленты лучше пустоты); лента — линия с 15-го
//  погашена. Возврат к ленте — дальше `showBack` от её конца, уход — на
//  `hide`, и не раньше `dwell` в виде; ленты в источнике нет — линия сразу.
//  Время приходит параметром.
//
//  Только картинка: оповещения и прогресс маршрута этого не читают.
//  Чистая логика; RouteLookTests.
//

import Foundation

nonisolated struct RouteLook: Equatable, Sendable {

    enum State: Equatable, Sendable {
        /// Только линия маршрута.
        case line
        /// Лента записана и видна, линия ещё не погашена.
        case rising
        /// Лента; линия маршрута с 15-го зума погашена.
        case ribbon

        /// Слои ленты видны.
        var ribbonVisible: Bool { self != .line }
        /// Линия маршрута погашена.
        var lineFaded: Bool { self == .ribbon }
    }

    struct Input: Equatable, Sendable {
        /// Лента готова и лежит в источнике этой карты.
        var written: Bool
        /// Машина на маршруте, м.
        var car: Double
        /// Конец прощупанного участка ленты, м.
        var verifiedEnd: Double
        /// Движок уже рисует записанную ленту.
        var drawn: Bool = false
        var now: TimeInterval
    }

    private(set) var state: State = .line
    private(set) var since: TimeInterval = -.infinity

    /// Новый стиль: источники пусты — линия, и лента вправе вернуться сразу
    /// (через «подъём», без провала).
    mutating func reset() {
        state = .line
        since = -.infinity
    }

    @discardableResult
    mutating func step(_ input: Input) -> State {
        let next = Self.next(state, since: since, input)
        if next != state {
            state = next
            since = input.now
        }
        return state
    }

    static func next(_ state: State, since: TimeInterval, _ input: Input,
                     showBack: Double = AppConfig.routeLookShowBackMeters,
                     hide: Double = AppConfig.drive3DTailOverlapMeters,
                     dwell: TimeInterval = AppConfig.routeLookMinDwellSeconds) -> State {
        // Ленты нет (сменился маршрут, не готова, не записана) — линия без
        // ожидания: иначе на карте не было бы ничего.
        guard input.written else { return .line }
        let held = input.now - since
        let keeps = Drive3D.showsRibbon(ready: true, car: input.car, verifiedEnd: input.verifiedEnd, overlap: hide)
        switch state {
        case .line:
            let returns = Drive3D.showsRibbon(ready: true, car: input.car, verifiedEnd: input.verifiedEnd,
                                              overlap: max(hide, showBack))
            return returns && held >= dwell ? .rising : .line
        case .rising:
            // Линия ещё горит: уйти к ней можно без провала. Гаснет она только
            // по подтверждению движка — не по времени.
            guard keeps else { return .line }
            return input.drawn ? .ribbon : .rising
        case .ribbon:
            // За концом ленты хвост лёг бы позади машины — линия без ожидания.
            if input.car >= input.verifiedEnd { return .line }
            return !keeps && held >= dwell ? .line : .ribbon
        }
    }
}
