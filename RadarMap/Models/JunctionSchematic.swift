//
//  JunctionSchematic.swift
//  RadarMap
//
//  Схема узла во врезке (пункт 7 разбора Amap, прототип 12.12): тот же снимок
//  нашей карты, но видом схемы, как у Baidu, — только асфальт, разметка,
//  стрелки полос, стоп-линии и светофоры, зелёные разделители и вода; без
//  домов, подписей, значков и кварталов. Наклон и камера со стороны подъезда,
//  наш путь — лентой в ширину полосы. Геометрия — настоящая, из наших тайлов:
//  нарисованную «как в учебнике» схему владелец убрал 21.10.
//  Чистое правило — JunctionSchematicTests.
//

import CoreLocation

nonisolated enum JunctionSchematic {
    /// Наклон камеры схемы, градусы.
    static let pitch: Double = 55
    /// Масштаб не дальше этого: разметка и стрелки полос рисуются с z17.
    static let zoom: Double = 17.2
    /// Центр снимка впереди узла, метры: подъезд внизу, выезды в глубине.
    static let centreAheadMeters: Double = 25
    /// Линия пути на схеме — не дальше этого от узла, метры.
    static let pathRadiusMeters: Double = 230
    /// Ширина ленты пути на схеме — одна полоса, метры.
    static let ribbonMeters: Double = 5

    /// Слои карты, которые выживают на схеме.
    private static let keptSourceLayers: Set<String> = ["roads", "transportation", "surface", "markings",
                                                         "paint", "arrows", "water", "park"]
    private static let droppedIDs: Set<String> = ["radar-asphalt-grain", "radar-speed-bump", "radar-exit-sign",
                                                  "radar-oneway", "radar-barrier-3d", "radar-bridge-shadow",
                                                  "radar-bridge-shadow-up"]

    /// Позади узла дальше этого — уже за камерой наклонной схемы, метры.
    static let behindMeters: Double = 30

    /// Точки линии, которые схема может нарисовать: не дальше `pathRadiusMeters`
    /// от узла и не дальше `behindMeters` позади него по курсу подъезда —
    /// точка за камерой проецируется наоборот и чертит линию через весь кадр.
    static func visible(_ points: [CLLocationCoordinate2D], node: CLLocationCoordinate2D,
                        course: Double) -> [CLLocationCoordinate2D] {
        let metersLat = 111_320.0
        let metersLon = 111_320.0 * cos(node.latitude * .pi / 180)
        let heading = course * .pi / 180
        return points.filter { point in
            let east = (point.longitude - node.longitude) * metersLon
            let north = (point.latitude - node.latitude) * metersLat
            let along = east * sin(heading) + north * cos(heading)
            return along >= -behindMeters && (east * east + north * north).squareRoot() <= pathRadiusMeters
        }
    }

    static func keeps(id: String, type: String, sourceLayer: String?) -> Bool {
        if type == "background" { return true }
        if droppedIDs.contains(id) { return false }
        if id.hasPrefix("radar-tree") || id.hasPrefix("radar-building") || id.hasPrefix("radar-house") { return false }
        if id == "landcover-grass" || id == "landcover-grass-park" { return true }
        guard let sourceLayer, keptSourceLayers.contains(sourceLayer) else { return false }
        switch type {
        case "symbol":
            return id == "radar-arrows" || id.hasPrefix("radar-signal")
        case "fill-extrusion", "circle":
            return false
        default:
            return true
        }
    }
}
