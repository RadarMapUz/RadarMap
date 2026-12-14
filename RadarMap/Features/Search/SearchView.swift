//
//  SearchView.swift
//  RadarMap
//
//  Поиск места/адреса: поле сразу в фокусе, ниже недавние и виды мест
//  рядом. Состояние и источники — SearchModel; выдача — один список.
//
//  Правило касания одно на весь экран и на «Мои места» (PlaceActions):
//  касание строки — маршрут, при идущем маршруте — вопрос «Заехать по пути» /
//  «Новая цель»; долгое нажатие — «Показать на карте». Дом и
//  Работа — в доке и «Моих местах», здесь их нет (язык дизайна, 4.5).
//  Режимы: назначить Дом/Работу (A4, `initialAssign`) и выбрать место для
//  «Избранного» (A5, `favoritePick`).
//

import MapKit
import SwiftUI

struct SearchView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(AppEnvironment.self) private var env
    @State private var model = SearchModel()
    /// Состояние «Сообщить, что адреса нет» по тексту запроса.
    private enum MissState { case sending, sent, failed }
    @State private var missState: [String: MissState] = [:]
    /// Открыть сразу с видом места: «АЗС рядом» из меню «Ещё» (этап 45).
    var initialCategory: Venue.Kind? = nil
    /// Выбор места: точка и её название (показать на карте; для «Избранного»
    /// — выбранная точка).
    var onSelect: ((CLLocationCoordinate2D, String) -> Void)? = nil
    var onRoute: ((CLLocationCoordinate2D, String) -> Void)? = nil
    /// Заезд по пути: место становится остановкой, а цель остаётся. nil —
    /// маршрута нет.
    var onAddStop: ((CLLocationCoordinate2D, String) -> Void)? = nil
    /// Открытие сразу в режиме «адрес для Дом/Работа» (из «Моих мест»).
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
    /// Касание при идущем маршруте: «Заехать по пути» или «Новая цель».
    @State private var choice: PlaceChoice?
    /// Назначение идёт (ждём адрес до секунды): строки и «Отмена» заняты,
    /// второе касание не запишет место дважды.
    @State private var saving = false
    @FocusState private var fieldFocused: Bool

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
            VStack(alignment: .leading, spacing: 0) {
                BandHero {
                    SheetSearchField(text: $model.query,
                                     prompt: isPicking ? Text("Адрес, улица") : Text("Адрес, место, улица"),
                                     focus: $fieldFocused, onBand: true)
                }
                List {
                    if isPicking {
                        pickSection
                    } else if model.isBlank {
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
                .scrollDismissesKeyboard(.immediately)
            }
            .background(Theme.background)
            .bandChrome(navigationTitle, nav: isPicking ? .close(close) : .done(close), cap: false)
            .onAppear {
                env.usage.noteScreen("search")
                // Поиск открывают, чтобы печатать: клавиатура сразу, без
                // второго касания по полю. Вид места из «Ещё» — уже ответ.
                if initialCategory == nil { fieldFocused = true }
            }
            .navigationDestination(isPresented: $showsCategory) {
                if let kind = model.category {
                    SearchCategoryList(model: model, kind: kind, actions: actions)
                }
            }
            .onChange(of: showsCategory) { _, shown in
                if !shown { model.clearCategory() }
            }
        }
        // На стеке, а не на корне: вопрос задаёт и экран вида места поверх.
        .placeChoiceDialog($choice, actions: actions)
        .presentationDetents([.large])
        .sheetChrome()
        .onAppear {
            assigning = initialAssign
            if here == nil { here = env.location.currentCoordinate }
        }
        .task {
            await model.load(store: env.searchIndexes, roads: env.roads,
                             car: env.location.currentCoordinate, mapCenter: mapCenter,
                             fallback: env.settings.place(for: .home)?.coordinate,
                             personal: personalPoints, savedPlaces: isPicking ? [] : savedPlaces,
                             languageCode: env.settings.appLanguage.mapCode,
                             online: env.network.isOnline)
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

    /// «Готово» у поиска, крестик у выбора адреса — оба закрывают лист.
    private func close() {
        guard !saving else { return }
        dismiss()
    }

    /// Касание строки и её меню — одни на поиск, виды мест и «Мои места».
    private var actions: PlaceActions {
        PlaceActions(show: { onSelect?($0, $1); dismiss() },
                     route: onRoute.map { route in { route($0, $1); dismiss() } },
                     addStop: onAddStop.map { add in { add($0, $1); dismiss() } },
                     ask: { choice = $0 })
    }

    private var navigationTitle: Text {
        if let assigning { return Text(assigning.assignTitle) }
        return favoritePick ? Text("Новое место") : Text("Поиск")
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

    /// Без значков и без стрелок: строка — адрес и расстояние, касание —
    /// маршрут. Дом, Работа, Избранное и место, где стоим, сюда не попадают.
    @ViewBuilder private var recentsSection: some View {
        let recents = env.settings.shownRecents(here: here)
        if !recents.isEmpty {
            Section {
                ForEach(recents, id: \.title) { place in
                    let title = PlaceName.shown(place.title)
                    // Удаление — крестик в строке и пункт меню, без свайпа: на
                    // телефоне свайп нажимал строку и строил маршрут, а сама
                    // карточка при свайпе обрезала текст (12.12).
                    HStack(spacing: 0) {
                        PlaceRow(title: title,
                                 caption: model.distance(to: place.coordinate).map { Formatting.distance($0) },
                                 hint: actions.hint,
                                 action: { actions.primary(place.coordinate, title) }, swipes: true) {
                            actions.menu(place.coordinate, title)
                            Button(role: .destructive) {
                                forgetRecent(place)
                            } label: {
                                Label("Удалить", systemImage: "trash")
                            }
                        }
                        Button {
                            forgetRecent(place)
                        } label: {
                            Image(systemName: "xmark")
                                .font(.ui(12, .bold))
                                .foregroundStyle(Theme.textTertiary)
                                .frame(width: Theme.controlSize, height: Theme.controlSize)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(PressableStyle())
                        .padding(.trailing, -Theme.Space.inset)
                        .accessibilityLabel(Text("Удалить из недавних"))
                    }
                }
            } header: {
                FormHeader("Недавние")
            }
            .listRowBackground(Theme.surface)
        }
    }

    private func forgetRecent(_ place: SavedPlace) {
        withMotion(Motion.standard) {
            env.settings.recentPlaces.removeAll { $0 == place }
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
        if let kind = model.own.category, !isPicking, !model.isBlank {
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
                    case .coordinate(let item):
                        resultRow(symbol: "mappin.and.ellipse", tone: .neutral, title: item.title, point: item.point,
                                  caption: [item.subtitle,
                                            model.distance(to: item.point).map { Formatting.distance($0) }]
                                      .compactMap { $0 }.joined(separator: " · "))
                    case .personal(let item):
                        let (symbol, tone) = personalLook(item)
                        resultRow(symbol: symbol, tone: tone, title: item.title, point: item.coordinate,
                                  caption: [item.subtitle.isEmpty ? nil : item.subtitle,
                                            model.distance(to: item.coordinate).map { Formatting.distance($0) }]
                                      .compactMap { $0 }.joined(separator: " · "))
                    case .address(let address):
                        resultRow(symbol: nil, title: title(address), point: address.point,
                                  caption: model.caption(id: address.id, kind: nil, address: address,
                                                         point: address.point))
                    case .venue(let venue):
                        if assigning == nil {
                            resultRow(symbol: venue.kind.symbol, tone: venue.kind.tone, title: venue.title, point: venue.point,
                                      caption: model.caption(id: venue.id, kind: venue.kind, point: venue.point))
                        }
                    case .apple(let item):
                        resultRow(symbol: item.kind?.symbol, tone: item.kind?.tone, title: item.title, point: item.point,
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
        } else if !model.isBlank, model.answered, model.own.category == nil {
            // Пустой список без единого слова читается как зависшее
            // приложение: человек ждёт результата, которого уже не будет.
            Section {
                VStack(spacing: Theme.Space.inset) {
                    EmptyState(symbol: "magnifyingglass", title: String(localized: "Ничего не найдено"),
                               message: String(localized: "Проверьте номер дома или выберите точку на карте"),
                               actionTitle: "Выбрать на карте", action: { openMap() }, card: false)
                    missRow
                }
                // Задержался на пустой выдаче — считаем её; пролистанные при
                // наборе буквы не в счёт (задача отменяется со сменой запроса).
                .task(id: model.query) {
                    guard (try? await Task.sleep(for: .seconds(AppConfig.searchEmptyDwellSeconds))) != nil else { return }
                    env.usage.noteSearchEmpty()
                }
            }
            .listRowBackground(Color.clear)
        }
    }

    /// «Сообщить, что адреса нет»: по нажатию уходит текст запроса и клетка
    /// поиска 0,5° (SearchMiss), больше ничего. Запрос, который отправлять
    /// нельзя (короткий, длинный, одни цифры), кнопки не получает.
    @ViewBuilder private var missRow: some View {
        if let body = SearchMiss.body(query: model.query, coordinate: model.missCoordinate) {
            switch missState[body.q] {
            case .sent:
                Label(String(localized: "Спасибо, передали на проверку"), systemImage: "checkmark.circle.fill")
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.success)
            case .failed:
                VStack(spacing: Theme.Space.tight) {
                    Text("Не отправилось — попробуйте позже")
                        .font(.ui(12))
                        .foregroundStyle(Theme.textSecondary)
                    SecondaryButton(title: "Сообщить, что адреса нет") { sendMiss(body) }
                }
            case .sending:
                ProgressView()
            case nil:
                SecondaryButton(title: "Сообщить, что адреса нет") { sendMiss(body) }
            }
        }
    }

    private func sendMiss(_ body: SearchMiss.Body) {
        missState[body.q] = .sending
        Task {
            let ok = await SearchMissService.send(body)
            missState[body.q] = ok ? .sent : .failed
        }
    }

    /// Значок — только у вида заведения: адрес от адреса он не отличает.
    @ViewBuilder
    private func resultRow(symbol: String?, tone: IconTone? = nil, title: String, point: CLLocationCoordinate2D,
                           caption: String?) -> some View {
        let caption = caption?.isEmpty == true ? nil : caption
        if let slot = assigning {
            PlaceRow(symbol: symbol, tone: tone, title: title, caption: caption) {
                assign(slot, point: point, known: title)
            }
        } else if favoritePick {
            PlaceRow(symbol: symbol, tone: tone, title: title, caption: caption) {
                onSelect?(point, title)
                dismiss()
            }
        } else {
            PlaceRow(symbol: symbol, tone: tone, title: title, caption: caption, hint: actions.hint,
                     action: { actions.primary(point, title) }) {
                actions.menu(point, title)
            }
        }
    }

    /// «Мои места» и недавние цели — «своё» в счёте поиска (7.9).
    private var personalPoints: [SearchRank.Personal] {
        SearchRank.personal(pinned: PlaceSlot.allCases.compactMap { env.settings.place(for: $0)?.coordinate }
                                + env.settings.favoritePlaces.map(\.coordinate),
                            recents: env.settings.recentPlaces.map { ($0.coordinate, $0.visitedAt) },
                            now: .now)
    }

    /// Дом, Работа и Избранное для прямого поиска по имени («дача», «дом»).
    private var savedPlaces: [SearchPersonal.Item] {
        var out: [SearchPersonal.Item] = []
        if let home = env.settings.homePlace {
            out.append(SearchPersonal.Item(id: "slot-home", kind: .home,
                                           title: String(localized: "Дом"),
                                           subtitle: PlaceName.shown(home.title),
                                           coordinate: home.coordinate,
                                           aliases: ["дом", "домой", "uy", "uyga", "home", PlaceName.shown(home.title)]))
        }
        if let work = env.settings.workPlace {
            out.append(SearchPersonal.Item(id: "slot-work", kind: .work,
                                           title: String(localized: "Работа"),
                                           subtitle: PlaceName.shown(work.title),
                                           coordinate: work.coordinate,
                                           aliases: ["работа", "на работу", "ish", "ishga", "work", PlaceName.shown(work.title)]))
        }
        for (index, place) in env.settings.favoritePlaces.enumerated() {
            let shown = PlaceName.shown(place.title)
            out.append(SearchPersonal.Item(id: "fav-\(index)-\(shown)", kind: .favorite,
                                           title: shown,
                                           subtitle: String(localized: "Избранное"),
                                           coordinate: place.coordinate,
                                           aliases: []))
        }
        return out
    }

    private func personalLook(_ item: SearchPersonal.Item) -> (String, IconTone) {
        switch item.kind {
        case .home: return (PlaceSlot.home.symbol, PlaceSlot.home.tone)
        case .work: return (PlaceSlot.work.symbol, PlaceSlot.work.tone)
        case .favorite:
            let kind = RecentPlaceLook.venueKind(in: item.title)
            return (kind?.symbol ?? Icon.myPlaces, kind?.tone ?? .neutral)
        }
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

    /// Адрес назначен: закрываемся, тост «Отменить» покажет «Мои места».
    /// Назначение бывает только из `initialAssign`.
    private func finishAssign(_ slot: PlaceSlot, previous: SavedPlace?, saved: SavedPlace) {
        model.query = ""
        onAssigned?(slot, previous, saved)
        dismiss()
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
