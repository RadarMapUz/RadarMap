//
//  SheetSearchField.swift
//  RadarMap
//
//  Поле поиска под шапкой листа (`SheetHeader`): поиск мест и поиск в
//  Настройках. Системное `.searchable` живёт в строке навигации, которой у
//  листа с `SheetHeader` нет, и открывается вторым касанием.
//

import SwiftUI

struct SheetSearchField: View {
    @Binding var text: String
    let prompt: Text
    var focus: FocusState<Bool>.Binding

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
        HStack(spacing: Theme.Space.gap) {
            Image(systemName: "magnifyingglass")
                .font(.ui(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
                .accessibilityHidden(true)
            TextField(text: $text, prompt: prompt.foregroundStyle(Theme.textSecondary)) { prompt }
                .font(.ui(TypeRole.heading, .semibold))
                .foregroundStyle(Theme.textPrimary)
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
                        .foregroundStyle(Theme.textTertiary)
                        .tapTarget()
                }
                .buttonStyle(PressableStyle(.cancel))
                .accessibilityLabel(Text("Очистить"))
            }
        }
        .padding(.leading, Theme.Space.inset)
        .padding(.trailing, text.isEmpty ? Theme.Space.inset : 0)
        .frame(minHeight: Theme.controlSize)
        .background { shape.fill(Theme.surface).overlay(shape.strokeBorder(Theme.edgePanel, lineWidth: 1)) }
        .contentShape(shape)
        .onTapGesture { focus.wrappedValue = true }
    }
}
