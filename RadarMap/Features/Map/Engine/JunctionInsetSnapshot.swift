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
        return await compose(base.image, path: path, arrow: arrow, daylight: daylight, scale: scale)
    }

    @concurrent
    private static func compose(_ image: UIImage, path: [CGPoint], arrow: [CGPoint],
                                daylight: Bool, scale: CGFloat) async -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = scale
        let body = Theme.rgb(daylight ? RouteColors.body.day : RouteColors.body.night)
        let casing = Theme.rgb(daylight ? RouteColors.casing.day : RouteColors.casing.night)
        let white = Theme.rgb(RouteColors.arrow)
        return UIGraphicsImageRenderer(size: image.size, format: format).image { context in
            image.draw(at: .zero)
            let cg = context.cgContext
            cg.setLineCap(.round)
            cg.setLineJoin(.round)
            stroke(path, width: Ink.routeCasing, color: casing, in: cg)
            stroke(path, width: Ink.routeBody, color: body, in: cg)
            drawArrow(arrow, fill: white, outline: casing, in: cg)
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
