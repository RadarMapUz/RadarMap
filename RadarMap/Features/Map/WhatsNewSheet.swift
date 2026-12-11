//
//  WhatsNewSheet.swift
//  RadarMap
//
//  Экран «Что нового» — см. WhatsNew. Три строки и одна кнопка: его
//  закрывают за секунду, и больше он не появится.
//

import SwiftUI

struct WhatsNewSheet: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        // Прокрутка, а не голый столбец: на SE с крупным шрифтом три пункта
        // выпуска 2 по-узбекски заняли экран почти до кнопки (снимок 14.6),
        // и любой следующий выпуск подлиннее уже обрезался бы. Кнопка — под
        // прокруткой, всегда на виду.
        SheetPage(title: Text("Что нового"), close: .cross) {
            ForEach(WhatsNew.items) { item in
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    RowContent(symbol: item.symbol, title: item.title)
                    // Абзац — от левого края: отступ под значок съедал ширину на SE.
                    Text(item.text)
                        .font(.ui(15))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .accessibilityElement(children: .combine)
            }
        }
        .safeAreaInset(edge: .bottom) {
            PrimaryButton(title: "Понятно", systemImage: "checkmark") { dismiss() }
                .padding(.horizontal, Theme.Space.edge)
                .padding(.top, Theme.Space.inset)
                .padding(.bottom, Theme.Space.section)
                .background(Theme.background)
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }
}
