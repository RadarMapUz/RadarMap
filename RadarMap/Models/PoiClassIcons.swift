//
//  PoiClassIcons.swift
//  RadarMap
//
//  Значки мест основы (poi-level-*, poi-railway) берутся из спрайта выпуска
//  по классу — «{class}_11» (osm-bright/Maki). У Maki «attraction_11» —
//  фотоаппарат, «cinema_11» — кинокамера: у «Эски Джува» и мастерских на
//  карте про камеры они читались камерой (план 09.12, шаг 1). Такие классы рисуются своим значком под своим
//  именем «radar-*» (EnginePlaceIcons): одноимённую картинку спрайт выпуска,
//  пришедший после стиля, перезаписал бы — как было со светофором.
//
//  Чистая логика; PoiClassIconsTests.
//

import Foundation

nonisolated enum PoiClassIcons {

    /// Имя значка места в стиле основы: класс + «_11».
    static let spriteToken = "{class}_11"

    static let attraction = "radar-poi-attraction"
    static let cinema = "radar-poi-cinema"

    /// Класс → свой значок вместо значка спрайта.
    static let own: [String: String] = ["attraction": attraction, "cinema": cinema]

    /// Слой места со значком спрайта по классу — со своими значками для `own`;
    /// остальные классы и слои — как были (те же id: на них завязаны
    /// MapDetailLayers и выключатель «Места»).
    static func withOwnIcons(_ layer: [String: Any]) -> [String: Any] {
        guard var layout = layer["layout"] as? [String: Any],
              layout["icon-image"] as? String == spriteToken else { return layer }
        var match: [Any] = ["match", ["get", "class"]]
        for (kind, name) in own.sorted(by: { $0.key < $1.key }) { match += [kind, name] }
        match.append(["concat", ["get", "class"], "_11"])
        layout["icon-image"] = match
        var out = layer
        out["layout"] = layout
        return out
    }
}
