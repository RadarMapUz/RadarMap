//
//  AlongRouteSheet.swift
//  RadarMap
//
//  «По пути» (19.3): заправки под топливо машины (метан — со статусом
//  водителей), гостиницы и кафе не дальше 2 км от дороги впереди — в том
//  порядке, в котором они встретятся. «Заехать» у строки — заезд по пути
//  (`addStop`): цель остаётся прежней; касание самой строки заезд не добавляет.
//
//  Что найдено и откуда данные — RouteCorridorService и чистый
//  CorridorVenues; здесь чипы, строки и честная подпись о том, чего нет.
//

import CoreLocation
import SwiftUI

struct AlongRouteSheet: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    /// Заехать: координата и подпись остановки.
    let onPick: (Venue) -> Void

    @State private var found: RouteCorridorService.Found?
    @State private var loading = true
    @State private var filter: Filter = .group(.fuel)
    /// Прогресс маршрута, к которому посчитано «через N км». Обновляется
    /// раз в `corridorListRefreshSeconds`, а не на каждом фиксе.
    @State private var progress: CLLocationDistance = 0
    @State private var detent: PresentationDetent = AlongRouteSheet.initialDetent

    enum Filter: Hashable {
        case all
        case group(CorridorVenues.Group)
    }

    var body: some View {
        SheetPage(title: Text("По пути"),
                  caption: found == nil ? nil
                      : Text(String(format: String(localized: "Не дальше %@ от дороги, по порядку вдоль пути"),
                                    Formatting.distance(AppConfig.corridorVenueMeters))),
                  scrolls: false) {
            VStack(spacing: 0) {
                chips
                ScrollView {
                    VStack(alignment: .leading, spacing: Theme.Space.edge) { content }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, Theme.Space.edge)
                        .padding(.top, Theme.Space.tight)
                        .padding(.bottom, Theme.Space.section)
                }
            }
        }
        .presentationDetents([.medium, .large], selection: $detent)
        .presentationDragIndicator(.visible)
        .task {
            await load()
            await keepFresh()
        }
    }

    /// Половина экрана — карта с маршрутом видна за листом; скриншот-хук
    /// `-alongLarge` (DEBUG) раскрывает лист целиком, чтобы снять больше строк.
    private static var initialDetent: PresentationDetent {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-alongLarge") { return .large }
        #endif
        return .medium
    }

    // MARK: - Данные

    private var kinds: [Venue.Kind] {
        CorridorVenues.alongSheetKinds(fuel: env.settings.vehicleEnergy.stops)
    }

    private func load() async {
        progress = env.route.progressAlong
        found = await env.corridor.venues(route: env.route, kinds: kinds)
        loading = false
    }

    /// Пока лист открыт и машина едет — «через N км» тает, проеханное уходит.
    private func keepFresh() async {
        while !Task.isCancelled {
            await Task.pause(seconds: AppConfig.corridorListRefreshSeconds)
            guard !Task.isCancelled else { return }
            let now = env.route.progressAlong
            if abs(now - progress) >= 1 { progress = now }
        }
    }

    private var rows: [CorridorVenues.Item] {
        (found?.items ?? []).filter { item in
            guard item.ahead(of: progress) >= AppConfig.corridorVenueAheadMeters else { return false }
            switch filter {
            case .all: return true
            case .group(let group): return CorridorVenues.group(of: item.venue.kind) == group
            }
        }
    }

    // MARK: - Чипы

    private var chips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: Theme.Space.gap) {
                chip(.all, title: String(localized: "Все"))
                chip(.group(.fuel), title: fuelTitle)
                chip(.group(.hotel), title: String(localized: "Гостиницы"))
                chip(.group(.food), title: String(localized: "Кафе"))
                chip(.group(.pharmacy), title: String(localized: "Аптеки"))
                chip(.group(.atm), title: String(localized: "Банкоматы"))
                chip(.group(.auto), title: String(localized: "Авто"))
            }
            .padding(.horizontal, Theme.Space.edge)
        }
    }

    /// «Зарядки» электромобилю, «Заправки» остальным (метан и пропан — тоже
    /// заправки; какие именно — по «Машине» в настройках).
    private var fuelTitle: String {
        env.settings.vehicleEnergy == .electric ? String(localized: "Зарядки") : String(localized: "Заправки")
    }

    private func chip(_ value: Filter, title: String) -> some View {
        ChoiceChip(title: LocalizedStringKey(title), isSelected: filter == value) {
            filter = value
            UISelectionFeedbackGenerator().selectionChanged()
        }
    }

    // MARK: - Список

    @ViewBuilder private var content: some View {
        if loading {
            HStack(spacing: Theme.Space.inset) {
                ProgressView()
                Text("Ищем по пути…")
                    .font(.ui(15))
                    .foregroundStyle(Theme.textSecondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .statCard(padding: 16)
        } else if found == nil {
            Text("Маршрута нет")
                .font(.ui(15))
                .foregroundStyle(Theme.textSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .statCard(padding: 16)
        } else {
            if rows.isEmpty {
                emptyState
            } else {
                VStack(spacing: 0) {
                    ForEach(Array(rows.enumerated()), id: \.element.id) { index, item in
                        if index > 0 {
                            Divider().overlay(Theme.stroke)
                                .padding(.leading, RowMetrics.dividerLeading)
                        }
                        row(item)
                    }
                }
                .statCard(padding: 0)
            }
            if let found, found.missingCells > 0 { dataNote(found) }
        }
    }

    private var emptyState: some View {
        let nothingKnown = (found?.unpublishedCells ?? 0) == (found?.totalCells ?? 0)
            && (found?.totalCells ?? 0) > 0
        return EmptyState(symbol: "magnifyingglass",
                          title: nothingKnown
                          ? String(localized: "Для этого пути данных о заведениях пока нет")
                          : String(format: String(localized: "Впереди в %@ от дороги ничего не нашлось"),
                                   Formatting.distance(AppConfig.corridorVenueMeters)),
                          card: false)
    }

    /// Чего нет на телефоне — словами и с размером, а по мобильной сети —
    /// кнопкой: молча её не будим (RouteCorridor.mayFetchCells).
    private func dataNote(_ found: RouteCorridorService.Found) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            let size = OfflineMapsView.size(Int64(found.missingBytes))
            if !env.network.isOnline {
                Text("Нет связи — в списке то, что уже на телефоне")
            } else if env.network.isExpensive {
                Text(String(format: String(localized: "Часть пути пока без данных — %@. Скачаются по Wi-Fi."),
                            Formatting.unbreakable(size)))
                noteButton(String(format: String(localized: "Скачать по мобильной сети · %@"),
                                  Formatting.unbreakable(size)), consent: true)
            } else {
                // По Wi-Fi недостающее качается само — раз его нет, загрузка сорвалась.
                Text(String(format: String(localized: "Часть пути не загрузилась — %@"),
                            Formatting.unbreakable(size)))
                noteButton(String(localized: "Повторить"), consent: false)
            }
        }
        .font(.ui(15))
        .foregroundStyle(Theme.textSecondary)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
        .statCard(padding: 16)
    }

    private func noteButton(_ title: String, consent: Bool) -> some View {
        PillButton(title: title) {
            if consent, let destination = env.route.destinationCoordinate {
                env.corridor.consent(key: RouteCorridor.routeKey(destination: destination))
            }
            loading = true
            Task { await load() }
        }
    }

    /// Строка только сообщает; заезд — кнопкой «Заехать», чтобы было видно,
    /// что маршрут изменится.
    private func row(_ item: CorridorVenues.Item) -> some View {
        let venue = item.venue
        let ahead = item.ahead(of: progress)
        let station = venue.kind == .cng && env.cng.isActive ? env.cng.station(for: venue.point) : nil
        return VStack(alignment: .leading, spacing: Theme.Space.tight) {
            HStack(spacing: RowMetrics.gap) {
                RowContent(symbol: venue.kind.symbol, tone: venue.kind.tone, title: venue.title,
                           caption: AlongRouteText.detail(item, ahead: ahead))
                    .accessibilityHidden(true)
                PillButton(title: String(localized: "Заехать")) {
                    onPick(venue)
                    dismiss()
                }
                // Голосом — одной фразой и словами: «через 47 километров, заправка
                // метан, газ есть», а не «47 км» буквами.
                .accessibilityLabel(Text(verbatim: AlongRouteText.spoken(item, ahead: ahead, station: station)))
                .accessibilityHint(Text("Заехать по пути"))
            }
            if let station, let caption = CngRules.caption(station) {
                Text(verbatim: caption)
                    .font(.ui(12, .semibold))
                    .foregroundStyle(station.status == .nogas ? Theme.textTertiary : Theme.success)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.leading, RowMetrics.dividerLeading - RowMetrics.horizontal)
                    .accessibilityHidden(true)
            }
        }
        .padding(.horizontal, RowMetrics.horizontal)
        .padding(.vertical, RowMetrics.vertical)
        .frame(minHeight: Theme.controlSize)
    }
}

