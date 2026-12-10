//
//  TripStatsSheet+Road.swift
//  RadarMap
//
//  Итоги (31E, каркас 08.12): «Пробки» и «Скорость вне камер» — время в
//  пробках и путь выше лимита вне камер, каждая тема — своя страница стека.
//
//  Всё здесь — своё, с телефона: пробки — по собственным трекам
//  (TrafficTime), превышения — по лимиту дороги, который и так считается в
//  поездке (OverLimit). Слова «штраф» тут нет нарочно: у камер своя карточка.
//

import SwiftUI
import CoreLocation

/// Какую расшифровку открыть — и данные, с которыми её открыли (правило 14:
/// шит объясняет ровно то число, по которому тапнули).
struct RoadHabitPayload: Identifiable {
    enum Kind { case jams, overLimit }
    let id = UUID()
    let kind: Kind
    let summary: PeriodSummary
    let jams: TrafficTime.Period
    let places: [OverLimit.Place]
    let periodTitle: String
}

extension TripStatsSheet {

    /// Данные листа «Пробки и лимит» — с той же сводкой, что строка раздела.
    func payload(_ kind: RoadHabitPayload.Kind, _ itogi: ItogiScreen) -> RoadHabitPayload {
        RoadHabitPayload(kind: kind, summary: itogi.summary, jams: itogi.jams, places: itogi.overLimitPlaces,
                         periodTitle: period.rangeTitle(containing: anchor))
    }

    /// «36 %», «меньше 1 %» — неразрывно с процентом.
    nonisolated static func percentText(_ share: Double) -> String {
        let percent = Int((share * 100).rounded())
        if percent == 0, share > 0 { return String(localized: "меньше 1 %") }
        return "\(percent)\u{00A0}%"
    }
}

/// «Пробки» и «Скорость вне камер» — две страницы стека «Итогов»: обе
/// открываются строками группы «Дорога». Как считаем — общая страница раздела.
struct RoadHabitPage: View {
    @Environment(AppEnvironment.self) private var env
    let payload: RoadHabitPayload
    private var kind: RoadHabitPayload.Kind { payload.kind }

