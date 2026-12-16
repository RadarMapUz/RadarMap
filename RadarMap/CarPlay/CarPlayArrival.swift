//
//  CarPlayArrival.swift
//  RadarMap
//
//  Прибытие в машине — по фазам телефона (ArrivalPhase, план 11.12, кейс 11).
//  Своих правил «приехали» у машины нет: последние метры и прибытие решает
//  RouteService, здесь только их пересказ на языке CarPlay.
//
//    * последние метры — манёвр «Цель справа / слева» с типом
//      arriveAtDestinationRight/Left и расстоянием до самой точки, а не до
//      конца линии (у бордюра линия кончилась, цель во дворе);
//    * конец сессии — только когда телефон перестал вести: «завершить» —
//      если он только что доказал прибытие (фаза arrived), иначе «отменить».
//
//  Чистая логика; CarPlayArrivalTests.
//

import CarPlay
import Foundation

nonisolated enum CarPlayArrival {

    /// Тип манёвра: в последних метрах — со стороной цели, иначе — по типу шага.
    static func maneuverType(_ step: RouteStep) -> CPManeuverType {
        switch step.lastMeters?.side {
        case .right?: return .arriveAtDestinationRight
        case .left?: return .arriveAtDestinationLeft
        case nil: return CarPlayGuidanceMapping.maneuverType(step.kind)
        }
    }

    /// Остаток поездки для панели прибытия. В последних метрах линия уже
    /// кончилась (остаток по ней ~0), а до цели во дворе ещё `stepDistance` —
    /// панель не пишет «0 м», пока карточка ведёт к точке.
    static func tripMeters(remainingAlong: Double, step: RouteStep?, stepDistance: Double) -> Double {
        guard step?.lastMeters != nil, stepDistance.isFinite else { return remainingAlong }
        return max(remainingAlong, stepDistance)
    }

    /// Что делать с навигационной сессией.
    enum SessionEnd: Equatable, Sendable {
        /// Телефон ведёт — сессия живёт (последние метры, проехали цель, шлагбаум).
        case keep
        /// Телефон доказал прибытие — CarPlay прощается «приехали».
        case finish
        /// Маршрут сняли, поездку остановили — «отменить».
        case cancel
    }

    /// - Parameters:
    ///   - guides: телефон ведёт (NavigationFlow.carGuides): маршрут не снят.
    ///     Маршрут снимается только в фазе arrived — последние метры его
    ///     держат, и ведение в машине тоже.
    ///   - arrivedAt: время последнего прибытия телефона (RouteService.lastArrival).
    static func sessionEnd(guides: Bool, arrivedAt: Date?, now: Date,
                           fresh: TimeInterval = AppConfig.carPlayArrivalFreshSeconds) -> SessionEnd {
        if guides { return .keep }
        guard let arrivedAt else { return .cancel }
        let age = now.timeIntervalSince(arrivedAt)
        return age >= 0 && age < fresh ? .finish : .cancel
    }
}
