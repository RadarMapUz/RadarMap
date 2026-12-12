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
    /// Нижняя граница масштаба схемы: разметка и стрелки полос рисуются с
    /// z17. Кольцо и многоуровневая развязка крупнее — их выезды не должны
    /// уйти за кадр, поэтому им граница ниже.
    static func minZoom(reason: JunctionInset.Reason?) -> Double {
        switch reason {
        case .roundabout, .multiLevel: 16.5
        default: 17.2
        }
    }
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

    /// Тема снимка: схема всегда ночная, как у Baidu, — на светлом асфальте
    /// дня белая разметка не читалась; без схемы — тема интерфейса.
    static func daylight(interface: Bool, schematic: Bool) -> Bool { schematic ? false : interface }

    /// Позади узла дальше этого — уже за камерой наклонной схемы, метры.
    static let behindMeters: Double = 30

    /// Видна ли точка схеме: не дальше `pathRadiusMeters` от узла и не
    /// дальше `behindMeters` позади него по курсу подъезда — точка за камерой
    /// проецируется наоборот и чертит линию через весь кадр.
    static func isVisible(_ point: CLLocationCoordinate2D, node: CLLocationCoordinate2D, course: Double) -> Bool {
        let (along, distance) = local(point, node: node, course: course)
        return along >= -behindMeters - 0.01 && distance <= pathRadiusMeters + 0.01
    }

    /// Видимая часть линии, обрезанная по границе: длинный отрезок подъезда
    /// начинается у нижней кромки, а не с первой вершины внутри. Отрезки
    /// дробятся по `clipStepMeters`; первый непрерывный видимый кусок.
    static func clipped(_ points: [CLLocationCoordinate2D], node: CLLocationCoordinate2D,
                        course: Double) -> [CLLocationCoordinate2D] {
        guard points.count >= 2 else { return points.filter { isVisible($0, node: node, course: course) } }
        var dense: [CLLocationCoordinate2D] = [points[0]]
        for index in 1..<points.count {
            let a = points[index - 1], b = points[index]
            let length = GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude)
            let parts = max(1, Int((length / clipStepMeters).rounded(.up)))
            for step in 1...parts {
                let t = Double(step) / Double(parts)
                dense.append(CLLocationCoordinate2D(latitude: a.latitude + (b.latitude - a.latitude) * t,
                                                    longitude: a.longitude + (b.longitude - a.longitude) * t))
            }
        }
        var run: [CLLocationCoordinate2D] = []
        for point in dense {
            if isVisible(point, node: node, course: course) {
                run.append(point)
            } else if !run.isEmpty {
                break
            }
        }
        return run
    }

    /// Шаг дробления линии при обрезке, метры.
    static let clipStepMeters: Double = 3

    private static func local(_ point: CLLocationCoordinate2D, node: CLLocationCoordinate2D,
                              course: Double) -> (along: Double, distance: Double) {
        let metersLat = 111_320.0
        let metersLon = 111_320.0 * cos(node.latitude * .pi / 180)
        let heading = course * .pi / 180
        let east = (point.longitude - node.longitude) * metersLon
        let north = (point.latitude - node.latitude) * metersLat
        return (east * sin(heading) + north * cos(heading), (east * east + north * north).squareRoot())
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
