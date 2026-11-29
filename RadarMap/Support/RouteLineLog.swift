//
//  RouteLineLog.swift
//  RadarMap
//
//  Журнал «ЛИНИЯ»: кто и когда стёр, заменил или спрятал линию маршрута
//  на карте. Без координат — только событие, карта и причина, чтобы по
//  журналу с телефона владельца найти, отчего линия «то пропадает, то
//  появляется» (docs/plan_map_drive_route_2026-11-29.md, этап 0).
//

import Foundation
import os

nonisolated enum RouteLineLog {
    static func note(_ map: String, _ event: String) {
        Log.route.notice("ЛИНИЯ \(map, privacy: .public): \(event, privacy: .public)")
    }
}
