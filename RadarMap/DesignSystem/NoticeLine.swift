//
//  NoticeLine.swift
//  RadarMap
//
//  Строка объявления под верхней карточкой поездки (docs/design_language.md,
//  4.2): значок, фраза и одно действие текстом справа. Одна на экран — что
//  показать, решает очередь MapTopQueue. Панель r20, сплошная: под ней едет
//  карта, стекло пересчитывало бы размытие каждый кадр.
//

import SwiftUI

struct NoticeLine: View {
    struct Action {
        let title: String
        var accessibilityHint: String?
        let perform: () -> Void
    }

    let symbol: String
    /// Цвет значка — по смыслу (2.4): янтарь — ухудшение, иначе нейтральный.
    var tint: Color = Theme.textSecondary
    let title: String
    /// Касание всей строки, кроме действия справа (поиск у «Куда едем?»).
    var onTap: (() -> Void)?
    /// Что делает касание строки — для VoiceOver.
    var tapHint: String?
    var action: Action?

    var body: some View {
        HStack(spacing: Theme.Space.gap) {
            if let onTap {
                Button(action: onTap) { lead }
                    .buttonStyle(PressableStyle(.row))
                    .accessibilityHint(tapHint.map { Text(verbatim: $0) } ?? Text(verbatim: ""))
            } else {
                lead.accessibilityElement(children: .combine)
            }
            if let action {
                Button(action: action.perform) {
                    Text(verbatim: action.title)
                        .font(.dense(15, .semibold))
                        .foregroundStyle(Theme.accent)
                        .fixedSize()
                        .frame(minHeight: Theme.controlSize)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityHint(action.accessibilityHint.map { Text(verbatim: $0) } ?? Text(verbatim: ""))
            }
        }
        .padding(.leading, Theme.Space.edge)
        .padding(.trailing, action == nil ? Theme.Space.edge : Theme.Space.inset)
        .frame(minHeight: Theme.controlSize + Theme.Space.gap)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .transition(.move(edge: .top).combined(with: .opacity))
    }

    private var lead: some View {
        HStack(spacing: Theme.Space.inset) {
            Image(systemName: symbol)
                .font(.dense(19, .semibold))
                .foregroundStyle(tint)
                .accessibilityHidden(true)
            Text(verbatim: title)
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .frame(minHeight: Theme.controlSize)
        .contentShape(Rectangle())
    }
}

// MARK: - Превью: SE (375 pt), день/ночь

private struct NoticeLinePreview: View {
    let scheme: ColorScheme

    var body: some View {
        VStack(spacing: Theme.Space.gap) {
            NoticeLine(symbol: "magnifyingglass", title: "Куда едем?", onTap: {},
                       action: .init(title: "Домой · 25 мин", perform: {}))
            NoticeLine(symbol: "figure.seated.seatbelt", title: "Вы пассажир — оповещения выключены",
                       action: .init(title: "Я за рулём", perform: {}))
            NoticeLine(symbol: "car.2.fill", tint: Theme.warning, title: "Пробка впереди: задержка 6 мин")
        }
        .padding(Theme.Space.edge)
        .frame(width: 375)
        .background(Theme.background)
        .environment(\.colorScheme, scheme)
    }
}

#Preview("SE · день") { NoticeLinePreview(scheme: .light) }
#Preview("SE · ночь") { NoticeLinePreview(scheme: .dark) }
