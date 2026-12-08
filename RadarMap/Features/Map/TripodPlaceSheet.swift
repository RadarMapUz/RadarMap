//
//  TripodPlaceSheet.swift
//  RadarMap
//
//  Касание серого ромба места треноги (план 03.12, 4.3): короткий лист —
//  что это за место, сколько отметок и когда чаще. Тот же MapShortSheet,
//  что у пробок.
//

import SwiftUI

struct TripodPlaceSheet: View {
    let place: TripodPlace
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        MapShortSheet(title: "Тренога") {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 12) {
                    Image(uiImage: icon)
                        .accessibilityHidden(true)
                    Text("Здесь часто ставят треногу")
                        .font(.rounded(19, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Text(verbatim: place.detail)
                    .font(.rounded(15))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                Text(place.own ? "По вашим отметкам — хранится только на телефоне"
                               : "Память о прошлом: стоит ли тренога сейчас, неизвестно")
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .combine)
        }
    }

    /// Тот же растр, что на карте, в теме листа.
    private var icon: UIImage {
        let suffix = scheme == .dark ? "-n" : "-d"
        let look = CameraMarkerLook.placeRasters.first { $0.suffix == suffix } ?? CameraMarkerLook.placeRasters[0]
        return CameraIconArt.marker(.tripod, look: look)
    }
}
