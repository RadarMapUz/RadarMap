//
//  TripStatsSheet+Pages.swift
//  RadarMap
//
//  Страницы стека «Итогов» (каркас 08.12): «Поездки» окна, «Поездки» за всё
//  время (по месяцам — бывший архив) и «Смены». Шапка push-страниц —
//  системная «‹ Итоги» слева. Глубина — не больше трёх уровней:
//  Итоги → Поездки → Поездка → Проезд.
//

import SwiftUI

extension TripStatsSheet {

    // MARK: - Поездки окна

    /// Подпись окна под заголовком, дни обычным регистром — одна группа на
    /// день. Свайп влево — «Удалить», долгое нажатие — повтор и склейка.
    /// Список — `List`: свайп удаления есть только у него.
    var tripsPage: some View {
        let itogi = current
        let summary = itogi.summary
        return List {
            Section {
                Text(windowCaption(summary))
                    .font(.ui(12))
                    .foregroundStyle(Theme.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, Theme.Space.tight)
                    .itogiPlainRow()
                if let pair = mergeSuggestion {
                    mergeSuggestionCard(pair)
                        .itogiPlainRow()
                }
            }
            tripRows(itogi.trips)
        }
        .listStyle(.insetGrouped)
        .listSectionSpacing(.compact)
        .scrollContentBackground(.hidden)
        .environment(\.defaultMinListRowHeight, 0)
        .background(Theme.background)
        .navigationTitle("Поездки")
        .navigationBarTitleDisplayMode(.inline)
    }

    /// «30 ноя – 6 дек · 14 поездок · 248 км».
    func windowCaption(_ summary: PeriodSummary) -> String {
        [period.rangeTitle(containing: anchor),
         "\(summary.trips)\u{00A0}" + Formatting.tripsLabel(summary.trips),
         Formatting.distance(summary.distance)].joined(separator: " · ")
    }

