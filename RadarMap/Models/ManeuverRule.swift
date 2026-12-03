//
//  ManeuverRule.swift
//  RadarMap
//
//  Объявлять ли шаг OSRM без стороны (`continue`, `new name`, `turn straight`,
//  `fork straight`) — по геометрии узла: очевидный выход молчит, неочевидный
//  объявляется всегда (М2 плана 03.12, ManeuverRuleTests).
//

import Foundation

nonisolated enum ManeuverRule {

    /// Класс манёвра по углу выхода от прямого.
    enum Grade: Equatable, Sendable {
        /// < 25°, рядом соперник: «держитесь левее/правее».
        case keep
        /// 25–60°: «плавно».
        case slight
        /// 60–135°: «поверните».
        case turn
        /// > 135°: «круто».
        case sharp
    }

    enum Side: Equatable, Sendable {
        case left, right
    }

    enum Verdict: Equatable, Sendable {
        /// Слово движка как есть: шаг со стороной, разворот, кольцо, прибытие —
        /// или геометрии узла в ответе нет.
        case engine
        /// Очевидное продолжение.
        case silent
        case announce(Grade, Side)
    }

    /// Узел манёвра: углы — от курса подъезда, −180…180, плюс — вправо.
    struct Node: Equatable, Sendable {
        /// Наш выход.
        let deviation: Double
        /// Прочие выходы, куда можно въехать (без дороги, по которой приехали).
        let rivals: [Double]
    }

    /// Узел из полей OSRM. nil — геометрии не хватает: нет `in`/`out` или
    /// курсов, номер вне списка.
    static func node(bearingBefore: Double?, bearingAfter: Double?, bearings: [Int]?,
                     entry: [Bool]?, inIndex: Int?, outIndex: Int?) -> Node? {
        guard let bearings, let inIndex, let outIndex,
              bearings.indices.contains(inIndex), bearings.indices.contains(outIndex), inIndex != outIndex
        else { return nil }
        let before = bearingBefore ?? Double(bearings[inIndex]) + 180
        let after = bearingAfter ?? Double(bearings[outIndex])
        var rivals: [Double] = []
        for index in bearings.indices where index != inIndex && index != outIndex {
            if let entry, entry.indices.contains(index), !entry[index] { continue }
            rivals.append(signed(Double(bearings[index]) - before))
        }
        return Node(deviation: signed(after - before), rivals: rivals)
    }

    /// Решение по шагу. `sameName` — улица после манёвра та же, что до него;
    /// `lineBend` — излом самой линии маршрута в широком окне (TurnBend.Measure.wide).
    static func decide(type: String, modifier: String?, node: Node?,
                       sameName: Bool, lineBend: Double? = nil) -> Verdict {
        let isStay = type == "continue" || type == "new name"
        let candidate: Bool
        switch type {
        case "continue", "new name":     candidate = modifier != "uturn"
        case "turn", "end of road", "fork": candidate = modifier == nil || modifier == "straight"
        default:                         candidate = false
        }
        guard candidate, let node else { return .engine }
        if isObvious(node, sameName: sameName) { return .silent }

        let deviation = node.deviation
        let grade = grade(abs(deviation))
        // «Ступенька» своей улицы (Seul: налево и сразу направо) — линия в
        // широком окне прямая, водитель едет прямо (TurnBend, 29.E).
        if grade != .keep, isStay, sameName, let lineBend,
           abs(lineBend) < AppConfig.maneuverObviousMaxDegrees {
            return .silent
        }
        let side: Side
        if grade == .keep, let nearest = node.rivals.min(by: { abs($0 - deviation) < abs($1 - deviation) }),
           nearest != deviation {
            side = nearest > deviation ? .left : .right
        } else {
            side = deviation < 0 ? .left : .right
        }
        return .announce(grade, side)
    }

    /// Очевидное продолжение: почти прямо, а ближайший к прямому соперник
    /// уходит намного круче — или та же улица, самая прямая, без соперника рядом.
    static func isObvious(_ node: Node, sameName: Bool) -> Bool {
        let ours = abs(node.deviation)
        let straightestRival = node.rivals.map(abs).min() ?? .infinity
        if ours < AppConfig.maneuverObviousMaxDegrees,
           straightestRival - ours >= AppConfig.maneuverRivalMarginDegrees {
            return true
        }
        guard sameName else { return false }
        let closest = node.rivals.map { abs(signed($0 - node.deviation)) }.min() ?? .infinity
        return closest >= AppConfig.maneuverRivalMarginDegrees && ours <= straightestRival
    }

    static func grade(_ angle: Double) -> Grade {
        if angle < AppConfig.maneuverObviousMaxDegrees { return .keep }
        if angle < AppConfig.maneuverSlightMaxDegrees { return .slight }
        if angle <= AppConfig.maneuverTurnMaxDegrees { return .turn }
        return .sharp
    }

    /// Те же слова OSRM, которыми приложение уже умеет говорить: фраза,
    /// стрелка, записанный голос и край ряда берутся из них.
    static func osrmWords(_ grade: Grade, _ side: Side) -> (type: String, modifier: String) {
        let way = side == .left ? "left" : "right"
        switch grade {
        case .keep:   return ("fork", "slight " + way)
        case .slight: return ("turn", "slight " + way)
        case .turn:   return ("turn", way)
        case .sharp:  return ("turn", "sharp " + way)
        }
    }

    static func signed(_ angle: Double) -> Double {
        let value = (angle + 540).truncatingRemainder(dividingBy: 360) - 180
        return value == -180 ? 180 : value
    }
}
