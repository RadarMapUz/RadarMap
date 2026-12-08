//
//  SearchView.swift
//  RadarMap
//
//  Поиск места/адреса, маршрут в один тап, сохранённые места «Дом» и «Работа».
//  Состояние и источники — SearchModel; выдача — один список (план 03.12, 7.10).
//

import SwiftUI
import MapKit

struct SearchView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(AppEnvironment.self) private var env
    @State private var model = SearchModel()
    /// Открыть сразу с плиткой заведений: «АЗС рядом» из меню «Ещё» (этап 45).
    var initialCategory: Venue.Kind? = nil
    /// Выбор места: точка и её название (для точки на карте).
    var onSelect: ((CLLocationCoordinate2D, String) -> Void)? = nil
    var onRoute: ((CLLocationCoordinate2D, String) -> Void)? = nil
    /// Заезд по пути: место из плитки категории, найденное впереди по
    /// маршруту, становится остановкой, а цель остаётся. nil — маршрута нет.
    var onAddStop: ((CLLocationCoordinate2D, String) -> Void)? = nil
    /// Открытие сразу в режиме «выбрать адрес для Дом/Работа» (из Настроек).
    var initialAssign: PlaceSlot? = nil
    /// Секция «Мои места». Нет — когда поиск выбирает точку для «Избранного»:
    /// тап по «Дому» предложил бы избранное «Дом», а пустой слот назначил бы
    /// Дом вместо выбора (ревью 19.10).
    var showsPlaces = true
    /// Центр карты, если её сдвинули с машины: от него считается близость.
    var mapCenter: CLLocationCoordinate2D? = nil

    @State private var assigning: PlaceSlot? = nil
    /// «Выбрать на карте» для назначаемого места — когда адрес словами не
    /// находится (дом без номера в OSM, новый квартал).
    @State private var pickSlot: PlaceSlot?
    /// Точку на карте подтвердили «Готово» — после закрытия карты завершаем
    /// назначение так же, как выбором адреса из списка.
    @State private var pickedOnMap = false

    var body: some View {
        @Bindable var model = model

        NavigationStack {
            List {
                if let slot = assigning {
                    assignBanner(slot)
                } else {
                    if showsPlaces { placesSection }
                    if model.query.isEmpty {
                        categoriesSection
                        recentsSection
                    }
                }
                resultsSection
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .onAppear { env.usage.noteScreen("search") }
            .searchable(text: $model.query, prompt: "Город, улица, место")
            .navigationTitle(assigning == nil ? Text("Поиск") : Text("Выбор адреса"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                // «Готово», как на всех листах приложения (7.1): «Отмена»
                // здесь ничего не отменяла — лист просто закрывался.
                ToolbarItem(placement: .confirmationAction) {
                    // В режиме назначения это выход без сохранения — так и
                    // называется.
                    Button(initialAssign != nil ? "Отмена" : "Готово") { dismiss() }
                }
            }
        }
        .presentationDetents([.large])
        .onAppear { assigning = initialAssign }
        .task {
            await model.load(store: env.searchIndexes, roads: env.roads,
                             car: env.location.currentCoordinate, mapCenter: mapCenter,
                             fallback: env.settings.place(for: .home)?.coordinate,
                             personal: personalPoints, online: env.network.isOnline)
            // Плитка сразу — только после своей книги заведений и точки: до неё
            // выбор ушёл бы в поиск Apple без региона, то есть по миру.
            if let initialCategory, model.category == nil {
                model.pick(initialCategory, route: env.route.selected.map { ($0.points, env.route.progressAlong) })
            }
        }
        .fullScreenCover(item: $pickSlot, onDismiss: finishMapPick) { slot in
            PlacePickerMap(slot: slot, start: .init(for: slot, env: env),
                           onSaved: { pickedOnMap = true })
        }
    }

    // MARK: - Мои места

    private var placesSection: some View {
        Section {
            ForEach(PlaceSlot.allCases) { slot in
                placeRow(slot)
            }
        } header: {
            FormHeader("Мои места")
        } footer: {
            if model.query.isEmpty {
                Text("Введите город, улицу или объект — или сохраните частые адреса выше.")
            }
        }
        .listRowBackground(Theme.surface)
    }

    private func placeRow(_ slot: PlaceSlot) -> some View {
        let place = env.settings.place(for: slot)
        // Выученное по поездкам — как в «Моих местах»: «Не задано» при
        // известном доме противоречило соседнему экрану (обзор экранов, 12.10).
        let learned = place == nil && env.settings.destinationSuggestions
            ? env.learnedPlaces.first { $0.kind.rawValue == slot.rawValue } : nil
        let target = place?.coordinate ?? learned?.coordinate
        let usual = env.commute.first { $0.direction == (slot == .work ? .toWork : .toHome) }?.usual
        let open: () -> Void = {
            if let target {
                if let onRoute {
                    onRoute(target, slot.name)
                } else {
                    onSelect?(target, slot.name)
                }
                dismiss()
            } else {
                assigning = slot   // не задано — тап настраивает
            }
        }
        return PlaceRow(
            symbol: slot.symbol, tint: slot.glyphTint(isSet: place != nil), title: slot.name,
            caption: place?.title
                ?? (learned != nil ? MyPlacesSheet.learnedSubtitle(usual: usual)
                                   : String(localized: "Не задано — нажмите, чтобы настроить"))
            , action: open
        ) {
            // Стрелка — та же кнопка, что и строка: её мишень 44 иначе съедала касание.
            if target != nil, onRoute != nil {
                Button(action: open) { RouteArrowGlyph() }
                    .buttonStyle(PressableStyle())
                    .accessibilityHidden(true)
            }
        }
        .contextMenu {
            if place == nil, learned != nil {
                Button { assigning = slot } label: {
                    Label("Задать адрес", systemImage: "pencil")
                }
            }
            if place != nil {
                Button { assigning = slot } label: {
                    Label("Изменить адрес", systemImage: "pencil")
                }
                Button(role: .destructive) {
                    env.settings.setPlace(nil, for: slot)
                } label: {
                    Label("Удалить", systemImage: "trash")
                }
            }
        }
    }

    // MARK: - Категории и заведения

    /// Плитки «АЗС, Парковка, Мойка…» — то, что ищут из машины. Ответ — сразу
    /// под плитками: ближайшие, со своего индекса и без сети.
    @ViewBuilder private var categoriesSection: some View {
        Section {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 76), spacing: 8)], spacing: 8) {
                ForEach(Venue.Kind.quick, id: \.self) { kind in
                    ChoiceChip(title: LocalizedStringKey(kind.title), systemImage: kind.symbol,
                               style: .tile, isSelected: model.category == kind) {
                        model.pick(kind, route: env.route.selected.map { ($0.points, env.route.progressAlong) })
                    }
                }
            }
            .padding(.vertical, 4)
            if let kind = model.category {
                if model.categoryLoading {
                    ProgressView().frame(maxWidth: .infinity)
                } else if model.categoryResults.isEmpty {
                    Text(String(format: String(localized: "%@ рядом не нашлось"), kind.title))
                        .font(.rounded(15))
                        .foregroundStyle(Theme.textSecondary)
                } else {
                    // «Метан» — сначала где газ есть, «нет газа» в конце (12б.4).
                    let results = kind == .cng && env.cng.isActive
                        ? CngRules.ranked(model.categoryResults, stations: env.cng.stations)
                        : model.categoryResults
                    ForEach(results.prefix(AppConfig.searchCategoryLimit)) { venue in
                        venueRow(venue)
                    }
                }
            }
        } header: {
            // «Заведения»: «рядом» обещало расстояние, а плитки — это виды мест.
            Text("Заведения")
        } footer: {
            if model.category != nil, !model.categoryResults.isEmpty {
                (model.categoryFromApple ? Text("По данным Apple") : Text("Из своей карты · без сети"))
            }
        }
        .listRowBackground(Theme.surface)
    }

    private func venueRow(_ venue: Venue) -> some View {
        let ahead = model.categoryAhead[venue.id]
        let caption: String? = ahead == nil
            ? model.caption(id: venue.id, kind: venue.kind, point: venue.point) : nil
        let cngStation = venue.kind == .cng && env.cng.isActive ? env.cng.station(for: venue.point) : nil
        let cng = cngStation.flatMap { CngRules.caption($0) }
        return PlaceRow(symbol: venue.kind.symbol, title: venue.title, caption: caption, action: {
            onSelect?(venue.point, venue.title)
            dismiss()
        }, extra: {
            if let ahead {
                Text(String(format: String(localized: "через %@ по пути"), Formatting.distance(ahead)))
                    .font(.rounded(12))
                    .foregroundStyle(Theme.accent)
            }
            if let cng {
                Text(cng)
                    .font(.rounded(12, .medium))
                    .foregroundStyle(cngStation?.status == .nogas ? Theme.textTertiary : Theme.success)
                    .lineLimit(2)
            }
        }, trailing: {
            if let onAddStop, ahead != nil {
                // Впереди по маршруту — заезд, а не новая цель: раньше эта
                // кнопка строила маршрут до заправки, и цель поездки терялась.
                Button {
                    onAddStop(venue.point, venue.title)
                    dismiss()
                } label: {
                    Image(systemName: "plus.circle.fill")
                        .font(.rounded(24))
                        .foregroundStyle(Theme.accent)
                        .tapTarget()
                }
                .buttonStyle(.borderless) // lint:allow строка List
                .accessibilityLabel(Text("Заехать по пути"))
            } else {
                routeAction(venue.point, venue.title)
            }
        })
    }

    /// Стрелка у строки. Без маршрута — «Маршрут сюда». С маршрутом — выбор
    /// «Заехать по пути / Новая цель»: стрелка молча заменяла цель поездки, а
    /// заправка не по пути — тот же заезд, просто с крюком (аудит 07.12).
    @ViewBuilder
    private func routeAction(_ point: CLLocationCoordinate2D, _ title: String) -> some View {
        let glyph = RouteArrowGlyph()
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
                glyph
            }
            .menuStyle(.button)
            .buttonStyle(.borderless) // lint:allow строка List
            .accessibilityLabel(Text("Заехать по пути или новая цель"))
        } else if let onRoute {
            Button {
                onRoute(point, title)
                dismiss()
            } label: {
                glyph
            }
            .buttonStyle(.borderless) // lint:allow строка List
            .accessibilityLabel(Text("Маршрут сюда"))
        }
    }

    private func assignBanner(_ slot: PlaceSlot) -> some View {
        Section {
            CardHeader(symbol: slot.symbol, tint: slot.glyphTint(isSet: true),
                       title: String(format: String(localized: "Найдите и выберите адрес для «%@»"), slot.name)) {
                if initialAssign == nil {
                    // Кнопка в строке List: стиль по умолчанию отдал бы касание
                    // всей строке, и тап по подсказке отменял бы выбор.
                    PillButton(title: String(localized: "Отмена")) {
                        assigning = nil
                    }
                    .buttonStyle(.borderless) // lint:allow строка List
                }
            }
            if env.location.hasLocation {
                Button {
                    assignCurrentLocation(slot)
                } label: {
                    Label("Использовать текущее местоположение", systemImage: "location.fill")
                        .font(.rounded(15, .semibold))
                        .foregroundStyle(Theme.accent)
                }
            }
            Button {
                pickSlot = slot
            } label: {
                Label("Выбрать на карте", systemImage: "map")
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(Theme.accent)
            }
        }
        .listRowBackground(Theme.surface)
    }

    // MARK: - Недавние места

    @ViewBuilder private var recentsSection: some View {
        if !env.settings.recentPlaces.isEmpty {
            Section("Недавние") {
                ForEach(env.settings.recentPlaces, id: \.title) { place in
                    // Как у любой строки поиска (7.1): тап показывает точку на
                    // карте, стрелка строит маршрут. Недавние одни строили
                    // маршрут на тап — и одно и то же касание в одном списке
                    // делало две разные вещи.
                    PlaceRow(symbol: "clock.arrow.circlepath", title: place.title, action: {
                        if let onSelect {
                            onSelect(place.coordinate, place.title)
                        } else {
                            onRoute?(place.coordinate, place.title)
                        }
                        dismiss()
                    }, trailing: {
                        routeAction(place.coordinate, place.title)
                    })
                }
                .onDelete { offsets in
                    env.settings.recentPlaces.remove(atOffsets: offsets)
                }
            }
            .listRowBackground(Theme.surface)
        }
    }

    // MARK: - Свои адреса

    /// Название в языке приложения: в OSM 72 % улиц Ташкента записаны
    /// латиницей («Alisher Navoiy ko'chasi»), а человек искал «Навои».
    private func title(_ address: Address) -> String {
        let street = StreetName.display(address.street, language: env.settings.appLanguage.mapCode)
        return address.house.isEmpty ? street : "\(street), \(address.house)"
    }

    private func mineRow(_ address: Address) -> some View {
        let title = title(address)
        return PlaceRow(symbol: address.isStreet ? "road.lanes" : "house.fill", title: title,
                        caption: model.caption(id: address.id, kind: nil, address: address, point: address.point),
                        action: {
            if let slot = assigning {
                assign(slot, coordinate: address.point, title: title)
            } else {
                onSelect?(address.point, title)
                dismiss()
            }
        }, trailing: {
            if assigning == nil {
                routeAction(address.point, title)
            }
        })
    }

    // MARK: - Результаты поиска

    /// Один список: свои адреса и места по одному счёту, Apple — следом
    /// (свои появляются сразу, Apple досыпается снизу и не двигает верх).
    @ViewBuilder private var resultsSection: some View {
        let rows = model.rows
        if let kind = model.own.category, model.category == nil, assigning == nil, !model.query.isEmpty {
            Section {
                categoryRow(kind)
            }
            .listRowBackground(Theme.surface)
        }
        if !rows.isEmpty {
            Section {
                ForEach(rows) { row in
                    switch row {
                    case .address(let address): mineRow(address)
                    case .venue(let venue):
                        if assigning == nil { venueRow(venue) }
                    case .apple(let item): resultRow(item)
                    }
                }
            } header: {
                if let swapped = model.own.layoutQuery {
                    Text(String(format: String(localized: "Показаны результаты для «%@»"), swapped))
                }
            }
            .listRowBackground(Theme.surface)
        } else if !model.query.isEmpty, model.answered, model.own.category == nil {
            // Пустой список без единого слова читается как зависшее
            // приложение: человек ждёт результата, которого уже не будет.
            Section {
                // Один литерал, а не склейка двух: `"a" + "b"` даёт String,
                // и Text выбирает НЕ-локализуемую перегрузку — строка
                // оставалась русской на всех языках. Продолжение строки
                // через «\» держит ключ каталога одним куском.
                EmptyState(symbol: "magnifyingglass", title: String(localized: "Ничего не найдено"),
                           message: String(localized: """
                                           Попробуйте название улицы или ближайший ориентир. \
                                           Свои адреса ищутся и без сети — «улица, номер».
                                           """),
                           card: false)
            }
            .listRowBackground(Color.clear)
        }
    }

    /// «Автосервисы рядом» — вид места отдельной строкой (7.8): начало слова
    /// вида больше не подменяет ответы по имени.
    private func categoryRow(_ kind: Venue.Kind) -> some View {
        Button {
            model.query = ""
            model.pick(kind, route: env.route.selected.map { ($0.points, env.route.progressAlong) })
        } label: {
            RowContent(symbol: kind.symbol,
                       title: String(format: String(localized: "%@ рядом"), kind.title), chevron: true)
                .frame(minHeight: Theme.controlSize)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.row))
        .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] + RowMetrics.badge + RowMetrics.gap }
    }

    private func resultRow(_ item: AppleSearchItem) -> some View {
        let parts = [item.subtitle.isEmpty ? nil : item.subtitle,
                     model.distance(to: item.point).map { Formatting.distance($0) }]
            .compactMap { $0 }
        return PlaceRow(symbol: "mappin.circle", title: item.title,
                        caption: parts.isEmpty ? nil : parts.joined(separator: " · "),
                        action: {
            if let slot = assigning {
                assign(slot, coordinate: item.point, title: item.title)
            } else {
                onSelect?(item.point, item.title)
                dismiss()
            }
        }, trailing: {
            if assigning == nil {
                // Построить маршрут прямо из поиска — самый короткий путь к цели.
                routeAction(item.point, item.title)
            }
        })
    }

    /// «Мои места» и недавние цели — «своё» в счёте поиска (7.9).
    private var personalPoints: [SearchRank.Personal] {
        let now = Date.now
        let places = PlaceSlot.allCases.compactMap { env.settings.place(for: $0) }
            .map { SearchRank.Personal(coordinate: $0.coordinate, weight: 1) }
        let recents = env.settings.recentPlaces.map {
            SearchRank.Personal(coordinate: $0.coordinate,
                                weight: SearchRank.recentWeight(visitedAt: $0.visitedAt, now: now))
        }
        return places + recents
    }

    // MARK: - Назначение места

    private func assign(_ slot: PlaceSlot, coordinate: CLLocationCoordinate2D, title: String) {
        env.settings.setPlace(SavedPlace(title: title,
                                         lat: coordinate.latitude,
                                         lon: coordinate.longitude), for: slot)
        model.query = ""
        if initialAssign != nil {
            dismiss()          // пришли из Настроек — адрес выбран, закрываем
        } else {
            assigning = nil    // остаёмся в поиске: строка «Дом/Работа» уже заполнена
        }
    }

    /// Карта закрылась: если точку подтвердили — назначение завершено (место
    /// сохранила сама карта), закрываемся или возвращаемся к поиску так же,
    /// как после выбора адреса. «Отмена» на карте оставляет выбор открытым.
    private func finishMapPick() {
        guard pickedOnMap else { return }
        pickedOnMap = false
        model.query = ""
        if initialAssign != nil {
            dismiss()
        } else {
            assigning = nil
        }
    }

    private func assignCurrentLocation(_ slot: PlaceSlot) {
        guard let coordinate = env.location.currentCoordinate else { return }
        Task {
            // Пытаемся получить человекочитаемый адрес; если нет сети — координаты.
            var title = String(format: "%.5f, %.5f", coordinate.latitude, coordinate.longitude)
            let location = CLLocation(latitude: coordinate.latitude, longitude: coordinate.longitude)
            // Обратный геокодинг — украшение заголовка; сбой оставит координаты.
            if #available(iOS 26.0, *) {
                if let request = MKReverseGeocodingRequest(location: location),
                   let item = try? await request.mapItems.first {
                    title = item.name ?? title
                }
            }
            assign(slot, coordinate: coordinate, title: title)
        }
    }
}
