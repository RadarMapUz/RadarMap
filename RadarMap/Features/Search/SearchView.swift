//
//  SearchView.swift
//  RadarMap
//
//  Поиск места/адреса, Дом и Работа, виды мест рядом, недавние. Состояние и
//  источники — SearchModel; выдача — один список (план 03.12, 7.10).
//
//  Правило касания одно на весь экран и на «Мои места»: строка (и плитка
//  Дома/Работы) показывает точку на карте, стрелка 44 pt строит маршрут.
//  Режимы: назначить Дом/Работу (A4, `initialAssign` или «задать» на плитке)
//  и выбрать место для «Избранного» (A5, `favoritePick`).
//

import MapKit
import SwiftUI

struct SearchView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(AppEnvironment.self) private var env
    @State private var model = SearchModel()
    /// Открыть сразу с видом места: «АЗС рядом» из меню «Ещё» (этап 45).
    var initialCategory: Venue.Kind? = nil
    /// Выбор места: точка и её название (показать на карте; для «Избранного»
    /// — выбранная точка).
    var onSelect: ((CLLocationCoordinate2D, String) -> Void)? = nil
    var onRoute: ((CLLocationCoordinate2D, String) -> Void)? = nil
    /// Заезд по пути: место становится остановкой, а цель остаётся. nil —
    /// маршрута нет.
    var onAddStop: ((CLLocationCoordinate2D, String) -> Void)? = nil
    /// Открытие сразу в режиме «адрес для Дом/Работа» (из Настроек, «Моих мест»).
    var initialAssign: PlaceSlot? = nil
    /// Поиск выбирает точку для «Избранного»: без мест, видов и недавних,
    /// тап сразу отдаёт точку (A5).
    var favoritePick = false
    /// Центр карты, если её сдвинули с машины: от него считается близость.
    var mapCenter: CLLocationCoordinate2D? = nil
    /// Назначили Дом/Работу из `initialAssign` и закрылись: прежнее и новое
    /// место — тост «Отменить» на экране, откуда пришли.
    var onAssigned: ((PlaceSlot, SavedPlace?, SavedPlace) -> Void)? = nil

    @State private var assigning: PlaceSlot?
    @State private var showsCategory = false
    @State private var mapPick: MapPick?
    /// Итог карты выбора — применяется, когда карта закрылась.
    @State private var mapResult: MapResult?
    /// Положение на момент открытия и его адрес — для «Здесь, где я сейчас»:
    /// чтение `currentCoordinate` в body пересобирало бы лист на каждом фиксе.
    @State private var here: CLLocationCoordinate2D?
    @State private var hereTitle: String?
    @State private var undo: PlaceUndo?
    /// Назначение идёт (ждём адрес до секунды): строки и «Отмена» заняты,
    /// второе касание не запишет место дважды.
    @State private var saving = false

    private enum MapPick: Identifiable {
        case slot(PlaceSlot)
        case point
        var id: String {
            switch self {
            case .slot(let slot): return slot.rawValue
            case .point: return "point"
            }
        }
    }

    private enum MapResult {
        case slot(PlaceSlot, previous: SavedPlace?, saved: SavedPlace)
        case point(CLLocationCoordinate2D, String)
    }

    private var isPicking: Bool { assigning != nil || favoritePick }

    var body: some View {
        @Bindable var model = model

        NavigationStack {
            List {
                if isPicking {
                    pickSection
                } else if model.query.isEmpty {
                    placesSection
                    chipsSection
                    recentsSection
                }
                resultsSection
            }
            .disabled(saving)
            .overlay {
                if saving { ProgressView().controlSize(.large) }
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .onAppear { env.usage.noteScreen("search") }
            .searchable(text: $model.query, prompt: isPicking ? Text("Адрес, улица") : Text("Адрес, место, улица"))
            .navigationTitle(navigationTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if isPicking {
                    // Один выход, слева: «Отмена» справа и жирным читалась как
                    // подтверждение (A4).
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Отмена") {
                            if initialAssign != nil || favoritePick { dismiss() } else { assigning = nil }
                        }
                        .disabled(saving)
                    }
                } else {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Готово") { dismiss() }
                    }
                }
            }
            .navigationDestination(isPresented: $showsCategory) {
                if let kind = model.category {
                    SearchCategoryList(model: model, kind: kind,
                                       onShow: { show($0, $1) },
                                       onRoute: onRoute.map { route in { route($0, $1); dismiss() } },
                                       onAddStop: onAddStop.map { add in { add($0, $1); dismiss() } })
                }
            }
            .onChange(of: showsCategory) { _, shown in
                if !shown { model.clearCategory() }
            }
            .placeUndoToast($undo)
        }
        .presentationDetents([.large])
        .onAppear {
            assigning = initialAssign
            if here == nil { here = env.location.currentCoordinate }
        }
        .task {
            await model.load(store: env.searchIndexes, roads: env.roads,
                             car: env.location.currentCoordinate, mapCenter: mapCenter,
                             fallback: env.settings.place(for: .home)?.coordinate,
                             personal: personalPoints, online: env.network.isOnline)
            // Вид сразу — только после своей книги заведений и точки: до неё
            // выбор ушёл бы в поиск Apple без региона, то есть по миру.
            if let initialCategory, model.category == nil {
                openCategory(initialCategory)
            }
        }
        .task(id: isPicking) {
            guard isPicking else { return }
            if here == nil { here = env.location.currentCoordinate }
            guard hereTitle == nil, let here else { return }
            hereTitle = await PlaceTitle.resolve(here, env: env)
        }
        .fullScreenCover(item: $mapPick, onDismiss: finishMapPick) { pick in
            switch pick {
            case .slot(let slot):
                PlacePickerMap(slot: slot, start: .init(for: slot, env: env)) { previous, saved in
                    mapResult = .slot(slot, previous: previous, saved: saved)
                }
            case .point:
                PlacePickerMap(start: .init(coordinate: here ?? mapCenter ?? AppConfig.searchFallbackCenter),
                               onPick: { mapResult = .point($0, $1) })
            }
        }
    }

    private var navigationTitle: Text {
        if let assigning { return Text(assigning.assignTitle) }
        return favoritePick ? Text("Новое место") : Text("Поиск")
    }

    // MARK: - Дом и Работа

    private var placesSection: some View {
        Section {
            HStack(alignment: .top, spacing: 8) {
                ForEach(PlaceSlot.allCases) { slot in
                    PlaceSlotCard(slot: slot,
                                  onShow: { show($0, $1) },
                                  onRoute: onRoute.map { route in { route($0, $1); dismiss() } },
                                  onChange: { assigning = $0 },
                                  undo: $undo)
                }
            }
            .listRowInsets(EdgeInsets())
            .listRowBackground(Color.clear)
        }
    }

    // MARK: - Виды мест

    private var chipsSection: some View {
        Section {
            VenueKindChips(kinds: VenueChips.kinds(first: env.settings.vehicleEnergy.stops),
                           selected: model.category) { openCategory($0) }
                .listRowInsets(EdgeInsets())
                .listRowBackground(Color.clear)
        } header: {
            FormHeader("Рядом")
        }
    }

    private func openCategory(_ kind: Venue.Kind) {
        model.query = ""
        model.pick(kind, route: env.route.selected.map { ($0.points, env.route.progressAlong) })
        showsCategory = true
    }

    // MARK: - Недавние

    @ViewBuilder private var recentsSection: some View {
        if !env.settings.recentPlaces.isEmpty {
            Section {
                ForEach(env.settings.recentPlaces, id: \.title) { place in
                    let look = env.settings.recentLook(place)
                    PlaceRow(symbol: look.symbol, tone: look.tone, title: place.title,
                             caption: model.distance(to: place.coordinate).map { Formatting.distance($0) }) {
                        show(place.coordinate, place.title)
                    } trailing: {
                        routeAction(place.coordinate, place.title)
                    }
                }
                .onDelete { offsets in
                    env.settings.recentPlaces.remove(atOffsets: offsets)
                }
            } header: {
                FormHeader("Недавние")
            }
            .listRowBackground(Theme.surface)
        }
    }

    // MARK: - Выбор точки: Дом/Работа и Избранное

    private var pickSection: some View {
        Section {
            if here != nil {
                PlaceActionRow(symbol: "location.fill", title: String(localized: "Здесь, где я сейчас"),
                               caption: hereTitle) { pickHere() }
            }
            PlaceActionRow(symbol: "map", title: String(localized: "Выбрать на карте"), chevron: true) {
                openMap()
            }
        }
        .listRowBackground(Theme.surface)
    }

    private func pickHere() {
        guard let point = here, !saving else { return }
        if let slot = assigning {
            assign(slot, point: point, known: hereTitle.flatMap { PlaceName.isPlaceholder($0) ? nil : $0 })
        } else {
            Task {
                var title = hereTitle
                if title == nil { title = await PlaceTitle.resolve(point, env: env) }
                onSelect?(point, title ?? PlaceName.placeholder)
                dismiss()
            }
        }
    }

    /// «Выбрать на карте» — тот же глагол в пустом ответе, выборе адреса и
    /// «Избранном».
    private func openMap() {
        mapPick = assigning.map(MapPick.slot) ?? .point
    }

    // MARK: - Результаты поиска

    /// Название в языке приложения: в OSM 72 % улиц Ташкента записаны
    /// латиницей («Alisher Navoiy ko'chasi»), а человек искал «Навои».
    private func title(_ address: Address) -> String {
        let street = StreetName.display(address.street, language: env.settings.appLanguage.mapCode)
        return address.house.isEmpty ? street : "\(street), \(address.house)"
    }

    /// Один список: свои адреса и места по одному счёту, Apple — следом
    /// (свои появляются сразу, Apple досыпается снизу и не двигает верх).
    @ViewBuilder private var resultsSection: some View {
        let rows = model.rows
        if let kind = model.own.category, !isPicking, !model.query.isEmpty {
            Section {
                PlaceActionRow(symbol: kind.symbol, tint: Theme.textSecondary, tone: kind.tone,
                               title: String(format: String(localized: "%@ рядом"), kind.title),
                               chevron: true) { openCategory(kind) }
            }
            .listRowBackground(Theme.surface)
        }
        if !rows.isEmpty {
            Section {
                ForEach(rows) { row in
                    switch row {
                    case .address(let address):
                        resultRow(symbol: "mappin", title: title(address), point: address.point,
                                  caption: model.caption(id: address.id, kind: nil, address: address,
                                                         point: address.point))
                    case .venue(let venue):
                        if assigning == nil {
                            resultRow(symbol: venue.kind.symbol, tone: venue.kind.tone, title: venue.title, point: venue.point,
                                      caption: model.caption(id: venue.id, kind: venue.kind, point: venue.point))
                        }
                    case .apple(let item):
                        resultRow(symbol: "mappin", title: item.title, point: item.point,
                                  caption: [item.subtitle.isEmpty ? nil : item.subtitle,
                                            model.distance(to: item.point).map { Formatting.distance($0) }]
                                      .compactMap { $0 }.joined(separator: " · "))
                    }
                }
            } header: {
                if let swapped = model.own.layoutQuery {
                    FormHeader(verbatim: String(format: String(localized: "Показаны результаты для «%@»"), swapped))
                }
            }
            .listRowBackground(Theme.surface)
        } else if !model.query.isEmpty, model.answered, model.own.category == nil {
            // Пустой список без единого слова читается как зависшее
            // приложение: человек ждёт результата, которого уже не будет.
            Section {
                EmptyState(symbol: "magnifyingglass", title: String(localized: "Ничего не найдено"),
                           message: String(localized: "Проверьте номер дома или выберите точку на карте"),
                           actionTitle: "Выбрать на карте", action: { openMap() }, card: false)
            }
            .listRowBackground(Color.clear)
        }
    }

    private func resultRow(symbol: String, tone: IconTone? = nil, title: String, point: CLLocationCoordinate2D,
                           caption: String?) -> some View {
        PlaceRow(symbol: symbol, tone: tone, title: title, caption: caption?.isEmpty == true ? nil : caption) {
            if let slot = assigning {
                assign(slot, point: point, known: title)
            } else if favoritePick {
                onSelect?(point, title)
                dismiss()
            } else {
                show(point, title)
            }
        } trailing: {
            if !isPicking {
                routeAction(point, title)
            }
        }
    }

    /// Стрелка у строки. Без маршрута — «Маршрут сюда». С маршрутом — выбор
    /// «Заехать по пути / Новая цель»: стрелка молча заменяла цель поездки
    /// (аудит 07.12).
    @ViewBuilder
    private func routeAction(_ point: CLLocationCoordinate2D, _ title: String) -> some View {
        if let onAddStop {
            Menu {
                Button {
                    onAddStop(point, title)
                    dismiss()
                } label: {
                    Label("Заехать по пути", systemImage: "plus.circle")
                }
                if let onRoute {
                    Button {
                        onRoute(point, title)
                        dismiss()
                    } label: {
                        Label("Новая цель вместо текущей", systemImage: "arrow.triangle.turn.up.right.circle")
                    }
                }
            } label: {
                Image(systemName: "arrow.triangle.turn.up.right.circle.fill")
                    .font(.rounded(24))
                    .foregroundStyle(Theme.accent)
                    .tapTarget()
            }
            .menuStyle(.button)
            .buttonStyle(.borderless) // lint:allow строка List
            .accessibilityLabel(Text("Заехать по пути или новая цель"))
        } else if let onRoute {
            RouteArrowButton {
                onRoute(point, title)
                dismiss()
            }
        }
    }

    private func show(_ point: CLLocationCoordinate2D, _ title: String) {
        onSelect?(point, title)
        dismiss()
    }

    /// «Мои места» и недавние цели — «своё» в счёте поиска (7.9).
    private var personalPoints: [SearchRank.Personal] {
        SearchRank.personal(pinned: PlaceSlot.allCases.compactMap { env.settings.place(for: $0)?.coordinate },
                            recents: env.settings.recentPlaces.map { ($0.coordinate, $0.visitedAt) },
                            now: .now)
    }

    // MARK: - Назначение места

    /// Одно назначение за раз; место поменяли, пока ждали адрес, — молча
    /// остаёмся в выборе (`PlaceTitle.assign` вернул nil).
    private func assign(_ slot: PlaceSlot, point: CLLocationCoordinate2D, known: String?) {
        guard !saving else { return }
        saving = true
        let previous = env.settings.place(for: slot)
        Task {
            let saved = await PlaceTitle.assign(slot, point: point, env: env, known: known)
            saving = false
            if let saved { finishAssign(slot, previous: previous, saved: saved) }
        }
    }

    /// Адрес назначен: из Настроек и «Моих мест» закрываемся (тост покажет
    /// хозяин экрана), из поиска — остаёмся, тост здесь.
    private func finishAssign(_ slot: PlaceSlot, previous: SavedPlace?, saved: SavedPlace) {
        model.query = ""
        if initialAssign != nil {
            onAssigned?(slot, previous, saved)
            dismiss()
        } else {
            assigning = nil
            undo = .saved(slot, previous: previous, now: saved, settings: env.settings)
        }
    }

    /// Карта закрылась: точку подтвердили — назначение завершено (место
    /// сохранила сама карта) или точка выбрана. «Отмена» на карте оставляет
    /// выбор открытым.
    private func finishMapPick() {
        guard let result = mapResult else { return }
        mapResult = nil
        switch result {
        case .slot(let slot, let previous, let saved):
            finishAssign(slot, previous: previous, saved: saved)
        case .point(let point, let title):
            onSelect?(point, title)
            dismiss()
        }
    }
}

