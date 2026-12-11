//
//  SheetSearchField.swift
//  RadarMap
//
//  Поле поиска под шапкой листа (`BandHeader`): поиск мест и поиск в
//  Настройках. Системное `.searchable` живёт в строке навигации, которой у
//  листа с `BandHeader` нет, и открывается вторым касанием.
//

import SwiftUI

struct SheetSearchField: View {
    @Binding var text: String
    let prompt: Text
    var focus: FocusState<Bool>.Binding
    /// Поле на цветной шапке (`BandHero`): прозрачная подложка и белый текст.
    var onBand = false

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
        HStack(spacing: Theme.Space.gap) {
            Image(systemName: "magnifyingglass")
                .font(.ui(15, .semibold))
                .foregroundStyle(secondary)
                .accessibilityHidden(true)
            TextField(text: $text, prompt: prompt.foregroundStyle(secondary)) { prompt }
                .font(.ui(TypeRole.heading, .semibold))
                .foregroundStyle(onBand ? Theme.onAccentFill : Theme.textPrimary)
                .tint(onBand ? Theme.onAccentFill : Theme.accent)
                .focused(focus)
                .submitLabel(.search)
                .autocorrectionDisabled()
            if !text.isEmpty {
                Button {
                    text = ""
                    focus.wrappedValue = true
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.ui(15))
                        .foregroundStyle(onBand ? Theme.onAccentFill : Theme.textTertiary)
                        .tapTarget()
                }
                .buttonStyle(PressableStyle(.cancel))
                .accessibilityLabel(Text("Очистить"))
            }
        }
        .padding(.leading, Theme.Space.inset)
        .padding(.trailing, text.isEmpty ? Theme.Space.inset : 0)
        .frame(minHeight: Theme.controlSize)
        .background {
            if onBand {
                shape.fill(Theme.Band.control)
            } else {
                shape.fill(Theme.surface).overlay(shape.strokeBorder(Theme.edgePanel, lineWidth: 1))
            }
        }
        .contentShape(shape)
        .onTapGesture { focus.wrappedValue = true }
    }

    private var secondary: Color { onBand ? Theme.onAccentFill.opacity(0.7) : Theme.textSecondary }
}
