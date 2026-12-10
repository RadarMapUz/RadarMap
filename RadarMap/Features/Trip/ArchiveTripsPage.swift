//
//  ArchiveTripsPage.swift
//  RadarMap
//
//  «Поездки» за всё время — сохранённые поездки по месяцам (каркас 08.12,
//  окно 18). Отдельного листа «Архив» больше нет: это страница стека
//  «Итогов» (Итоги → Поездки → Поездка), строка та же, что у поездок окна.
//

import SwiftUI
import CoreLocation

struct ArchiveTripsPage: View {
    @Environment(AppEnvironment.self) private var env
    let onOpen: (TripRecord) -> Void

    @State private var onlyFined = false
    @State private var months: [TripArchive.Month] = []
    /// Километры месяца (по дневным итогам) — вместе с группировкой, не в body.
    @State private var monthMeters: [Date: Double] = [:]

    private struct Key: Equatable {
        let revision: Int
        let onlyFined: Bool
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: Theme.Space.gap) {
                if env.trip.history.isEmpty {
                    EmptyState(symbol: Icon.trips,
                               title: String(localized: "Поездок пока нет"),
                               message: String(localized: "Первая появится здесь сразу после того, как вы доедете."))
                } else {
                    Picker("", selection: $onlyFined.animation(Motion.ok(Motion.standard))) {
                        Text("Все").tag(false)
                        Text("С превышениями").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .padding(.bottom, Theme.Space.tight)
                    if months.isEmpty, onlyFined {
                        Text("Поездок с превышениями среди сохранённых нет")
                            .font(.ui(15))
                            .foregroundStyle(Theme.textSecondary)
                            .padding(.top, Theme.Space.inset)
                    }
                }
                ForEach(months, id: \.start) { month in
                    HStack(alignment: .firstTextBaseline) {
                        Text(month.start.formatted(.dateTime.month(.wide).year()
                                                    .locale(NumberFormat.locale)))
                            .font(.ui(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                        Spacer(minLength: Theme.Space.gap)
                        Text(Formatting.distance(monthMeters[month.start] ?? 0))
                            .font(.ui(15).monospacedDigit())
                            .foregroundStyle(Theme.textSecondary)
                    }
                    .padding(.horizontal, Theme.Space.tight)
                    .padding(.top, Theme.Space.gap)
                    .accessibilityElement(children: .combine)
                    .accessibilityAddTraits(.isHeader)
                    VStack(spacing: 0) {
                        ForEach(Array(month.records.enumerated()), id: \.element.id) { index, record in
                            if index > 0 { Divider().overlay(Theme.stroke).padding(.leading, RowMetrics.horizontal) }
                            row(record)
                        }
                    }
                    .statCard(padding: 0)
                }
                // Месяцы, не прочитанные на старте (история по месяцам,
                // 15.1), — по прокрутке: список дошёл до конца — читаем
                // следующий месяц вне main. Не прочёлся — не крутимся.
                if !env.trip.olderMonths.isEmpty {
                    ProgressView()
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, Theme.Space.inset)
                        .task(id: env.trip.olderMonths.first) { await env.trip.loadOlderMonth() }
                }
                if !months.isEmpty {
                    Text("Треки хранятся неделю, итоги — без срока")
                        .font(.ui(12))
                        .foregroundStyle(Theme.textTertiary)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.horizontal, Theme.Space.tight)
                        .padding(.top, Theme.Space.gap)
                }
            }
            .padding(Theme.Space.edge)
        }
        .backport.scrollEdgeEffectStyle(.hard, for: .top)
        .background(Theme.background)
        .onAppear { env.usage.noteScreen("allTrips") }
        .navigationTitle("Поездки")
        .navigationBarTitleDisplayMode(.inline)
        // Группировка — на смену истории или фильтра, не в body.
        .task(id: Key(revision: env.trip.dataRevision, onlyFined: onlyFined)) {
            let grouped = TripArchive.months(env.trip.history, onlyFined: onlyFined)
            months = grouped
            // Сумма месяца — по дневным итогам, как в календаре: записи
            // старше месяца вычищены, и сумма по ним занижала бы месяц.
            let days = env.trip.days
            monthMeters = Dictionary(uniqueKeysWithValues: grouped.map { month in
                let interval = Calendar.current.dateInterval(of: .month, for: month.start)
                    ?? DateInterval(start: month.start, duration: 31 * 86_400)
                return (month.start, TripDayBook.summary(days, in: interval).distance)
            })
        }
    }

    private var homeCoordinate: CLLocationCoordinate2D? {
        env.settings.homePlace?.coordinate
            ?? env.learnedPlaces.first { $0.kind == .home }?.coordinate
    }

    private var workCoordinate: CLLocationCoordinate2D? {
        env.settings.workPlace?.coordinate
            ?? env.learnedPlaces.first { $0.kind == .work }?.coordinate
    }

    private func row(_ record: TripRecord) -> some View {
        let finish = TripArchive.finish(record.endCoordinate, home: homeCoordinate, work: workCoordinate)
        return Button {
            onOpen(record)
        } label: {
            // Та же строка, что в поездках окна; по месяцам — с датой.
            TripListRow(record: record,
                        title: Formatting.dateAndClock(record.startedAt, .dateTime.weekday(.abbreviated).day().month(.abbreviated)),
                        finish: finish)
        }
        .buttonStyle(PressableStyle(.row))
        .accessibilityElement(children: .combine)
        .accessibilityHint(Text("Открыть подробности"))
    }
}
