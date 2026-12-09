//
//  PlaceRows.swift
//  RadarMap
//
//  Общие части поиска и «Моих мест». Одно правило касания на оба экрана:
//  строка (и плитка Дома/Работы) показывает точку, стрелка 44 pt строит
//  маршрут. Строка — `RowContent`, плитки видов мест — `VenueKindChips`.
//

import SwiftUI

extension PlaceSlot {
    /// Цвет глифа: заданное место — по смыслу (`Theme.Icon`), не заданное — тихий.
    func glyphTint(isSet: Bool) -> Color {
        guard isSet else { return Theme.textTertiary }
        switch self {
        case .home: return Theme.Icon.home
        case .work: return Theme.Icon.work
        }
    }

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

    /// Подпись стрелки для VoiceOver.
    var routeLabel: String {
        switch self {
        case .home: return String(localized: "Маршрут домой")
        case .work: return String(localized: "Маршрут на работу")
        }
    }
}

extension AppSettings {
    /// Значок недавней цели по типу места (RecentPlaceLook).
    func recentLook(_ place: SavedPlace) -> RecentPlaceLook {
        RecentPlaceLook.classify(title: place.title, lat: place.lat, lon: place.lon,
                                 home: self.place(for: .home).map { ($0.lat, $0.lon) },
                                 work: self.place(for: .work).map { ($0.lat, $0.lon) })
    }
}

/// Стрелка «Маршрут сюда»: значок 24, мишень 44 — на ходу палец промахивается
/// мимо значка.
struct RouteArrowButton: View {
    var label: String = String(localized: "Маршрут сюда")
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: "arrow.triangle.turn.up.right.circle.fill")
                .font(.rounded(24))
                .foregroundStyle(Theme.accent)
                .tapTarget()
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(Text(label))
    }
}

/// Строка места: тап по телу — показать точку, справа свой контрол (стрелка,
/// «Заехать»). Высота не меньше 44.
struct PlaceRow<Extra: View, Trailing: View>: View {
    let symbol: String
    var tint: Color = Theme.textSecondary
    var tone: IconTone? = nil
    let title: String
    var caption: String? = nil
    let action: () -> Void
    /// Строки подписи другого цвета (газ) — под текстом, на его отступе.
    @ViewBuilder var extra: Extra
    @ViewBuilder var trailing: Trailing

    var body: some View {
        HStack(spacing: 8) {
            Button(action: action) {
                VStack(alignment: .leading, spacing: 2) {
                    RowContent(symbol: symbol, tint: tint, tone: tone, title: title, caption: caption)
                    extra.padding(.leading, RowMetrics.badge + RowMetrics.gap)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .frame(minHeight: Theme.controlSize)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle(.row))
            trailing
        }
        .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] + RowMetrics.badge + RowMetrics.gap }
    }
}

