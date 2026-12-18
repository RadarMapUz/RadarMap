//
//  LaneGlyphTests.swift
//  RadarMapTests
//
//  Один рисунок полос (Shared/LaneGlyph): у каждой стрелки и у каждого
//  сочетания стрелок на полосе есть рисунок, «налево» — точное зеркало
//  «направо», код полосы переживает дорогу в плашку, а подсвечивается та
//  стрелка, по которой ведёт маршрут.
//

import CoreGraphics
import XCTest
@testable import RadarMap

final class LaneGlyphTests: XCTestCase {

    private let rect = CGRect(x: 0, y: 0, width: 48, height: 48)

    /// Все стрелки, которые OSRM даёт в `lanes[].indications`.
    private let osrm = ["none", "straight", "slight left", "left", "sharp left", "uturn",
                        "slight right", "right", "sharp right", "merge to left", "merge to right"]

    private func area(_ path: CGPath?) -> Int {
        guard let path else { return 0 }
        var hits = 0
        for y in 0..<48 {
            for x in 0..<48 where path.contains(CGPoint(x: Double(x) + 0.37, y: Double(y) + 0.61)) {
                hits += 1
            }
        }
        return hits
    }

    func testEveryOSRMIndicationHasADirection() {
        let arrows = osrm.compactMap(LaneArrow.fromOSRM)
        XCTAssertEqual(arrows.count, osrm.count)
        XCTAssertEqual(Set(arrows.map(\.glyph)), Set(LaneGlyph.Direction.allCases), "у каждой стрелки свой рисунок")
    }

    /// Каждая полоса до трёх стрелок (больше в `turn:lanes` Ташкента не
    /// встречается) — непустой рисунок, подсвечена она или нет; подсвеченная
    /// ветка видна отдельно от приглушённых.
    func testEveryCombinationDrawsSomething() {
        let all = LaneGlyph.Direction.allCases
        var combos: [Set<LaneGlyph.Direction>] = all.map { [$0] }
        for i in all.indices {
            for j in all.indices where j > i {
                combos.append([all[i], all[j]])
                for k in all.indices where k > j { combos.append([all[i], all[j], all[k]]) }
            }
        }
        for arrows in combos {
            let off = LaneGlyph.Code(arrows: arrows)
            XCTAssertGreaterThan(area(LaneGlyph.outline(off, layer: .dim, in: rect)), 0, "\(arrows)")
            XCTAssertNil(LaneGlyph.outline(off, layer: .lit, in: rect), "полоса не по маршруту — без подсветки")
            for lit in arrows {
                let on = LaneGlyph.Code(arrows: arrows, lit: lit)
                XCTAssertGreaterThan(area(LaneGlyph.outline(on, layer: .lit, in: rect)), 0, "\(arrows) → \(lit)")
                if arrows.count > 1 {
                    XCTAssertGreaterThan(area(LaneGlyph.outline(on, layer: .dim, in: rect)), 0, "\(arrows) → \(lit)")
                }
            }
        }
    }

    /// «Налево» — отражённое «направо» до пикселя: у рисунков нет своей
    /// левой геометрии, которая могла бы разъехаться с правой.
    func testLeftIsTheMirrorOfRight() {
        for direction in LaneGlyph.Direction.allCases where direction.isLeft {
            for layer in [LaneGlyph.Layer.lit, .dim] {
                let left = LaneGlyph.outline(LaneGlyph.Code(arrows: [direction], lit: direction), layer: layer, in: rect)
                let right = LaneGlyph.outline(LaneGlyph.Code(arrows: [direction.mirrored], lit: direction.mirrored),
                                              layer: layer, in: rect)
                var mismatches = 0, filled = 0
                for y in 0..<48 {
                    for x in 0..<48 {
                        let point = CGPoint(x: Double(x) + 0.37, y: Double(y) + 0.61)
                        let mirror = CGPoint(x: rect.width - point.x, y: point.y)
                        let a = left?.contains(point) ?? false
                        let b = right?.contains(mirror) ?? false
                        if a != b { mismatches += 1 }
                        if a { filled += 1 }
                    }
                }
                XCTAssertEqual(mismatches, 0, "\(direction) \(layer)")
                if layer == .lit { XCTAssertGreaterThan(filled, 0, "\(direction)") }
            }
        }
        XCTAssertEqual(Set(LaneGlyph.Direction.allCases.map(\.mirrored)), Set(LaneGlyph.Direction.allCases))
    }

