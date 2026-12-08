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
        MapShortSheet(title: "Частое место треноги") {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 12) {
                    Image(uiImage: icon)
                        .accessibilityHidden(true)
                    Text(verbatim: caption)
                        .font(.rounded(15))
                        .foregroundStyle(Theme.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Text("Память о прошлом: стоит ли тренога сейчас, неизвестно")
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                if place.own {
                    Text("По вашим отметкам — хранится только на телефоне")
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityElement(children: .combine)
        }
    }

    /// «Отметок за 90 дней: 7 · в разные дни: 4 · чаще утром» — только из данных
    /// места; без перевеса по времени части про время нет.
    private var caption: String {
        let marks = place.own
            ? String(format: String(localized: "Ваших отметок: %lld"), place.marks)
            : String(format: String(localized: "Отметок за 90 дней: %lld"), place.marks)
        var parts = [marks, String(format: String(localized: "в разные дни: %lld"), place.days)]
        if let peak = TripodHabit.mapLabel(peak: place.peak) { parts.append(peak) }
        return parts.joined(separator: " · ")
    }

    /// Тот же растр, что на карте, в теме листа.
    private var icon: UIImage {
        let suffix = scheme == .dark ? "-n" : "-d"
        let look = CameraMarkerLook.placeRasters.first { $0.suffix == suffix } ?? CameraMarkerLook.placeRasters[0]
        return CameraIconArt.marker(.tripod, look: look)
    }
}