extension PlaceRow where Extra == EmptyView {
    init(symbol: String, tint: Color = Theme.textSecondary, tone: IconTone? = nil, title: String,
         caption: String? = nil, action: @escaping () -> Void, @ViewBuilder trailing: () -> Trailing) {
        self.init(symbol: symbol, tint: tint, tone: tone, title: title, caption: caption, action: action,
                  extra: { EmptyView() }, trailing: trailing)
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

/// Плитка Дома или Работы — одна в поиске и в «Моих местах». Тап — точка на
/// карте (у пустой — назначить), стрелка — маршрут, «…» — меню места.
struct PlaceSlotTile<Menu: View>: View {
    let title: String
    /// Значок места в плитке тона (Дом — синий, Работа — янтарь); у пустого — тихий.
    var symbol: String? = nil
    var tone: IconTone = .system
    /// Подписи: «обычно 39 мин», «по вашим поездкам» или адрес.
    var lines: [String] = []
    /// Пустое место: подпись «задать» цветом действия.
    var isEmpty = false
    var routeLabel: String = String(localized: "Маршрут сюда")
    let onOpen: () -> Void
    /// nil — без стрелки (место не задано или строить не от чего).
    var onRoute: (() -> Void)? = nil
    @ViewBuilder var menu: Menu

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous)
        Button(action: onOpen) {
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 8) {
                    if let symbol {
                        IconBadge(symbol: symbol, tint: isEmpty ? Theme.textTertiary : Theme.textSecondary,
                                  size: RowMetrics.badge, tone: isEmpty ? nil : tone)
                    }
                    Text(title)
                        .font(.rounded(19, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                }
                .frame(minHeight: Theme.controlSize, alignment: .leading)
                .padding(.trailing, Menu.self == EmptyView.self ? 0 : Theme.controlSize - 8)
                if isEmpty {
                    Text("задать")
                        .font(.rounded(15, .semibold))
                        .foregroundStyle(Theme.accent)
                }
                ForEach(lines, id: \.self) { line in
                    Text(line)
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.trailing, onRoute == nil ? 0 : Theme.controlSize - 12)
                }
                Spacer(minLength: 0)
            }
            .padding(.leading, symbol == nil ? 14 : 12)
            .padding(.trailing, 4)
            .padding(.bottom, 12)
            .frame(maxWidth: .infinity, minHeight: 104, alignment: .topLeading)
            .background(Theme.surface, in: shape)
            .contentShape(shape)
        }
        .buttonStyle(PressableStyle(.row))
        .accessibilityElement(children: .combine)
        .overlay(alignment: .topTrailing) {
            if Menu.self != EmptyView.self {
                menu.padding(2)
            }
        }
        .overlay(alignment: .bottomTrailing) {
            if let onRoute {
                RouteArrowButton(label: routeLabel, action: onRoute).padding(2)
            }
        }
    }
}

/// Кнопка «…» плитки места.
struct PlaceMoreLabel: View {
    var body: some View {
        Image(systemName: "ellipsis")
            .font(.rounded(15, .semibold))
            .foregroundStyle(Theme.textSecondary)
            .tapTarget()
            .accessibilityLabel(Text("Ещё"))
    }
}

/// Меню «…» Дома/Работы — одно на поиск и «Мои места»: изменить, «это не
/// мой дом» (только у выученного), удалить (только у заданного).
struct PlaceSlotMenu: View {
    let slot: PlaceSlot
    var isSet: Bool
    var isLearned: Bool
    let onChange: () -> Void
    let onReject: () -> Void
    let onDelete: () -> Void

    var body: some View {
        Menu {
            Button(action: onChange) {
                Label("Изменить", systemImage: "pencil")
            }
            if isLearned {
                Button(action: onReject) {
                    Label(slot == .home ? "Это не мой дом" : "Это не моя работа", systemImage: "hand.raised")
                }
            }
            if isSet {
                Button(role: .destructive, action: onDelete) {
                    Label("Удалить", systemImage: "trash")
                }
            }
        } label: {
            PlaceMoreLabel()
        }
        .menuStyle(.button)
        .buttonStyle(.borderless) // lint:allow строка List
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
            HStack(spacing: 8) {
                ForEach(kinds, id: \.self) { kind in
                    ChoiceChip(title: LocalizedStringKey(kind.title), systemImage: kind.symbol,
                               tone: kind.tone, isSelected: selected == kind) { pick(kind) }
                }
            }
            .padding(.horizontal, 16)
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
                    .padding(.horizontal, 16)
                    .padding(.bottom, 12)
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
        HStack(spacing: 12) {
            Text(undo.text)
                .font(.rounded(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(2)
                .frame(maxWidth: .infinity, alignment: .leading)
            PillButton(title: String(localized: "Отменить")) {
                undo.undo()
                close()
            }
        }
        .padding(.leading, 16)
        .padding(.trailing, 8)
        .padding(.vertical, 8)
        .liftedBackground(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
        .task {
            await Task.pause(seconds: AppConfig.placeUndoSeconds)
            // Снятый тост (его сменил новый) не закрывает чужой.
            guard !Task.isCancelled else { return }
            close()
        }
    }
}
