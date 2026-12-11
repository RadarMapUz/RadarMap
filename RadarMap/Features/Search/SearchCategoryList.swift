//
//  SearchCategoryList.swift
//  RadarMap
//
//  Ответ плитки вида места — свой экран «Метан рядом» (A2): прежде список
//  вставал под четыре ряда плиток, ниже сгиба, и тап «ничего не делал».
//  Правило касания то же, что у поиска (PlaceActions): с маршрутом касание —
//  заезд по пути, без маршрута — маршрут сюда; «Показать на карте» и «Новая
//  цель» — долгим нажатием. Метан — сначала где газ есть.
//

import CoreLocation
import SwiftUI

struct SearchCategoryList: View {
    @Environment(AppEnvironment.self) private var env
    let model: SearchModel
    let kind: Venue.Kind
    /// Касание строки и её меню — те же, что у поиска.
    let actions: PlaceActions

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
        let way: String? = actions.addStop == nil ? nil
            : ahead.map { String(format: String(localized: "через %@ по пути"), Formatting.distance($0)) }
                ?? String(localized: "не по пути")
        let caption = [station.flatMap { CngRules.caption($0) },
                       ahead == nil ? model.caption(id: venue.id, kind: venue.kind, point: venue.point) : nil,
                       way]
            .compactMap { $0 }
            .joined(separator: " · ")
        return PlaceRow(symbol: venue.kind.symbol, tone: venue.kind.tone, title: venue.title,
                        caption: caption.isEmpty ? nil : caption, hint: actions.hint,
                        action: { actions.primary(venue.point, venue.title) }) {
            actions.menu(venue.point, venue.title)
        }
    }
}
