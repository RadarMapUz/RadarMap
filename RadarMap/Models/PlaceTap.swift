//
//  PlaceTap.swift
//  RadarMap
//
//  Что делает касание строки места в поиске, «Рядом» и «Моих местах». При
//  идущем маршруте касание не добавляет заезд молча, а спрашивает «Заехать
//  по пути» / «Новая цель»: тот же жест без маршрута строит маршрут, и
//  человек, который хотел новую цель, получал остановку на старом пути.
//
//  Чистая логика — PlaceTapTests.
//

import Foundation

nonisolated enum PlaceTap: Equatable, Sendable {
    /// Маршрут идёт: спросить «Заехать по пути» / «Новая цель».
    case choose
    case addStop
    case route
    case show
    /// Касанию нечего делать: строка только показывает место.
    case nothing

    static func decide(canRoute: Bool, canAddStop: Bool, canShow: Bool) -> PlaceTap {
        switch (canAddStop, canRoute) {
        case (true, true): return .choose
        case (true, false): return .addStop
        case (false, true): return .route
        case (false, false): return canShow ? .show : .nothing
        }
    }
}