    /// Поездки по дням: секция на день, свайп влево — «Удалить» (полный свайп
    /// выключен: поездка не должна исчезать от неловкого жеста).
    @ViewBuilder
    func tripRows(_ records: [TripRecord]) -> some View {
        ForEach(TripHistory.dayGroups(records.filter { !deletedTripIDs.contains($0.id) }), id: \.day) { group in
            Section {
                ForEach(group.records) { record in
                    Button {
                        path.append(.trip(record.id))
                    } label: {
                        TripListRow(record: record, title: Formatting.clock(record.startedAt))
                    }
                    .buttonStyle(PressableStyle(.row))
                    .accessibilityElement(children: .combine)
                    .accessibilityHint(Text("Открыть подробности"))
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Theme.surface)
                    .listRowSeparatorTint(Theme.stroke)
                    .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                        Button(role: .destructive) {
                            pendingDeleteID = record.id
                        } label: {
                            Label("Удалить", systemImage: "trash")
                        }
                    }
                    .contextMenu { tripMenu(record) }
                    .confirmationDialog(Text("Удалить поездку?"),
                                        isPresented: Binding(get: { pendingDeleteID == record.id },
                                                             set: { if !$0 { pendingDeleteID = nil } }),
                                        titleVisibility: .visible) {
                        Button("Удалить поездку", role: .destructive) { deleteTrip(record) }
                        Button("Отмена", role: .cancel) {}
                    } message: {
                        Text(Self.deleteMessage(record))
                    }
                }
            } header: {
                Text(Self.dayHeader(group.day))
                    .font(.ui(12, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                    .textCase(nil)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }

    /// «Сегодня, 6 декабря» / «Пт, 4 декабря» — обычным регистром.
    static func dayHeader(_ day: Date) -> String {
        let calendar = Calendar.current
        let date = day.formatted(.dateTime.day().month(.wide).locale(Formatting.numberLocale))
        if calendar.isDateInToday(day) || calendar.isDateInYesterday(day) {
            return Formatting.dayTitle(day) + ", " + date
        }
        return day.formatted(.dateTime.weekday(.abbreviated).locale(Formatting.numberLocale)) + ", " + date
    }

    @ViewBuilder
    func tripMenu(_ record: TripRecord) -> some View {
        if let onRoute, let end = record.endCoordinate {
            Button {
                dismiss()
                onRoute(end, String(localized: "Как в прошлый раз"))
            } label: {
                Label("Повторить маршрут", systemImage: "arrow.triangle.turn.up.right.circle")
            }
        }
        if env.trip.canMergeWithPrevious(id: record.id) {
            Button {
                merge(next: record)
            } label: {
                Label("Объединить с предыдущей", systemImage: "arrow.triangle.merge")
            }
        }
        Button(role: .destructive) {
            pendingDeleteID = record.id
        } label: {
            Label("Удалить запись", systemImage: "trash")
        }
    }

    /// «5 декабря, 08:42 · 12,4 км» — какая именно поездка уйдёт, и что вернуть её нельзя.
    static func deleteMessage(_ record: TripRecord) -> String {
        let trip = Formatting.tripTitle(record.startedAt) + " · " + Formatting.distance(record.distanceMeters)
        return String(format: String(localized: "%@. Трек, проезды камер и дневные итоги удалятся без возврата."), trip)
    }

    func deleteTrip(_ record: TripRecord) {
        pendingDeleteID = nil
        // Прячем строку, только если удаление прошло: отклонённое (история
        // ещё не прочитана) иначе скрыло бы живую запись до переоткрытия.
        withMotion {
            guard env.trip.deleteRecord(id: record.id) else { return }
            deletedTripIDs.insert(record.id)
        }
    }

    // MARK: - Поездки за всё время

    var archivePage: some View {
        ArchiveTripsPage { record in path.append(.trip(record.id)) }
    }

    // MARK: - Смены

    var shiftsPage: some View {
        ScrollView {
            VStack(spacing: Theme.Space.edge) {
                WorkShiftsCard(shifts: WorkShiftsCard.shown(env.workShifts))
            }
            .padding(Theme.Space.edge)
        }
        .background(Theme.background)
        .navigationTitle("Смены")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// «Новые камеры на ваших дорогах» — список. Вход из «Итогов» убран (решение
/// 08.12: камеры переезжают на карту). Плашку на карте, которая будет его
/// открывать, делает другой этап — до него экран ниоткуда не открывается.
struct CameraNewsPage: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    let items: [CameraNews.Item]

    @State private var cameras: [Camera] = []

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Theme.Space.edge) {
                Text("Появились с обновлением базы там, где вы ездили за два месяца")
                    .font(.ui(12))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, Theme.Space.tight)
                if !cameras.isEmpty {
                    ItogiRowGroup(items: cameras.prefix(AppConfig.cameraNewsRows).map { camera in
                        ItogiRowItem(id: "\(camera.id)", symbol: Icon.cameras, title: camera.displayTitle,
                                     caption: camera.kind.displayName)
                    })
                }
                SecondaryButton(title: "Понятно") {
                    withMotion(Motion.standard) { env.roadMemory.dismissNews() }
                    dismiss()
                }
            }
            .padding(Theme.Space.edge)
        }
        .background(Theme.background)
        .navigationTitle(String(localized: "Новые камеры: \(items.count)"))
        .navigationBarTitleDisplayMode(.inline)
        .task(id: items.map(\.id)) {
            let ids = Set(items.map(\.id))
            let order = Dictionary(items.enumerated().map { ($1.id, $0) }, uniquingKeysWith: { a, _ in a })
            cameras = env.cameras.cameras.filter { ids.contains($0.id) }
                .sorted { (order[$0.id] ?? 0) < (order[$1.id] ?? 0) }
        }
    }
}

/// Строка `List` без своей подложки и разделителя: карточки страниц «Итогов»
/// рисуют фон сами (statCard), список даёт только прокрутку и свайп.
extension View {
    func itogiPlainRow() -> some View {
        self.listRowInsets(EdgeInsets(top: Theme.Space.gap, leading: 0, bottom: Theme.Space.gap, trailing: 0))
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
    }
}
