//
//  JunctionInsetSnapshot.swift
//  RadarMap
//
//  Картинка врезки развязки: снимок НАШЕЙ карты вокруг узла (стиль и
//  подписанные тайлы — те же, что у живой карты и «Итогов»), повёрнутый курсом
//  подъезда вверх, и поверх — линия маршрута цветом маршрута и белая стрелка
//  манёвра с каймой линии. Снимок движок рендерит у себя, линии рисуются вне
//  главного потока; вызывающий делает это один раз на узел (JunctionInsetSlot).
//

#if canImport(MapLibre)
import CoreLocation
import UIKit

enum JunctionInsetSnapshot {

    /// Толщины в точках снимка: линия — как маршрут на карте у поворота,
    /// стрелка уже линии, чтобы читалась поверх неё.
    private enum Ink {
        static let routeBody: CGFloat = 7
        static let routeCasing: CGFloat = 10
        static let arrowShaft: CGFloat = 6
        static let arrowOutline: CGFloat = 2
        static let headLength: CGFloat = 15
        static let headHalfWidth: CGFloat = 11
        static let chipFont: CGFloat = 13
        static let chipPadding: CGFloat = 8
        static let chipMargin: CGFloat = 6
        static let laneCell: CGFloat = 44
    }

    /// Врезка узла размером `size` точек. nil — снимка нет (офлайн, нет
    /// выпуска тайлов): тогда врезки нет, догадку вместо карты не рисуем.
    @MainActor
    static func render(_ geometry: JunctionInset.Geometry, reason: JunctionInset.Reason?, size: CGSize,
                       daylight: Bool, scale: CGFloat) async -> UIImage? {
        let zoom = JunctionInset.zoom(reach: geometry.reach ?? JunctionInset.reach(reason),
                                      halfHeight: Double(size.height) / 2, latitude: geometry.node.latitude,
                                      minZoom: geometry.minZoom ?? AppConfig.junctionInsetMinZoom)
        guard let base = await EngineMapSnapshot.render(center: geometry.center ?? geometry.node, zoom: zoom,
                                                        heading: geometry.course,
                                                        size: size, daylight: daylight, scale: scale)
        else { return nil }
        let path = geometry.path.map(base.project)
        let arrow = geometry.arrow.map(base.project)
        let labels = geometry.labels.map { Chip(point: base.project($0.coordinate), text: $0.text, ours: $0.ours) }
        let lanes = geometry.lanes.map { Lane(symbol: $0.primaryArrow(for: geometry.kind).symbolName, valid: $0.isValid) }
        return await compose(base.image, path: path, arrow: arrow, labels: labels, lanes: lanes,
                             daylight: daylight, scale: scale)
    }

    /// Полоса ряда под схемой: стрелка полосы и ведёт ли она по маршруту.
    private struct Lane: Sendable {
        let symbol: String
        let valid: Bool
    }

    /// Подпись ветки на снимке: точка дороги и текст.
    private struct Chip: Sendable {
        let point: CGPoint
        let text: String
        let ours: Bool
    }

