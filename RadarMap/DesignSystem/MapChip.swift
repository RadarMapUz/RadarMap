//
//  MapChip.swift
//  RadarMap
//
//  Чип над картой по правилу 1.8 плана 08.12: капсула `mapSurface`, слева 8
//  при кружке-глифе 28 и 14 без него, справа 14; высота 44 у нажимаемого и
//  36 у справочного. Заголовок `.dense(15, .semibold)`, подпись `.dense(12)`.
//

import SwiftUI

extension View {
    /// Рамка чипа вокруг своего содержимого (кружок, живой прибор, кнопка внутри).
    /// `trailing` уменьшают, когда справа стоит своя мишень 44 с пустым полем.
    func mapChip(glyph hasGlyph: Bool = false, tappable: Bool = false,
                 trailing: CGFloat = Theme.Space.inset) -> some View {
        padding(.leading, hasGlyph ? Theme.Space.gap : Theme.Space.inset)
            .padding(.trailing, trailing)
            .frame(minHeight: tappable ? Theme.controlSize : 36)
            .mapSurface(Capsule())
    }
}

struct MapChip: View {
    /// Кружок 28 слева: значок на заливке.
    struct Glyph {
        let systemName: String
        var fill: Color = Theme.accentFill
        var ink: Color = Theme.onAccentFill

        static func accent(_ systemName: String) -> Glyph { Glyph(systemName: systemName) }
        static func quiet(_ systemName: String, ink: Color = Theme.textSecondary) -> Glyph {
            Glyph(systemName: systemName, fill: Theme.quietFill, ink: ink)
        }
    }

    var glyph: Glyph? = nil
    let title: String
    var caption: String? = nil
    var action: (() -> Void)? = nil

    var body: some View {
        if let action {
            Button(action: action) { chip }
                .buttonStyle(PressableStyle())
        } else {
            chip
        }
    }

    private var chip: some View {
        HStack(spacing: Theme.Space.gap) {
            if let glyph {
                Image(systemName: glyph.systemName)
                    .font(.dense(12, .bold))
                    .tapMotion(glyph.systemName)
                    .foregroundStyle(glyph.ink)
                    .frame(width: 28, height: 28)
                    .background(glyph.fill, in: Circle())
                    .accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 0) {
                Text(title)
                    .font(.dense(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(1)
                if let caption {
                    Text(caption)
                        .font(.dense(12))
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(1)
                }
            }
        }
        .mapChip(glyph: glyph != nil, tappable: action != nil)
        .contentShape(Capsule())
    }
}
