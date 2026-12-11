//
//  ForkBranch.swift
//  RadarMap
//
//  Куда уходит соседняя ветка развилки. «Держитесь правее на улицу Беруни»
//  на развилке в 10° водитель не понимает: дорога выглядит прямой, правее —
//  чего? Строка «улица Навои — левее» называет то, что он видит: по чему
//  едет сейчас и что останется в стороне.
//
//  Называем только доказанное своей сетью дорог: у узла есть дорога с именем
//  той, по которой едем, и её точка впереди лежит на луче соседнего выхода —
//  не дальше нескольких метров вбок и ближе к нему, чем к нашему. Не
//  доказали — строки нет.
//

import CoreLocation

nonisolated enum ForkBranch {

    enum Side: Equatable, Sendable { case left, right }

    struct Other: Equatable, Sendable {
        /// Имя OSM соседней ветки — та же улица, по которой едем к развилке.
        let name: String
        let side: Side
    }

    /// Соседняя ветка развилки. `course` — курс подъезда; `deviation` и
    /// `rivals` — наш выход и прочие выходы узла от курса (ManeuverRule.Node);
    /// `approachName` — улица, по которой едем; `takenName` — улица после
    /// развилки; `roads` — своя сеть у узла.
    static func other(node: CLLocationCoordinate2D, course: Double, deviation: Double, rivals: [Double],
                      approachName: String, takenName: String, roads: [RoadLine]) -> Other? {
        let approach = approachName.trimmingCharacters(in: .whitespaces)
        guard !approach.isEmpty, !RouteService.sameStreet(takenName, approach),
              let rival = rivals.min(by: { abs(ManeuverRule.signed($0 - deviation)) < abs(ManeuverRule.signed($1 - deviation)) })
        else { return nil }
        let ours = course + deviation
        let theirs = course + rival
        let proven = roads.contains { road in
            RouteService.sameStreet(road.name, approach) && road.points.contains { point in
                let distance = GeoMath.fastDistance(node.latitude, node.longitude, point.latitude, point.longitude)
                guard distance >= AppConfig.forkBranchProbeMinMeters,
                      distance <= AppConfig.forkBranchProbeMaxMeters else { return false }
                let bearing = GeoMath.bearing(from: node, to: point)
                // Вбок от луча, метры: точка позади луча (угол больше 90°) не годится.
                func lateral(_ ray: Double) -> Double? {
                    let off = abs(ManeuverRule.signed(bearing - ray))
                    return off < 90 ? distance * sin(off * .pi / 180) : nil
                }
                guard let toTheirs = lateral(theirs) else { return false }
                return toTheirs <= AppConfig.forkBranchLateralMeters && toTheirs < (lateral(ours) ?? .infinity)
            }
        }
        guard proven else { return nil }
        return Other(name: approach, side: ManeuverRule.signed(rival - deviation) < 0 ? .left : .right)
    }

    /// «улица Навои — левее»: улица в именительном падеже языка приложения.
    static func caption(_ other: Other, language: String) -> String {
        let street = StreetName.display(other.name, language: language, grammaticalCase: .nominative)
        return other.side == .left
            ? String(format: String(localized: "%@ — левее"), street)
            : String(format: String(localized: "%@ — правее"), street)
    }
}