    func testRawCodeRoundTrips() {
        for direction in LaneGlyph.Direction.allCases {
            let codes = [LaneGlyph.Code(arrows: [direction]),
                         LaneGlyph.Code(arrows: [direction, .straight], lit: direction),
                         LaneGlyph.Code(arrows: Set(LaneGlyph.Direction.allCases), lit: direction)]
            for code in codes { XCTAssertEqual(LaneGlyph.Code(raw: code.raw), code) }
        }
        XCTAssertEqual(LaneGlyph.Code(raw: 0).arrows, [.straight], "полоса без стрелок — прямо, а не пустая клетка")
        XCTAssertEqual(LaneGlyph.Code(arrows: [.left], lit: .straight).arrows, [.left, .straight],
                       "подсвеченная стрелка всегда на полосе")
    }

    /// Подсвечивается то, куда ведёт маршрут, а не первая стрелка полосы.
    func testLitArrowFollowsTheManeuver() {
        let leftAndU = LaneHint(arrows: [.uturn, .left], isValid: true)
        XCTAssertEqual(leftAndU.litArrow(for: .left), .left, "налево, а не разворот: у обоих сторона левая")
        XCTAssertEqual(leftAndU.litArrow(for: .uturn), .uturn)
        let leftAndStraight = LaneHint(arrows: [.left, .straight], isValid: true)
        XCTAssertEqual(leftAndStraight.litArrow(for: .straight), .straight, "прямой проезд — «прямо»")
        XCTAssertEqual(leftAndStraight.litArrow(for: .sharpLeft), .left, "крутой налево — по стороне")
        XCTAssertNil(LaneHint(arrows: [.right], isValid: false).litArrow(for: .right))
        let code = LaneHint(arrows: [.straight, .right], isValid: true).glyph(for: .right)
        XCTAssertEqual(code.arrows, [.straight, .right])
        XCTAssertEqual(code.lit, .right)
    }

    /// Ствол — со слоем подсвеченной стрелки: у полосы по маршруту он
    /// белый, а не серый под белой веткой.
    func testTrunkGoesWithTheLitArrow() {
        let code = LaneGlyph.Code(arrows: [.straight, .right], lit: .right)
        let foot = CGPoint(x: rect.midX, y: rect.height * 0.9)
        XCTAssertTrue(LaneGlyph.outline(code, layer: .lit, in: rect)?.contains(foot) ?? false)
        XCTAssertFalse(LaneGlyph.outline(code, layer: .dim, in: rect)?.contains(foot) ?? true)
        let off = LaneGlyph.Code(arrows: [.straight, .right])
        XCTAssertTrue(LaneGlyph.outline(off, layer: .dim, in: rect)?.contains(foot) ?? false)
    }

    /// Головы разных стрелок одной полосы не касаются (18.12: «прямо» над
    /// «направо» сливались в одну кляксу), а рисунок не выходит за клетку.
    func testHeadsOfOneLaneStayApartAndInside() {
        let pairs: [Set<LaneGlyph.Direction>] = [
            [.straight, .right], [.straight, .left], [.straight, .slightRight], [.straight, .slightLeft],
            [.straight, .sharpRight], [.left, .straight, .right], [.left, .uturn], [.straight, .mergeToRight]]
        for arrows in pairs {
            let code = LaneGlyph.Code(arrows: arrows)
            let heads = arrows.map { LaneGlyph.head(LaneGlyph.branch($0, in: code)) }
            for i in heads.indices {
                for j in heads.indices where j > i {
                    XCTAssertTrue(heads[i].intersection(heads[j]).isEmpty, "\(arrows)")
                }
            }
        }
        let unit = CGRect(x: -0.02, y: -0.02, width: 1.04, height: 1.04)
        for direction in LaneGlyph.Direction.allCases {
            for arrows in [[direction], [direction, .straight]] as [Set<LaneGlyph.Direction>] {
                let code = LaneGlyph.Code(arrows: arrows, lit: direction)
                for layer in [LaneGlyph.Layer.lit, .dim] {
                    guard let box = LaneGlyph.unitOutline(code, layer: layer)?.boundingBoxOfPath else { continue }
                    XCTAssertTrue(unit.contains(box), "\(arrows) \(layer): \(box)")
                }
            }
        }
    }
}
