//
//  ForkGlyph.swift
//  RadarMap
//
//  Значок развилки: ствол и две ветки, наша — толстой линией со стрелкой,
//  соседняя — бледной. Стрелка «↗» читалась как «сверните направо в
//  переулок», а на развилке водитель выбирает ветку. Один рисунок на карточку
//  манёвра (SwiftUI) и выноску у развилки на карте (UIKit).
//

import SwiftUI
import UIKit

nonisolated enum ForkGlyphShape {

    struct Parts {
        /// Ствол и наша ветка до головы стрелки.
        let ours: CGPath
        /// Соседняя ветка.
        let other: CGPath
        /// Голова стрелки на нашей ветке.
        let head: CGPath
        let thickness: CGFloat
    }

    static func parts(in rect: CGRect, side: ManeuverKind.Side) -> Parts {
        let w = rect.width, h = rect.height
        func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: rect.minX + w * x, y: rect.minY + h * y) }
        let split = p(0.5, 0.56)
        let left = p(0.2, 0.12), right = p(0.8, 0.12)
        let tip = side == .left ? left : right
        let far = side == .left ? right : left

        let other = CGMutablePath()
        other.move(to: split)
        other.addLine(to: far)

        let dx = tip.x - split.x, dy = tip.y - split.y
        let length = max((dx * dx + dy * dy).squareRoot(), 0.001)
        let headLength = w * 0.2
        let base = CGPoint(x: tip.x - dx / length * headLength, y: tip.y - dy / length * headLength)
        let ours = CGMutablePath()
        ours.move(to: p(0.5, 0.96))
        ours.addLine(to: split)
        ours.addLine(to: base)

        let nx = -dy / length * headLength * 0.62, ny = dx / length * headLength * 0.62
        let head = CGMutablePath()
        head.move(to: tip)
        head.addLine(to: CGPoint(x: base.x + nx, y: base.y + ny))
        head.addLine(to: CGPoint(x: base.x - nx, y: base.y - ny))
        head.closeSubpath()
        return Parts(ours: ours, other: other, head: head, thickness: max(3, w * 0.12))
    }

    /// Рисунок в контексте UIKit (выноска на карте).
    static func draw(in rect: CGRect, side: ManeuverKind.Side, color: UIColor, context cg: CGContext) {
        let parts = parts(in: rect, side: side)
        cg.saveGState()
        cg.setLineCap(.round)
        cg.setLineJoin(.round)
        cg.setStrokeColor(color.withAlphaComponent(0.4).cgColor)
        cg.setLineWidth(parts.thickness * 0.7)
        cg.addPath(parts.other)
        cg.strokePath()
        cg.setStrokeColor(color.cgColor)
        cg.setLineWidth(parts.thickness)
        cg.addPath(parts.ours)
        cg.strokePath()
        cg.setFillColor(color.cgColor)
        cg.addPath(parts.head)
        cg.fillPath()
        cg.restoreGState()
    }
}

struct ForkGlyph: View {
    /// Наша ветка.
    let side: ManeuverKind.Side
    var color: Color = Theme.onAccentFill
    var size: CGFloat = 56

    var body: some View {
        Canvas { context, canvas in
            let parts = ForkGlyphShape.parts(in: CGRect(origin: .zero, size: canvas), side: side)
            context.stroke(Path(parts.other), with: .color(color.opacity(0.4)),
                           style: StrokeStyle(lineWidth: parts.thickness * 0.7, lineCap: .round))
            context.stroke(Path(parts.ours), with: .color(color),
                           style: StrokeStyle(lineWidth: parts.thickness, lineCap: .round, lineJoin: .round))
            context.fill(Path(parts.head), with: .color(color))
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}
