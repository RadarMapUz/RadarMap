//
//  CameraActivityAttributes.swift
//  RadarMap
//
//  Контракт Live Activity — компилируется и в приложение, и в widget-extension.
//

import Foundation
#if canImport(ActivityKit)
import ActivityKit

// nonisolated: приложение собрано с MainActor по умолчанию, а ActivityKit
// кодирует состояние вне главного потока (`@concurrent` в LiveActivityService) —
// изолированное соответствие в Swift 6 стало бы ошибкой.
nonisolated struct CameraActivityAttributes: ActivityAttributes {
    nonisolated struct TripFinish: Codable, Hashable {
        var tripID: Double
        var distanceMeters: Double
        var minutes: Int
        var cameras: Int
        var score: Int?
        /// Штрафуемые и все проезды с известным исходом — вердикт словом
        /// (`CameraVerdict`); денег на плашке нет. nil у старых состояний.
        var overPasses: Int? = nil
        var judgedPasses: Int? = nil
    }

    /// Ведение по маршруту на плашке (этап Д плана 16.12): манёвр, ряд полос
    /// и полоса маршрута. Только числа и короткие строки — плашка не знает ни
    /// маршрута, ни языка приложения; всё считает телефон. Пределы ниже держат
    /// состояние под 4 КБ ActivityKit (тест в LiveActivityGuidanceTests).
    nonisolated struct Guidance: Codable, Hashable {
        /// Отрезок пробок на полосе маршрута: с какой доли пути (‰) и уровень
        /// (1 — свободно, 2 — медленно, 3 — пробка, 0 — нет данных). Конец
        /// отрезка — начало следующего или финиш.
        nonisolated struct Jam: Codable, Hashable {
            var from: Int
            var level: Int
        }

        /// Вид манёвра (`Turn`), из которого виджет рисует стрелку; nil —
        /// движок вид не сообщил.
        var turn: Int?
        /// Метры до манёвра на момент отправки.
        var turnMeters: Double?
        /// Улица после манёвра (имя OSM), обрезанная до `maxStreet`.
        var street: String?
        /// Ряд полос перед манёвром — `LaneGlyph.Code.raw`, не больше `maxLanes`.
        var lanes: [Int]?
        /// Длина маршрута и остаток, метры.
        var routeMeters: Double
        var leftMeters: Double
        /// Пройденная доля маршрута на момент отправки, ‰ (та же мера, что у
        /// полосы хода на телефоне — RouteProgressBar).
        var done: Int
        /// Прибытие (минута та же, что на панели — RouteService.arrival).
        var eta: Date?
        /// Момент отправки: от него до `eta` «я» на полосе едет сам
        /// (ProgressView(timerInterval:)) — плашку не будят ради движения.
        var since: Date
        /// Пробки по маршруту, не больше `maxJams` отрезков.
        var jams: [Jam]?
        /// Камеры маршрута впереди — доли пути, ‰, не больше `maxCameras`.
        var cameras: [Int]?

        static let maxLanes = 8
        static let maxJams = 24
        static let maxCameras = 12
        static let maxStreet = 48
    }

    /// Вид манёвра для стрелки плашки. Направления — те же номера, что у
    /// `LaneGlyph.Direction` (стрелка манёвра — полоса с одной стрелкой);
    /// кольцо и финиш — свои. Неизвестный номер — без стрелки.
    nonisolated enum Turn: Int, Sendable {
        case roundabout = 100
        case arrive = 101
    }

    nonisolated struct ContentState: Codable, Hashable {
        /// Адрес/название ближайшей камеры (nil — рядом камер нет).
        var nearestTitle: String?
        /// SF Symbol типа камеры ("camera.fill" / "speedometer").
        var nearestSymbol: String
        /// Расстояние до ближайшей камеры, метры.
        var distanceMeters: Double?
        /// Когда машина будет у камеры на текущей скорости; nil — стоим или
        /// камеры нет. Полосу приближения между обновлениями двигает сама
        /// система (ProgressView(timerInterval:)) — плашку не нужно будить на
        /// каждые 25 м, чтобы картинка жила (аудит энергии 19.10).
        var arrivesAt: Date?
        /// Начало полосы — момент отправки состояния.
        var since: Date?
        /// Призрак дороги на работу (8.8.3б): прибытие по своим поездкам и
        /// готовая подпись на языке ПРИЛОЖЕНИЯ («Работа · +4 мин к обычному»)
        /// — плашка не знает ни языка приложения, ни правил запаса. `etaAlert`
        /// — подпись тревожная (позже срока, впритык, заметно дольше). nil —
        /// призрака нет; у старых состояний полей нет вовсе.
        var etaClock: Date? = nil
        var etaCaption: String? = nil
        var etaAlert: Bool? = nil
        /// Ограничение дороги, км/ч (9.1) — знак рядом с дистанцией; nil — не знаем.
        var limitKmh: Int? = nil
        /// Уровень тревоги 0–3 (9.1): цвет дистанции и полосы приближения —
        /// чем ближе, тем горячее; nil у старых состояний — как 0.
        var alertLevel: Int? = nil
        /// Звук выключен (9.1б) — значок кнопки «Звук» на плашке; nil у
        /// старых состояний — как «включён».
        var muted: Bool? = nil
        /// Ответ на «Радар!» с плашки (9.1б): true — отмечено, false —
        /// отказ (причину произносит голос); nil — кнопка в покое. Держится
        /// `AppConfig.liveActivityReportFlashSeconds` и снимается приложением.
        var reportFlash: Bool? = nil
        /// Отметку ещё можно отменить: на месте «Отметить» — «Отменить»
        /// (окно `AppConfig.reportUndoSeconds`); nil у старых состояний — нет.
        var reportUndo: Bool? = nil
        /// Итог поездки — финальный кадр плашки: поездка кончилась, а телефон
        /// на экране блокировки. nil — обычное состояние.
        var finish: TripFinish? = nil
        /// Ближайшая — свежая отметка водителей (TripodFreshness.isActive):
        /// янтарный ромб; nil — нет или погасла (графит), у старых состояний тоже.
        var liveActive: Bool? = nil
        /// Ведение по маршруту (этап Д): nil — маршрута нет, плашка — прежний
        /// радар-детектор; у старых состояний поля нет вовсе.
        var guidance: Guidance? = nil
        // «Камер вокруг» убрано 19.10: строка «следит за N камерами» была шумом,
        // а неквантованный счётчик слал обновления плашки и в пробке на месте.
    }
}

