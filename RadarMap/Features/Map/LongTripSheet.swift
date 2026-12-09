//
//  LongTripSheet.swift
//  RadarMap
//
//  «Перед дальней дорогой» (12.4) — лист из панели маршрута длиннее 100 км,
//  до «Поехали»: карта областей по пути (что на телефоне, что докачать одной
//  кнопкой), камеры и посты по порядку с километром от старта, заправки
//  своего топлива по «Машине» с отклонением от дороги и самым длинным
//  отрезком без них.
//
//  Решения — в чистом LongTripBrief, данные — RouteCorridorService (только с
//  телефона: ни одного нового запроса о маршруте). Здесь разметка.
//
//  CarPlay этого листа нет — сознательно. В машине на вопросы этого листа
//  уже отвечают «Куда» → «Камеры впереди» (с постами) и плитки «АЗС»/«Метан»
//  (впереди по маршруту — заездом). Остальное здесь — решение на стоянке:
//  мегабайты и план заправок на 300 км, а длинный справочный список на
//  экране машины — ровно то, чего Developer Guide просит не делать.
//

import CoreLocation
import SwiftUI

struct LongTripSheet: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    /// Показать камеру на карте.
    let onFocus: (Camera) -> Void
    /// Заехать на заправку по пути.
    let onPick: (Venue) -> Void

    @State private var report: RouteCorridorService.LongTrip?
    @State private var loading = true
    @State private var fuelKind: Venue.Kind?

    var body: some View {
        ScrollViewReader { proxy in
            SheetPage(title: Text("Перед дальней дорогой")) {
                summary
                LongTripMapSection(missingBytes: report?.missingBytes ?? 0)
                // Заправки — до камер: короткий раздел, по которому решают
                // до выезда, не должен прятаться за полусотней строк камер.
                section { fuel }.id(Anchor.fuel)
                section { checkpoints }.id(Anchor.cameras)
                footer
            }
            #if DEBUG
            // Скриншот-хук `-longTripSection cameras|fuel`: прокрутить к разделу.
            .onChange(of: loading) { _, now in
                let args = ProcessInfo.processInfo.arguments
                guard !now, let i = args.firstIndex(of: "-longTripSection"), i + 1 < args.count,
                      let anchor = Anchor(rawValue: args[i + 1]) else { return }
                Task {
                    await Task.pause(seconds: 0.5)
                    proxy.scrollTo(anchor, anchor: anchor == .download ? .center : .top)
                }
            }
            #endif
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .task(id: loadKey) {
            report = await env.corridor.brief(route: env.route, kinds: env.settings.vehicleEnergy.stops)
            loading = false
        }
    }

    /// Новый вариант, другая машина в настройках или докачанные файлы
    /// заведений — пересборка.
    private var loadKey: LoadKey {
        LoadKey(line: env.route.selected.map { ObjectIdentifier($0.polyline) },
                energy: env.settings.vehicleEnergy, cells: env.corridor.cellsRevision)
    }

    /// Разделы для скриншот-хука; `download` — кнопка карты (LongTripMapSection).
    enum Anchor: String { case cameras, fuel, download }

    private struct LoadKey: Equatable {
        let line: ObjectIdentifier?
        let energy: VehicleEnergy
        let cells: Int
    }

    // MARK: - Сводка

    private var summary: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(verbatim: env.route.destinationName)
                .font(.rounded(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
                .lineLimit(2)
            Text(verbatim: env.route.distanceText + " · " + env.route.etaText)
                .font(.numeral(24, .heavy))
                .foregroundStyle(Theme.textPrimary)
            if let line = tallyLine {
                Text(verbatim: line)
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 2)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statCard(padding: 16, radius: Theme.cornerMedium)
    }

    /// «28 камер · 4 поста ДПС · 3 заправки с метаном»: заправки — своего топлива.
    private var tallyLine: String? {
        guard let brief = report?.brief else { return nil }
        var parts: [String] = []
        if !brief.tally.isEmpty { parts.append(LongTripText.tally(brief.tally)) }
        if let kind = shownKind,
           let plan = brief.fuel.first(where: { $0.kind == kind }), !plan.items.isEmpty {
            parts.append(LongTripText.fuelTally(kind, count: plan.items.count))
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    // MARK: - Камеры и посты

    @ViewBuilder private var checkpoints: some View {
        GroupTitle(title: String(localized: "Камеры и посты по порядку"))
        if loading {
            loadingRow
        } else if let brief = report?.brief {
            if brief.checkpoints.isEmpty {
                note(String(localized: "Камер и постов по пути нет"))
            } else {
                LazyVStack(spacing: 0) {
                    ForEach(Array(brief.checkpoints.enumerated()), id: \.element.id) { index, checkpoint in
                        if index > 0 { divider }
                        checkpointRow(checkpoint)
                    }
                }
                .statCard(padding: 0, radius: Theme.cornerMedium)
            }
        }
    }

    /// Адрес — заголовком, под ним «64 км от старта · Камера скорости».
    private func checkpointRow(_ checkpoint: LongTripBrief.Checkpoint) -> some View {
        let place = checkpoint.lead.displayTitle
        let kind = LongTripText.title(checkpoint)
        let from = String(format: String(localized: "%@ от старта"), LongTripText.km(checkpoint.along))
        return Button {
            onFocus(checkpoint.lead)
            dismiss()
        } label: {
            HStack(spacing: RowMetrics.gap) {
                CameraIcon(kind: checkpoint.lead.kind, side: RowMetrics.badge,
                           dashedRim: checkpoint.lead.isUnconfirmedLiveMark,
                           active: checkpoint.lead.isActiveLiveMark(now: Date()))
                RowContent(title: place.isEmpty ? kind : place, caption: from + " · " + kind)
            }
            .padding(.horizontal, RowMetrics.horizontal)
            .padding(.vertical, RowMetrics.vertical)
            .frame(minHeight: Theme.controlSize)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.row))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: LongTripText.spoken(checkpoint)))
        .accessibilityHint(Text("Показать на карте"))
    }

    // MARK: - Заправки

    private var kinds: [Venue.Kind] { env.settings.vehicleEnergy.stops }

    private var shownKind: Venue.Kind? {
        fuelKind.flatMap { kinds.contains($0) ? $0 : nil } ?? kinds.first
    }

    @ViewBuilder private var fuel: some View {
        if let kind = shownKind {
            GroupTitle(title: LongTripText.fuelHeader(kind))
            if kinds.count > 1 { fuelChips }
            if loading {
                loadingRow
            } else if let report, let plan = report.brief.fuel.first(where: { $0.kind == kind }) {
                fuelPlan(plan, report: report)
            }
        }
    }

    @ViewBuilder
    private func fuelPlan(_ plan: LongTripBrief.Fuel, report: RouteCorridorService.LongTrip) -> some View {
        let progress = env.route.progressAlong
        if let gap = plan.gap {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: plan.items.isEmpty ? LongTripText.none(plan.kind)
                     : LongTripText.gapTitle(plan.kind, meters: gap.meters))
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(plan.items.isEmpty ? Theme.warning : Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                if !plan.items.isEmpty {
                    Text(verbatim: LongTripText.gapDetail(gap, progress: progress,
                                                          routeLength: report.brief.routeLength))
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textSecondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .statCard(padding: 16, radius: Theme.cornerMedium)
            .accessibilityElement(children: .combine)
        } else {
            // Данных на весь путь нет — «дальше нет» не обещаем.
            note(report.missingCells > 0
                 ? String(localized: "Часть пути без данных о заправках — скачаются кнопкой выше")
                 : String(localized: "Для части пути данных о заправках пока нет — список может быть неполным"))
        }
        let shown = Array(plan.items.prefix(AppConfig.longTripFuelRows))
        if !shown.isEmpty {
            VStack(spacing: 0) {
                ForEach(Array(shown.enumerated()), id: \.element.id) { index, item in
                    if index > 0 { divider }
                    venueRow(item)
                }
            }
            .statCard(padding: 0, radius: Theme.cornerMedium)
        }
        if plan.items.count > AppConfig.longTripFuelRows {
            note(String(format: String(localized: "Ещё %@ дальше по пути"),
                        String(plan.items.count - AppConfig.longTripFuelRows)))
        }
    }

    private var fuelChips: some View {
        HStack(spacing: 8) {
            ForEach(kinds, id: \.self) { kind in
                ChoiceChip(title: LocalizedStringKey(kind.title), isSelected: kind == shownKind) {
                    fuelKind = kind
                    UISelectionFeedbackGenerator().selectionChanged()
                }
            }
        }
    }

    /// «Заехать» — кнопкой, как в «По пути»: видно, что маршрут изменится.
    private func venueRow(_ item: CorridorVenues.Item) -> some View {
        let venue = item.venue
        let station = venue.kind == .cng && env.cng.isActive ? env.cng.station(for: venue.point) : nil
        let from = String(format: String(localized: "%@ от старта"), LongTripText.km(item.along))
        return VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: RowMetrics.gap) {
                RowContent(title: venue.title, caption: from + " · " + LongTripText.venueDetail(item))
                    .accessibilityHidden(true)
                PillButton(title: String(localized: "Заехать")) {
                    onPick(venue)
                    dismiss()
                }
                .accessibilityLabel(Text(verbatim: LongTripText.spoken(item)))
                .accessibilityHint(Text("Заехать по пути"))
            }
            if let station, let caption = CngRules.caption(station) {
                Text(verbatim: caption)
                    .font(.rounded(12, .semibold))
                    .foregroundStyle(station.status == .nogas ? Theme.textTertiary : Theme.success)
                    .accessibilityHidden(true)
            }
        }
        .padding(.horizontal, RowMetrics.horizontal)
        .padding(.vertical, RowMetrics.vertical)
        .frame(minHeight: Theme.controlSize)
    }

    // MARK: - Общие куски

    /// Раздел одним вью: якорь `id` ставится на целое, а не на каждую строку.
    private func section<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 16) { content() }
    }

    private var divider: some View {
        Divider().overlay(Theme.stroke)
            .padding(.leading, RowMetrics.horizontal)
    }

    private var loadingRow: some View {
        HStack(spacing: 12) {
            ProgressView()
            Text("Собираем по пути…")
                .font(.rounded(15))
                .foregroundStyle(Theme.textSecondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statCard(padding: 16, radius: Theme.cornerMedium)
    }

    private func note(_ text: String) -> some View {
        Text(verbatim: text)
            .font(.rounded(15))
            .foregroundStyle(Theme.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .statCard(padding: 16, radius: Theme.cornerMedium)
    }

    /// Один футер в конце листа: что собрано на телефоне, радиус поиска заправок
    /// и срок жизни отметок водителей (когда они есть в списке).
    private var footer: some View {
        var parts = [String(localized: "Собрано на телефоне из уже скачанного — о маршруте сервер ничего нового не узнаёт.")]
        if shownKind != nil {
            parts.append(String(format: String(localized: "Не дальше %@ от дороги"),
                                Formatting.distance(AppConfig.corridorVenueMeters)) + ".")
        }
        if (report?.brief.tally.crowd ?? 0) > 0 {
            parts.append(String(localized: "Отметки водителей живут несколько часов — к этому месту их может уже не быть."))
        }
        return Text(verbatim: parts.joined(separator: " "))
            .font(.rounded(12))
            .foregroundStyle(Theme.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, 4)
    }
}
