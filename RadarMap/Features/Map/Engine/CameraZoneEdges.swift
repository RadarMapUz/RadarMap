//
//  CameraZoneEdges.swift
//  RadarMap
//
//  Кромки зоны камеры на экране (EngineCameraZone): толщина и смещение —
//  выражения стиля движка. Признаки отрезка: `o` — сдвиг середины участка,
//  `w` — ширина между кромками (точки на масштабе 0), `s` — сторона ±1.
//  Линия маршрута лежит на оси отрезка, поэтому каждая кромка не ближе к
//  оси, чем край свечения линии (оно шире каймы) плюс зазор: на двусторонней
//  дороге середина участка сдвинута на нашу половину, и левая кромка иначе
//  ушла бы под линию.
//
//  Чистая логика; CameraZoneEdgesTests.
//

import Foundation

nonisolated enum CameraZoneEdges {

    /// Ступени смещения; между ними движок ведёт экспоненту по основанию 2.
    static let zooms: [Double] = [15, 16, 17, 18, 19, 20, 22]

    /// Толщина кромки, точки (AppConfig.cameraZoneEdgePoints × толщина линии экрана).
    static func edgeWidth(zoom: Double, routeScale: Double) -> Double {
        let points = AppConfig.cameraZoneEdgePoints
        let stops: [(Double, Double)] = [(15, points.z15), (17, points.z17), (20, points.z20)]
        guard zoom > stops[0].0 else { return stops[0].1 * routeScale }
        for (a, b) in zip(stops, stops.dropFirst()) where zoom <= b.0 {
            return (a.1 + (b.1 - a.1) * (zoom - a.0) / (b.0 - a.0)) * routeScale
        }
        return stops[stops.count - 1].1 * routeScale
    }

    /// Ближе этого к оси линии маршрута середина кромки не встаёт: полуширина
    /// свечения, зазор и полкромки.
    static func clearHalf(zoom: Double, routeScale: Double) -> Double {
        (EngineMapStyle.routeBodyWidth(zoom: zoom) + EngineMapStyle.routeGlowExtra) * routeScale / 2
            + AppConfig.cameraZoneEdgeGapPoints + edgeWidth(zoom: zoom, routeScale: routeScale) / 2
    }

    static func widthExpression(routeScale: Double) -> [Any] {
        let points = AppConfig.cameraZoneEdgePoints
        return ["interpolate", ["linear"], ["zoom"],
                15, points.z15 * routeScale, 17, points.z17 * routeScale, 20, points.z20 * routeScale]
    }

    /// Смещение кромки: край участка (`o ± w/2`), но не ближе `clearHalf` к оси.
    static func offsetExpression(routeScale: Double) -> [Any] {
        var out: [Any] = ["interpolate", ["exponential", 2], ["zoom"]]
        for zoom in zooms {
            let scale = pow(2, zoom)
            let half = clearHalf(zoom: zoom, routeScale: routeScale)
            let middle: [Any] = ["*", ["get", "o"], scale]
            let halfSpan: [Any] = ["*", ["get", "w"], scale / 2]
            out += [zoom, ["case", ["<", ["get", "s"], 0],
                           ["min", ["-", middle, halfSpan], -half],
                           ["max", ["+", middle, halfSpan], half]]]
        }
        return out
    }
}
