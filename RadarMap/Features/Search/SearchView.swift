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
            Text("Мои места")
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
        return Button {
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
        } label: {
            HStack(spacing: 12) {
                Image(systemName: slot.symbol)
                    .font(.rounded(15, .bold))
                    // Белое на accentFill: Theme.background ночью графитовый,
                    // и на светлом ночном accent значок читался цветом фона.
                    .foregroundStyle(place == nil ? Theme.textSecondary : Theme.onAccentFill)
                    .frame(width: 36, height: 36)
                    .background(place == nil ? AnyShapeStyle(Theme.stroke)
                                             : AnyShapeStyle(Theme.accentFill), in: Circle())
                VStack(alignment: .leading, spacing: 2) {
                    Text(slot.name)
                        .font(.rounded(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                    Text(place?.title
                         ?? (learned != nil ? MyPlacesSheet.learnedSubtitle(usual: usual)
                                            : String(localized: "Не задано — нажмите, чтобы настроить")))
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
                if target != nil, onRoute != nil {
                    Image(systemName: "arrow.triangle.turn.up.right.circle.fill")
                        .font(.rounded(24))
                        .foregroundStyle(Theme.accent)
                }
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
                    Button {
                        model.pick(kind, route: env.route.selected.map { ($0.points, env.route.progressAlong) })
                    } label: {
                        VStack(spacing: 4) {
                            Image(systemName: kind.symbol)
                                .font(.rounded(17, .bold))
                            Text(kind.title)
                                .font(.rounded(11, .semibold))
                                .lineLimit(1)
                                .minimumScaleFactor(0.8)
                        }
                        .foregroundStyle(model.category == kind ? Theme.onAccentFill : Theme.textPrimary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 9)
                        .background(model.category == kind ? AnyShapeStyle(Theme.accentFill)
                                                           : AnyShapeStyle(Theme.background),
                                    in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(model.category == kind ? .isSelected : [])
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
        HStack(spacing: 10) {
            Button {
                onSelect?(venue.point, venue.title)
                dismiss()
            } label: {
                HStack(spacing: 10) {
                    Image(systemName: venue.kind.symbol)
                        .font(.rounded(13, .semibold))
                        .foregroundStyle(Theme.textSecondary)
                        .frame(width: 24)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(venue.title)
                            .font(.rounded(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                            .lineLimit(2)
                        if let ahead = model.categoryAhead[venue.id] {
                            Text(String(format: String(localized: "через %@ по пути"), Formatting.distance(ahead)))
                                .font(.rounded(12))
                                .foregroundStyle(Theme.accent)
                        } else if let caption = model.caption(id: venue.id, kind: venue.kind, point: venue.point) {
                            Text(caption)
                                .font(.rounded(12))
                                .foregroundStyle(Theme.textSecondary)
                                .lineLimit(2)
                        }
                        if venue.kind == .cng, env.cng.isActive,
                           let station = env.cng.station(for: venue.point),
                           let caption = CngRules.caption(station) {
                            Text(caption)
                                .font(.rounded(12, .medium))
                                .foregroundStyle(station.status == .nogas ? Theme.textTertiary : Theme.success)
                                .lineLimit(2)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            if let onAddStop, model.categoryAhead[venue.id] != nil {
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
                .buttonStyle(.plain)
                .accessibilityLabel(Text("Заехать по пути"))
            } else if let onRoute {
                Button {
                    onRoute(venue.point, venue.title)
                    dismiss()
                } label: {
                    Image(systemName: "arrow.triangle.turn.up.right.circle.fill")
                        .font(.rounded(24))
                        .foregroundStyle(Theme.accent)
                        .tapTarget()
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("Маршрут сюда"))
            }
        }
    }

    private func assignBanner(_ slot: PlaceSlot) -> some View {
        Section {
            HStack(spacing: 12) {
                Image(systemName: slot.symbol)
                    .font(.rounded(15, .bold))
                    .foregroundStyle(Theme.onAccentFill)
                    .frame(width: 36, height: 36)
                    .background(Theme.accentFill, in: Circle())
                Text(String(format: String(localized: "Найдите и выберите адрес для «%@»"), slot.name))
                    .font(.rounded(14, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Spacer(minLength: 8)
                if initialAssign == nil {
                    // .borderless обязателен: кнопка со стилем по умолчанию в
                    // строке List забирает касание всей строки, и тап по
                    // подсказке «Найдите и выберите адрес» тоже отменял выбор.
                    Button {
                        assigning = nil
                    } label: {
                        Text("Отмена")
                            .font(.rounded(13, .semibold))
                            .foregroundStyle(Theme.accent)
                            .tapTarget()
                    }
                    .buttonStyle(.borderless)
                }
            }
            if env.location.hasLocation {
                Button {
                    assignCurrentLocation(slot)
                } label: {
                    Label("Использовать текущее местоположение", systemImage: "location.fill")
                        .font(.rounded(14, .semibold))
                        .foregroundStyle(Theme.accent)
                }
            }
            Button {
                pickSlot = slot
            } label: {
                Label("Выбрать на карте", systemImage: "map")
                    .font(.rounded(14, .semibold))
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
                    HStack(spacing: 12) {
                        Button {
                            if let onSelect {
                                onSelect(place.coordinate, place.title)
                            } else {
                                onRoute?(place.coordinate, place.title)
                            }
                            dismiss()
                        } label: {
                            HStack(spacing: 12) {
                                Image(systemName: "clock.arrow.circlepath")
                                    .font(.rounded(14, .semibold))
                                    .foregroundStyle(Theme.textSecondary)
                                    .frame(width: 24)
                                Text(place.title)
                                    .font(.rounded(14, .medium))
                                    .foregroundStyle(Theme.textPrimary)
                                    .lineLimit(2)
                                Spacer(minLength: 0)
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.borderless)
                        if let onRoute {
                            Button {
                                onRoute(place.coordinate, place.title)
                                dismiss()
                            } label: {
                                Image(systemName: "arrow.triangle.turn.up.right.circle.fill")
                                    .font(.rounded(24))
                                    .foregroundStyle(Theme.accent)
                                    .tapTarget()
                            }
                            .buttonStyle(.borderless)
                            .accessibilityLabel(Text("Маршрут сюда"))
                        }
                    }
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
        return HStack(spacing: 10) {
            Button {
                if let slot = assigning {
                    assign(slot, coordinate: address.point, title: title)
                } else {
                    onSelect?(address.point, title)
                    dismiss()
                }
            } label: {
                HStack(spacing: 10) {
                    Image(systemName: address.isStreet ? "road.lanes" : "house.fill")
                        .font(.rounded(13, .semibold))
                        .foregroundStyle(Theme.textSecondary)
                        .frame(width: 24)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(title)
                            .font(.rounded(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                            .lineLimit(2)
                        if let caption = model.caption(id: address.id, kind: nil, address: address, point: address.point) {
                            Text(caption)
                                .font(.rounded(12))
                                .foregroundStyle(Theme.textSecondary)
                                .lineLimit(2)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            if let onRoute, assigning == nil {
                Button {
                    onRoute(address.point, title)
                    dismiss()
                } label: {
                    Image(systemName: "arrow.triangle.turn.up.right.circle.fill")
                        .font(.rounded(24))
                        .foregroundStyle(Theme.accent)
                        .tapTarget()
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("Маршрут сюда"))
            }
        }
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
                VStack(alignment: .leading, spacing: 4) {
                    Text("Ничего не найдено")
                        .font(.rounded(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                    // Один литерал, а не склейка двух: `"a" + "b"` даёт String,
                    // и Text выбирает НЕ-локализуемую перегрузку — строка
                    // оставалась русской на всех языках. Продолжение строки
                    // через «\» держит ключ каталога одним куском.
                    Text("""
                         Попробуйте название улицы или ближайший ориентир. \
                         Свои адреса ищутся и без сети — «улица, номер».
                         """)
                        .font(.rounded(15))
                        .foregroundStyle(Theme.textSecondary)
                }
                .padding(.vertical, 4)
            }
            .listRowBackground(Theme.surface)
        }
    }

    /// «Автосервисы рядом» — вид места отдельной строкой (7.8): начало слова
    /// вида больше не подменяет ответы по имени.
    private func categoryRow(_ kind: Venue.Kind) -> some View {
        Button {
            model.query = ""
            model.pick(kind, route: env.route.selected.map { ($0.points, env.route.progressAlong) })
        } label: {
            HStack(spacing: 10) {
                Image(systemName: kind.symbol)
                    .font(.rounded(13, .semibold))
                    .foregroundStyle(Theme.accent)
                    .frame(width: 24)
                Text(String(format: String(localized: "%@ рядом"), kind.title))
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Spacer(minLength: 0)
                Image(systemName: "chevron.right")
                    .font(.rounded(12, .semibold))
                    .foregroundStyle(Theme.textTertiary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func resultRow(_ item: AppleSearchItem) -> some View {
        HStack(spacing: 10) {
            Button {
                if let slot = assigning {
                    assign(slot, coordinate: item.point, title: item.title)
                } else {
                    onSelect?(item.point, item.title)
                    dismiss()
                }
            } label: {
                HStack(spacing: 10) {
                    Image(systemName: "mappin.circle")
                        .font(.rounded(13, .semibold))
                        .foregroundStyle(Theme.textSecondary)
                        .frame(width: 24)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.title)
                            .font(.rounded(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                            .lineLimit(2)
                        let parts = [item.subtitle.isEmpty ? nil : item.subtitle,
                                     model.distance(to: item.point).map { Formatting.distance($0) }]
                            .compactMap { $0 }
                        if !parts.isEmpty {
                            Text(parts.joined(separator: " · "))
                                .font(.rounded(12))
                                .foregroundStyle(Theme.textSecondary)
                                .lineLimit(2)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            if let onRoute, assigning == nil {
                // Построить маршрут прямо из поиска — самый короткий путь к цели.
                Button {
                    onRoute(item.point, item.title)
                    dismiss()
                } label: {
                    Image(systemName: "arrow.triangle.turn.up.right.circle.fill")
                        .font(.rounded(24))
                        .foregroundStyle(Theme.accent)
                        .tapTarget()
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("Маршрут сюда"))
            }
        }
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
