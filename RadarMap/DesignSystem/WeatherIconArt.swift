//
//  WeatherIconArt.swift
//  RadarMap
//
//  Значки погоды из набора tools/icons (семейство «погода»: глиф без плашки на
//  сетке 24). Контуры — IconPaths (генерирует build.py); цвет — тон от Theme,
//  который приходит снаружи, так что день и ночь решает тема, а не значок.
//

import SwiftUI
import UIKit

enum WeatherIconArt {

    /// Глиф набора по имени; nil — такого значка погоды нет.
    private static func parts(_ name: String) -> [IconPaths.Part]? {
        guard WeatherToday.glyphNames.contains(name) else { return nil }
        return IconPaths.glyphs[name]?.filter { !$0.bareOnly }
    }

    static func isWeather(_ name: String) -> Bool { parts(name) != nil }

    /// Толщина линии в pt для глифа стороной `side`: не тоньше, чем в наборе.
    private static func unit(_ side: CGFloat) -> CGFloat {
        max(side / 24, CGFloat(IconPaths.Plate.minLine) / 2)
    }

    /// Растр для CarPlay и других мест без SwiftUI.
    static func image(_ name: String, side: CGFloat, ink: UIColor, scale: CGFloat) -> UIImage? {
        guard let parts = parts(name) else { return nil }
        let format = UIGraphicsImageRendererFormat()
        format.scale = scale
        format.opaque = false
        let rect = CGRect(x: 0, y: 0, width: side, height: side)
        let unit = unit(side)
        return UIGraphicsImageRenderer(size: rect.size, format: format).image { context in
            let cg = context.cgContext
            cg.setLineCap(.round)
            cg.setLineJoin(.round)
            for part in parts {
                cg.addPath(IconPaths.path(part.d, in: rect))
                switch part.role {
                case .stroke:
                    cg.setStrokeColor(ink.cgColor)
                    cg.setLineWidth(CGFloat(part.width) * unit)
                    cg.strokePath()
                case .fill:
                    cg.setFillColor(ink.cgColor)
                    cg.fillPath(using: part.evenOdd ? .evenOdd : .winding)
                }
            }
        }.withRenderingMode(.alwaysOriginal)
    }

    fileprivate static func draw(_ name: String, in context: inout GraphicsContext, size: CGSize, tint: Color) {
        guard let parts = parts(name) else { return }
        let rect = CGRect(origin: .zero, size: size)
        let unit = unit(min(size.width, size.height))
        for part in parts {
            let path = Path(IconPaths.path(part.d, in: rect))
            switch part.role {
            case .stroke:
                context.stroke(path, with: .color(tint),
                               style: StrokeStyle(lineWidth: CGFloat(part.width) * unit, lineCap: .round, lineJoin: .round))
            case .fill:
                context.fill(path, with: .color(tint), style: FillStyle(eoFill: part.evenOdd))
            }
        }
    }
}

/// Значок погоды в квадрате `side`, цветом `tint`.
struct WeatherIconView: View {
    let name: String
    let tint: Color
    let side: CGFloat

    var body: some View {
        Canvas { context, size in
            WeatherIconArt.draw(name, in: &context, size: size, tint: tint)
        }
        .frame(width: side, height: side)
    }
}