/// Подписи строки «По пути» — экранная и для VoiceOver. Отдельно от вида,
/// чтобы фразу можно было проверить тестом.
enum AlongRouteText {

    /// Значок «По пути» в панели маршрута и меню: колонка — машине на
    /// топливе, вилка зарядки — электромобилю.
    static func symbol(_ energy: VehicleEnergy) -> String {
        energy == .electric ? "bolt.car.fill" : "fuelpump.fill"
    }

    /// Тон «По пути» — тон того вида, чей значок стоит (`symbol`).
    static func tone(_ energy: VehicleEnergy) -> IconTone {
        (energy == .electric ? Venue.Kind.charging : .fuel).tone
    }

    /// Вид заведения на экране: «Кафе», а не «Еда» плитки поиска.
    static func title(_ kind: Venue.Kind) -> String {
        kind == .food ? String(localized: "Кафе") : kind.title
    }

    /// Вид словами для голоса: «заправка метан», а не «Метан» или «АЗС» буквами.
    static func spokenKind(_ kind: Venue.Kind) -> String {
        switch kind {
        case .fuel:     return String(localized: "заправка")
        case .cng:      return String(localized: "заправка метан")
        case .lpg:      return String(localized: "заправка пропан")
        case .charging: return String(localized: "зарядная станция")
        case .hotel:    return String(localized: "гостиница")
        case .food:     return String(localized: "кафе")
        default:        return kind.title
        }
    }

