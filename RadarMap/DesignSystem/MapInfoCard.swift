//
//  MapInfoCard.swift
//  RadarMap
//
//  Одна вёрстка справочных карточек над картой (11.12): погода, «Карта без
//  интернета», «Новые камеры на ваших дорогах». До 11.12 у каждой были свои
//  значок, кегль подписи, поля и место кнопки: погода тянула «Понятно» словом
//  и ломала подпись на две строки, офлайн-карточка уводила «Скачать» на
//  отдельную строку с пустым полем слева.
//
//  Строка одна: плитка 36, заголовок (до двух строк) и подпись (одна строка),
//  тихая кнопка действия, крестик 44. Сплошная `mapSurface` r20 — под ней
//  карта, стекло пересчитывало бы размытие каждый кадр. Какая карточка на
//  экране — решает MapCardQueue.
//

import SwiftUI

struct MapInfoCard<Leading: View, Texts: View>: View {
    struct Action {
        let title: String
        var spoken: String? = nil
        let perform: () -> Void
    }

    var action: Action?
    /// Крестик: «Понятно», «Не сейчас»; nil — закрывать нечего.
    var closeLabel: LocalizedStringKey = "Закрыть"
    var onClose: (() -> Void)?
    @ViewBuilder let leading: Leading
    @ViewBuilder let texts: Texts

    var body: some View {
        HStack(spacing: Theme.Space.inset) {
            leading
            texts
                .frame(maxWidth: .infinity, alignment: .leading)
            if action != nil || onClose != nil {
                HStack(spacing: Theme.Space.tight) {
                    if let action { actionButton(action) }
                    if let onClose { CloseButton(label: closeLabel, action: onClose) }
                }
            }
        }
        .padding(.leading, Theme.Space.inset)
        .padding(.trailing, onClose == nil ? Theme.Space.inset : Theme.Space.tight)
        .padding(.vertical, Theme.Space.gap)
        .frame(minHeight: Theme.controlSize + Theme.Space.gap)
        .mapSurface(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
        .accessibilityElement(children: .contain)
    }

    /// Тихая кнопка (как `PillButton`), поля уже: место в строке отдано тексту.
    /// Жёлтая на экране одна — у дока.
    private func actionButton(_ action: Action) -> some View {
        Button(action: action.perform) {
            Text(verbatim: action.title)
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.accent)
                .lineLimit(1)
                .fixedSize()
                .padding(.horizontal, Theme.Space.inset)
                .frame(minHeight: Theme.controlSize)
                .background(Theme.quietFill,
                            in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(Text(verbatim: action.spoken ?? action.title))
    }
}

/// Заголовок и подпись справочной карточки. Подпись — одна строка: из
/// вариантов (от полного к короткому) встаёт первый, что помещается целиком;
/// не поместился ни один — последний с многоточием.
struct MapInfoText: View {
    let title: String
    /// Заголовку можно две строки (узбекские длиннее), подписи — нет.
    var titleLines = 1
    var details: [String] = []

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(verbatim: title)
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(titleLines)
                .minimumScaleFactor(0.9)
                .fixedSize(horizontal: false, vertical: true)
            let variants = details.filter { !$0.isEmpty }
            if !variants.isEmpty {
                ViewThatFits(in: .horizontal) {
                    ForEach(variants, id: \.self) { variant in
                        detail(variant)
                    }
                }
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: ([title] + details.prefix(1)).joined(separator: ", ")))
    }

    private func detail(_ text: String) -> some View {
        Text(verbatim: text)
            .font(.dense(12))
            .foregroundStyle(Theme.textSecondary)
            .lineLimit(1)
    }
}

/// Значок справки на плитке тона: цвет — по смыслу, плитка — тот же тон на
/// поверхности. Квадрат, а не круг: круг со значком на этой карте — камера.
struct MapInfoGlyph: View {
    let symbol: String
    var tint: Color = Theme.textSecondary

    /// Сторона плитки — одна у всех справочных карточек и плашек.
    static let side: CGFloat = 36

    var body: some View {
        WeatherGlyph(symbol: symbol, tint: tint, size: Self.side)
    }
}

// MARK: - Превью: SE (375 pt), день/ночь

private struct MapInfoCardPreview: View {
    let scheme: ColorScheme

    var body: some View {
        VStack(spacing: Theme.Space.gap) {
            MapInfoCard(closeLabel: "Понятно", onClose: {}) {
                MapInfoGlyph(symbol: WeatherToday.symbol(.rainHeavy), tint: Theme.warning)
            } texts: {
                MapInfoText(title: "Ливень · 2°",
                            details: ["Узгидромет · до 14:00 · на дорогах вода", "до 14:00 · на дорогах вода"])
            }
            MapInfoCard(action: .init(title: "Yuklab olish", perform: {}), closeLabel: "Не сейчас", onClose: {}) {
                MapInfoGlyph(symbol: "arrow.down.circle.fill")
            } texts: {
                MapInfoText(title: "Internetsiz xarita", titleLines: 2, details: ["Toshkent · 20,2 MB"])
            }
            MapInfoCard(action: .init(title: "Koʻrsatish", perform: {}), closeLabel: "Не сейчас", onClose: {}) {
                MapInfoGlyph(symbol: "camera.fill", tint: Theme.Icon.camera)
            } texts: {
                MapInfoText(title: "Yangi kameralar: 2", titleLines: 2, details: ["yoʻllaringizda"])
            }
        }
        .padding(Theme.Space.edge)
        .frame(width: 375)
        .background(Theme.background)
        .environment(\.colorScheme, scheme)
    }
}

#Preview("SE · день") { MapInfoCardPreview(scheme: .light) }
#Preview("SE · ночь") { MapInfoCardPreview(scheme: .dark) }
