//
//  ListRows.swift
//  RadarMap
//
//  Одна строка на всё приложение (план 08.12, п. 1.5): значок в плитке тона (IconTone) ·
//  заголовок · подпись · значение · шеврон. Бывшая строка «Итогов», вынесена
//  в систему; `ItogiRows.swift` держит только псевдонимы.
//
//  Заголовок группы, заголовок внутри карточки и пустое состояние — здесь же:
//  это те же поля, кегль и цвета, что у строки.
//

import SwiftUI

/// Размеры строки: поля, плашка, зазор и отступ разделителя считаются отсюда.
enum RowMetrics {
    static let horizontal: CGFloat = 16
    static let vertical: CGFloat = 12
    static let badge: CGFloat = 30
    static let gap: CGFloat = 12
    /// Разделитель начинается там же, где текст: после поля, плашки и зазора.
    static let dividerLeading: CGFloat = horizontal + badge + gap

    static func dividerLeading(hasSymbol: Bool) -> CGFloat {
        hasSymbol ? dividerLeading : horizontal
    }
}

/// Что стоит справа: факт (жирное число) или выбор (тихое значение).
enum RowValueKind {
    case fact
    case choice
}

/// Тело строки без внешних полей: его же берут строки `Form` и `List`.
struct RowContent: View {
    var symbol: String? = nil
    var tint: Color = Theme.textSecondary
    /// Тон плитки (IconTone) — только явно; без него плитка нейтральная.
    var tone: IconTone? = nil
    /// Свежая отметка водителей — значок типа янтарный (IconBadge.cameraActive).
    var cameraActive = false
    let title: String
    var titleWeight: Font.Weight = .semibold
    var caption: String? = nil
    var value: String? = nil
    var valueKind: RowValueKind = .fact
    var valueTint: Color? = nil
    var chevron: Bool = false
    /// Раскрывашка: шеврон вниз, повёрнут, когда открыто; nil — переход.
    var expanded: Bool? = nil

    /// Значение длиннее и без цифр — фраза: ей разрешено уйти под заголовок;
    /// число («2,2 млн сум») остаётся справа и сжимается, как раньше.
    private static let wordyValueLength = 8