/// Плитка Дома или Работы с данными: заданное место старше выученного,
/// «обычно 39 мин» — медиана своих поездок (Commute), выученное подписано
/// «по вашим поездкам». Одна на поиск и «Мои места».
struct PlaceSlotCard: View {
    @Environment(AppEnvironment.self) private var env
    let slot: PlaceSlot
    let onShow: (CLLocationCoordinate2D, String) -> Void
    var onRoute: ((CLLocationCoordinate2D, String) -> Void)?
    /// Изменить или задать адрес (A4).
    let onChange: (PlaceSlot) -> Void
    @Binding var undo: PlaceUndo?

    var body: some View {
        let place = env.settings.place(for: slot)
        let learned = place == nil && env.settings.destinationSuggestions
            ? env.learnedPlaces.first { $0.kind.rawValue == slot.rawValue } : nil
        if let target = place?.coordinate ?? learned?.coordinate {
            PlaceSlotTile(title: slot.name, symbol: slot.symbol, tone: slot.tone, lines: lines(place: place),
                          routeLabel: slot.routeLabel,
                          onOpen: { onShow(target, slot.name) },
                          onRoute: onRoute.map { route in { route(target, slot.name) } }) {
                PlaceSlotMenu(slot: slot, isSet: place != nil, isLearned: learned != nil,
                              onChange: { onChange(slot) },
                              onReject: { if let learned { env.rejectLearnedPlace(learned) } },
                              onDelete: { delete(place) })
            }
        } else {
            PlaceSlotTile(title: slot.name, symbol: slot.symbol, tone: slot.tone, isEmpty: true,
                          onOpen: { onChange(slot) }) {
                EmptyView()
            }
        }
    }

    private func lines(place: SavedPlace?) -> [String] {
        let usual = env.commute.first { $0.direction == (slot == .work ? .toWork : .toHome) }?.usual
        return [usual.map { String(format: String(localized: "обычно %@"),
                                   Formatting.unbreakable(Formatting.duration($0))) },
                place.map { PlaceName.shown($0.title) } ?? String(localized: "по вашим поездкам")]
            .compactMap { $0 }
    }

    private func delete(_ place: SavedPlace?) {
        guard let place else { return }
        env.settings.setPlace(nil, for: slot)
        undo = .deleted(slot, previous: place, settings: env.settings)
    }
}