    /// Строки мест с подписью улицы — после адресника, слитые по улице (34):
    /// две пробки на одной улице были двумя строками «улица Навои» подряд.
    /// nil — адресник ещё читается, показываем места без слияния.
    @State private var named: [PlaceRow]?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Theme.Space.edge) {
                headline
                placesCard
                if kind == .jams { hoursCard }
                ItogiMethodLink()
            }
            .padding(Theme.Space.edge)
        }
        .background(Theme.background)
        .navigationTitle(Text(kind == .jams ? String(localized: "Пробки")
                                            : String(localized: "Скорость вне камер")))
        .navigationBarTitleDisplayMode(.inline)
        .task(id: payload.periodTitle) {
            named = nil
            await loadStreets()
        }
    }

    private var headline: some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            Text(payload.periodTitle)
                .font(.ui(15))
                .foregroundStyle(Theme.textSecondary)
            Text(headlineValue)
                .font(.numeral(30, .bold))
                .foregroundStyle(Theme.textPrimary)
            Text(headlineCaption)
                .font(.ui(15))
                .foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statCard()
        .accessibilityElement(children: .combine)
    }

    private var headlineValue: String {
        switch kind {
        case .jams:
            return Formatting.duration(payload.summary.jamSeconds ?? 0)
        case .overLimit:
            return payload.summary.overLimitShare.map(TripStatsSheet.percentText) ?? "—"
        }
    }

    private var headlineCaption: String {
        switch kind {
        case .jams:
            return String(format: String(localized: "в пробках из %@ за рулём"),
                          Formatting.duration(payload.summary.movingDuration))
        case .overLimit:
            return String(format: String(localized: "%1$@ из %2$@ пути с известным лимитом"),
                          Formatting.distance(payload.summary.overLimitMeters),
                          Formatting.distance(payload.summary.limitKnownMeters))
        }
    }

    @ViewBuilder
    private var placesCard: some View {
        let rows = named ?? placeRows
        if !rows.isEmpty {
            VStack(alignment: .leading, spacing: Theme.Space.gap) {
                GroupTitle(title: kind == .jams ? String(localized: "Где стояли дольше всего")
                                                : String(localized: "Где чаще"))
                VStack(spacing: 0) {
                    ForEach(rows.indices, id: \.self) { index in
                        if index > 0 { Divider().overlay(Theme.stroke) }
                        HStack(alignment: .firstTextBaseline) {
                            Text(rows[index].street ?? String(localized: "Улица не определена"))
                                .font(.ui(15, .semibold))
                                .foregroundStyle(Theme.textPrimary)
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: Theme.Space.gap)
                            Text(rows[index].value(kind))
                                .font(.ui(15, .bold).monospacedDigit())
                                .foregroundStyle(Theme.textPrimary)
                        }
                        .padding(.vertical, Theme.Space.gap)
                        Text(rows[index].caption(kind))
                            .font(.ui(15))
                            .foregroundStyle(Theme.textSecondary)
                            .padding(.bottom, Theme.Space.gap)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                .statCard(padding: 14)
            }
        }
    }

    /// Место — числами, а подписи собираются при показе: так два места одной
    /// улицы складываются честно (секунды и разы — суммой, скорость — максимумом).
    private struct PlaceRow {
        let coordinate: CLLocationCoordinate2D
        var street: String?
        var seconds: TimeInterval = 0
        var times: Int
        var limitKmh = 0
        var maxKmh: Double = 0

        /// Справа — то, что отличает место: время в пробке или скорость, до
        /// которой разгонялись («до 78»); лимит и разы — подписью под ним.
        func value(_ kind: RoadHabitPayload.Kind) -> String {
            kind == .jams ? Formatting.duration(seconds)
                          : String(format: String(localized: "до %lld"), Int(maxKmh.rounded()))
        }

        func caption(_ kind: RoadHabitPayload.Kind) -> String {
            kind == .jams
                ? String(format: String(localized: "Вставали в пробку: %@"), ItogiWords.times(times))
                : String(format: String(localized: "лимит %1$lld · %2$@"), limitKmh, ItogiWords.times(times))
        }

        /// Ключ слияния: улица, а для «выше лимита» — ещё и лимит: «лимит 60»
        /// и «лимит 80» одной длинной улицы — разные места.
        func key(_ kind: RoadHabitPayload.Kind) -> String? {
            guard let street else { return nil }
            return kind == .jams ? street : "\(street)|\(limitKmh)"
        }
    }

    private var placeRows: [PlaceRow] {
        switch kind {
        case .jams:
            return payload.jams.places.map {
                PlaceRow(coordinate: $0.coordinate, seconds: $0.seconds, times: $0.times)
            }
        case .overLimit:
            return payload.places.map {
                PlaceRow(coordinate: $0.coordinate, times: $0.times, limitKmh: $0.limitKmh, maxKmh: $0.maxKmh)
            }
        }
    }

    @ViewBuilder
    private var hoursCard: some View {
        if let peak = payload.jams.peakBlock {
            HStack(spacing: Theme.Space.inset) {
                IconBadge(symbol: "clock.fill", tint: Theme.textSecondary, size: 30)
                Text(String(format: String(localized: "Больше всего — %1$@: %2$@ всех пробок"),
                            PeakBlock(index: peak.index, count: 0, share: peak.share).title,
                            TripStatsSheet.percentText(peak.share)))
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
            }
            .statCard(padding: 14)
            .accessibilityElement(children: .combine)
        }
    }

    /// Улица ближайшего дома — свой адресник, один файл на клетку за проход.
    private func loadStreets() async {
        var rows = placeRows
        for index in rows.indices {
            let point = rows[index].coordinate
            guard let book = await env.roads.addressBook(for: point),
                  let address = book.nearest(to: point, within: AppConfig.commuteLossNameMeters),
                  !address.street.isEmpty else { continue }
            if Task.isCancelled { return }
            rows[index].street = StreetName.display(address.street, language: env.settings.appLanguage.mapCode)
        }
        let kind = self.kind
        let merged = PlaceMerge.byStreet(rows, street: { $0.key(kind) }) { lhs, rhs in
            var sum = lhs
            sum.seconds += rhs.seconds
            sum.times += rhs.times
            sum.maxKmh = max(lhs.maxKmh, rhs.maxKmh)
            return sum
        }
        // Порядок — как у движка: пробки — по времени, «выше лимита» — по разам.
        named = kind == .jams ? merged.sorted { $0.seconds > $1.seconds }
                              : merged.sorted { $0.times > $1.times }
    }
}
