//
//  PeriodShareCard.swift
//  RadarMap
//
//  «Моя неделя за рулём» — шеринг-карточка периода: карта и тот же герой,
//  что в «Итогах» (километры, время за рулём · поездки, вердикт у камер,
//  рейтинг кольцом). Место превышения наружу не уходит: карточка
//  публикуется, а «где» — часть чужого маршрута. Без плиток, чипов и денег.
//

import SwiftUI

struct PeriodShareCard: View {
    let summary: PeriodSummary
    let periodTitle: String
    var mapImage: UIImage? = nil
    var format: ShareFormat = .feed
    var scheme: ColorScheme = .dark

    var body: some View {
        ShareCardShell(subtitle: periodTitle, format: format, scheme: scheme) {
            if let mapImage {
                ShareMapFrame(image: mapImage)
                    .padding(.horizontal, Theme.Space.section)
                    .padding(.top, Theme.Space.edge)
                hero
                    .padding(.vertical, Theme.Space.section)
            } else {
                // Треки старше недели не хранятся: без карты итог — по центру.
                Spacer(minLength: 0)
                hero
                Spacer(minLength: 0)
            }
        }
    }

    private var hero: some View {
        ShareHero(distanceMeters: summary.distance,
                  facts: ItogiPeriodHero<EmptyView>.factsLine(moving: summary.movingDuration, count: summary.trips),
                  verdict: TripStatsSheet.verdict(summary), score: summary.rating)
    }
}
