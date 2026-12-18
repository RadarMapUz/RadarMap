//
//  LaneGlyph.swift
//  RadarMap (+ виджеты, часы)
//
//  Один рисунок полосы для всех поверхностей (этап А плана 16.12): карточка
//  манёвра телефона, ряд полос в машине (растр), врезка узла, плашка экрана
//  блокировки и Dynamic Island. До него полосы рисовались трижды и по-разному
//  — SF Symbols в карточке, растр SF Symbols в машине, свой растр во врезке, —
//  и одна полоса несла одну стрелку: «налево и разворот» показывался
//  «налево», а водитель на «прямо и направо» видел только «прямо».
//
//  Полоса — общий ствол снизу и ветки по её стрелкам. Подсвеченная ветка
//  (куда ведёт маршрут) вместе со стволом — слой `lit`, прочие ветки — слой
//  `dim`; полоса не по маршруту целиком в `dim`. Цвета слоям даёт место
//  показа: на синей карточке белый и приглушённый белый, на плашке — белый
//  и серый.
//
//  Геометрия левых веток — зеркало правых, поэтому «налево» и «направо»
//  одинаковы до точки. Разворот в правостороннем движении — слева, крючком
//  ниже развилки: так он не задевает стрелку «налево» на той же полосе.
//
//  Только CoreGraphics и SwiftUI: файл собирается и в виджеты, и в часы.
//  Чистые пути; LaneGlyphTests.
//

import SwiftUI
import CoreGraphics