nonisolated extension CameraActivityAttributes.Guidance {
    /// Сколько пути «я» на полосе проезжает сам от отправки: с запасом к
    /// ступени обновления (250 м, AppConfig.liveActivityRouteStepMeters) и к
    /// интервалу ступени на трассе. Дальше отметка ждёт следующего состояния.
    static let liveSpanMeters = 1_000.0

    /// Отрезок, по которому «я» едет сам: доли пути и момент, когда отметка
    /// дойдёт до его конца по среднему темпу до прибытия. nil — прибытия нет
    /// (стоим, не знаем) или путь кончился.
    var liveSpan: (from: Double, to: Double, until: Date)? {
        guard let eta, eta > since, leftMeters > 0, routeMeters > 0 else { return nil }
        let from = Double(done) / 1000
        let meters = min(leftMeters, Self.liveSpanMeters)
        let to = min(1, from + meters / routeMeters)
        guard to > from else { return nil }
        return (from, to, since.addingTimeInterval(eta.timeIntervalSince(since) * meters / leftMeters))
    }

    /// Минут до прибытия на момент отправки (вверх: «1 мин», а не «0»).
    var minutesLeft: Int? {
        eta.map { max(1, Int((max(0, $0.timeIntervalSince(since)) / 60).rounded(.up))) }
    }

    /// Отрезки пробок с концами, доли пути [from, to).
    var jamSpans: [(from: Double, to: Double, level: Int)] {
        guard let jams, !jams.isEmpty else { return [] }
        return jams.indices.map { index in
            let to = jams.indices.contains(index + 1) ? jams[index + 1].from : 1000
            return (Double(jams[index].from) / 1000, Double(to) / 1000, jams[index].level)
        }
    }
}
#endif
