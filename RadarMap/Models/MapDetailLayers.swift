//
//  MapDetailLayers.swift
//  RadarMap
//
//  Решение MapDetailPolicy → слои стиля (29.H): какие спрятать, какие
//  показать поверх режима «в поездке». Отдельно от движка, чтобы проверить
//  тестом главное: ни камеры, ни маршрут, ни события дороги, ни пробки в эти
//  списки не попадают никогда. Слоя нет в стиле — карта его пропускает.
//

import Foundation

nonisolated enum MapDetailLayers {

    /// «Не дорога»: подземные пешеходные переходы и тротуары (широкие
    /// фиолетовые полосы поперёк проспекта — «убери тоннели», 12.10),
    /// деревья и тени, зерно асфальта, имена арыков (у
    /// моста ложились наискось поперёк проспекта, CarPlay 13.10). Подписи
    /// дорожек (`highway-name-path`) прячет режим «в поездке» сам.
    /// Тени у подножия домов (`building-ground-shadow`) здесь нет с 29.F:
    /// это часть объёма, а не «не дорога» — без неё дом под наклоном висит
    /// над землёй «пластиковым» кубом; гаснет только с объёмом на горячем
    /// телефоне (EngineMapView.hotHiddenLayers).
    static let decor = [
        "tunnel-path-steps-casing", "tunnel-path-steps", "tunnel-path",
        "bridge-path-shadow", "bridge-path-casing", "bridge-path-steps", "bridge-path",
        "highway-path-steps-casing", "highway-path", "highway-path-steps",
        // Автомобильный тоннель в поездке виден (владелец, 14.11): маршрут через
        // тоннель Бунёдкора иначе шёл по парку без дороги под ним.
        "trees", "radar-tree-shadow", "radar-tree", "radar-tree-light", "radar-tree-3d", "radar-barrier-3d",
        "radar-asphalt-grain",
        "waterway-name",
    ]
    /// Плоские кроны и узор крон на газоне (Р5): в машине — и на ходу, и в
    /// «Вождении 3D». Объёмных деревьев и тени крон здесь нет (`carTrees3D`).
    static let flatTrees = ["trees", "radar-tree", "radar-tree-light"]
    /// Объёмные деревья и тень кроны — в машине никогда: деревья там только
    /// плоские. Тень досаженных крон без объёма лежала бы тёмным пятном без
    /// кроны (make_style: у planted тень с TREE_3D_FROM).
    static let carTrees3D = ["radar-tree-3d", "radar-tree-shadow"]
    /// Ориентиры машины — первый ряд основы с фильтром `landmarkLayer`.
    static let landmarkRow = "poi-level-1"
    /// Ориентиры телефона в поездке (план 16.12, Ж): «Места» на ходу прячет
    /// режим «в поездке», а мечеть, больница и торговый центр остаются — копией
    /// первого ряда с тем же фильтром, что у машины (`landmarkLayer`).
    static let tripLandmarks = "radar-landmarks"
    /// Подписи улиц основы — их шаг, отступ и ключ раскладки машина меняет (Р5).
    static let carStreetLabels = ["highway-name-major", "highway-name-minor"]
    /// Плоские кроны, которые машина продлевает ближе TREE_3D_FROM.
    static let carCrowns = ["radar-tree", "radar-tree-light"]
    /// Все слои, чьи свойства (не видимость) машина меняет на смене решения
    /// (EngineCarScale.Detail). Камер и маршрута здесь нет.
    static let carDetailLayers = carStreetLabels + [landmarkRow] + carCrowns

    /// Ряды значков заведений основы — по порядку важности.
    static let placeRows = ["poi-level-1", "poi-level-2", "poi-level-3"]
    /// Ориентиры города (make_style ORIENTATION_LAYERS, 11.12): метро и его
    /// входы, вокзалы, стадионы, торговые центры, базары. Видны всегда, когда
    /// видны заведения: показать ларёк и спрятать метро рядом с ним — карта,
    /// по которой место не узнать.
    static let orientation = ["poi-landmark", "poi-sight", "poi-railway", "poi-metro-entrance"]
    static let houseNumbers = ["housenumber"]
    /// Заправки слоя тайлов (все в кадре).
    static let fuel = ["radar-poi-fuel"]
    /// Контуры стоянок и разметка мест.
    static let parkingAreas = ["radar-parking", "radar-parking-kerb", "radar-parking-stall"]
    /// Значки парковок слоя тайлов.
    static let parkingIcons = ["radar-poi-parking"]

    /// Все слои, которыми распоряжается решение: видимость остальных оно не
    /// трогает.
    static let managed: Set<String> = Set(decor + placeRows + orientation + houseNumbers + fuel + parkingAreas
                                          + parkingIcons + [tripLandmarks])

    /// Экран машины и плитка (40J, исследование 40F, D11–D12). Подземные
    /// переходы и дорожки — и стоя: на каждом светофоре сиреневые полосы
    /// поперёк проспекта появлялись и гасли при трогании.
    static let carPaths = [
        "tunnel-path-steps-casing", "tunnel-path-steps", "tunnel-path",
        "bridge-path-shadow", "bridge-path-casing", "bridge-path-steps", "bridge-path",
        "highway-path-steps-casing", "highway-path", "highway-path-steps",
    ]
    /// Стрелки одностороннего движения — только стоя: на ходу это мелкий
    /// повторяющийся узор на дворах.
    static let carMoving = ["radar-oneway"]
    /// Слои, которыми распоряжается правило машины сверх `managed`.
    static let carManaged: Set<String> = Set(carMoving)

    /// Что ещё спрятать на экране машины. Камер, маршрута, пробок и событий
    /// дороги здесь нет, как и во всём решении.
    static func carHidden(_ d: MapDetailPolicy.Decision) -> Set<String> {
        var out = Set(carPaths).union(carTrees3D)
        if !d.decor { out.formUnion(carMoving) }
        return out
    }

    /// Что машина показывает поверх «тихого мира» «Вождения 3D» (он гасит
    /// и плоские кроны): зелень по решению Р5.
    static func carShown(_ d: MapDetailPolicy.Decision) -> Set<String> {
        d.flatTrees ? Set(flatTrees) : []
    }

    /// Спрятать.
    static func hidden(_ d: MapDetailPolicy.Decision, destinationParkingsKnown: Bool = true) -> Set<String> {
        managed.subtracting(shown(d, destinationParkingsKnown: destinationParkingsKnown))
    }

    /// Показать — и поверх режима «в поездке» (он прячет заведения и номера
    /// домов на любой скорости).
    static func shown(_ d: MapDetailPolicy.Decision, destinationParkingsKnown: Bool = true) -> Set<String> {
        var out = Set<String>()
        if d.decor { out.formUnion(decor) }
        if d.flatTrees { out.formUnion(flatTrees) }
        out.formUnion(placeRows.prefix(rows(d.places)))
        if d.places != .none { out.formUnion(orientation) }
        if d.landmarks != .none { out.insert(landmarkRow) }
        if d.tripLandmarks { out.insert(tripLandmarks) }
        if d.houseNumbers { out.formUnion(houseNumbers) }
        if d.fuel == .nearby { out.formUnion(fuel) }
        switch d.parking {
        case .hidden:
            break
        case .nearby:
            out.formUnion(parkingAreas)
            out.formUnion(parkingIcons)
        case .destination:
            out.formUnion(parkingAreas)
            // Своих значков у цели нет — значки тайлов, а не пустота.
            if !destinationParkingsKnown { out.formUnion(parkingIcons) }
        }
        return out
    }

    /// Слой, который карта при загрузке стиля кладёт под линию маршрута
    /// (EngineStopDetail): ряды заведений и их копия — ориентиры поездки
    /// телефона (как первый ряд машины). Ориентиры города — нет: их место над
    /// подписями улиц и махаллей задаёт стиль (make_style ORIENTATION_ABOVE),
    /// а с линии маршрута их и так снимают заслонки route-label-guard.
    static func liesUnderRoute(_ id: String) -> Bool {
        id.hasPrefix("poi-level") || id == tripLandmarks
    }

    /// Ряды значков, вернувшиеся на карту поездки (стоим, у цели): их карта
    /// не кладёт под «я» (EngineStopDetail, 29.D). Вне поездки телефона — пусто:
    /// там значки как были, без круга у машины.
    static func tripPlaceRows(_ d: MapDetailPolicy.Decision) -> [String] {
        guard d.mode != .browse, d.places != .none else { return [] }
        return orientation + placeRows.prefix(rows(d.places))
    }

    // MARK: - Ориентиры и кроны в стиле машины

    /// Классы основы (OpenMapTiles poi), которые в машине — ориентир:
    /// мечеть и храм, больница, торговый центр. Школа, банк и салон красоты
    /// из первого ряда — нет (снимок остановки, 29.H).
    static let landmarkClasses = ["place_of_worship", "hospital", "mall"]
    static let landmarkSubclasses = ["mall", "department_store", "mosque", "hospital"]

    /// Первый ряд основы → ориентиры машины: фильтр по классам, отступ
    /// `carLandmarkPadding` (держит их «не больше 5–6 на экран»), масштаб
    /// стоя и скрыт до решения — видимость ставит решение, а не шаблон: без
    /// этого кадр до первого применения показывал бы ряд. Фильтр — в той же
    /// записи, что у слоя (старая или выражения): смешанную движок не читает.
    static func landmarkLayer(_ layer: [String: Any]) -> [String: Any] {
        var own = layer
        let legacy = layer["filter"].map { !isExpressionFilter($0) } ?? true
        let only: [Any] = legacy
            ? ["any", ["in", "class"] + landmarkClasses, ["in", "subclass"] + landmarkSubclasses]
            : ["any", ["in", ["get", "class"], ["literal", landmarkClasses]],
               ["in", ["get", "subclass"], ["literal", landmarkSubclasses]]]
        own["filter"] = layer["filter"].map { ["all", $0, only] as [Any] } ?? only
        var layout = layer["layout"] as? [String: Any] ?? [:]
        layout["text-padding"] = AppConfig.carLandmarkPadding
        layout["icon-padding"] = AppConfig.carLandmarkPadding
        layout["visibility"] = "none"
        own["layout"] = layout
        own["minzoom"] = AppConfig.carLandmarksSlowMinZoom
        return own
    }

    /// Фильтр в записи выражений (как isExpressionFilter у MapLibre): старая
    /// запись — сравнения с ключом строкой («$type», «rank»), `!in`, `!has`, `none`.
    static func isExpressionFilter(_ filter: Any) -> Bool {
        if filter is Bool { return true }
        guard let f = filter as? [Any], let op = f.first as? String else { return false }
        switch op {
        case "has":
            guard f.count >= 2, let key = f[1] as? String else { return f.count >= 2 }
            return key != "$id" && key != "$type"
        case "in":
            return f.count >= 3 && (!(f[1] is String) || f[2] is [Any])
        case "!in", "!has", "none":
            return false
        case "==", "!=", ">", ">=", "<", "<=":
            return f.count != 3 || f[1] is [Any] || f[2] is [Any]
        case "any", "all":
            return f.dropFirst().allSatisfy { $0 is Bool || isExpressionFilter($0) }
        default:
            return true
        }
    }

    /// Непрозрачность плоской кроны без затухания к объёмной
    /// (`["interpolate", …, z, v, …]`): хвост после последней ступени с
    /// наибольшим значением отрезан — в машине объёмных деревьев нет, и
    /// плоская крона остаётся и ближе TREE_3D_FROM. Не ступени — как было.
    static func withoutFadeOut(_ expression: Any) -> Any {
        guard let e = expression as? [Any], e.count >= 5, (e.first as? String) == "interpolate" else {
            return expression
        }
        let stops = Array(e.dropFirst(3))
        guard stops.count % 2 == 0 else { return expression }
        let values = stride(from: 1, to: stops.count, by: 2).compactMap { (stops[$0] as? NSNumber)?.doubleValue }
        guard values.count == stops.count / 2, let top = values.max(),
              let last = values.lastIndex(of: top), last < values.count - 1 else { return expression }
        return Array(e.prefix(3)) + Array(stops.prefix((last + 1) * 2))
    }

    /// Ключ раскладки подписей улиц машины: улица манёвра — 0 (первой),
    /// остальные — 1. Имя OSRM — это `name` OSM; русское и латинское — на
    /// случай, если основа подписала улицу ими.
    static func streetSortKey(_ street: String) -> [Any] {
        let same: [Any] = ["any"] + ["name", "name:ru", "name:uz", "name:latin"].map { ["==", ["get", $0], street] as [Any] }
        return ["case", same, 0, 1]
    }

    private static func rows(_ places: MapDetailPolicy.Places) -> Int {
        switch places {
        case .none: 0
        case .top:  1
        case .more: 2
        case .all:  placeRows.count
        }
    }
}
