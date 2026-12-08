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

import UIKit

enum PlaceIconArt {

    /// Номинал значка на телефоне, pt (плашка места — 22 pt).
    static let side: CGFloat = 22
    /// Поле под тень вокруг формы, pt.
    static let pad = CGFloat(IconPaths.Plate.pad)

    /// Точка места на дальнем зуме: диаметр в картинке, pt. Слой рисует её с
    /// размером первой ступени (PoiClassIcons.smallShare) — на карте ≈ 6 pt.
    static let dotDiameter: CGFloat = 7.5
    static let dotRim: CGFloat = 1
    /// Кромка точки ночью — цвет ночной земли, днём — белая.
    static let nightLand: UInt32 = 0x16181C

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

    /// Точка группы места: днём — заливка группы с белой кромкой, ночью —
    /// светлый тон группы (тот же, что у подписи) с кромкой цвета земли.
    static func dot(_ group: PoiClassIcons.Group, daylight: Bool) -> UIImage {
        let fill = daylight ? (IconPaths.roles[group.rawValue]?.day.fill ?? 0x5E6773)
                            : PoiClassIcons.labelRGB(group, daylight: false)
        let rim = daylight ? 0xFFFFFF : nightLand
        let side = ceil(dotDiameter + 2 * dotRim)
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side)).image { _ in
            let outer = CGRect(x: (side - dotDiameter) / 2 - dotRim, y: (side - dotDiameter) / 2 - dotRim,
                               width: dotDiameter + 2 * dotRim, height: dotDiameter + 2 * dotRim)
            Theme.rgb(rim).setFill()
            UIBezierPath(ovalIn: outer).fill()
            Theme.rgb(fill).setFill()
            UIBezierPath(ovalIn: outer.insetBy(dx: dotRim, dy: dotRim)).fill()
        }
    }
}
