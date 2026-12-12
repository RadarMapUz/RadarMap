//
//  PlaceRows.swift
//  RadarMap
//
//  Общие части поиска и «Моих мест». Одно правило касания на оба экрана:
//  касание строки — маршрут (`PlaceActions`), долгое нажатие — меню с
//  «Показать на карте». Строка — `RowContent`, виды мест — `VenueKindChips`.
//

import CoreLocation
import SwiftUI

extension PlaceSlot {
    /// Заголовок поиска в режиме назначения (A4).
    var assignTitle: LocalizedStringKey {
        switch self {
        case .home: return "Адрес дома"
        case .work: return "Адрес работы"
        }
    }

    /// Подпись главной кнопки карты выбора (A8).
    var saveTitle: LocalizedStringKey {
        switch self {
        case .home: return "Сохранить как Дом"
        case .work: return "Сохранить как Работу"
        }
    }
}

extension AppSettings {
    /// Недавние цели к показу в поиске: без Дома, Работы, Избранного и места,
    /// где стоим (RecentPlaceLook.isShown).
    func shownRecents(here: CLLocationCoordinate2D?) -> [SavedPlace] {
        let home = place(for: .home).map { (lat: $0.lat, lon: $0.lon) }
        let work = place(for: .work).map { (lat: $0.lat, lon: $0.lon) }
        let saved = favoritePlaces.map { (lat: $0.lat, lon: $0.lon) }
        let point = here.map { (lat: $0.latitude, lon: $0.longitude) }
        return recentPlaces.filter {
            RecentPlaceLook.isShown(lat: $0.lat, lon: $0.lon, home: home, work: work, saved: saved, here: point)
        }
    }
}

/// Что делает касание строки места и что лежит в её меню (долгое нажатие).
/// Касание — одно главное действие (`PlaceTap`): с маршрутом — вопрос «Заехать
/// по пути» / «Новая цель» (`placeChoiceDialog`), без маршрута — маршрут сюда,
/// без геопозиции — точка на карте. Остальное — в меню: синяя стрелка в каждой
/// строке повторяла одно действие шесть раз (аудит листов 10.12).
struct PlaceActions {
    var show: ((CLLocationCoordinate2D, String) -> Void)?
    var route: ((CLLocationCoordinate2D, String) -> Void)?
    var addStop: ((CLLocationCoordinate2D, String) -> Void)?
    /// Маршрут идёт — спросить, заехать или сменить цель. nil — без вопроса
    /// касание добавляет заезд.
    var ask: ((PlaceChoice) -> Void)?

    var tap: PlaceTap {
        PlaceTap.decide(canRoute: route != nil, canAddStop: addStop != nil, canShow: show != nil)
    }

    /// Касанию нечего делать: строка только показывает место.
    var isEmpty: Bool { tap == .nothing }

    func primary(_ point: CLLocationCoordinate2D, _ title: String) {
        switch tap {
        case .choose:
            if let ask { ask(PlaceChoice(point: point, title: title)) } else { addStop?(point, title) }
        case .addStop: addStop?(point, title)
        case .route: route?(point, title)
        case .show: show?(point, title)
        case .nothing: break
        }
    }

    /// Подсказка VoiceOver к касанию.
    var hint: String? {
        switch tap {
        case .choose: return String(localized: "Заехать по пути или новая цель")
        case .addStop: return String(localized: "Заехать по пути")
        case .route: return String(localized: "Маршрут сюда")
        case .show: return String(localized: "Показать на карте")
        case .nothing: return nil
        }
    }

    @ViewBuilder
    func menu(_ point: CLLocationCoordinate2D, _ title: String) -> some View {
        if addStop != nil, let route {
            Button {
                route(point, title)
            } label: {
                Label("Новая цель вместо текущей", systemImage: "arrow.triangle.turn.up.right.circle")
            }
        }
        if addStop != nil || route != nil, let show {
            Button {
                show(point, title)
            } label: {
                Label("Показать на карте", systemImage: "map")
            }
        }
    }
}

/// Место, о котором спрашивает касание при идущем маршруте.
struct PlaceChoice: Identifiable {
    let id = UUID()
    let point: CLLocationCoordinate2D
    let title: String
}

extension View {
    /// Вопрос касания при идущем маршруте: «Заехать по пути» оставляет цель,
    /// «Новая цель» строит маршрут сюда вместо текущего.
    func placeChoiceDialog(_ choice: Binding<PlaceChoice?>, actions: PlaceActions) -> some View {
        confirmationDialog(Text(verbatim: choice.wrappedValue?.title ?? ""),
                           isPresented: Binding(get: { choice.wrappedValue != nil },
                                                set: { if !$0 { choice.wrappedValue = nil } }),
                           titleVisibility: .visible, presenting: choice.wrappedValue) { place in
            Button("Заехать по пути") { actions.addStop?(place.point, place.title) }
            Button("Новая цель") { actions.route?(place.point, place.title) }
            Button("Отмена", role: .cancel) {}
        }
    }
}

