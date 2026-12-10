//
//  SearchCategoryList.swift
//  RadarMap
//
//  Ответ плитки вида места — свой экран «Метан рядом» (A2): прежде список
//  вставал под четыре ряда плиток, ниже сгиба, и тап «ничего не делал».
//  Одно действие на весь список: с маршрутом — «Заехать» у всех, без
//  маршрута — стрелка у всех. Метан — сначала где газ есть.
//

import CoreLocation
import SwiftUI

struct SearchCategoryList: View {
    @Environment(AppEnvironment.self) private var env
    let model: SearchModel
    let kind: Venue.Kind
    /// Показать точку на карте и закрыть поиск.
    let onShow: (CLLocationCoordinate2D, String) -> Void
    /// Маршрут сюда; nil — строить не от чего.
    var onRoute: ((CLLocationCoordinate2D, String) -> Void)?
    /// Заезд по пути; не nil — маршрут идёт, у строк «Заехать».
    var onAddStop: ((CLLocationCoordinate2D, String) -> Void)?

    var body: some View {
        List {
            if model.categoryLoading && model.categoryResults.isEmpty {
                ProgressView()
                    .frame(maxWidth: .infinity, minHeight: Theme.controlSize)
                    .listRowBackground(Color.clear)
            } else if model.categoryResults.isEmpty {
                Section {
                    EmptyState(symbol: kind.symbol, tone: kind.tone,
                               title: String(format: String(localized: "%@ рядом не нашлось"), kind.title),
                               message: model.canSearchFurther ? nil
                                   : String(localized: "Без сети ищем только в своей карте"),
                               actionTitle: model.canSearchFurther ? "Искать дальше" : nil,
                               action: model.canSearchFurther ? { model.searchFurther() } : nil,
                               card: false)
                }
                .listRowBackground(Color.clear)
            } else {
                Section {
                    ForEach(results.prefix(AppConfig.searchCategoryLimit)) { venue in
                        row(venue)
                    }
                    // Только пока строк меньше лимита: иначе ответ Apple встал
                    // бы за отрезанным хвостом.
                    if model.canSearchFurther, model.categoryResults.count < AppConfig.searchCategoryLimit {
                        PlaceActionRow(symbol: "magnifyingglass", title: String(localized: "Искать дальше")) {
                            model.searchFurther()
                        }
                    }
                } header: {
                    if !model.online {
                        FormHeader("Без сети — из своей карты")
                    }
                }
                .listRowBackground(Theme.surface)
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .navigationTitle(Text(String(format: String(localized: "%@ рядом"), kind.title)))
        .navigationBarTitleDisplayMode(.inline)
    }

    /// «Метан» — сначала где газ есть, «Газа нет» в конце.
    private var results: [Venue] {
        kind == .cng && env.cng.isActive
            ? CngRules.ranked(model.categoryResults, stations: env.cng.stations)
            : model.categoryResults
    }

    private func row(_ venue: Venue) -> some View {
        let station = venue.kind == .cng && env.cng.isActive ? env.cng.station(for: venue.point) : nil
        let ahead = model.categoryAhead[venue.id]
        let way: String? = onAddStop == nil ? nil
            : ahead.map { String(format: String(localized: "через %@ по пути"), Formatting.distance($0)) }
                ?? String(localized: "не по пути")
        let caption = [station.flatMap { CngRules.caption($0) },
                       ahead == nil ? model.caption(id: venue.id, kind: venue.kind, point: venue.point) : nil,
                       way]
            .compactMap { $0 }
            .joined(separator: " · ")
        return PlaceRow(symbol: venue.kind.symbol, tone: venue.kind.tone, title: venue.title,
                        caption: caption.isEmpty ? nil : caption) {
            onShow(venue.point, venue.title)
        } trailing: {
            if let onAddStop {
                // Касание — заезд, цель остаётся; долгое нажатие — «Новая цель
                // вместо текущей», как у стрелки в результатах поиска.
                Menu {
                    if let onRoute {
                        Button {
                            onRoute(venue.point, venue.title)
                        } label: {
                            Label("Новая цель вместо текущей", systemImage: "arrow.triangle.turn.up.right.circle")
                        }
                    }
                } label: {
                    Text("Заехать")
                        .font(.ui(15, .semibold))
                        .foregroundStyle(Theme.accent)
                        .lineLimit(1)
                        .padding(.horizontal, 14)
                        .frame(minHeight: Theme.controlSize)
                        .background(Theme.quietFill, in: Capsule())  // lint:allow чип выбора
                        .contentShape(Capsule())  // lint:allow чип выбора
                } primaryAction: {
                    onAddStop(venue.point, venue.title)
                }
                .menuStyle(.button)
                .buttonStyle(.borderless) // lint:allow строка List
                .accessibilityLabel(Text("Заехать по пути"))
                .accessibilityHint(Text("Долгое нажатие — новая цель вместо текущей"))
            } else if let onRoute {
                RouteArrowButton { onRoute(venue.point, venue.title) }
            }
        }
    }
}
