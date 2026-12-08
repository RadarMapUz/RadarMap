//
//  TripStatsSheet+Map.swift
//  RadarMap
//
//  Итоги: картинка карты периода (слой частоты и камеры) и переход на полную карту.
//

import SwiftUI
import CoreLocation

extension TripStatsSheet {

    // MARK: - Карта проездов (превью → полноэкранная)

    /// Карта периода: слой частоты — постоянный коридор яркий и толстый,
    /// разовая поездка едва видна. Камеры: чистые — маленькие зелёные, с
    /// превышением — крупнее, красные и поверх: сотня одинаковых кругов
    /// читалась пятном, а не картой.
    var mapPicture: MapPicture {
        var picture = MapPicture()
        // Сначала все каймы, потом все линии: кайма следующей линии не
        // должна перечёркивать предыдущую.
        for line in mapData.heat where line.tier > 0 {
            picture.lines.append(.init(coordinates: line.coordinates,
                                       color: Theme.routeCasing.opacity(0.8),
                                       width: Self.heatWidth(line.tier) + 3))
        }
        for line in mapData.heat {
            picture.lines.append(.init(coordinates: line.coordinates,
                                       color: Theme.route.opacity(Self.heatOpacity(line.tier)),
                                       width: Self.heatWidth(line.tier)))
        }
        picture.dots += markerDots(mapData.markers)
        return picture
    }

    func markerDots(_ markers: [PassMarker]) -> [MapPicture.Dot] {
        let calm = markers.filter { $0.verdict == .clean || $0.verdict == .unknown }
        let edge = markers.filter { $0.verdict == .edge }
        let over = markers.filter { $0.verdict == .over }
        let cleanSize: CGFloat = markers.count > 60 ? 6 : 8
        // Цвет — тот же, что на полной карте (PassVerdict): лимит неизвестен —
        // серая точка, «на грани» — жёлтая крупнее, превышение — красная поверх.
        return calm.map {
            MapPicture.Dot(coordinate: $0.coordinate, diameter: cleanSize,
                           fill: PeriodMapSheet.tint($0), ringWidth: 1.2)
        } + edge.map {
            MapPicture.Dot(coordinate: $0.coordinate, diameter: 11, fill: PassVerdict.edge.mark, ringWidth: 1.6)
        } + over.map {
            MapPicture.Dot(coordinate: $0.coordinate, diameter: 13, fill: PassVerdict.over.mark, ringWidth: 2)
        }
    }

    static func heatWidth(_ tier: Int) -> CGFloat {
        switch tier {
        case 2:  return 5
        case 1:  return 3.5
        default: return 2
        }
    }

    static func heatOpacity(_ tier: Int) -> Double {
        switch tier {
        case 2:  return 1
        case 1:  return 0.7
        default: return 0.35
        }
    }

    // MARK: - Полная карта

    func openMap(focus: PassMarker?) {
        mapPayload = PeriodMapPayload(data: mapData, focus: focus)
    }
}
