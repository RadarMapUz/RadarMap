//
//  DriveFrameLog.swift
//  RadarMap
//
//  DEBUG `-logDriveFrame`: раз в 2 с строка «КАДР» с целью и итогом камеры
//  поездки (DriveCamera) — стоим ли, до развилки, удерживаемые точки, масштаб
//  цели и сглаженный. Масштаб карты на снимке на глаз не измерить, а «вид
//  остановки отдаляет ниже z15» (29.F, 26.10) проверяется только числом.
//  У карт машины (этап А плана 29.11) — и кадр целиком: доля «я», наклон,
//  метры впереди, тревожный значок, линия и лента, плашки (DriveFrameLine);
//  разбирает tools/car_frames/check.py.
//

#if DEBUG
import CoreGraphics
import Foundation
import os

@MainActor
enum DriveFrameLog {
    static let enabled = ProcessInfo.processInfo.arguments.contains("-logDriveFrame")
    private static var lastAt: [String: Date] = [:]
    private static let log = Logger(subsystem: "uz.radarmap.ios", category: "location")

    /// Плашки поверх карты, измеренные самими вью (driveFrameProbe), по
    /// поверхности: имя → прямоугольник в точках окна без безопасной зоны.
    private static var panels: [String: [String: CGRect]] = [:]

    static func panel(_ name: String, surface: String, rect: CGRect?) {
        guard enabled else { return }
        // Пустая плашка (улицы нет) — не плашка.
        panels[surface, default: [:]][name] = rect.flatMap { $0.width > 0 && $0.height > 0 ? $0 : nil }
    }

    /// Измеренные плашки поверхности, сдвинутые на безопасную зону окна.
    static func panels(surface: String, offset: CGPoint) -> [DriveFrameLine.Panel] {
        (panels[surface] ?? [:]).map { name, rect in
            DriveFrameLine.Panel(name: name, rect: rect.offsetBy(dx: offset.x, dy: offset.y))
        }
    }

    static func note(_ tag: String, stop: StopView.State, maneuver: Double?, keep: DriveCamera.Keep?,
                     also: Int, target: DriveCamera.Frame, frame: DriveCamera.Frame, bias: Double,
                     shot: () -> DriveFrameLine.Shot? = { nil }) {
        guard enabled else { return }
        let now = Date()
        if let last = lastAt[tag], now.timeIntervalSince(last) < 2 { return }
        lastAt[tag] = now
        let line = DriveFrameLine(
            surface: tag, standing: stop.standing, maneuver: maneuver,
            keep: keep.map { DriveFrameLine.Keep(forward: $0.forward, right: $0.right, anyDirection: $0.anyDirection) },
            also: also, targetZoom: target.zoom, zoom: frame.zoom, bias: bias, shot: shot())
        log.notice("\(line.text, privacy: .public)")
    }
}
#endif
