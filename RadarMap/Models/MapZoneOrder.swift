//
//  MapZoneOrder.swift
//  RadarMap
//
//  Где в стопке слоёв лежат зоны на асфальте — участок треноги
//  (EngineTripodZone), план 29.11, 4.4, и кромки зоны камеры
//  (EngineCameraZone, `cameraEdgeAnchor`, 09.12).
//
//  До этапа 4 зона лежала над всей разметкой, под самой линией маршрута:
//  красная полупрозрачная полоса красила «зебру» в розовый, а ленту
//  «Вождения 3D» (она под разметкой) — в фиолетовый. Теперь зона — сразу над
//  полотном дороги, под всей краской на асфальте и под лентой и линией
//  маршрута: «зебра» белая, цвет маршрута в зоне тот же, что вне её, а зона
//  видна по бокам линии. Цена — зона на мосту прячется под настилом (флага
//  моста у камеры в базе приложения нет).
//
//  Чистая логика; MapZoneOrderTests (в том числе по стилю из бандла).
//

import Foundation

nonisolated enum MapZoneOrder {

    /// Краска на асфальте снизу вверх (make_style GROUND_PAINT и переход).
    static let groundPaint = ["radar-crossing", "radar-asphalt-grain", "radar-markings-solid", "radar-markings",
                              "radar-centre-dashed", "radar-centre-solid", "radar-zebra-base", "radar-zebra",
                              "radar-stop-line", "radar-arrows"]

    /// Прежний якорь — под линией маршрута и пробками: для стиля без нашей
    /// разметки (шаблон выпуска).
    static let fallback = ["traffic", "route-traveled", "route-case"]

    /// Под каким слоем вставить зону: самый нижний из краски на асфальте и
    /// уже вставленных слоёв ленты (`ribbon`), если он ниже линии маршрута и
    /// пробок; иначе — прежний якорь. Краска, поднятая над линией (стрелки
    /// полос, EngineLaneArrowsOrder), якорем не становится: зона легла бы на маршрут.
    /// - Parameter layerIDs: слои стиля снизу вверх.
    static func anchor(in layerIDs: [String], ribbon: [String] = []) -> String? {
        let old = layerIDs.firstIndex(where: fallback.contains)
        let below = Set(groundPaint).union(ribbon)
        if let lowest = layerIDs.firstIndex(where: below.contains), old.map({ lowest < $0 }) ?? true {
            return layerIDs[lowest]
        }
        return old.map { layerIDs[$0] }
    }

    /// Кромки зоны камеры (09.12) — над лентой «Вождения 3D» и свечением
    /// линии, сразу под каймой маршрута: тонкая кромка под лентой не видна,
    /// под свечением — фиолетовая. Кромки лежат вне свечения и линию не
    /// закрывают. Каймы нет (стиль без маршрута) — над лентой, иначе прежний якорь.
    static func cameraEdgeAnchor(in layerIDs: [String], ribbon: [String] = []) -> String? {
        if layerIDs.contains("route-case") { return "route-case" }
        if let top = layerIDs.lastIndex(where: Set(ribbon).contains), top + 1 < layerIDs.count {
            return layerIDs[top + 1]
        }
        return anchor(in: layerIDs, ribbon: ribbon)
    }
}
