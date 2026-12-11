//
//  TripStatsSheet+Trips.swift
//  RadarMap
//
//  Итоги: предложение склеить две поездки (список — TripStatsSheet+Pages).
//

import SwiftUI

extension TripStatsSheet {

    // MARK: - Предложение склейки

    /// Пара «предыдущую завершили кнопкой, новая стартовала рядом и скоро»:
    /// автосклейка не имела права (ручной стоп — намерение), но чаще всего это
    /// заезд в магазин со стопом по привычке — предлагаем объединить одним тапом.
    var mergeSuggestion: (previous: TripRecord, next: TripRecord)? {
        guard !mergeSuggestionHidden else { return nil }
        let history = env.trip.history
        guard history.count >= 2 else { return nil }
        let next = history[0], previous = history[1]
        // Уже отклоняли для этой пары — не пристаём.
        guard Storage.double(.mergeSuggestDismissedID) != next.id else { return nil }
        // Карточка живёт рядом со списком своего окна, а не во всех периодах.
        guard period.interval(containing: anchor).contains(next.startedAt) else { return nil }
        guard TripMerge.suggestsMerge(previous: previous, next: next,
                                      savedPlaces: env.settings.savedPlaceCoordinates)
        else { return nil }
        return (previous, next)
    }

    func mergeSuggestionCard(_ pair: (previous: TripRecord, next: TripRecord)) -> some View {
        let gap = pair.next.startedAt.timeIntervalSince(pair.previous.endedAt)
        return VStack(alignment: .leading, spacing: Theme.Space.inset) {
            HStack(spacing: Theme.Space.inset) {
                IconBadge(symbol: "arrow.triangle.merge", tint: Theme.textSecondary, size: 30)
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    Text("Похоже, это одна поездка")
                        .font(.ui(15, .bold))
                        .foregroundStyle(Theme.textPrimary)
                    Text(String(format: String(localized: "%1$@ и %2$@ разделяет стоянка %3$@"),
                                Formatting.clock(pair.previous.startedAt),
                                Formatting.clock(pair.next.startedAt),
                                Formatting.duration(gap)))
                        .font(.ui(15))
                        .foregroundStyle(Theme.textSecondary)
                }
                Spacer(minLength: 0)
            }
            HStack(spacing: Theme.Space.gap) {
                // Средняя вибрация — в merge(): тот же путь у контекстного меню.
                PillButton(title: String(localized: "Объединить"), fill: true, touch: .ownFeedback) {
                    merge(next: pair.next)
                }
                PillButton(title: String(localized: "Это разные"), style: .quiet, fill: true, touch: .cancel) {
                    Storage.set(pair.next.id, for: .mergeSuggestDismissedID)
                    withMotion(Motion.standard) { mergeSuggestionHidden = true }
                }
            }
        }
        .statCard()
    }

    /// Объединение из карточки и из контекстного меню — одним путём.
    func merge(next record: TripRecord) {
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        withMotion(Motion.standard) {
            env.trip.mergeWithPrevious(id: record.id)
        }
    }
}
