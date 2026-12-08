//
//  PoiClassIcons.swift
//  RadarMap
//
//  Значки мест основы (poi-level-*, poi-railway) — из одного набора приложения
//  (tools/icons, стиль Б, этап 5 плана 09.12) вместо значков «{class}_11»
//  спрайта выпуска: серый глиф Maki ночью не читался (1,5:1 к земле), а его
//  «attraction_11» — фотоаппарат — на карте про камеры читался камерой.
//
//  Лестница по зуму от базового зума слоя b (ряд 1 — 14, ряд 2 — 15, ряд 3 — 16):
//  до b+1 — точка цвета группы, с b+1 — значок в плашке 18 pt без подписи,
//  с b+2 — 22 pt и подпись цветом группы. Ступени icon-image и text-field —
//  на целых зумах: layout считается на целом зуме тайла.
//
//  Имена картинок — свои «radar-poi-*» (EnginePlaceIcons рисует их по теме):
//  одноимённую картинку спрайт выпуска, пришедший после стиля, перезаписал бы.
//  Id слоёв не меняются — на них завязаны «Места», ряды машины и EngineStopDetail.
//
//  Чистая логика; PoiClassIconsTests.
//

import Foundation

nonisolated enum PoiClassIcons {

    /// Имя значка места в стиле основы: класс + «_11».
    static let spriteToken = "{class}_11"

    /// Группа места — цветовая роль набора (tools/icons/masters/palette.json).
    enum Group: String, CaseIterable, Sendable {
        case auto, sign, food, shop, health, culture, other
    }

    static let prefix = "radar-poi-"

    /// Картинка значка из набора: «radar-poi-food».
    static func iconName(_ icon: String) -> String { prefix + icon }
    /// Точка группы на дальнем зуме: «radar-poi-dot-food».
    static func dotName(_ group: Group) -> String { prefix + "dot-" + group.rawValue }

    /// Класс OMT (poi.class; без своего класса OMT кладёт подкласс) → значок набора.
    /// Фотоаппарата и кинокамеры нет: достопримечательность — звезда, кино — попкорн.
    /// Класс не из словаря — нейтральная точка без глифа.
    static let classIcons: [String: String] = {
        let table: [(String, [String])] = [
            ("food", ["restaurant", "fast_food", "food_court"]),
            ("cafe", ["cafe", "ice_cream", "bakery", "confectionery", "bar", "beer", "pub", "biergarten"]),
            ("supermarket", ["grocery", "supermarket", "convenience"]),
            ("mall", ["mall", "shop", "clothing_store", "department_store", "shoe", "jewelry", "gift", "books",
                      "florist", "cosmetics", "optician", "mobile_phone", "electronics", "furniture", "hardware",
                      "doityourself", "music", "alcohol_shop", "toys", "stationery", "kiosk", "variety_store",
                      "laundry", "hairdresser", "beauty"]),
            ("bazaar", ["marketplace"]),
            ("bank", ["bank"]),
            ("atm", ["atm"]),
            ("hotel", ["lodging", "hotel", "hostel", "motel", "guest_house"]),
            ("hospital", ["hospital", "clinic"]),
            ("pharmacy", ["pharmacy", "chemist", "doctors", "doctor", "dentist", "veterinary"]),
            ("attraction", ["attraction", "museum", "art_gallery", "arts_centre", "monument", "castle", "memorial",
                            "artwork", "viewpoint", "archaeological_site", "theatre", "zoo", "aquarium"]),
            ("cinema", ["cinema"]),
            ("worship", ["place_of_worship", "religious_muslim", "mosque"]),
            ("school", ["school", "kindergarten", "library"]),
            ("university", ["college", "university"]),
            ("park", ["park", "garden", "playground", "dog_park", "picnic_site"]),
            ("sport", ["stadium", "pitch", "sports_centre", "swimming", "swimming_pool", "golf", "fitness_centre",
                       "ice_rink"]),
            ("parking", ["parking"]),
            ("railway", ["railway"]),
            ("metro", ["rail_metro", "subway"]),
            ("bus-stop", ["bus", "bus_station", "bus_stop"]),
            ("fuel", ["fuel"]),
            ("car", ["car"]),
            ("car-repair", ["car_repair"]),
            ("car-wash", ["car_wash"]),
            ("charging", ["charging_station"]),
            ("tyres", ["tyres"]),
            ("post", ["post", "post_office"]),
            ("police", ["police"]),
            ("government", ["town_hall", "townhall", "government", "courthouse", "embassy"]),
        ]
        var out: [String: String] = [:]
        for (icon, classes) in table { for kind in classes { out[kind] = icon } }
        return out
    }()

    /// Группа значка — его цветовая роль в наборе.
    static func group(ofIcon icon: String) -> Group {
        IconPaths.icons[icon].flatMap { Group(rawValue: $0.role) } ?? .other
    }

    /// Все значки мест, что может назвать стиль (словарь классов + АЗС и парковка).
    static var icons: [String] {
        Array(Set(classIcons.values).union(["fuel", "parking"])).sorted()
    }

    /// Все имена картинок мест в стиле: значки и точки групп.
    static var imageNames: [String] {
        icons.map(iconName) + Group.allCases.map(dotName)
    }

    // MARK: - Слои

    /// Базовый зум лестницы для слоя мест; nil — слой не наш.
    static func ladderBase(_ id: String) -> Int? {
        switch id {
        case "poi-level-1": return 14
        case "poi-level-2": return 15
        case "poi-level-3": return 16
        case "poi-railway": return 13
        default: return nil
        }
    }

    /// Плашка 18 pt на первой ступени при значке 22 pt.
    static let smallShare = 18.0 / 22.0
    /// Значок ориентира в машине — без лестницы, чуть меньше телефонного.
    static let landmarkScale = 0.85

    /// `["match", ["get", "class"], [классы…], значение, …, запасное]`: классы,
    /// дающие одно значение, собраны в одну ветку (метки ветвей уникальны).
    static func classMatch(_ value: (String) -> String, fallback: Any) -> [Any] {
        var arms: [String: [String]] = [:]
        for (kind, icon) in classIcons { arms[value(icon), default: []].append(kind) }
        var out: [Any] = ["match", ["get", "class"]]
        for (output, kinds) in arms.sorted(by: { $0.key < $1.key }) {
            let labels = kinds.sorted()
            out += [labels.count == 1 ? labels[0] as Any : labels as Any, output]
        }
        out.append(fallback)
        return out
    }

    /// Значок по классу: значок набора, неизвестный класс — нейтральная точка.
    static var iconMatch: [Any] { classMatch(iconName, fallback: dotName(.other)) }
    /// Точка по классу — цвета группы значка.
    static var dotMatch: [Any] { classMatch({ dotName(group(ofIcon: $0)) }, fallback: dotName(.other)) }

    /// Цвет подписи места — цвет группы (тот же тон, что у плашки), неизвестный класс — `fallback`.
    static func labelMatch(daylight: Bool, fallback: Any) -> [Any] {
        classMatch({ hex(group(ofIcon: $0), daylight: daylight) }, fallback: fallback)
    }

    /// Цвет подписи и точки группы на карте (#RRGGBB).
    static func hex(_ group: Group, daylight: Bool) -> String {
        let rgb = labelRGB(group, daylight: daylight)
        return String(format: "#%06X", rgb)
    }

    static func labelRGB(_ group: Group, daylight: Bool) -> UInt32 {
        guard let roles = IconPaths.roles[group.rawValue] else { return daylight ? 0x4A5260 : 0xAEB6C2 }
        return daylight ? roles.day.bare : roles.night.bare
    }

    /// Слой мест основы — со значками набора. `ladder` — лестница телефона;
    /// без неё (ориентиры машины) — значок на всех зумах, подпись как была.
    static func withOwnIcons(_ layer: [String: Any], daylight: Bool = true, ladder: Bool = true) -> [String: Any] {
        guard let id = layer["id"] as? String, let base = ladderBase(id),
              var layout = layer["layout"] as? [String: Any],
              layout["icon-image"] as? String == spriteToken else { return layer }
        var out = layer
        layout["icon-padding"] = 0
        if ladder {
            let b = Double(base)
            layout["icon-image"] = ["step", ["zoom"], dotMatch, b + 1, iconMatch] as [Any]
            layout["icon-size"] = ["interpolate", ["linear"], ["zoom"], b + 1, smallShare, b + 2, 1.0] as [Any]
            if let name = layout["text-field"] {
                layout["text-field"] = ["step", ["zoom"], "", b + 2, name] as [Any]
            }
            layout["text-optional"] = true
            layout["text-offset"] = [0, 1.15]
        } else {
            layout["icon-image"] = iconMatch
            layout["icon-size"] = landmarkScale
            layout["text-offset"] = [0, 1.05]
        }
        out["layout"] = layout
        var paint = layer["paint"] as? [String: Any] ?? [:]
        let fallback = (paint["text-color"] as? [Any])?.last ?? paint["text-color"] ?? (daylight ? "#2d3036" : "#e6e9ee")
        paint["text-color"] = labelMatch(daylight: daylight, fallback: fallback)
        out["paint"] = paint
        return out
    }
}
