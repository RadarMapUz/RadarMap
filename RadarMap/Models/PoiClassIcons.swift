//
//  PoiClassIcons.swift
//  RadarMap
//
//  Значки мест основы (poi-level-*, poi-railway) — из одного набора приложения
//  (tools/icons, стиль Б, этап 5 плана 09.12) вместо значков «{class}_11»
//  спрайта выпуска: серый глиф Maki ночью не читался (1,5:1 к земле), а его
//  «attraction_11» — фотоаппарат — на карте про камеры читался камерой.
//
//  Лестница по зуму от базового зума слоя b (ряд 1 — 14, ряд 2 — 15, ряд 3 — 16,
//  вокзалы с метро и ориентиры — 12, достопримечательности — 14):
//  до b+1 мест нет (точек на обзоре нет), с b+1 — значок в плашке 18 pt без
//  подписи, с b+2 — 22 pt и подпись цветом группы. Ступени icon-image и text-field —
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

    /// Класс OMT (poi.class; без своего класса OMT кладёт подкласс) → значок набора.
    /// Фотоаппарата и кинокамеры нет: достопримечательность — звезда, кино — попкорн.
    /// Каждый класс, у которого был значок «_11» в спрайте выпуска, здесь есть
    /// (tools/icons/test_sprite_cover.py, PoiClassIconsTests). Класса не из словаря на карте нет картинки — только подпись, как было со
    /// спрайтом: безымянные шлагбаумы, урны и ворота (тысячи в Ташкенте) не
    /// должны стать россыпью серых точек.
    static let classIcons: [String: String] = {
        let table: [(String, [String])] = [
            ("food", ["restaurant", "fast_food", "food_court"]),
            ("cafe", ["cafe", "ice_cream", "bakery", "confectionery", "bar", "beer", "pub", "biergarten"]),
            ("supermarket", ["grocery", "supermarket", "convenience"]),
            ("mall", ["mall", "shop", "clothing_store", "department_store", "shoe", "jewelry", "gift", "books",
                      "florist", "cosmetics", "optician", "mobile_phone", "electronics", "furniture", "hardware",
                      "doityourself", "alcohol_shop", "toys", "stationery", "kiosk", "variety_store",
                      "laundry", "hairdresser", "beauty", "suitcase"]),
            ("bazaar", ["marketplace"]),
            ("bank", ["bank"]),
            ("atm", ["atm"]),
            ("hotel", ["lodging", "hotel", "hostel", "motel", "guest_house"]),
            ("hospital", ["hospital", "clinic"]),
            ("pharmacy", ["pharmacy", "chemist", "doctors", "doctor", "dentist", "veterinary"]),
            ("attraction", ["attraction", "museum", "art_gallery", "arts_centre", "monument", "castle", "memorial",
                            "artwork", "viewpoint", "archaeological_site", "theatre", "zoo", "aquarium",
                            "amusement_park", "theme_park", "water_park"]),
            ("cinema", ["cinema"]),
            ("worship", ["religious_muslim", "mosque"]),
            ("church", ["religious_christian", "church"]),
            ("synagogue", ["religious_jewish", "synagogue"]),
            ("faith", ["place_of_worship"]),
            ("school", ["school", "kindergarten", "library"]),
            ("university", ["college", "university"]),
            ("park", ["park", "garden", "playground", "dog_park", "picnic_site"]),
            ("sport", ["stadium", "pitch", "sports_centre", "swimming", "swimming_pool", "golf", "fitness_centre",
                       "ice_rink"]),
            ("parking", ["parking"]),
            ("railway", ["railway", "rail_light"]),
            ("airport", ["airport", "aerodrome", "airfield", "heliport"]),
            ("bicycle", ["bicycle", "bicycle_rental", "bicycle_parking"]),
            ("harbor", ["harbor", "ferry_terminal"]),
            ("information", ["information"]),
            ("toilets", ["toilets", "toilet"]),
            ("drinking-water", ["drinking_water"]),
            ("music", ["music"]),
            ("campsite", ["campsite"]),
            ("cemetery", ["cemetery", "grave_yard"]),
            ("fire-station", ["fire_station"]),
            ("prison", ["prison"]),
            ("entrance", ["entrance"]),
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

    /// Подкласс внутри класса: станция метро в OMT — class railway, subclass subway;
    /// место веры — class place_of_worship, религия в subclass. Мечеть — только у
    /// мусульманских мест; религия не из списка — нейтральное «место веры».
    static let subclassIcons: [String: [String: String]] = [
        "railway": ["subway": "metro"],
        // Базар в OMT — class grocery, subclass marketplace: был тележкой супермаркета.
        "grocery": ["marketplace": "bazaar"],
        // Вход в метро — та же «М», что у станции, только мельче (ladderScale).
        "entrance": ["subway_entrance": "metro"],
        "place_of_worship": ["muslim": "worship", "christian": "church", "jewish": "synagogue"],
    ]

    /// Картинки нет — класс не из словаря (символ остаётся подписью).
    static let noImage = ""

    /// Группа значка — его цветовая роль в наборе.
    static func group(ofIcon icon: String) -> Group {
        IconPaths.icons[icon].flatMap { Group(rawValue: $0.role) } ?? .other
    }

    /// Все значки мест, что может назвать стиль (словарь классов + АЗС/Метан/Пропан/Электро и парковка).
    static var icons: [String] {
        Array(Set(classIcons.values).union(subclassIcons.values.flatMap(\.values))
            .union(["fuel", "cng", "lpg", "charging", "parking"])).sorted()
    }

    /// Все имена картинок мест в стиле.
    static var imageNames: [String] { icons.map(iconName) }

    // MARK: - Слои

    /// Слои, у которых подпись не ждёт ступени: названия вокзалов, метро и
    /// ориентиров видны с зума слоя (z13, достопримечательности — z15) — по ним узнают город.
    static let labelsFromMinZoom: Set<String> = ["poi-railway", "poi-landmark", "poi-sight"]

    /// Базовый зум лестницы для слоя мест; nil — слой не наш.
    static func ladderBase(_ id: String) -> Int? {
        switch id {
        case "poi-level-1": return 14
        case "poi-level-2": return 15
        case "poi-level-3": return 16
        case "poi-railway", "poi-landmark": return 12
        case "poi-sight": return 14
        case "poi-metro-entrance": return 16
        default: return nil
        }
    }

    /// Ориентиры города (make_style ORIENTATION_LAYERS) — значок чуть крупнее
    /// заведения: они выигрывают место у ларьков и видны с обзора.
    static func ladderScale(_ id: String) -> Double {
        switch id {
        case "poi-landmark", "poi-sight": return 1.15
        case "poi-railway": return 1.1
        case "poi-metro-entrance": return 0.7
        default: return 1.0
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

    /// Значок по классу (метро — по подклассу), неизвестный класс — без картинки.
    static var iconMatch: [Any] { placeMatch(iconName, fallback: noImage) }

    /// Выражение иконки для слоя `radar-poi-fuel`: отличает бензин (АЗС),
    /// Метан (АГНКС), Пропан (АГЗС) и Электрозарядки по подклассу и названию.
    static var fuelIconExpression: [Any] {
        let lower: [Any] = ["downcase", ["coalesce", ["get", "name:ru"], ["get", "name"], ""]]
        return [
            "case",
            ["any",
             ["==", ["get", "subclass"], "charging_station"],
             ["in", "электро", lower], ["in", "electro", lower],
             ["in", "tokbor", lower], ["in", "megawatt", lower]],
            iconName("charging"),
            ["any",
             ["in", "метан", lower], ["in", "metan", lower],
             ["in", "cng", lower], ["in", "агнкс", lower], ["in", "agnks", lower]],
            iconName("cng"),
            ["any",
             ["in", "пропан", lower], ["in", "propan", lower],
             ["in", "lpg", lower], ["in", "агзс", lower], ["in", "agzs", lower]],
            iconName("lpg"),
            iconName("fuel"),
        ]
    }

    /// То же, но для слоя `poi-railway`: станции метро Ташкента получают значок
    /// с цветной полосой своей ветки (MetroLines.iconMatch).
    static var railwayIconMatch: [Any] {
        var match = iconMatch
        let metroName = iconName("metro")
        for i in stride(from: 2, to: match.count - 1, by: 2) {
            if let str = match[i + 1] as? String, str == metroName {
                match[i + 1] = MetroLines.iconMatch
            } else if var inner = match[i + 1] as? [Any], inner.first as? String == "match" {
                for j in stride(from: 2, to: inner.count - 1, by: 2) {
                    if inner[j + 1] as? String == metroName {
                        inner[j + 1] = MetroLines.iconMatch
                    }
                }
                match[i + 1] = inner
            }
        }
        return match
    }

    /// `classMatch` с подклассами `subclassIcons`: ветка класса, где значение
    /// подкласса отличается от значения класса, становится вложенным
    /// `["match", ["get", "subclass"], …]`. Одно правило для значка и цвета
    /// подписи — иначе базар рисовался бы значком базара с подписью цвета магазина.
    static func placeMatch(_ value: (String) -> String, fallback: Any) -> [Any] {
        var match = classMatch(value, fallback: fallback)
        for (kind, bySubclass) in subclassIcons.sorted(by: { $0.key < $1.key }) {
            // Ветка класса: метка — сам класс или список классов с тем же значением.
            guard let at = match.indices.dropFirst(2).first(where: { i in
                i % 2 == 0 && i + 1 < match.count
                    && ((match[i] as? String) == kind || (match[i] as? [String])?.contains(kind) == true)
            }), let own = classIcons[kind] else { continue }
            let arms = bySubclass.sorted(by: { $0.key < $1.key }).filter { value($0.value) != value(own) }
            guard !arms.isEmpty else { continue }
            // Два класса со вложенными подклассами в одной ветке — общий match.
            var inner = match[at + 1] as? [Any] ?? ["match", ["get", "subclass"], value(own)]
            let tail = inner.removeLast()
            for (sub, icon) in arms { inner += [sub, value(icon)] }
            inner.append(tail)
            match[at + 1] = inner
        }
        return match
    }

    /// Цвет подписи мест задаёт `withOwnIcons` по группе: правки стиля поверх
    /// (разницы машины и «Вождения 3D», EngineDriveAsphalt) его не перекрашивают,
    /// иначе плашка и подпись расходятся цветом.
    static func ownsProperty(layer: String, property: String) -> Bool {
        property == "text-color" && ladderBase(layer) != nil
    }

    /// Цвет подписи места — цвет группы (тот же тон, что у плашки), неизвестный класс — `fallback`.
    static func labelMatch(daylight: Bool, fallback: Any) -> [Any] {
        placeMatch({ hex(group(ofIcon: $0), daylight: daylight) }, fallback: fallback)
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
        let match = id == "poi-railway" ? railwayIconMatch : iconMatch
        if ladder {
            let b = Double(base)
            let scale = ladderScale(id)
            // Поле тени входит в картинку — отступа сверх неё не нужно.
            layout["icon-padding"] = 0
            layout["icon-image"] = ["step", ["zoom"], noImage, b + 1, match] as [Any]
            layout["icon-size"] = ["interpolate", ["linear"], ["zoom"], b + 1, smallShare * scale, b + 2, scale] as [Any]
            if let name = layout["text-field"], !labelsFromMinZoom.contains(id) {
                layout["text-field"] = ["step", ["zoom"], "", b + 2, name] as [Any]
            }
            // Подпись не вытесняет значок — кроме слоя, где стиль просит
            // обратного (ориентир без имени ничего не говорит, make_style).
            if layout["text-optional"] as? Bool != false { layout["text-optional"] = true }
            layout["text-offset"] = [0, 1.15 * scale]
        } else {
            layout["icon-image"] = match
            layout["icon-size"] = landmarkScale
            layout["text-offset"] = [0, 1.05]
        }
        out["layout"] = layout
        // Ниже значка слой пуст — его не считаем; подпись вокзалов идёт с зума слоя.
        if ladder, !labelsFromMinZoom.contains(id) { out["minzoom"] = max((layer["minzoom"] as? NSNumber)?.doubleValue ?? 0, Double(base + 1)) }
        var paint = layer["paint"] as? [String: Any] ?? [:]
        let fallback = (paint["text-color"] as? [Any])?.last ?? paint["text-color"] ?? (daylight ? "#2d3036" : "#e6e9ee")
        paint["text-color"] = labelMatch(daylight: daylight, fallback: fallback)
        out["paint"] = paint
        return out
    }
}