/// Строка места: касание — главное действие, долгое нажатие — меню. Значок
/// — только там, где он различает места (вид заведения, Дом и Работа); у
/// недавних и адресов его нет. Высота не меньше 44.
struct PlaceRow<Menu: View>: View {
    var symbol: String? = nil
    var tone: IconTone? = nil
    let title: String
    var caption: String? = nil
    var value: String? = nil
    var hint: String? = nil
    /// nil — строка только показывает (касанию нечего делать).
    let action: (() -> Void)?
    /// Строка удаляется свайпом: нажатие — системное, его список отменяет,
    /// как только палец пошёл вбок. Своё (сжатие и блёклость) на телефоне
    /// срабатывало вместе со свайпом — вместо удаления строился маршрут, а
    /// строка сжималась и выцветала посреди свайпа (12.12).
    var swipes = false
    @ViewBuilder var menu: Menu

    var body: some View {
        Group {
            if let action, swipes {
                Button(action: action) { content }
                    .accessibilityHint(Text(hint ?? ""))
            } else if let action {
                Button(action: action) { content }
                    .buttonStyle(PressableStyle(.row))
                    .accessibilityHint(Text(hint ?? ""))
            } else {
                content
            }
        }
        .contextMenu { menu }
        .alignmentGuide(.listRowSeparatorLeading) {
            $0[.leading] + (symbol == nil ? 0 : RowMetrics.badge + RowMetrics.gap)
        }
    }

    private var content: some View {
        RowContent(symbol: symbol, tone: tone, title: title, caption: caption, value: value, valueKind: .choice)
            .frame(maxWidth: .infinity, alignment: .leading)
            .frame(minHeight: Theme.controlSize)
            .contentShape(Rectangle())
    }
}

extension PlaceRow where Menu == EmptyView {
    init(symbol: String? = nil, tone: IconTone? = nil, title: String, caption: String? = nil,
         value: String? = nil, hint: String? = nil, action: (() -> Void)?) {
        self.init(symbol: symbol, tone: tone, title: title, caption: caption, value: value, hint: hint,
                  action: action, swipes: false) { EmptyView() }
    }
}

/// Строка-действие списка: «Здесь, где я сейчас», «Выбрать на карте ›»,
/// «Добавить место» — та же строка, что у мест, а не синий `Label`.
struct PlaceActionRow: View {
    let symbol: String
    var tint: Color = Theme.accent
    var tone: IconTone? = nil
    let title: String
    var caption: String? = nil
    var chevron = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            RowContent(symbol: symbol, tint: tint, tone: tone, title: title, caption: caption, chevron: chevron)
                .frame(minHeight: Theme.controlSize)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.row))
        .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] + RowMetrics.badge + RowMetrics.gap }
    }
}

/// Ряд видов мест «Рядом»: все десять прокручиваются, первыми — топливо своей
/// машины (`VenueChips`); значок вида — в плитке своего тона.
struct VenueKindChips: View {
    let kinds: [Venue.Kind]
    let selected: Venue.Kind?
    let pick: (Venue.Kind) -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: Theme.Space.gap) {
                ForEach(kinds, id: \.self) { kind in
                    ChoiceChip(title: LocalizedStringKey(kind.title), systemImage: kind.symbol,
                               tone: kind.tone, isSelected: selected == kind) { pick(kind) }
                }
            }
            .padding(.horizontal, Theme.Space.edge)
        }
        .scrollClipDisabled()
    }
}

/// Отмена последнего сохранения: «Дом: ул. Нурафшон, 14 · Отменить».
struct PlaceUndo: Identifiable {
    let id = UUID()
    let text: String
    let undo: () -> Void

    /// Тост после сохранения Дома/Работы: вернуть прежнее значение.
    @MainActor
    static func saved(_ slot: PlaceSlot, previous: SavedPlace?, now: SavedPlace,
                      settings: AppSettings) -> PlaceUndo {
        PlaceUndo(text: "\(slot.name): \(PlaceName.shown(now.title))") {
            settings.setPlace(previous, for: slot)
        }
    }

    @MainActor
    static func deleted(_ slot: PlaceSlot, previous: SavedPlace, settings: AppSettings) -> PlaceUndo {
        PlaceUndo(text: slot == .home ? String(localized: "Дом удалён") : String(localized: "Работа удалена")) {
            settings.setPlace(previous, for: slot)
        }
    }
}

extension View {
    /// Тост внизу экрана на `AppConfig.placeUndoSeconds`; «Отменить» — вернуть.
    func placeUndoToast(_ item: Binding<PlaceUndo?>) -> some View {
        overlay(alignment: .bottom) {
            if let undo = item.wrappedValue {
                PlaceUndoToast(undo: undo) { item.wrappedValue = nil }
                    .id(undo.id)
                    .padding(.horizontal, Theme.Space.edge)
                    .padding(.bottom, Theme.Space.inset)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .motionAnimation(Motion.standard, value: item.wrappedValue?.id)
    }
}

private struct PlaceUndoToast: View {
    let undo: PlaceUndo
    let close: () -> Void

    var body: some View {
        HStack(spacing: Theme.Space.inset) {
            Text(undo.text)
                .font(.ui(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(2)
                .frame(maxWidth: .infinity, alignment: .leading)
            PillButton(title: String(localized: "Отменить")) {
                undo.undo()
                close()
            }
        }
        .padding(.leading, Theme.Space.edge)
        .padding(.trailing, Theme.Space.gap)
        .padding(.vertical, Theme.Space.gap)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .task {
            await Task.pause(seconds: AppConfig.placeUndoSeconds)
            // Снятый тост (его сменил новый) не закрывает чужой.
            guard !Task.isCancelled else { return }
            close()
        }
    }
}
