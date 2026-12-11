//
//  ForkGlyph.swift
//  RadarMap
//
//  Значок развилки в карточке манёвра: ствол и две ветки, наша — толстой
//  линией со стрелкой, соседняя — бледной. Стрелка «↗» читалась как
//  «сверните направо в переулок», а на развилке водитель выбирает ветку.
//

import SwiftUI

struct ForkGlyph: View {
    /// Наша ветка.
    let side: ManeuverKind.Side
    var color: Color = Theme.onAccentFill
    var size: CGFloat = 56

    var body: some View {
        Canvas { context, canvas in
            let w = canvas.width, h = canvas.height
            let split = CGPoint(x: w * 0.5, y: h * 0.56)
            let left = CGPoint(x: w * 0.2, y: h * 0.12)
            let right = CGPoint(x: w * 0.8, y: h * 0.12)
            let ours = side == .left ? left : right
            let theirs = side == .left ? right : left
            let thick = max(3, w * 0.12)

            var other = Path()
            other.move(to: split)
            other.addLine(to: theirs)
            context.stroke(other, with: .color(color.opacity(0.4)),
                           style: StrokeStyle(lineWidth: thick * 0.7, lineCap: .round))

            var stem = Path()
            stem.move(to: CGPoint(x: w * 0.5, y: h * 0.96))
            stem.addLine(to: split)
            // Ветка короче на голову стрелки: голова дорисовывается отдельно.
            let dx = ours.x - split.x, dy = ours.y - split.y
            let length = max((dx * dx + dy * dy).squareRoot(), 0.001)
            let head = w * 0.2
            let base = CGPoint(x: ours.x - dx / length * head, y: ours.y - dy / length * head)
            stem.addLine(to: base)
            context.stroke(stem, with: .color(color),
                           style: StrokeStyle(lineWidth: thick, lineCap: .round, lineJoin: .round))

            let nx = -dy / length * head * 0.62, ny = dx / length * head * 0.62
            var arrow = Path()
            arrow.move(to: ours)
            arrow.addLine(to: CGPoint(x: base.x + nx, y: base.y + ny))
            arrow.addLine(to: CGPoint(x: base.x - nx, y: base.y - ny))
            arrow.closeSubpath()
            context.fill(arrow, with: .color(color))
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}
