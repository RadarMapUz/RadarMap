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
        // Метрики — те же, что у справочных карточек (MapInfoCard, 11.12):
        // плитка 36, заголовок 15, подпись 12, поля 12/8, сплошная r20.
        // Здесь текст переносится: причина и что работает — две фразы, а не ярлык.
        HStack(spacing: Theme.Space.inset) {
            MapInfoGlyph(symbol: symbol, tint: tint)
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
            .frame(maxWidth: .infinity, alignment: .leading)
            if let onDismiss {
                CloseButton(label: "Закрыть объявление", action: onDismiss)
            }
        }
        .padding(.leading, Theme.Space.inset)
        .padding(.trailing, onDismiss == nil ? Theme.Space.inset : Theme.Space.tight)
        .padding(.vertical, Theme.Space.gap)
        .frame(minHeight: Theme.controlSize + Theme.Space.gap)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
    }
}
