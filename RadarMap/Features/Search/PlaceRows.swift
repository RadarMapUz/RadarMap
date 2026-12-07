//
//  PlaceRows.swift
//  RadarMap
//
//  Одна строка поиска и «Моих мест» (план 08.12, этап 179): плашка 30, заголовок
//  15, подпись 12 — это `RowContent`; справа стрелка маршрута или «+».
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
}

/// Стрелка «Маршрут сюда» справа в строке.
struct RouteArrowGlyph: View {
    var body: some View {
        Image(systemName: "arrow.triangle.turn.up.right.circle.fill")
            .font(.rounded(24))
            .foregroundStyle(Theme.accent)
            .tapTarget()
    }
}

/// Строка места: тап по телу — действие, справа свой контрол (стрелка, «+», меню).
struct PlaceRow<Extra: View, Trailing: View>: View {
    let symbol: String
    var tint: Color = Theme.textSecondary
    let title: String
    var caption: String? = nil
    let action: () -> Void
    /// Строки подписи другого цвета (путь, газ) — под текстом, на его отступе.
    @ViewBuilder var extra: Extra
    @ViewBuilder var trailing: Trailing

    var body: some View {
        HStack(spacing: 8) {
            Button(action: action) {
                VStack(alignment: .leading, spacing: 2) {
                    RowContent(symbol: symbol, tint: tint, title: title, caption: caption)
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
    init(symbol: String, tint: Color = Theme.textSecondary, title: String, caption: String? = nil,
         action: @escaping () -> Void, @ViewBuilder trailing: () -> Trailing) {
        self.init(symbol: symbol, tint: tint, title: title, caption: caption, action: action,
                  extra: { EmptyView() }, trailing: trailing)
    }
}
