//
//  EnginePlaceIcons.swift
//  RadarMap
//
//  Значки мест и дороги на карте — один набор (tools/icons, стиль Б, этап 5
//  плана 09.12) вместо трёх источников: значков «_11» спрайта выпуска, SF
//  Symbols на плашках и STOP текстом поверх восьмиугольника. Рисует
//  PlaceIconArt по IconPaths; встают в стиль под своими именами «radar-*» —
//  спрайт выпуска, пришедший с сервера позже стиля, их не перебьёт.
//
//  Картинки — только текущей темы: тема меняется перезагрузкой стиля, и на
//  ней набор рисуется заново (≈ 45 значков, один раз на тему, не на фикс).
//

#if canImport(MapLibre)
import MapLibre
import os
import UIKit

enum EnginePlaceIcons {
    // nonisolated: имена читает сборка стиля (EngineModernStyle) вне main.
    nonisolated static let fuel = PoiClassIcons.iconName("fuel")
    nonisolated static let cng = PoiClassIcons.iconName("cng")
    nonisolated static let lpg = PoiClassIcons.iconName("lpg")
    nonisolated static let charging = PoiClassIcons.iconName("charging")
    nonisolated static let parking = PoiClassIcons.iconName("parking")

    /// Значки дороги и маршрута из набора — под прежними именами стиля
    /// (слои и точки источников их уже называют).
    static let roadIcons: [(name: String, icon: String)] = [
        ("radar-stop", "stop"), ("radar-roadwork", "roadworks"), ("radar-closure", "closure"),
        ("radar-flag", "route-flag"), ("radar-parked", "route-parked"),
    ]

    /// Флаг цели — булавка: остриё на точке (слой marks берёт якорь из свойства).
    static let flagAnchor = "bottom"

    /// Значок набора для вида места поиска и «Куда» (EngineMapDetail);
    /// у «местности» (на карту не идёт) своего значка нет — графит служб.
    static func setIcon(_ kind: Venue.Kind) -> String {
        switch kind {
        case .fuel: return "fuel"
        case .parking: return "parking"
        case .carWash: return "car-wash"
        case .carRepair: return "car-repair"
        case .tyres: return "tyres"
        case .charging: return "charging"
        case .food: return "food"
        case .pharmacy: return "pharmacy"
        case .atm: return "atm"
        case .supermarket: return "supermarket"
        case .hotel: return "hotel"
        case .cng: return "cng"
        case .lpg: return "lpg"
        case .metro: return "metro"
        case .mall: return "mall"
        case .market: return "bazaar"
        case .hospital: return "hospital"
        case .university: return "university"
        case .government: return "government"
        case .station: return "railway"
        case .airport: return "airport"
        case .mosque: return "worship"
        case .place: return "government"
        }
    }

    /// Все картинки набора для темы: значки мест, дорога, лежачий и плашка указателя.
    static func images(daylight: Bool) -> [(name: String, image: UIImage)] {
        var out: [(name: String, image: UIImage)] = []
        for icon in PoiClassIcons.icons {
            guard let image = PlaceIconArt.icon(icon, daylight: daylight) else {
                Log.app.error("значок места \(icon, privacy: .public) не нарисован: нет в наборе")
                continue
            }
            out.append((PoiClassIcons.iconName(icon), image))
        }
        for line in MetroLines.Line.allCases {
            guard let image = PlaceIconArt.metroIcon(barColor: line.barRGB(daylight: daylight),
                                                     daylight: daylight) else {
                Log.app.error("значок линии метро \(line.rawValue, privacy: .public) не нарисован")
                continue
            }
            out.append((line.iconName, image))
        }
        for item in roadIcons {
            guard let image = PlaceIconArt.icon(item.icon, daylight: daylight) else {
                Log.app.error("значок дороги \(item.icon, privacy: .public) не нарисован: нет в наборе")
                continue
            }
            out.append((item.name, image))
        }
        return out + RoadSignArt.images(daylight: daylight)
    }

    /// Имена, что регистрирует `images` (EngineCameraMarkersTests и проверки стиля).
    static var imageNames: [String] {
        PoiClassIcons.imageNames + MetroLines.Line.allCases.map(\.iconName)
            + roadIcons.map(\.name) + RoadSignArt.ownNames.values.sorted()
    }

    /// Набор одной темы на процесс: на смене темы заменяется, а не копится.
    private static var cache: (daylight: Bool, images: [(name: String, image: UIImage)])?

    static func install(in style: MLNStyle, daylight: Bool) {
        let images: [(name: String, image: UIImage)]
        if let cache, cache.daylight == daylight {
            images = cache.images
        } else {
            images = Self.images(daylight: daylight)
            cache = (daylight, images)
        }
        for item in images { style.setImage(item.image, forName: item.name) }
    }
}
#endif
