//
//  MapShortSheet.swift
//  RadarMap
//
//  Короткий лист над картой (33H3, 28.10, выбор владельца): та же шапка,
//  что у остальных листов с карты (`SheetHeader`: заголовок 24 слева,
//  крестик справа), фон `Theme.background`, но высотой ровно по
//  содержимому, а не medium/large: справка на три строки не должна
//  открываться на полэкрана.
//
//  До этого листы пробок жили своим обликом: заголовок 20 pt слева, белая
//  поверхность, без «Готово», высота — числом на глаз (320 при содержимом
//  на 240 — внизу пустота).
//

import SwiftUI

struct MapShortSheet<Content: View>: View {
    let title: LocalizedStringKey
    @ViewBuilder var content: Content

    @Environment(\.dismiss) private var dismiss
    /// Высота содержимого вместе с шапкой — мерится, лист подстраивается (uz длиннее ru).
    @State private var contentHeight: CGFloat = 0

    /// Ручка листа над шапкой, точки.
    private static var chromeHeight: CGFloat { 16 }
    /// Пока содержимое не измерено — не выше половины SE.
    private static var fallbackHeight: CGFloat { 280 }

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            // Та же шапка, что у остальных листов с карты: заголовок 24 слева,
            // крестик справа — короткая справка закрывается одним касанием.
            SheetHeader(title: Text(title), close: .cross, onClose: { dismiss() })
                .padding(.trailing, -Theme.Space.gap)
            content
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, Theme.Space.edge)
        .padding(.top, Theme.Space.edge)
        .padding(.bottom, Theme.Space.section)
        .fixedSize(horizontal: false, vertical: true)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { contentHeight = $0 }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(Theme.background)
        .presentationDetents([.height(contentHeight > 0 ? contentHeight + Self.chromeHeight
                                                        : Self.fallbackHeight)])
        .presentationDragIndicator(.visible)
    }
}
