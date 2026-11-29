//
//  DriveFrameLine.swift
//  RadarMap
//
//  Строка «КАДР» (DEBUG `-logDriveFrame`, этап А плана 29.11): числа кадра
//  карты одной строкой `ключ=значение` через пробел — её разбирает
//  tools/car_frames/check.py. Координат в ней нет: доли высоты, метры от
//  машины и точки экрана. Чистая, покрыта DriveFrameLineTests — пример
//  строки там же, что в tools/car_frames/test_check.py.
//

import CoreGraphics
import Foundation

nonisolated struct DriveFrameLine: Equatable, Sendable {

    /// Удерживаемая точка кадра (DriveCamera.Keep): метры вперёд и вправо.
    struct Keep: Equatable, Sendable {
        var forward: Double
        var right: Double
        var anyDirection: Bool
    }

    /// Плашка поверх карты в точках окна: имя и прямоугольник.
    struct Panel: Equatable, Sendable {
        var name: String
        var rect: CGRect
    }

    /// Числа камеры — есть у каждой поверхности, телефона тоже.
    var surface: String
    var standing: Bool
    var maneuver: Double?
    var keep: Keep?
    var also: Int
    var targetZoom: Double
    var zoom: Double
    var bias: Double

    /// Кадр целиком — только у карт машины (`shot`); без него строка прежняя.
    struct Shot: Equatable, Sendable {
        var scene: String?
        var size: CGSize
        var daylight: Bool
        var speedKmh: Double
        var courseKnown: Bool
        /// Доля высоты окна, на которой стоит «я».
        var meY: Double
        var pitch: Double
        /// Метров дороги от машины до верха открытой части кадра.
        var ahead: Double
        /// Сторона тревожного значка на экране, pt; nil — тревоги нет.
        var alertSide: Double?
        var routeActive: Bool
        var line: Bool
        var ribbon: Bool
        /// Плитка: машина над прибором (узкая плитка); nil — не плитка.
        var carAboveGauge: Bool?
        /// Значок «я» в точках окна.
        var me: CGRect
        var panels: [Panel]
    }

    var shot: Shot?

    var text: String {
        var parts = ["КАДР", "поверхность=\(Self.word(surface))"]
        if let shot {
            parts.append("сцена=\(shot.scene.map(Self.word) ?? "-")")
            parts.append("размер=\(Int(shot.size.width.rounded()))x\(Int(shot.size.height.rounded()))")
            parts.append("тема=\(shot.daylight ? "день" : "ночь")")
            parts.append("скорость=\(Int(shot.speedKmh.rounded()))")
            parts.append("курс=\(Self.flag(shot.courseKnown))")
        }
        parts.append("стоим=\(Self.flag(standing))")
        parts.append("развилка=\(maneuver.map { String(Int($0.rounded())) } ?? "-")")
        if let keep {
            parts.append("камера=\(Self.fixed(keep.forward, 0))/\(Self.fixed(keep.right, 0))")
            parts.append("камера_любая=\(Self.flag(keep.anyDirection))")
        } else {
            parts.append("камера=-")
        }
        parts.append("ещё=\(also)")
        parts.append("z_цель=\(Self.fixed(targetZoom, 2))")
        parts.append("z=\(Self.fixed(zoom, 2))")
        parts.append("сдвиг=\(Self.fixed(bias, 1))")
        guard let shot else { return parts.joined(separator: " ") }
        parts.append("meY=\(Self.fixed(shot.meY, 3))")
        parts.append("наклон=\(Self.fixed(shot.pitch, 1))")
        parts.append("впереди=\(Int(shot.ahead.rounded()))")
        parts.append("тревога=\(shot.alertSide.map { Self.fixed($0, 1) } ?? "-")")
        parts.append("маршрут=\(Self.flag(shot.routeActive))")
        parts.append("линия=\(Self.flag(shot.line))")
        parts.append("лента=\(Self.flag(shot.ribbon))")
        if let above = shot.carAboveGauge { parts.append("низ=\(above ? "над" : "рядом")") }
        parts.append("я=\(Self.rect(shot.me))")
        for panel in shot.panels.sorted(by: { $0.name < $1.name }) {
            parts.append("плашка.\(Self.word(panel.name))=\(Self.rect(panel.rect))")
        }
        return parts.joined(separator: " ")
    }

    /// Прямоугольник «x,y,w,h» целыми точками.
    static func rect(_ r: CGRect) -> String {
        [r.minX, r.minY, r.width, r.height].map { String(Int($0.rounded())) }.joined(separator: ",")
    }

    /// Значок «я» по центру ширины окна на доле `meY` высоты.
    static func me(width: Double, height: Double, meY: Double, cursorWidth: Double,
                   cursorHalfHeight: Double) -> CGRect {
        CGRect(x: width / 2 - cursorWidth / 2, y: meY * height - cursorHalfHeight,
               width: cursorWidth, height: cursorHalfHeight * 2)
    }

    private static func flag(_ value: Bool) -> String { value ? "1" : "0" }

    /// Число с точкой независимо от языка телефона.
    private static func fixed(_ value: Double, _ digits: Int) -> String {
        String(format: "%.\(digits)f", locale: Locale(identifier: "en_US_POSIX"), value)
    }

    /// Значение без пробелов и «=»: иначе строка не разберётся.
    private static func word(_ text: String) -> String {
        String(text.map { $0 == " " || $0 == "=" ? "_" : $0 })
    }
}
