//
//  StyleReloadPolicy.swift
//  RadarMap
//
//  Когда карта движка вправе перезагрузить стиль (план 29.11, этап 2.2).
//  Перезагрузка стирает все источники — линию маршрута тоже, и на трассе
//  Ташкент — Бухара связь пропадает и возвращается десятки раз: каждая
//  смена офлайн ↔ онлайн (скачанная область) была перезагрузкой посреди
//  ведения. Теперь такая смена при маршруте ждёт остановки — или пока тайлы
//  правда перестали приходить (кадр не дорисовывается), тогда без
//  офлайн-файлов карта пуста и ждать нечего, — но не дольше минуты в любом
//  случае: ошибочный тайл движок тоже считает «дорисованным», и серая карта
//  на ходу признаком не служит. День ↔ ночь, дома и «Места» —
//  сразу: их просит человек или солнце, раз-два в сутки.
//
//  Чистая логика; StyleReloadPolicyTests.
//

import Foundation

nonisolated enum StyleReloadPolicy {

    /// Отчего стиль просится заново.
    enum Cause: Equatable, Sendable {
        case theme, houses, places, offline
    }

    /// - Parameters:
    ///   - routeActive: на карте маршрут.
    ///   - speedKmh: скорость значка.
    ///   - incompleteFor: сколько секунд подряд кадр не дорисован (nil — дорисован).
    ///   - deferredFor: сколько секунд смена уже ждёт (nil — только что просится).
    static func reloadsNow(_ cause: Cause, routeActive: Bool, speedKmh: Double,
                           incompleteFor: TimeInterval?, deferredFor: TimeInterval? = nil) -> Bool {
        guard cause == .offline, routeActive else { return true }
        if !(speedKmh >= AppConfig.styleReloadStopKmh) { return true }
        if (deferredFor ?? 0) >= AppConfig.styleReloadMaxDeferSeconds { return true }
        return (incompleteFor ?? 0) >= AppConfig.styleReloadTileStallSeconds
    }
}