    var body: some View {
        HStack(spacing: RowMetrics.gap) {
            if let symbol {
                IconBadge(symbol: symbol, tint: tint, size: RowMetrics.badge, tone: tone, cameraActive: cameraActive)
                    .tapMotion(symbol)
            }
            if valueKind == .choice, let value {
                // Выбор не сжимает заголовок в столбик по букве: не влез рядом
                // с заголовком — уходит под него (снимок 08.12: «Д/о/м и
                // р/а/б/о/т/а»). Меряется только заголовок со значением —
                // длинная подпись ниже не гонит значение вниз.
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: RowMetrics.gap) {
                            titleText
                            Spacer(minLength: Theme.Space.gap)
                            valueText(value).fixedSize()
                        }
                        VStack(alignment: .leading, spacing: Theme.Space.tight) {
                            titleText
                            valueText(value)
                                .lineLimit(2)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    captionText
                }
            } else if let value, value.count > Self.wordyValueLength,
                      !value.contains(where: \.isNumber) {
                // Значение-фраза («обо всех заранее») не рвёт заголовок посреди
                // слова: не влезло рядом — уходит под заголовок (снимок 390 pt).
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: RowMetrics.gap) {
                            titleText.lineLimit(1).fixedSize(horizontal: true, vertical: false)
                            Spacer(minLength: Theme.Space.gap)
                            valueText(value).lineLimit(1).fixedSize()
                        }
                        VStack(alignment: .leading, spacing: Theme.Space.tight) {
                            titleText
                            valueText(value)
                                .lineLimit(2)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    captionText
                }
            } else {
                texts
                Spacer(minLength: Theme.Space.gap)
                if let value {
                    // Факт — число целиком: ему ширина в первую очередь.
                    valueText(value)
                        .lineLimit(1)
                        .minimumScaleFactor(0.75)
                        .layoutPriority(1)
                }
            }
            if chevron {
                Image(systemName: expanded == nil ? "chevron.right" : "chevron.down")
                    .font(.ui(12, .semibold))
                    .foregroundStyle(Theme.textTertiary)
                    .rotationEffect(.degrees(expanded == true ? 180 : 0))
                    .accessibilityHidden(true)
            }
        }
    }

    private var texts: some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            titleText
            captionText
        }
    }

    private var titleText: some View {
        Text(title)
            .font(.ui(TypeRole.body, titleWeight))
            .foregroundStyle(Theme.textPrimary)
            .fixedSize(horizontal: false, vertical: true)
    }

    @ViewBuilder
    private var captionText: some View {
        if let caption, !caption.isEmpty {
            Text(caption)
                .font(.ui(12))
                .foregroundStyle(Theme.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func valueText(_ value: String) -> some View {
        Text(value)
            .font(valueKind == .fact
                  ? .ui(15, .bold).monospacedDigit()
                  : .ui(15))
            .foregroundStyle(valueTint ?? (valueKind == .fact ? Theme.textPrimary : Theme.textSecondary))
    }
}

/// Строка раздела: модель, а не вью — группа сама расставляет разделители,
/// и пропущенная по условию строка не оставляет двойной линии.
struct ListRowItem: Identifiable {
    let id: String
    let symbol: String
    var tint: Color = Theme.textSecondary
    var tone: IconTone? = nil
    let title: String
    var caption: String? = nil
    var value: String? = nil
    var valueTint: Color = Theme.textPrimary
    /// nil — строка только сообщает (без шеврона и касания).
    var action: (() -> Void)? = nil
    var accessibilityHint: String? = nil
    /// Раскрывашка вместо перехода: открыта ли.
    var expanded: Bool? = nil
}

/// Группа строк одной карточкой с волосяными разделителями.
struct RowGroup: View {
    let items: [ListRowItem]

    var body: some View {
        VStack(spacing: 0) {
            ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                if index > 0 {
                    Divider().overlay(Theme.stroke)
                        .padding(.leading, RowMetrics.dividerLeading)
                }
                ListRow(item: item)
            }
        }
        .statCard(padding: 0)
    }
}

struct ListRow: View {
    let item: ListRowItem

    var body: some View {
        if let action = item.action {
            Button {
                action()
            } label: {
                content(chevron: true)
            }
            .buttonStyle(PressableStyle(.row))
            .accessibilityElement(children: .combine)
            .accessibilityHint(Text(item.accessibilityHint ?? ""))
        } else {
            content(chevron: false)
                .accessibilityElement(children: .combine)
        }
    }

    private func content(chevron: Bool) -> some View {
        RowContent(symbol: item.symbol, tint: item.tint, tone: item.tone, title: item.title,
                   caption: item.caption, value: item.value,
                   valueTint: item.valueTint, chevron: chevron, expanded: item.expanded)
            .padding(.horizontal, RowMetrics.horizontal)
            .padding(.vertical, RowMetrics.vertical)
            .frame(minHeight: Theme.controlSize)
            .contentShape(Rectangle())
    }
}

/// Заголовок группы на листе — 19 semibold (docs/design_language.md, 2.3):
/// один вид у всех групп; над ним 24 до предыдущей карточки, под ним 8.
struct GroupTitle: View {
    let title: String

    var body: some View {
        Text(title)
            .font(.ui(TypeRole.heading, .semibold))
            .foregroundStyle(Theme.textPrimary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.top, Theme.Space.gap)
            .accessibilityAddTraits(.isHeader)
    }
}

/// Заголовок внутри карточки: плашка 30, заголовок, подпись, справа аксессуар.
struct CardHeader<Accessory: View>: View {
    var symbol: String? = nil
    var tint: Color = Theme.textSecondary
    var tone: IconTone? = nil
    let title: String
    var caption: String? = nil
    @ViewBuilder var accessory: Accessory

    var body: some View {
        HStack(spacing: RowMetrics.gap) {
            if let symbol {
                IconBadge(symbol: symbol, tint: tint, size: RowMetrics.badge, tone: tone)
            }
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(title)
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                if let caption, !caption.isEmpty {
                    Text(caption)
                        .font(.ui(12))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: Theme.Space.gap)
            accessory
        }
    }
}

extension CardHeader where Accessory == EmptyView {
    init(symbol: String? = nil, tint: Color = Theme.textSecondary, tone: IconTone? = nil, title: String,
         caption: String? = nil) {
        self.init(symbol: symbol, tint: tint, tone: tone, title: title, caption: caption) { EmptyView() }
    }
}

/// Пустое состояние: плашка 44, заголовок, не больше двух строк текста, кнопка.
/// `card: false` — без карточки, для `List` (там же `.listRowBackground(.clear)`).
struct EmptyState: View {
    let symbol: String
    var tint: Color = Theme.textSecondary
    var tone: IconTone? = nil
    let title: String
    var message: String? = nil
    var actionTitle: LocalizedStringKey? = nil
    var action: (() -> Void)? = nil
    var card: Bool = true

    var body: some View {
        let stack = VStack(spacing: Theme.Space.inset) {
            IconBadge(symbol: symbol, tint: tint, size: 44, tone: tone)
            Text(title)
                .font(.ui(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .multilineTextAlignment(.center)
            if let message, !message.isEmpty {
                Text(message)
                    .font(.ui(15))
                    .foregroundStyle(Theme.textSecondary)
                    .multilineTextAlignment(.center)
            }
            if let actionTitle, let action {
                SecondaryButton(title: actionTitle, action: action)
            }
        }
        .frame(maxWidth: .infinity)
        if card {
            stack.statCard(padding: 24)
        } else {
            stack
        }
    }
}
