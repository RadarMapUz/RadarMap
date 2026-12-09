//
//  MyPlacesSheet.swift
//  RadarMap
//
//  «Мои места» — кнопкой в нижнем баре, на месте спидометра.
//
//  Спидометр владелец попросил убрать («мне кажется не нужен») и поставить
//  вместо него полезное. Самое полезное, что навигатор даёт одним тапом, —
//  дорога домой или на работу: у Яндекса и Amap «Мои места» / «Избранное»
//  живут ровно там же, в нижнем баре. Раньше Дом и Работа прятались строкой в
//  «Поиске» и страницей в Настройках, и задать их можно было только адресом
//  из поиска — «там выбор по карте нет».
//
//  Здесь, как в поиске: плитка или строка показывает место на карте, стрелка
//  строит маршрут; незаданное место — выбор адреса (A4); ниже — Избранное и
//  недавние цели.
//

import CoreLocation
import SwiftUI

struct MyPlacesSheet: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    /// Маршрут — тот же путь, что у поиска (MapScreen.buildRoute). nil — нет
    /// геопозиции, строить не от чего: стрелок нет, строка показывает точку.
    var onRoute: ((CLLocationCoordinate2D, String) -> Void)?
    /// Показать точку на карте (с её панелью «Маршрут сюда» / «Радар здесь»).
    var onShow: ((CLLocationCoordinate2D, String) -> Void)?

    @State private var searchSlot: PlaceSlot?
    @State private var pickSlot: PlaceSlot?
    /// «Избранное»: поиск точки для нового места и имя перед сохранением.
    @State private var searchingFavorite = false
    @State private var pendingFavorite: SavedPlace?
    @State private var favoriteName = ""
    /// Выбранное в поиске — имя спросим, когда лист поиска закроется.
    @State private var pickedFavorite: SavedPlace?
    @State private var undo: PlaceUndo?
    /// Положение на момент открытия — подпись расстояния «Дача · 32 км».
    @State private var here: CLLocationCoordinate2D?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    HStack(alignment: .top, spacing: 8) {
                        ForEach(PlaceSlot.allCases) { slot in
                            PlaceSlotCard(slot: slot,
                                          onShow: { show($0, $1) },
                                          onRoute: onRoute.map { route in { route($0, $1); dismiss() } },
                                          onChange: { searchSlot = $0 },
                                          undo: $undo)
                        }
                    }
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
                }
                favoritesSection
                recentsSection
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .navigationTitle("Мои места")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Готово") { dismiss() }
                }
            }
            .placeUndoToast($undo)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .onAppear {
            env.usage.noteScreen("places")
            here = env.location.currentCoordinate
            #if DEBUG
            // Снимки экрана: сразу открыть выбор Дома на карте.
            if ProcessInfo.processInfo.arguments.contains("-pickHome") {
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { pickSlot = .home }
            }
            #endif
        }
        .sheet(item: $searchSlot) { slot in
            SearchView(initialAssign: slot, onAssigned: { slot, previous, saved in
                undo = .saved(slot, previous: previous, now: saved, settings: env.settings)
            })
        }
        .sheet(isPresented: $searchingFavorite, onDismiss: {
            // После закрытия, а не по таймеру: алерт поверх уходящего листа
            // не показывается, и выбор пропадал на медленной анимации.
            if let picked = pickedFavorite {
                pickedFavorite = nil
                favoriteName = ""
                pendingFavorite = picked
            }
        }) {
            SearchView(onSelect: { coordinate, title in
                pickedFavorite = SavedPlace(title: title, lat: coordinate.latitude,
                                            lon: coordinate.longitude)
            }, favoritePick: true)
        }
        // Поле пустое, адрес — в сообщении и в плейсхолдере: выделить текст
        // в поле системного алерта нельзя, а «Дача» пишется без стирания.
        .alert("Как назвать?", isPresented: Binding(get: { pendingFavorite != nil },
                                                    set: { if !$0 { pendingFavorite = nil } }),
               presenting: pendingFavorite) { place in
            TextField(PlaceName.shown(place.title), text: $favoriteName)
            Button("Сохранить") { saveFavorite(place) }
            Button("Отмена", role: .cancel) { pendingFavorite = nil }
        } message: { place in
            Text(verbatim: PlaceName.shown(place.title) + "\n" + String(localized: "Пусто — сохраним адрес"))
        }
        .fullScreenCover(item: $pickSlot) { slot in
            PlacePickerMap(slot: slot, start: .init(for: slot, env: env)) { previous, saved in
                undo = .saved(slot, previous: previous, now: saved, settings: env.settings)
            }
        }
    }

    // MARK: - Недавние

    @ViewBuilder private var recentsSection: some View {
        if !env.settings.recentPlaces.isEmpty {
            Section {
                ForEach(env.settings.recentPlaces, id: \.title) { place in
                    let look = env.settings.recentLook(place)
                    placeRow(symbol: look.symbol, tone: look.tone, place: place)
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

    // MARK: - Избранное

    /// Свои места с именем (7.2): строка показывает, стрелка ведёт.
    @ViewBuilder private var favoritesSection: some View {
        if env.settings.favoritePlaces.isEmpty {
            Section {
                EmptyState(symbol: Icon.myPlaces, tone: .money,
                           title: String(localized: "Избранного пока нет"),
                           message: String(localized: "Дача, спортзал, родители — маршрут в одно касание"),
                           actionTitle: "Добавить место", action: { searchingFavorite = true }, card: false)
            } header: {
                FormHeader("Избранное")
            }
            .listRowBackground(Color.clear)
        } else {
            Section {
                // По позиции, не по имени: два места с одним именем в разных
                // концах страны давали одинаковый id (ревью 19.10).
                ForEach(Array(env.settings.favoritePlaces.enumerated()), id: \.offset) { _, place in
                    placeRow(symbol: Icon.myPlaces, tone: .money, place: place)
                }
                .onDelete { offsets in
                    env.settings.favoritePlaces.remove(atOffsets: offsets)
                }
                PlaceActionRow(symbol: "plus", title: String(localized: "Добавить место")) {
                    searchingFavorite = true
                }
            } header: {
                FormHeader("Избранное")
            }
            .listRowBackground(Theme.surface)
        }
    }

    private func placeRow(symbol: String, tone: IconTone, place: SavedPlace) -> some View {
        let title = PlaceName.shown(place.title)
        let distance = here.map {
            Formatting.distance(GeoMath.fastDistance($0.latitude, $0.longitude, place.lat, place.lon))
        }
        return PlaceRow(symbol: symbol, tone: tone, title: title, caption: distance) {
            show(place.coordinate, title)
        } trailing: {
            if let onRoute {
                RouteArrowButton {
                    onRoute(place.coordinate, title)
                    dismiss()
                }
            }
        }
    }

    private func saveFavorite(_ place: SavedPlace) {
        var place = place
        let name = favoriteName.trimmingCharacters(in: .whitespacesAndNewlines)
        // Пусто — адрес; адреса нет — заглушка пустым именем (PlaceName.stored).
        place.title = name.isEmpty ? PlaceName.stored(PlaceName.isPlaceholder(place.title) ? nil : place.title)
                                   : name
        env.settings.addFavorite(place)
        pendingFavorite = nil
    }

    // MARK: - Действие

    private func show(_ coordinate: CLLocationCoordinate2D, _ name: String) {
        onShow?(coordinate, name)
        dismiss()
    }
}

/// «Задать» / «Изменить» Дом или Работу — двумя путями: найти адрес словами
/// или показать на карте.
///
/// Одно меню на оба входа — «Мои места» в баре и страницу в Настройках. Два
/// входа в одно действие расходятся, стоит завести второй список пунктов:
/// так уже было с двумя жёлтыми кнопками «Радар».
struct PlaceAssignMenu<Content: View>: View {
    let onSearch: () -> Void
    let onMap: () -> Void
    /// «Текущее место» (7.2) — стоя у дома, его не ищут словами.
    var onCurrent: (() -> Void)? = nil
    @ViewBuilder var label: Content

    var body: some View {
        Menu {
            if let onCurrent {
                Button(action: onCurrent) {
                    Label("Текущее место", systemImage: "location.fill")
                }
            }
            Button(action: onSearch) {
                Label("Найти адрес", systemImage: "magnifyingglass")
            }
            Button(action: onMap) {
                Label("Выбрать на карте", systemImage: "map")
            }
        } label: {
            label
        }
        // Своя мишень у меню: в строке List кнопка со стилем по умолчанию
        // забирает касание всей строки, и тап по месту открывал бы меню
        // вместо маршрута.
        .menuStyle(.button)
        .buttonStyle(.borderless) // lint:allow строка List
    }
}

/// Подпись меню в строке: «Задать» у пустого места, «Изменить» у заданного.
struct PlaceAssignLabel: View {
    let isSet: Bool

    var body: some View {
        Text(isSet ? String(localized: "Изменить") : String(localized: "Задать"))
            .font(.rounded(15, .semibold))
            .foregroundStyle(Theme.accent)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            .tapTarget()
    }
}
