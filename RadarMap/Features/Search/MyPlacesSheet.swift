//
//  MyPlacesSheet.swift
//  RadarMap
//
//  «Мои места» — Дом, Работа, Избранное (язык дизайна, 4.6). Единственное
//  место, где места правят (дубль 3): лист из «Ещё», в Настройках раздела нет.
//  Касание строки строит маршрут, правка Дома и Работы — «Изменить» справа
//  (поиск, точка на карте, текущее место). Под Работой — срок «Быть на работе
//  к сроку». Недавние живут в поиске, здесь их нет.
//

import CoreLocation
import SwiftUI

struct MyPlacesSheet: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    /// Маршрут — тот же путь, что у поиска (MapScreen.buildRoute). nil — нет
    /// геопозиции, строить не от чего: касание показывает точку.
    var onRoute: ((CLLocationCoordinate2D, String) -> Void)?
    /// Показать точку на карте (с её панелью «Маршрут сюда» / «Радар здесь»).
    var onShow: ((CLLocationCoordinate2D, String) -> Void)?

    @State private var undo: PlaceUndo?

    var body: some View {
        SheetPage(title: Text("Мои места"), scrolls: false) {
            MyPlacesList(actions: PlaceActions(show: onShow.map { show in { show($0, $1); dismiss() } },
                                               route: onRoute.map { route in { route($0, $1); dismiss() } }),
                         undo: $undo)
                .listStyle(.insetGrouped)
                .scrollContentBackground(.hidden)
                .placeUndoToast($undo)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .onAppear { env.usage.noteScreen("places") }
    }
}

/// Строки «Моих мест»: Дом и Работа (плитка места), срок работы, Избранное
/// (плитка вида заведения, если он угадан по имени).
struct MyPlacesList: View {
    @Environment(AppEnvironment.self) private var env
    /// Касание строки; пусто — строка только показывает адрес.
    let actions: PlaceActions
    @Binding var undo: PlaceUndo?

    @State private var searchSlot: PlaceSlot?
    @State private var pickSlot: PlaceSlot?
    /// «Избранное»: поиск точки для нового места и имя перед сохранением.
    @State private var searchingFavorite = false
    @State private var pendingFavorite: SavedPlace?
    @State private var favoriteName = ""
    /// Выбранное в поиске — имя спросим, когда лист поиска закроется.
    @State private var pickedFavorite: SavedPlace?
    /// Положение на момент открытия — подпись расстояния «Дача · 32 км».
    @State private var here: CLLocationCoordinate2D?
    /// У каких мест стоим — прошлое решение для гистерезиса, как у дока.
    @State private var hereKinds: Set<FrequentPlaces.Kind> = []

