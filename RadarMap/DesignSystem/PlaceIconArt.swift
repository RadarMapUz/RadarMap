//
//  PlaceIconArt.swift
//  RadarMap
//
//  Значки мест и дороги из набора tools/icons стилем Б (этап 5 плана 09.12):
//  плашка цвета группы, кант (белый днём, полупрозрачный ночью) и мягкая тень
//  только под формой. Контуры и цвета — IconPaths (генерирует build.py), так что
//  карта и лист набора рисуются из одних мастеров. Тень запечена в пиксели:
//  движку она ничего не стоит.
//

// lint:allow-file R8 растр значка для движка карты, как Engine/: мягкая тень отделяет значок от пёстрой земли

import UIKit

enum PlaceIconArt {

    /// Номинал значка на телефоне, pt (плашка места — 22 pt).
    static let side: CGFloat = 22
    /// Поле под тень вокруг формы, pt.
    static let pad = CGFloat(IconPaths.Plate.pad)

    /// Значок набора по имени (`IconPaths.icons`), nil — такого нет.
    static func icon(_ name: String, daylight: Bool, side: CGFloat = side) -> UIImage? {
        guard let icon = IconPaths.icons[name], let carrier = IconPaths.carriers[icon.carrier],
              let colours = IconPaths.roles[icon.role], let parts = IconPaths.glyphs[icon.glyph] else { return nil }
        let role = daylight ? colours.day : colours.night
        let u = side * CGFloat(icon.factor) / 24
        let w = CGFloat(carrier.width) * u, h = CGFloat(carrier.height) * u
        let size = CGSize(width: ceil(w + 2 * pad), height: ceil(h + 2 * pad))
        let plate = CGRect(x: (size.width - w) / 2, y: (size.height - h) / 2, width: w, height: h)
        let format = UIGraphicsImageRendererFormat.preferred()
        format.opaque = false
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            let cg = context.cgContext
            cg.setLineCap(.round)
            cg.setLineJoin(.round)
            let shape = IconPaths.path(carrier.d, in: plate, grid: carrier.width)
            let plateStyle = IconPaths.Plate.self
            cg.saveGState()
            cg.setShadow(offset: CGSize(width: 0, height: daylight ? plateStyle.shadowOffset.day : plateStyle.shadowOffset.night),
                         blur: daylight ? plateStyle.shadowBlur.day : plateStyle.shadowBlur.night,
                         color: Theme.rgb(0x000000).withAlphaComponent(
                            daylight ? plateStyle.shadowAlpha.day : plateStyle.shadowAlpha.night).cgColor)
            cg.addPath(shape)
            cg.setFillColor(Theme.rgb(role.fill).cgColor)
            cg.fillPath()
            cg.restoreGState()
            cg.addPath(shape)
            cg.setStrokeColor(Theme.rgb(0xFFFFFF).withAlphaComponent(
                daylight ? plateStyle.rimAlpha.day : plateStyle.rimAlpha.night).cgColor)
            cg.setLineWidth(daylight ? plateStyle.rimWidth.day : plateStyle.rimWidth.night)
            cg.strokePath()

            let g = carrier.glyph
            let glyphRect = CGRect(x: plate.minX + CGFloat(g.0) * u, y: plate.minY + CGFloat(g.1) * u,
                                   width: CGFloat(g.2) * u, height: CGFloat(g.2) * u)
            let unit = max(glyphRect.width / 24, CGFloat(plateStyle.minLine) / 2)
            let ink = Theme.rgb(role.ink).cgColor
            for part in parts where !part.bareOnly {
                cg.addPath(IconPaths.path(part.d, in: glyphRect))
                switch part.role {
                case .stroke:
                    cg.setStrokeColor(ink)
                    cg.setLineWidth(CGFloat(part.width) * unit)
                    cg.strokePath()
                case .fill:
                    cg.setFillColor(ink)
                    cg.fillPath(using: part.evenOdd ? .evenOdd : .winding)
                }
            }
        }
    }

    /// Значок станции метро с цветной нижней полосой линии (MetroLines):
    /// плашка и глиф «М» — те же, что у общего значка, но глиф слегка поднят,
    /// а нижний край плашки несёт полосу цвета линии (3 pt).
    static func metroIcon(barColor rgb: UInt32, daylight: Bool, side: CGFloat = side) -> UIImage? {
        guard let icon = IconPaths.icons["metro"], let carrier = IconPaths.carriers[icon.carrier],
              let colours = IconPaths.roles[icon.role], let parts = IconPaths.glyphs[icon.glyph] else { return nil }
        let role = daylight ? colours.day : colours.night
        let u = side * CGFloat(icon.factor) / 24
        let w = CGFloat(carrier.width) * u, h = CGFloat(carrier.height) * u
        let size = CGSize(width: ceil(w + 2 * pad), height: ceil(h + 2 * pad))
        let plate = CGRect(x: (size.width - w) / 2, y: (size.height - h) / 2, width: w, height: h)
        let format = UIGraphicsImageRendererFormat.preferred()
        format.opaque = false
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            let cg = context.cgContext
            cg.setLineCap(.round)
            cg.setLineJoin(.round)
            let shape = IconPaths.path(carrier.d, in: plate, grid: carrier.width)
            let plateStyle = IconPaths.Plate.self
            cg.saveGState()
            cg.setShadow(offset: CGSize(width: 0, height: daylight ? plateStyle.shadowOffset.day : plateStyle.shadowOffset.night),
                         blur: daylight ? plateStyle.shadowBlur.day : plateStyle.shadowBlur.night,
                         color: Theme.rgb(0x000000).withAlphaComponent(
                            daylight ? plateStyle.shadowAlpha.day : plateStyle.shadowAlpha.night).cgColor)
            cg.addPath(shape)
            cg.setFillColor(Theme.rgb(role.fill).cgColor)
            cg.fillPath()
            cg.restoreGState()

            // Цветная полоса линии по нижнему краю плашки (обрезана по контуру плашки).
            let barHeight = max(2.5, h * 0.16)
            cg.saveGState()
            cg.addPath(shape)
            cg.clip()
            cg.setFillColor(Theme.rgb(rgb).cgColor)
            cg.fill(CGRect(x: plate.minX, y: plate.maxY - barHeight, width: plate.width, height: barHeight))
            cg.restoreGState()

            cg.addPath(shape)
            cg.setStrokeColor(Theme.rgb(0xFFFFFF).withAlphaComponent(
                daylight ? plateStyle.rimAlpha.day : plateStyle.rimAlpha.night).cgColor)
            cg.setLineWidth(daylight ? plateStyle.rimWidth.day : plateStyle.rimWidth.night)
            cg.strokePath()

            let g = carrier.glyph
            let lift = barHeight * 0.42
            let glyphRect = CGRect(x: plate.minX + CGFloat(g.0) * u, y: plate.minY + CGFloat(g.1) * u - lift,
                                   width: CGFloat(g.2) * u, height: CGFloat(g.2) * u)
            let unit = max(glyphRect.width / 24, CGFloat(plateStyle.minLine) / 2)
            let ink = Theme.rgb(role.ink).cgColor
            for part in parts where !part.bareOnly {
                cg.addPath(IconPaths.path(part.d, in: glyphRect))
                switch part.role {
                case .stroke:
                    cg.setStrokeColor(ink)
                    cg.setLineWidth(CGFloat(part.width) * unit)
                    cg.strokePath()
                case .fill:
                    cg.setFillColor(ink)
                    cg.fillPath(using: part.evenOdd ? .evenOdd : .winding)
                }
            }
        }
    }
}
