//
//  CameraZoneAxis.swift
//  RadarMap
//
//  Пунктирная осевая зоны камеры без маршрута (EngineCameraZone, 10.12):
//  толщина, штрих и смещение на нашу половину — выражения стиля движка.
//  Признак отрезка `o` — сдвиг вправо по ходу в точках экрана на масштабе 0;
//  движок домножает на 2^z (интерполяция по основанию 2 между двумя
//  ступенями точна).
//
//  Чистая логика; CameraZoneAxisTests.
//

import Foundation

nonisolated enum CameraZoneAxis {

    /// Толщина осевой, точки (AppConfig.cameraZoneAxisPoints × толщина линии экрана).
    static func widthExpression(routeScale: Double) -> [Any] {
        let points = AppConfig.cameraZoneAxisPoints
        return ["interpolate", ["linear"], ["zoom"],
                15, points.z15 * routeScale, 17, points.z17 * routeScale, 20, points.z20 * routeScale]
    }

    /// Смещение осевой: `o` × 2^z.
    static func offsetExpression() -> [Any] {
        let low = AppConfig.cameraZoneMinZoom, high = 22.0
        return ["interpolate", ["exponential", 2], ["zoom"],
                low, ["*", ["get", "o"], pow(2, low)],
                high, ["*", ["get", "o"], pow(2, high)]]
    }

    /// Штрих и промежуток в толщинах линии.
    static var dash: [Double] { [AppConfig.cameraZoneAxisDash.dash, AppConfig.cameraZoneAxisDash.gap] }
}
