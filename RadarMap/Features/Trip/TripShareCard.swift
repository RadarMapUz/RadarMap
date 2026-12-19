//
//  TripShareCard.swift
//  RadarMap
//
//  Карточка поездки для соцсетей (картинка 1080×1350 или 1080×1920): карта
//  в рамке карточки, под ней тот же герой, что в «Итогах», — километры,
//  время за рулём, вердикт у камер словом и балл кольцом. Без карты
//  (офлайн) — трек на том же месте. Без плиток-метрик, градиентов и денег:
//  сумма штрафа — только в «Итогах».
//

import SwiftUI
import UIKit

struct TripShareCard: View {
    let record: TripRecord
    var mapImage: UIImage? = nil
    var format: ShareFormat = .feed
    var scheme: ColorScheme = .dark

    var body: some View {
        ShareCardShell(subtitle: Formatting.dateAndClock(record.startedAt), format: format, scheme: scheme) {
            map
                .padding(.horizontal, Theme.Space.section)
                .padding(.top, Theme.Space.edge)
            ShareHero(distanceMeters: record.distanceMeters, facts: facts,
                      verdict: record.cameraVerdict, score: record.score.map { Int($0) })
                .padding(.vertical, Theme.Space.section)
        }
    }

    @ViewBuilder private var map: some View {
        if let mapImage {
            ShareMapFrame(image: mapImage)
        } else {
            let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
            TrackCanvas(points: record.trackPoints, passes: record.passed, lineWidth: 5)
                .padding(Theme.Space.section)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Theme.surface, in: shape)
                .overlay(shape.strokeBorder(Theme.stroke, lineWidth: 1))
        }
    }

    /// «29 мин за рулём · 3 проезда камер» — длительность та же, что везде
    /// (`movingDuration`): стоянка в поездке за рулём не считается.
    private var facts: String { Self.facts(record) }

    static func facts(_ record: TripRecord) -> String {
        var parts = [Formatting.unbreakable(Formatting.duration(record.movingDuration)) + " "
                     + String(localized: "за рулём")]
        if record.camerasPassed > 0 {
            parts.append("\(record.camerasPassed)\u{00A0}" + Formatting.passesLabel(record.camerasPassed))
        }
        return parts.joined(separator: " · ")
    }
}
