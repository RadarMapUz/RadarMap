//
//  FormParts.swift
//  RadarMap
//
//  Заголовок, сноска и пояснение секции системного `Form` (план 08.12, п. 1.6):
//  тот же кегль и цвета, что у `GroupTitle` на листах, обычным регистром.
//

import SwiftUI

/// Заголовок секции `Form`: 12 semibold, обычный регистр.
struct FormHeader: View {
    private let text: Text

    init(_ title: LocalizedStringKey) { text = Text(title) }
    init(verbatim title: String) { text = Text(verbatim: title) }

    var body: some View {
        text
            .font(.rounded(12, .semibold))
            .foregroundStyle(Theme.textSecondary)
            .textCase(nil)
            .accessibilityAddTraits(.isHeader)
    }
}

/// Сноска под секцией `Form`: 12 `textTertiary`, одно предложение.
struct FormFooter: View {
    private let text: Text

    init(_ note: LocalizedStringKey) { text = Text(note) }
    init(verbatim note: String) { text = Text(verbatim: note) }

    var body: some View {
        text
            .font(.rounded(12))
            .foregroundStyle(Theme.textTertiary)
            .textCase(nil)
            .fixedSize(horizontal: false, vertical: true)
    }
}

/// Пояснение внутри секции `Form`: 12 `textSecondary`, со значком или без.
struct FormNote: View {
    private let text: Text
    var symbol: String? = nil
    var tint: Color = Theme.textSecondary

    init(_ note: LocalizedStringKey, symbol: String? = nil, tint: Color = Theme.textSecondary) {
        text = Text(note)
        self.symbol = symbol
        self.tint = tint
    }

    init(verbatim note: String, symbol: String? = nil, tint: Color = Theme.textSecondary) {
        text = Text(verbatim: note)
        self.symbol = symbol
        self.tint = tint
    }

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            if let symbol {
                Image(systemName: symbol)
                    .font(.rounded(12, .semibold))
                    .foregroundStyle(tint)
                    .accessibilityHidden(true)
            }
            text
                .font(.rounded(12))
                .foregroundStyle(symbol == nil ? tint : Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}
