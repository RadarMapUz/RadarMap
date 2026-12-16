//
//  EngineGroundDetail.swift
//  RadarMap
//
//  Две мелочи земли, которые просил владелец (14.12):
//
//  Шлагбаумы (barrier=lift_gate) — они уже лежат в слое poi тайлов основы, но
//  значка у них не было. Цель во дворе или в ЖК чаще всего за шлагбаумом, и
//  водитель ищет именно его. Видны вблизи (с z16,5) вне поездки и в поездке —
//  только в последний километр до цели: на ходу по проспекту россыпь значков
//  у каждого двора — шум.
//
//  Кромка домов при виде сверху: сверху объём гаснет, и плоская заливка дома
//  почти в цвет земли — квартал читался пустым. Тонкая кромка видна ровно
//  тогда, когда виден плоский слой домов.
//

#if canImport(MapLibre)
import MapLibre
import UIKit

@MainActor
final class EngineGroundDetail {
    static let gatesID = "radar-lift-gates"
    static let edgeID = "radar-building-flat-edge"
    private static let flatHouses = "building-flat"

    private var daylight: Bool?
    private var gatesShown: Bool?

    func styleLoaded() {
        daylight = nil
        gatesShown = nil
    }

    func update(gatesShown shown: Bool, daylight: Bool, in style: MLNStyle) {
        install(in: style)
        if daylight != self.daylight {
            self.daylight = daylight
            paint(daylight: daylight, in: style)
        }
        if shown != gatesShown {
            gatesShown = shown
            style.layer(withIdentifier: Self.gatesID)?.isVisible = shown
        }
        // Кромка — вместе с плоскими домами (вид сверху, горячий телефон).
        if let flat = style.layer(withIdentifier: Self.flatHouses),
           let edge = style.layer(withIdentifier: Self.edgeID), edge.isVisible != flat.isVisible {
            edge.isVisible = flat.isVisible
        }
    }

    private func install(in style: MLNStyle) {
        guard style.layer(withIdentifier: Self.gatesID) == nil,
              let source = style.source(withIdentifier: "openmaptiles") else { return }
        let edge = MLNLineStyleLayer(identifier: Self.edgeID, source: source)
        edge.sourceLayerIdentifier = "building"
        edge.minimumZoomLevel = 15
        edge.lineWidth = NSExpression(mglJSONObject: ["interpolate", ["linear"], ["zoom"], 15, 0.5, 18, 1.5])
        edge.isVisible = style.layer(withIdentifier: Self.flatHouses)?.isVisible ?? false
        if let flat = style.layer(withIdentifier: Self.flatHouses) {
            style.insertLayer(edge, above: flat)
        } else {
            style.addLayer(edge)
        }
        let gates = MLNSymbolStyleLayer(identifier: Self.gatesID, source: source)
        gates.sourceLayerIdentifier = "poi"
        gates.predicate = NSPredicate(mglJSONObject: ["any", ["==", ["get", "class"], "lift_gate"],
                                                      ["==", ["get", "subclass"], "lift_gate"]])
        gates.minimumZoomLevel = Float(AppConfig.liftGateMinZoom)
        gates.iconScale = NSExpression(mglJSONObject: ["interpolate", ["linear"], ["zoom"],
                                                       AppConfig.liftGateMinZoom, 1.0, 18, 1.35])
        // Шлагбаум уступает место всему остальному и сам никого не выталкивает.
        gates.iconAllowsOverlap = NSExpression(forConstantValue: false)
        gates.iconIgnoresPlacement = NSExpression(forConstantValue: true)
        gates.iconPitchAlignment = NSExpression(forConstantValue: "viewport")
        gates.isVisible = false
        if let numbers = style.layer(withIdentifier: "housenumber") {
            style.insertLayer(gates, above: numbers)
        } else {
            style.addLayer(gates)
        }
    }

    private func paint(daylight: Bool, in style: MLNStyle) {
        let image = daylight ? "radar-lift-gate-d" : "radar-lift-gate-n"
        if style.image(forName: image) == nil { style.setImage(Self.gate(daylight: daylight), forName: image) }
        (style.layer(withIdentifier: Self.gatesID) as? MLNSymbolStyleLayer)?.iconImageName =
            NSExpression(forConstantValue: image)
        (style.layer(withIdentifier: Self.edgeID) as? MLNLineStyleLayer)?.lineColor =
            NSExpression(forConstantValue: Theme.rgb(daylight ? 0xB8BEC8 : 0x3C424D))
    }

    /// Значок шлагбаума: стойка и стрела в красно-белую полоску, белая кайма —
    /// читается и на асфальте, и на крыше.
    static func gate(daylight: Bool) -> UIImage {
        let size = CGSize(width: 26, height: 14)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 3
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            let cg = context.cgContext
            let halo = UIColor.white
            let post = Theme.rgb(daylight ? 0x3A3F48 : 0x5A616D)
            let red = Theme.rgb(MapIconColors.stopSign)
            // Кайма.
            cg.setFillColor(halo.cgColor)
            cg.fill(CGRect(x: 1, y: 1, width: 6, height: 12))
            cg.addPath(UIBezierPath(roundedRect: CGRect(x: 5, y: 3, width: 20, height: 6), cornerRadius: 3).cgPath)
            cg.fillPath()
            // Стойка.
            cg.setFillColor(post.cgColor)
            cg.fill(CGRect(x: 2, y: 2, width: 4, height: 10))
            // Стрела: белая с красными полосами.
            let bar = CGRect(x: 6, y: 4, width: 18, height: 4)
            cg.saveGState()
            cg.addPath(UIBezierPath(roundedRect: bar, cornerRadius: 2).cgPath)
            cg.clip()
            cg.setFillColor(halo.cgColor)
            cg.fill(bar)
            cg.setFillColor(red.cgColor)
            for stripe in stride(from: bar.minX, to: bar.maxX, by: 6) {
                cg.fill(CGRect(x: stripe, y: bar.minY, width: 3, height: bar.height))
            }
            cg.restoreGState()
        }
    }
}
#endif
