//
//  ActionRows.swift
//  RadarMap
//
//  Строки с действиями под заголовком — «Пришёл / Не пришёл», «Оплатить»:
//  та же карточка, поля и разделители, что у `RowGroup`, но строка — своя
//  вью, потому что под `RowContent` стоят кнопки и пометки.
//
//  Поля — внутри строки, а не вокруг неё: голова-кнопка (`rowHead`)
//  подсвечивается до краёв карточки, как `ListRow`. Строки ленивые — список
//  проездов за месяц бывает в десятки строк.
//

import SwiftUI

/// Группа строк одной карточкой: каждая строка — своя вью со своими полями
/// (`rowHead` + `RowFooter`).
struct ActionRowGroup<Data: RandomAccessCollection, Row: View>: View where Data.Element: Identifiable {
    let data: Data
    @ViewBuilder let row: (Data.Element) -> Row

    var body: some View {
        LazyVStack(spacing: 0) {
            ForEach(Array(data.enumerated()), id: \.element.id) { index, element in
                if index > 0 { RowDivider() }
                row(element)
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
        .statCard(padding: 0, radius: Theme.cornerMedium)
    }
}

/// Разделитель строк: с отступа текста, как в `RowGroup`.
struct RowDivider: View {
    var hasSymbol = true

    var body: some View {
        Divider().overlay(Theme.stroke)
            .padding(.leading, RowMetrics.dividerLeading(hasSymbol: hasSymbol))
    }
}

/// Действия и пометки под головой строки — с отступа текста (после плашки
/// значка), с нижним полем строки.
struct RowFooter<Content: View>: View {
    var indented = true
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 8) { content }
            .padding(.leading, RowMetrics.horizontal + (indented ? RowMetrics.badge + RowMetrics.gap : 0))
            .padding(.trailing, RowMetrics.horizontal)
            .padding(.bottom, RowMetrics.vertical)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

extension View {
    /// Поля строки 16×12 и высота от 44 — как у `ListRow`.
    func rowPadding() -> some View {
        padding(.horizontal, RowMetrics.horizontal)
            .padding(.vertical, RowMetrics.vertical)
            .frame(maxWidth: .infinity, minHeight: Theme.controlSize, alignment: .leading)
            .contentShape(Rectangle())
    }

    /// Голова строки, под которой идёт `RowFooter`: те же поля, но снизу
    /// короче — нижнее поле строки даёт подвал.
    func rowHead() -> some View {
        padding(.horizontal, RowMetrics.horizontal)
            .padding(.top, RowMetrics.vertical)
            .padding(.bottom, 8)
            .frame(maxWidth: .infinity, minHeight: Theme.controlSize, alignment: .leading)
            .contentShape(Rectangle())
    }
}
