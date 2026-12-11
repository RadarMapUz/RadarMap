//
//  FieldLabel.swift
//  RadarMap
//
//  Подпись поля формы над ним: 15 regular вторичным цветом. Это не заголовок
//  группы (`GroupTitle`, 19 semibold) — без `.isHeader`, VoiceOver читает её
//  вместе с полем.
//

import SwiftUI

struct FieldLabel: View {
    let title: String

    var body: some View {
        Text(title)
            .font(.ui(TypeRole.body))
            .foregroundStyle(Theme.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}