nonisolated enum LaneGlyph {

    /// Куда ведёт стрелка полосы. Номера — контракт плашки (код полосы уходит
    /// в Live Activity числом): не перенумеровывать, новые — только в конец.
    enum Direction: Int, CaseIterable, Sendable {
        case straight = 0
        case slightLeft, left, sharpLeft, uturn
        case slightRight, right, sharpRight
        case mergeToLeft, mergeToRight

        /// Левая сторона ↔ правая. Разворот и «прямо» — сами себе.
        var mirrored: Direction {
            switch self {
            case .straight, .uturn: return self
            case .slightLeft:   return .slightRight
            case .left:         return .right
            case .sharpLeft:    return .sharpRight
            case .mergeToLeft:  return .mergeToRight
            case .slightRight:  return .slightLeft
            case .right:        return .left
            case .sharpRight:   return .sharpLeft
            case .mergeToRight: return .mergeToLeft
            }
        }

        var isLeft: Bool {
            switch self {
            case .slightLeft, .left, .sharpLeft, .mergeToLeft: return true
            default: return false
            }
        }
    }

    /// Код полосы: её стрелки и подсвеченная (nil — полоса не по маршруту).
    /// Одним числом (`raw`) — так он едет в состоянии плашки.
    struct Code: Hashable, Sendable {
        let arrows: Set<Direction>
        let lit: Direction?

        /// Полоса без стрелок — «прямо» (как `none` у OSRM): пустая клетка в
        /// ряду читается поломкой. Подсвеченная стрелка всегда среди стрелок.
        init(arrows: Set<Direction>, lit: Direction? = nil) {
            let set: Set<Direction> = arrows.isEmpty ? [.straight] : arrows
            self.arrows = lit.map { set.union([$0]) } ?? set
            self.lit = lit
        }

        /// Биты 0…9 — стрелки (`Direction.rawValue`), 10…13 — подсвеченная + 1.
        init(raw: Int) {
            let arrows = Set(Direction.allCases.filter { raw & (1 << $0.rawValue) != 0 })
            let lit = (raw >> Code.litShift) & 0xF
            self.init(arrows: arrows, lit: lit > 0 ? Direction(rawValue: lit - 1) : nil)
        }

        var raw: Int {
            let bits = arrows.reduce(0) { $0 | 1 << $1.rawValue }
            return bits | ((lit.map { $0.rawValue + 1 } ?? 0) << Code.litShift)
        }

        static let litShift = 10
    }

    enum Layer: Sendable { case lit, dim }

    // MARK: - Геометрия (единичный квадрат, y вниз)

    /// Толщина линии, голова стрелки, развилка и низ ствола — доли стороны.
    /// Повороты уходят вбок ниже головы «прямо»: головы соседних стрелок
    /// одной полосы не касаются (до 18.12 «направо» вставало вровень с «прямо»).
    static let lineWidth: CGFloat = 0.15
    static let headLength: CGFloat = 0.24
    static let headHalfWidth: CGFloat = 0.16
    static let forkY: CGFloat = 0.66
    static let footY: CGFloat = 0.92
    static let axisX: CGFloat = 0.5

    /// Ветка: осевая линия от ствола до основания головы и направление головы.
    struct Branch {
        let start: CGPoint
        let line: CGPath
        let base: CGPoint
        let heading: CGVector
    }

    private static func unit(_ dx: CGFloat, _ dy: CGFloat) -> CGVector {
        let length = max(hypot(dx, dy), 0.0001)
        return CGVector(dx: dx / length, dy: dy / length)
    }

    /// Ветка стрелки. Левые — отражение правых по оси ствола.
    static func branch(_ direction: Direction) -> Branch {
        if direction.isLeft {
            let right = branch(direction.mirrored)
            var flip = CGAffineTransform(translationX: 2 * axisX, y: 0).scaledBy(x: -1, y: 1)
            return Branch(start: right.start.applying(flip),
                          line: right.line.copy(using: &flip) ?? right.line,
                          base: right.base.applying(flip),
                          heading: CGVector(dx: -right.heading.dx, dy: right.heading.dy))
        }
        let fork = CGPoint(x: axisX, y: forkY)
        let line = CGMutablePath()
        line.move(to: fork)
        switch direction {
        case .straight:
            let base = CGPoint(x: axisX, y: 0.30)
            line.addLine(to: base)
            return Branch(start: fork, line: line, base: base, heading: unit(0, -1))
        case .slightRight:
            let control = CGPoint(x: axisX, y: 0.56), base = CGPoint(x: 0.74, y: 0.44)
            line.addQuadCurve(to: base, control: control)
            return Branch(start: fork, line: line, base: base, heading: unit(1, -0.62))
        case .right:
            let control = CGPoint(x: axisX, y: 0.50), base = CGPoint(x: 0.68, y: 0.50)
            line.addQuadCurve(to: base, control: control)
            return Branch(start: fork, line: line, base: base, heading: unit(1, 0))
        case .sharpRight:
            let base = CGPoint(x: 0.72, y: 0.60)
            line.addCurve(to: base, control1: CGPoint(x: axisX, y: 0.46), control2: CGPoint(x: 0.62, y: 0.46))
            return Branch(start: fork, line: line, base: base, heading: unit(1, 1))
        case .mergeToRight:
            let base = CGPoint(x: 0.80, y: 0.38)
            line.addCurve(to: base, control1: CGPoint(x: axisX, y: 0.52), control2: CGPoint(x: 0.80, y: 0.54))
            return Branch(start: fork, line: line, base: base, heading: unit(0, -1))
        case .uturn:
            // Крючок ниже развилки: вверх по стволу, дугой налево, вниз.
            let start = CGPoint(x: axisX, y: 0.88), radius: CGFloat = 0.13
            let centre = CGPoint(x: axisX - radius, y: 0.77)
            let base = CGPoint(x: axisX - 2 * radius, y: 0.77)
            let hook = CGMutablePath()
            hook.move(to: start)
            hook.addLine(to: CGPoint(x: axisX, y: centre.y))
            hook.addArc(center: centre, radius: radius, startAngle: 0, endAngle: .pi, clockwise: true)
            return Branch(start: start, line: hook, base: base, heading: unit(0, 1))
        case .slightLeft, .left, .sharpLeft, .mergeToLeft:
            return branch(direction.mirrored)   // недостижимо: левые отражены выше
        }
    }

    /// Разворот — единственная стрелка полосы: высокий крючок со своим
    /// стволом правее оси, иначе низкий крючок сидит на огрызке ствола.
    static func loneUturn() -> Branch {
        let stemX: CGFloat = 0.62, radius: CGFloat = 0.18, top: CGFloat = 0.40
        let line = CGMutablePath()
        line.move(to: CGPoint(x: stemX, y: footY))
        line.addLine(to: CGPoint(x: stemX, y: top))
        line.addArc(center: CGPoint(x: stemX - radius, y: top), radius: radius,
                    startAngle: 0, endAngle: .pi, clockwise: true)
        let base = CGPoint(x: stemX - 2 * radius, y: 0.50)
        line.addLine(to: base)
        return Branch(start: CGPoint(x: stemX, y: footY), line: line, base: base, heading: unit(0, 1))
    }

    /// Голова стрелки — треугольник на основании ветки.
    static func head(_ branch: Branch) -> CGPath {
        let h = branch.heading, b = branch.base
        let normal = CGVector(dx: -h.dy * headHalfWidth, dy: h.dx * headHalfWidth)
        let path = CGMutablePath()
        path.addLines(between: [CGPoint(x: b.x + normal.dx, y: b.y + normal.dy),
                                CGPoint(x: b.x + h.dx * headLength, y: b.y + h.dy * headLength),
                                CGPoint(x: b.x - normal.dx, y: b.y - normal.dy)])
        path.closeSubpath()
        return path
    }

    private static func stroked(_ line: CGPath) -> CGPath {
        line.copy(strokingWithWidth: lineWidth, lineCap: .round, lineJoin: .round, miterLimit: 10)
    }

    /// Стрелки слоя: подсвеченная — в `lit`, прочие — в `dim`; без
    /// подсветки всё в `dim`. Ствол — со слоем подсвеченной стрелки.
    static func directions(_ code: Code, layer: Layer) -> [Direction] {
        let all = Direction.allCases.filter(code.arrows.contains)
        switch layer {
        case .lit: return code.lit.map { [$0] } ?? []
        case .dim: return all.filter { $0 != code.lit }
        }
    }

    /// Контур слоя в единичном квадрате; nil — слой пуст.
    /// Насколько поднять повороты: без стрелки вверх на полосе им незачем
    /// уступать место голове «прямо», и низкий поворот читается огрызком.
    static func lift(_ code: Code) -> CGFloat {
        code.arrows.contains { [.straight, .mergeToLeft, .mergeToRight].contains($0) } ? 0 : 0.2
    }

    /// Ветка на полосе: разворот всегда внизу, прочие подняты на `lift`.
    static func branch(_ direction: Direction, in code: Code) -> Branch {
        if code.arrows == [.uturn] { return loneUturn() }
        let plain = branch(direction)
        let dy = lift(code)
        guard direction != .uturn, dy > 0 else { return plain }
        var up = CGAffineTransform(translationX: 0, y: -dy)
        return Branch(start: plain.start.applying(up), line: plain.line.copy(using: &up) ?? plain.line,
                      base: plain.base.applying(up), heading: plain.heading)
    }

    static func unitOutline(_ code: Code, layer: Layer) -> CGPath? {
        let lone = code.arrows == [.uturn]
        let branches = directions(code, layer: layer).map { branch($0, in: code) }
        let trunkInLayer = (layer == .lit) == (code.lit != nil)
        var pieces = branches.flatMap { [stroked($0.line), head($0)] }
        if trunkInLayer && !lone {
            let top = Direction.allCases.filter(code.arrows.contains).map { branch($0, in: code).start.y }.min() ?? forkY
            let trunk = CGMutablePath()
            trunk.move(to: CGPoint(x: axisX, y: footY))
            trunk.addLine(to: CGPoint(x: axisX, y: top))
            pieces.append(stroked(trunk))
        }
        // Объединение, а не addPath: у обведённых частей разный обход, и в
        // перекрытиях nonzero давал бы прозрачные дыры (как в CameraGlyph).
        guard let first = pieces.first else { return nil }
        return pieces.dropFirst().reduce(first) { $0.union($1) }
    }

    /// Квадрат рисунка по центру `rect`.
    static func square(in rect: CGRect) -> CGRect {
        let side = min(rect.width, rect.height)
        return CGRect(x: rect.midX - side / 2, y: rect.midY - side / 2, width: side, height: side)
    }

    /// Контур слоя в `rect` (квадрат по центру).
    static func outline(_ code: Code, layer: Layer, in rect: CGRect) -> CGPath? {
        guard let path = unitOutline(code, layer: layer) else { return nil }
        let box = square(in: rect)
        var transform = CGAffineTransform(translationX: box.minX, y: box.minY).scaledBy(x: box.width, y: box.height)
        return path.copy(using: &transform)
    }

    /// Растр (CarPlay, врезка узла): сначала приглушённое, сверху подсвеченное.
    static func draw(_ code: Code, in cg: CGContext, rect: CGRect, lit: CGColor, dim: CGColor) {
        for (layer, color) in [(Layer.dim, dim), (Layer.lit, lit)] {
            guard let path = outline(code, layer: layer, in: rect) else { continue }
            cg.addPath(path)
            cg.setFillColor(color)
            cg.fillPath()
        }
    }
}

/// Слой полосы формой — цвет из fill/foregroundStyle.
struct LaneGlyphShape: Shape {
    let code: LaneGlyph.Code
    let layer: LaneGlyph.Layer

    func path(in rect: CGRect) -> Path {
        LaneGlyph.outline(code, layer: layer, in: rect).map(Path.init) ?? Path()
    }
}

/// Полоса целиком: приглушённые ветки и поверх — подсвеченная со стволом.
/// Своей подписи для VoiceOver нет — её даёт ряд (номер полосы, подходит ли).
struct LaneGlyphView: View, Equatable {
    let code: LaneGlyph.Code
    let lit: Color
    let dim: Color

    var body: some View {
        ZStack {
            LaneGlyphShape(code: code, layer: .dim).fill(dim)
            LaneGlyphShape(code: code, layer: .lit).fill(lit)
        }
        .aspectRatio(1, contentMode: .fit)
    }
}