    /// «Метан · через 47 км, 300 м от дороги» — вид пишется, только если
    /// у заведения есть своё имя (иначе вид уже стоит заголовком).
    static func detail(_ item: CorridorVenues.Item, ahead: CLLocationDistance) -> String {
        let distance = Formatting.distance(max(0, ahead))
        let place = item.offset <= AppConfig.corridorVenueRoadsideMeters
            ? String(format: String(localized: "через %@, у дороги"), distance)
            : String(format: String(localized: "через %1$@, %2$@ от дороги"), distance,
                     Formatting.distance(item.offset))
        return item.venue.name.isEmpty ? place : title(item.venue.kind) + " · " + place
    }

    /// «через 47 километров, заправка метан, Metan Chinoz, газ есть, 300 метров от дороги».
    static func spoken(_ item: CorridorVenues.Item, ahead: CLLocationDistance,
                       station: CngStation?, locale: Locale = NumberFormat.locale) -> String {
        var parts = [spokenKind(item.venue.kind)]
        if !item.venue.name.isEmpty { parts.append(item.venue.name) }
        if let station { parts += spokenStatus(station, locale: locale) }
        parts.append(item.offset <= AppConfig.corridorVenueRoadsideMeters
                     ? String(localized: "у дороги")
                     : String(format: String(localized: "%@ от дороги"),
                              SpokenUnits.distance(item.offset, locale: locale)))
        return String(format: String(localized: "через %1$@, %2$@"),
                      SpokenUnits.distance(max(0, ahead), locale: locale), parts.joined(separator: ", "))
    }

    /// Статус метана голосом: «газ есть, по словам водителя», «очередь около 15 минут».
    static func spokenStatus(_ station: CngStation, locale: Locale = NumberFormat.locale) -> [String] {
        var parts: [String] = []
        if let status = station.status {
            // Строчными: середина фразы, а не заголовок строки.
            parts.append((status == .gas ? String(localized: "Газ есть") : String(localized: "Газа нет"))
                .lowercased(with: locale))
            if !station.confirmed { parts.append(String(localized: "по словам водителя")) }
        }
        if let queue = station.queue {
            parts.append(queue >= 60
                         ? String(localized: "очередь больше 30 минут")
                         : String(format: String(localized: "очередь около %@"),
                                  SpokenUnits.minutes(queue, locale: locale)))
        }
        return parts
    }
}
