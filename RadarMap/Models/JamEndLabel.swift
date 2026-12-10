//
//  JamEndLabel.swift
//  RadarMap
//
//  Подпись у пробки на линии маршрута (план 25.10, «Осталось»): сколько ещё
//  стоять. Линия маршрута красит пробку цветом, но длины не говорит.
//
//  Машина в пробке — у её конца «ещё 650 м». Пробка впереди (≤ 3 км) — у её
//  НАЧАЛА «пробка 800 м»: подпись стоит там, где начинается цвет на линии и
//  куда едет машина, и попадает в кадр поездки (сотни метров вперёд) задолго
//  до того, как в него попадёт конец пробки. Въехали — подпись переходит к
//  концу: начало в этот момент уже под значком «я».
//
//  Данные — куски линии маршрута (RouteTraffic.Piece): только живые, только
//  наша сторона дороги (совпадение по месту и направлению сделала линия).
//  «Медленно» и «пробка» подряд — одна пробка, разрыв до `jamLabelGapMeters`
//  её не делит. Одна подпись — ближайшая пробка. Гистерезис по длине, окну
//  и расстоянию: шум фикса и обновление пробок раз в 2 мин не мигают ей.
//
//  Только картинка: ни голос, ни оповещения, ни ETA отсюда не читают.
//  Чистая логика, покрыта JamEndLabelTests.
//

import Foundation

nonisolated enum JamEndLabel {

    enum Kind: Equatable, Sendable {
        /// Машина в пробке: «ещё N» у её конца.
        case inside
        /// Пробка впереди: «пробка N» у её начала.
        case ahead
    }

    /// Пробка на линии: места в метрах линии, уровень — тяжелейший внутри.
    struct Jam: Equatable, Sendable {
        var from: Double
        var to: Double
        var level: Int
        var length: Double { to - from }

        func overlaps(_ other: Jam) -> Bool { from < other.to && to > other.from }
    }

    struct Label: Equatable, Sendable {
        let kind: Kind
        /// Где стоит подпись на линии, м: конец пробки или её начало.
        let along: Double
        /// Показанное расстояние, м, уже округлённое (`rounded`).
        let meters: Int
        /// Цвет: 3 — пробка, 2 — медленно (как кусок линии под подписью).
        let level: Int
    }

    // MARK: - Пробки

    /// Живые куски линии, слитые в пробки: подряд и с разрывом не больше
    /// `gap` — одна пробка. По возрастанию места.
    static func jams(_ pieces: [RouteTraffic.Piece], gap: Double = AppConfig.jamLabelGapMeters) -> [Jam] {
        var out: [Jam] = []
        for piece in RouteTraffic.live(pieces).sorted(by: { $0.from < $1.from })
        where (2...3).contains(piece.level) && piece.to > piece.from {
            if var last = out.last, piece.from - last.to <= gap {
                last.to = max(last.to, piece.to)
                last.level = max(last.level, piece.level)
                out[out.count - 1] = last
            } else {
                out.append(Jam(from: piece.from, to: piece.to, level: piece.level))
            }
        }
        return out
    }

    // MARK: - Округление

    /// Шаг подписи: 50 м до километра, 0,1 км дальше.
    static func step(_ meters: Double) -> Double { meters < 1000 ? 50 : 100 }

    /// Округлённое до шага, не меньше одного шага.
    static func rounded(_ meters: Double) -> Int {
        guard meters.isFinite else { return 0 }
        let step = step(meters)
        return Int(max(step, (meters / step).rounded() * step))
    }

    /// Новое число — только когда сырое ушло от показанного дальше ¾ шага:
    /// шум у границы ступени (625 ↔ 630) не перекидывает «600» и «650».
    static func settled(raw: Double, shown: Int?) -> Int {
        let candidate = rounded(raw)
        guard let shown, candidate != shown else { return candidate }
        return abs(raw - Double(shown)) < step(raw) * AppConfig.jamLabelStepHysteresis ? shown : candidate
    }

    // MARK: - Выбор

    /// Подпись по пробкам и месту машины на линии; `previous` — показанная
    /// сейчас (её пробка держится мягче: гистерезис длины, окна и въезда).
    static func label(jams: [Jam], along: Double, previous: (label: Label, jam: Jam)?) -> (label: Label, jam: Jam)? {
        guard along.isFinite else { return nil }
        for jam in jams {
            let held = previous.map { $0.jam.overlaps(jam) } ?? false
            // Короткая — без подписи (пятно на перекрёстке); подпись — у
            // следующей длинной.
            guard jam.length >= (held ? AppConfig.jamLabelKeepMeters : AppConfig.jamLabelMinMeters) else { continue }
            let wasInside = held && previous?.label.kind == .inside
            let lead = AppConfig.jamLabelInsideLeadMeters
            let inside = along >= jam.from - (wasInside ? lead * 2 : lead)
            let remaining = jam.to - along
            if inside {
                // Позади (или почти позади) — следующая пробка.
                let floor = wasInside ? AppConfig.jamLabelInsideKeepMeters : AppConfig.jamLabelInsideMinMeters
                guard remaining >= floor else { continue }
                let shown = wasInside ? previous?.label.meters : nil
                return (Label(kind: .inside, along: jam.to, meters: settled(raw: remaining, shown: shown),
                              level: jam.level), jam)
            }
            let window = held ? AppConfig.jamLabelAheadKeepMeters : AppConfig.jamLabelAheadMeters
            guard jam.from - along <= window else { return nil }
            let shown = held && previous?.label.kind == .ahead ? previous?.label.meters : nil
            return (Label(kind: .ahead, along: jam.from, meters: settled(raw: jam.length, shown: shown),
                          level: jam.level), jam)
        }
        return nil
    }

    /// Гистерезис подписи между применениями модели (раз на фикс).
    struct Tracker: Sendable {
        private var shown: (label: Label, jam: Jam)?

        var label: Label? { shown?.label }

        /// - Parameters:
        ///   - pieces: куски пробок линии маршрута (места — метры линии);
        ///   - along: где машина на той же линии, м; nil — маршрута нет или
        ///     линия ещё не та (замена) — подписи нет.
        @discardableResult
        mutating func update(pieces: [RouteTraffic.Piece], along: Double?) -> Label? {
            guard let along else {
                shown = nil
                return nil
            }
            shown = JamEndLabel.label(jams: JamEndLabel.jams(pieces), along: along, previous: shown)
            return shown?.label
        }
    }

    // MARK: - Облик

    /// Цвета плашки числами (стиль движка — строки, проверка — PaletteTests).
    enum Look {
        /// Заливка — цвет куска линии маршрута под подписью в теме линии
        /// (RouteColors.trafficLine): пробка — гранат, медленно — охра.
        static func fill(level: Int, daylight: Bool) -> UInt32 {
            let pair = level >= 3 ? RouteColors.jam : RouteColors.slow
            return daylight ? pair.day : pair.night
        }

        static let lightInk: UInt32 = 0xFFFFFF
        static let darkInk: UInt32 = 0x16181C
        /// Кайма — белая, как у выноски манёвра: плашка того же цвета, что
        /// линия под ней, отделяется от неё краем.
        static let rim: UInt32 = 0xFFFFFF

        /// Текст — белый или графит, у кого контраст с заливкой выше.
        static func ink(on fill: UInt32) -> UInt32 {
            contrast(lightInk, fill) >= contrast(darkInk, fill) ? lightInk : darkInk
        }

        static func contrast(_ a: UInt32, _ b: UInt32) -> Double {
            let la = TrafficPalette.luminance(a), lb = TrafficPalette.luminance(b)
            return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
        }
    }
}