    @concurrent
    private static func compose(_ image: UIImage, path: [CGPoint], arrow: [CGPoint], labels: [Chip],
                                lanes: [Lane], daylight: Bool, scale: CGFloat) async -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = scale
        let body = Theme.rgb(daylight ? RouteColors.body.day : RouteColors.body.night)
        let casing = Theme.rgb(daylight ? RouteColors.casing.day : RouteColors.casing.night)
        let white = Theme.rgb(RouteColors.arrow)
        let band = lanes.isEmpty ? 0 : CGFloat(JunctionInset.laneBandHeight)
        let canvas = CGSize(width: image.size.width, height: image.size.height + band)
        return UIGraphicsImageRenderer(size: canvas, format: format).image { context in
            image.draw(at: .zero)
            if band > 0 {
                drawLanes(lanes, in: CGRect(x: 0, y: image.size.height, width: canvas.width, height: band),
                          daylight: daylight, cg: context.cgContext)
            }
            let cg = context.cgContext
            cg.setLineCap(.round)
            cg.setLineJoin(.round)
            stroke(path, width: Ink.routeCasing, color: casing, in: cg)
            stroke(path, width: Ink.routeBody, color: body, in: cg)
            drawArrow(arrow, fill: white, outline: casing, in: cg)
            for label in labels {
                drawChip(label, daylight: daylight, bounds: CGRect(origin: .zero, size: image.size), in: cg)
            }
        }
    }

    /// Плашка с названием улицы: наша ветка — цветом карточки манёвра, соседняя
    /// — графитом. Внутри кадра, у своей точки; на острие стрелки — чуть выше.
    private static func drawChip(_ chip: Chip, daylight: Bool, bounds: CGRect, in cg: CGContext) {
        let font = UIFont.systemFont(ofSize: Ink.chipFont, weight: .bold)
        let ink = UIColor.white
        let accent = daylight ? WidgetPalette.accentFill.light : WidgetPalette.accentFill.dark
        let fill = Theme.rgb(chip.ours ? accent : WidgetPalette.quiet.dark)
        let text = NSAttributedString(string: chip.text, attributes: [.font: font, .foregroundColor: ink])
        let size = text.size()
        let width = min(size.width + 2 * Ink.chipPadding, bounds.width - 2 * Ink.chipMargin)
        let height = size.height + Ink.chipPadding
        var origin = CGPoint(x: chip.point.x - width / 2,
                             y: chip.point.y - height - (chip.ours ? Ink.headLength : 0))
        origin.x = min(max(Ink.chipMargin, origin.x), bounds.maxX - width - Ink.chipMargin)
        origin.y = min(max(Ink.chipMargin, origin.y), bounds.maxY - height - Ink.chipMargin)
        let rect = CGRect(origin: origin, size: CGSize(width: width, height: height))
        cg.setFillColor(fill.cgColor)
        cg.addPath(UIBezierPath(roundedRect: rect, cornerRadius: height / 2).cgPath)
        cg.fillPath()
        text.draw(with: rect.insetBy(dx: Ink.chipPadding, dy: Ink.chipPadding / 2),
                  options: [.usesLineFragmentOrigin, .truncatesLastVisibleLine], context: nil)
    }

    /// Ряд полос под схемой (Baidu): синяя полоса цвета карточки манёвра,
    /// полосы маршрута — белые стрелки, прочие — приглушённые, между ними —
    /// разметка.
    private static func drawLanes(_ lanes: [Lane], in rect: CGRect, daylight: Bool, cg: CGContext) {
        let accent = daylight ? WidgetPalette.accentFill.light : WidgetPalette.accentFill.dark
        cg.setFillColor(Theme.rgb(accent).cgColor)
        cg.fill(rect)
        let cell = min(Ink.laneCell, (rect.width - 2 * Ink.chipMargin) / CGFloat(lanes.count))
        let left = rect.midX - cell * CGFloat(lanes.count) / 2
        let configuration = UIImage.SymbolConfiguration(pointSize: rect.height * 0.5, weight: .bold)
        for (index, lane) in lanes.enumerated() {
            let x = left + cell * CGFloat(index)
            if index > 0 {
                cg.setFillColor(UIColor.white.withAlphaComponent(0.35).cgColor)
                cg.fill(CGRect(x: x - 0.75, y: rect.minY + rect.height * 0.2, width: 1.5, height: rect.height * 0.6))
            }
            guard let symbol = UIImage(systemName: lane.symbol, withConfiguration: configuration) else { continue }
            let color = lane.valid ? UIColor.white : UIColor.white.withAlphaComponent(0.4)
            let fit = min(1, (cell - 6) / max(1, symbol.size.width), rect.height * 0.7 / max(1, symbol.size.height))
            let drawn = CGSize(width: symbol.size.width * fit, height: symbol.size.height * fit)
            symbol.withTintColor(color, renderingMode: .alwaysOriginal)
                .draw(in: CGRect(x: x + (cell - drawn.width) / 2, y: rect.midY - drawn.height / 2,
                                 width: drawn.width, height: drawn.height))
        }
    }

    private static func stroke(_ points: [CGPoint], width: CGFloat, color: UIColor, in cg: CGContext) {
        guard points.count >= 2 else { return }
        cg.beginPath()
        cg.addLines(between: points)
        cg.setLineWidth(width)
        cg.setStrokeColor(color.cgColor)
        cg.strokePath()
    }

    /// Стрелка: древко до основания головы и голова-треугольник по
    /// направлению последнего отрезка; кайма — под ними тем же контуром.
    private static func drawArrow(_ points: [CGPoint], fill: UIColor, outline: UIColor, in cg: CGContext) {
        guard let (shaft, base, tip) = split(points, headLength: Ink.headLength) else { return }
        let dx = tip.x - base.x, dy = tip.y - base.y
        let length = max(hypot(dx, dy), 0.001)
        let nx = -dy / length * Ink.headHalfWidth, ny = dx / length * Ink.headHalfWidth
        let head = [CGPoint(x: base.x + nx, y: base.y + ny), tip, CGPoint(x: base.x - nx, y: base.y - ny)]
        func headPath() {
            cg.beginPath()
            cg.addLines(between: head)
            cg.closePath()
        }
        stroke(shaft, width: Ink.arrowShaft + 2 * Ink.arrowOutline, color: outline, in: cg)
        headPath()
        cg.setLineWidth(2 * Ink.arrowOutline)
        cg.setStrokeColor(outline.cgColor)
        cg.strokePath()
        stroke(shaft, width: Ink.arrowShaft, color: fill, in: cg)
        headPath()
        cg.setFillColor(fill.cgColor)
        cg.fillPath()
    }

    /// Древко (линия без последних `headLength` точек), основание и острие головы.
    private static func split(_ points: [CGPoint], headLength: CGFloat) -> ([CGPoint], CGPoint, CGPoint)? {
        guard points.count >= 2, let tip = points.last else { return nil }
        var left = headLength
        var index = points.count - 1
        while index > 0 {
            let a = points[index - 1], b = points[index]
            let segment = hypot(b.x - a.x, b.y - a.y)
            if segment >= left {
                let t = segment > 0 ? left / segment : 0
                let base = CGPoint(x: b.x + (a.x - b.x) * t, y: b.y + (a.y - b.y) * t)
                return (Array(points[..<index]) + [base], base, tip)
            }
            left -= segment
            index -= 1
        }
        return nil
    }
}
#endif
