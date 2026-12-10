//
//  StatusBanner.swift
//  RadarMap
//
//  Одна форма баннера «почему не в полную силу» над картой (5.10): нет сети,
//  перегрев, лимиты, объявление сервера, доступ к геопозиции и уведомлениям.
//  Их было два вида — у баннера состояния крестик, свой кегль и обводка
//  цветом, у баннера доступа другой кегль, тень и серая обводка, — и рядом
//  они читались как два разных приложения.
//

import SwiftUI

struct StatusBanner: View {
    struct Action {
        let title: String
        var isBusy = false
        let perform: () -> Void
    }

    let symbol: String
    let tint: Color
    let title: String
    var detail: String?
    var action: Action?
    /// Крестик — только у того, что можно отложить; доступ к геопозиции
    /// закрыть нельзя: без него приложение не делает главного.
    var onDismiss: (() -> Void)?

    var body: some View {
        HStack(alignment: .top, spacing: Theme.Space.inset) {
            Image(systemName: symbol)
                .foregroundStyle(tint)
                .font(.dense(19, .semibold))
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(title)
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                if let detail, !detail.isEmpty {
                    Text(detail)
                        .font(.dense(12))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if let action {
                    // Кнопка, а не подпись: промах за рулём — второй взгляд.
                    PillButton(title: action.isBusy ? String(localized: "Загружаю…") : action.title,
                               isBusy: action.isBusy, action: action.perform)
                    .typeDensity(.dense)
                    .padding(.top, Theme.Space.tight)
                }
            }
            Spacer(minLength: 0)
            if let onDismiss {
                CloseButton(label: "Закрыть объявление", action: onDismiss)
            }
        }
        .padding(.horizontal, Theme.Space.edge)
        .padding(.vertical, Theme.Space.inset)
        .background(Theme.surface,
                          in: RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
            .stroke(tint.opacity(0.35), lineWidth: 1))
    }
}
