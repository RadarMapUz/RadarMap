//
//  TripodPlaceSheet.swift
//  RadarMap
//
//  Касание серого ромба места треноги (план 03.12, 4.3): короткий лист —
//  «Здесь часто ставят треногу» и одна фраза словами, без «ключ: значение»
//  (язык дизайна, 4.8). Тот же MapShortSheet, что у пробок.
//

import SwiftUI

struct TripodPlaceSheet: View {
    let place: TripodPlace
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        MapShortSheet(title: "Здесь часто ставят треногу") {
            HStack(alignment: .top, spacing: RowMetrics.gap) {
                Image(uiImage: icon)
                    .accessibilityHidden(true)
                Text(verbatim: phrase)
                    .font(.ui(15))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .combine)
        }
    }

    /// «Разные водители в разные дни отмечали здесь треногу. Чаще утром.
    /// Стоит ли она сейчас, неизвестно.» Время — только при перевесе.
    private var phrase: String {
        var parts = [place.own
            ? String(localized: "Вы не раз отмечали здесь треногу — это хранится только на телефоне.")
            : place.moderator
            ? String(localized: "Модератор RadarMap отметил: здесь ставят треногу в разные дни.")
            : String(localized: "Разные водители в разные дни отмечали здесь треногу.")]
        if let peak = TripodHabit.mapLabel(peak: place.peak) {
            parts.append(peak.prefix(1).uppercased() + peak.dropFirst() + ".")
        }
        parts.append(String(localized: "Стоит ли она сейчас, неизвестно."))
        return parts.joined(separator: " ")
    }

    /// Тот же растр, что на карте, в теме листа.
    private var icon: UIImage {
        let suffix = scheme == .dark ? "-n" : "-d"
        let look = CameraMarkerLook.placeRasters.first { $0.suffix == suffix } ?? CameraMarkerLook.placeRasters[0]
        return CameraIconArt.marker(.tripod, look: look)
    }
}