    var body: some View {
        let built = IdleDock.chips(env, guess: IdleDock.guess(env), wasHere: hereKinds)
        let minutes = Self.minutes(built.chips)
        List {
            Section {
                ForEach(PlaceSlot.allCases) { slot in
                    slotRow(slot, minutes: minutes[slot])
                }
            }
            .listRowBackground(Theme.surface)
            if hasWork {
                ArrivalTargetSection()
                    .listRowBackground(Theme.surface)
            }
            favoritesSection
        }
        .onChange(of: built.here, initial: true) { _, now in hereKinds = now }
        .onAppear {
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

    // MARK: - Дом и Работа

    /// Заданное место старше выученного; выученное подписано «по вашим
    /// поездкам». Пустое место — касание открывает поиск адреса.
    private func slotRow(_ slot: PlaceSlot, minutes: String?) -> some View {
        let place = env.settings.place(for: slot)
        let learned = place == nil && env.settings.destinationSuggestions
            ? env.learnedPlaces.first { $0.kind.rawValue == slot.rawValue } : nil
        let target = place?.coordinate ?? learned?.coordinate
        let caption = place.map { PlaceName.shown($0.title) }
            ?? (learned == nil ? slot.notSetTitle : String(localized: "по вашим поездкам"))
        let action: (() -> Void)?
        if let target {
            action = actions.isEmpty ? nil : { actions.primary(target, slot.name) }
        } else {
            action = { searchSlot = slot }
        }
        return HStack(spacing: RowMetrics.gap) {
            PlaceRow(symbol: slot.symbol, tone: target == nil ? nil : slot.tone, title: slot.name,
                     caption: caption, value: minutes,
                     hint: target == nil ? String(localized: "Задать место") : actions.hint,
                     action: action) {
                if let target { actions.menu(target, slot.name) }
            }
            PlaceAssignMenu(onSearch: { searchSlot = slot }, onMap: { pickSlot = slot },
                            onCurrent: PlaceTitle.currentAssigner(slot, env: env) { previous, saved in
                                undo = .saved(slot, previous: previous, now: saved, settings: env.settings)
                            },
                            onSaveLearned: learned.map { learned in { saveLearned(slot, learned: learned) } },
                            onReject: learned.map { learned in
                                (slot == .home ? String(localized: "Это не мой дом")
                                               : String(localized: "Это не моя работа"),
                                 { env.rejectLearnedPlace(learned) })
                            },
                            onDelete: place.map { place in { delete(slot, place: place) } }) {
                PlaceAssignLabel(isSet: target != nil)
            }
        }
    }

    /// Минуты у Дома/Работы — ровно чипы дока (`IdleDock.chips`): только у
    /// уверенной догадки «сейчас туда» и не у места, где стоим. Иначе цифр
    /// нет: «обычно 53 мин» рядом с «54 мин» в доке читалось как ошибка.
    private static func minutes(_ chips: [DestinationChips.Chip]) -> [PlaceSlot: String] {
        var result: [PlaceSlot: String] = [:]
        for chip in chips {
            guard let minutes = chip.minutes else { continue }
            result[chip.kind == .home ? .home : .work] =
                Formatting.unbreakable(Formatting.duration(Double(minutes) * 60))
        }
        return result
    }

    /// Работа известна — заданная или выученная: срок без работы не к чему.
    private var hasWork: Bool {
        env.settings.place(for: .work) != nil
            || (env.settings.destinationSuggestions && env.learnedPlaces.contains { $0.kind == .work })
    }

    /// «Сохранить это место»: выученная точка становится адресом, заданным
    /// рукой. Название — тем же резолвером, что у «Текущего места».
    private func saveLearned(_ slot: PlaceSlot, learned: FrequentPlaces.Place) {
        let previous = env.settings.place(for: slot)
        Task {
            if let saved = await PlaceTitle.assign(slot, point: learned.coordinate, env: env) {
                undo = .saved(slot, previous: previous, now: saved, settings: env.settings)
            }
        }
    }

    private func delete(_ slot: PlaceSlot, place: SavedPlace) {
        withMotion(Motion.standard) {
            env.settings.setPlace(nil, for: slot)
            undo = .deleted(slot, previous: place, settings: env.settings)
        }
    }

    // MARK: - Избранное

    /// Свои места с именем (7.2): касание — маршрут, долгое нажатие — карта.
    @ViewBuilder private var favoritesSection: some View {
        if env.settings.favoritePlaces.isEmpty {
            Section {
                EmptyState(symbol: Icon.myPlaces, tone: .neutral,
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
                    favoriteRow(place)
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

    /// Плитка вида заведения, если он угадан по имени («АГНКС Сергели»),
    /// иначе — нейтральная звезда.
    private func favoriteRow(_ place: SavedPlace) -> some View {
        let title = PlaceName.shown(place.title)
        let kind = RecentPlaceLook.venueKind(in: place.title)
        let distance = here.map {
            Formatting.distance(GeoMath.fastDistance($0.latitude, $0.longitude, place.lat, place.lon))
        }
        return PlaceRow(symbol: kind?.symbol ?? Icon.myPlaces, tone: kind?.tone ?? .neutral, title: title,
                        caption: distance, hint: actions.hint,
                        action: actions.isEmpty ? nil : { actions.primary(place.coordinate, title) },
                        swipes: true) {
            actions.menu(place.coordinate, title)
            Button(role: .destructive) {
                env.settings.favoritePlaces.removeAll { $0 == place }
            } label: {
                Label("Удалить", systemImage: "trash")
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
}

/// «Задать» / «Изменить» Дом или Работу: найти адрес словами, показать на
/// карте, взять текущее место; у выученного — «Сохранить это место» и «это
/// не мой дом», у заданного — «Удалить».
struct PlaceAssignMenu<Content: View>: View {
    let onSearch: () -> Void
    let onMap: () -> Void
    /// «Текущее место» (7.2) — стоя у дома, его не ищут словами.
    var onCurrent: (() -> Void)? = nil
    /// Выученное место: сохранить его точку как свой адрес.
    var onSaveLearned: (() -> Void)? = nil
    /// Выученное место: подпись и отказ от догадки.
    var onReject: (title: String, action: () -> Void)? = nil
    var onDelete: (() -> Void)? = nil
    @ViewBuilder var label: Content

    var body: some View {
        Menu {
            if let onSaveLearned {
                Button(action: onSaveLearned) {
                    Label("Сохранить это место", systemImage: "checkmark")
                }
            }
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
            if let onReject {
                Button(action: onReject.action) {
                    Label(onReject.title, systemImage: "hand.raised")
                }
            }
            if let onDelete {
                Button(role: .destructive, action: onDelete) {
                    Label("Удалить", systemImage: "trash")
                }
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
            .font(.ui(15, .semibold))
            .foregroundStyle(Theme.accent)
            .fixedSize()
            .tapTarget()
    }
}

/// «Быть на работе к 9:00» (8.6): запас в дороге вместо «как обычно». Живёт
/// под Работой в «Моих местах» — срок без работы не к чему.
struct ArrivalTargetSection: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let settings = env.settings
        let learns = settings.commuteLearning
        let enabled = Binding<Bool>(
            get: { settings.workArrivalTarget != nil },
            set: { on in
                settings.workTargetAsked = true
                settings.workArrivalTarget = on
                    ? ArrivalTarget(minute: env.workTargetSuggestion ?? AppConfig.arrivalTargetDefaultMinute)
                    : nil
            })
        let time = Binding<Date>(
            get: {
                let minute = settings.workArrivalTarget?.minute ?? AppConfig.arrivalTargetDefaultMinute
                return Calendar.current.date(bySettingHour: minute / 60, minute: minute % 60, second: 0,
                                             of: Date()) ?? Date()
            },
            set: { settings.workArrivalTarget?.minute = Commute.minuteOfDay($0) })
        let saturday = Binding<Bool>(
            get: { settings.workArrivalTarget?.saturday ?? false },
            set: { settings.workArrivalTarget?.saturday = $0 })
        Section {
            SettingsToggle("Быть на работе к сроку",
                           caption: learns ? nil : "нужно «Запоминать время дороги» в «Приложение учится»",
                           isOn: enabled)
            if settings.workArrivalTarget != nil {
                DatePicker("Срок", selection: time, displayedComponents: .hourAndMinute)
                SettingsToggle("И по субботам", isOn: saturday)
            }
        } footer: {
            FormFooter("В дороге будет видно, успеваете ли: «с запасом 9 мин» или «впритык».")
        }
        .disabled(!learns)
    }
}
