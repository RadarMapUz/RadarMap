//
//  TripStatsSheet+Lifetime.swift
//  RadarMap
//
//  «Всё время» — третий сегмент «Итогов» (каркас 08.12, окно 17): герой —
//  пробег и время за рулём, рекорд без штрафа, «Поездки по месяцам ›» (бывший
//  архив), полученные достижения строками и «Впереди» с прогрессом. Здесь же
//  отправка карточки периода.
//

import SwiftUI

extension TripStatsSheet {

    // MARK: - Всё время

    @ViewBuilder
    func lifetimeBody(trip: TripStats) -> some View {
        if trip.isLifetimeTrusted {
            let stats = trip.lifetime
            // Пока дневные итоги не сложены — без нулей в герое.
            if let facts = lifetimeFacts {
                lifetimeHero(facts)
            }
            ItogiRowGroup(items: lifetimeRows(stats, trip: trip))
            achievementGroups(stats)
        } else {
            // До переноса старых счётчиков цифры «всего» — не ответ (S9).
            EmptyState(symbol: Icon.lifetime,
                       title: String(localized: "Считаем итоги за всё время"),
                       message: String(localized: "Это займёт несколько секунд"))
        }
    }

    /// Пробег, время и поездки — из дневных итогов, как «с …» в шапке.
    private func lifetimeHero(_ facts: ItogiLifetimeFacts) -> some View {
        let parts = ItogiPeriodHero<EmptyView>.split(Formatting.distance(facts.distanceMeters))
        let moving = facts.movingDuration
        let rest = " " + String(localized: "за рулём") + " · \(facts.trips)\u{00A0}" + Formatting.tripsLabel(facts.trips)
        return VStack(alignment: .leading, spacing: 4) {
            Text("Пробег")
                .font(.rounded(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
                .accessibilityAddTraits(.isHeader)
            HStack(alignment: .firstTextBaseline, spacing: 4) {
                Text(parts.number)
                    .font(.numeral(38, .heavy))
                    .foregroundStyle(Theme.textPrimary)
                Text(parts.unit)
                    .font(.rounded(19, .semibold))
                    .foregroundStyle(Theme.textSecondary)
            }
            (Text(Formatting.unbreakable(Formatting.duration(moving)))
                .font(.rounded(15, .semibold)).foregroundStyle(Theme.textPrimary)
             + Text(rest).foregroundStyle(Theme.textSecondary))
                .font(.rounded(15))
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statCard()
        .accessibilityElement(children: .combine)
    }

    private func lifetimeRows(_ stats: LifetimeStats, trip: TripStats) -> [ItogiRowItem] {
        var items: [ItogiRowItem] = []
        if stats.bestStreak > 0 {
            items.append(ItogiRowItem(
                id: "record", symbol: Icon.record,
                title: String(localized: "Рекорд без штрафа"),
                value: "\(stats.bestStreak)\u{00A0}" + Formatting.tripsLabel(stats.bestStreak) + " "
                    + String(localized: "подряд")))
        }
        items.append(ItogiRowItem(
            id: "archive", symbol: Icon.archive,
            title: String(localized: "Поездки по месяцам"),
            value: "\(trip.storedTripCount)", valueTint: Theme.textSecondary,
            action: { path.append(.archive) }))
        return items
    }

    // MARK: - Достижения

    /// Полученные — строками, впереди — с прогрессом. Тап — лист достижения.
    @ViewBuilder
    private func achievementGroups(_ stats: LifetimeStats) -> some View {
        let all = Achievements.all(for: stats)
        let earned = all.filter(\.earned)
        let ahead = all.filter { !$0.earned }
        if !earned.isEmpty {
            group(String(format: String(localized: "Достижения · получено %lld"), earned.count),
                  earned.map { badge in
                      ItogiRowItem(id: badge.id, symbol: badge.icon, tint: Theme.success,
                                   title: badge.title,
                                   action: { selectedBadge = badge })
                  })
        }
        if !ahead.isEmpty {
            VStack(alignment: .leading, spacing: 14) {
                ItogiGroupTitle(title: String(localized: "Впереди"))
                VStack(spacing: 0) {
                    ForEach(Array(ahead.prefix(AppConfig.itogiAchievementsAhead).enumerated()), id: \.element.id) { index, badge in
                        if index > 0 {
                            Divider().overlay(Theme.stroke).padding(.leading, RowMetrics.dividerLeading)
                        }
                        aheadRow(badge)
                    }
                }
                .statCard(padding: 0, radius: Theme.cornerMedium)
            }
        }
    }

    /// «15 000 км · 12 480 из 15 000 · 83 %» и полоса под строкой.
    private func aheadRow(_ badge: Achievement) -> some View {
        Button {
            selectedBadge = badge
        } label: {
            VStack(alignment: .leading, spacing: 8) {
                RowContent(symbol: badge.icon, title: badge.title,
                           caption: badge.progressText,
                           value: Formatting.decimal(badge.fraction * 100, digits: 0) + "\u{00A0}%",
                           valueKind: .choice, chevron: true)
                MeterBar(value: badge.fraction)
                    .padding(.leading, RowMetrics.badge + RowMetrics.gap)
            }
            .padding(.horizontal, RowMetrics.horizontal)
            .padding(.vertical, RowMetrics.vertical)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.row))
        .accessibilityElement(children: .combine)
    }

    // MARK: - Шеринг

    /// «Всё время» — та же карточка периода по дневным итогам с первого дня.
    func shareLifetime() {
        guard let first = lifetimeFacts?.firstDay else { return }
        let summary = TripDayBook.summary(env.trip.days, in: DateInterval(start: first, end: Date()))
        guard !summary.isEmpty else { return }
        let title = String(format: String(localized: "с %@"),
                           first.formatted(.dateTime.day().month(.wide).year().locale(Formatting.numberLocale)))
        shareSubject = ShareSubjectBox(subject: .period(summary, title: title, map: nil))
    }

    /// Рендерим карточку в момент тапа — данные всегда свежие, открытие не тормозим.
    func share(summary: PeriodSummary) {
        guard !summary.isEmpty else { return }
        // Даты, а не одно слово: «Неделя» на картинке через месяц не значит
        // ничего, «3–9 августа» остаётся понятным всегда.
        let periodTitle = period.rangeTitle(containing: anchor)
        let tracks = mapData.tracks
        Task {
            let passes = TripHistory.records(env.trip.history, period: period,
                                             anchor: anchor).flatMap(\.passed)
            let map = await TripMapSnapshot.render(
                track: tracks.flatMap { $0 }, passes: passes,
                size: CGSize(width: 1032, height: 420))
            shareSubject = ShareSubjectBox(
                subject: .period(summary, title: periodTitle, map: map))
        }
    }
}
