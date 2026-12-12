//
//  Controls.swift
//  RadarMap
//
//  Малые элементы управления по правилам 1.7–1.8 плана 08.12: тихая кнопка,
//  кнопка-капсула, крестик, чип выбора, тег состояния. Отклик — только
//  `PressableStyle`, кегль — от `typeDensity`, как у `PrimaryButton`.
//

import SwiftUI

/// Тихий второй ответ: «Не сейчас», «Удалить…» перед подтверждением.
/// Форма и высота как у `PrimaryButton`, заливка `quietFill`.
struct QuietButton: View {
    let title: LocalizedStringKey
    var systemImage: String? = nil
    /// `.destructive` красит текст в `danger`.
    var role: ButtonRole? = nil
    var touch: TouchRole = .regular
    let action: () -> Void
    @Environment(\.typeDensity) private var density

    var body: some View {
        Button(role: role, action: { IconMotion.perform(systemImage, action) }) {
            HStack(spacing: Theme.Space.gap) {
                if let systemImage { Image(systemName: systemImage).tapMotion(systemImage) }
                Text(title)
            }
            .font(.ui(TypeRole.heading, .semibold, density: density))
            .foregroundStyle(role == .destructive ? Theme.danger : Theme.textPrimary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, Theme.Space.edge)
            .background(Theme.quietFill,
                        in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
            .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(PressableStyle(touch))
    }
}

/// Действие внутри карточки или строки: «Оплатить», «Поправить», «Вернуть».
/// Вложенное — радиус `cornerInner`; капсула только у чипов выбора.
/// `.quiet` — тот же размер, текст `textPrimary`: второй ответ рядом с главным.
struct PillButton: View {
    enum Style { case accent, quiet }

    let title: String
    var systemImage: String? = nil
    var style: Style = .accent
    /// Занять всю ширину: пара кнопок в ряду делит её поровну.
    var fill = false
    var isBusy = false
    var touch: TouchRole = .regular
    let action: () -> Void
    @Environment(\.typeDensity) private var density

    var body: some View {
        Button(action: { IconMotion.perform(systemImage, action) }) {
            Group {
                if let systemImage {
                    Label { Text(title) } icon: { Image(systemName: systemImage).tapMotion(systemImage) }
                } else {
                    Text(title)
                }
            }
            .font(.ui(15, .semibold, density: density))
            .foregroundStyle(style == .accent ? Theme.accent : Theme.textPrimary)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            .padding(.horizontal, Theme.Space.edge)
            .frame(maxWidth: fill ? .infinity : nil, minHeight: Theme.controlSize)
            .background(Theme.quietFill, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
            .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(PressableStyle(touch))
        .disabled(isBusy)
    }
}

/// Единственный крестик панелей, баннеров и шапок меню: значок 30 pt в круге
/// `quietFill`, мишень 44, отклик `.cancel`.
struct CloseButton: View {
    var label: LocalizedStringKey = "Закрыть"
    let action: () -> Void

    var body: some View {
        Button(role: .cancel, action: action) {
            Image(systemName: "xmark")
                .font(.dense(12, .bold))
                .foregroundStyle(Theme.textSecondary)
                .frame(width: 30, height: 30)
                .background(Theme.quietFill, in: Circle())
                .tapTarget()
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(Text(label))
    }
}

/// Чип выбора: режим, формат, вариант. `.tile` — для сеток: глиф над подписью.
struct ChoiceChip: View {
    enum Style { case chip, tile }

    let title: LocalizedStringKey
    var systemImage: String? = nil
    /// Значок в мини-плитке тона (виды мест «Рядом»); nil — глиф цветом текста.
    var tone: IconTone? = nil
    var style: Style = .chip
    let isSelected: Bool
    let action: () -> Void
    @Environment(\.typeDensity) private var density

    /// Мини-плитка в капсуле 36: поля по 7 сверху и снизу.
    static let chipTile: CGFloat = 22

    var body: some View {
        let ink = isSelected ? Theme.onAccentFill : Theme.textPrimary
        let fill = isSelected ? Theme.accentFill : Theme.quietFill
        Button(action: action) {
            switch style {
            case .chip:
                HStack(spacing: tone == nil ? Theme.Space.tight : Theme.Space.gap) {
                    if let systemImage, let tone {
                        IconTile(symbol: systemImage, tone: tone, size: Self.chipTile, onAccent: isSelected)
                            .tapMotion(.bounce)
                    } else if let systemImage {
                        Image(systemName: systemImage).tapMotion(.bounce)
                    }
                    Text(title)
                }
                .font(.ui(15, .semibold, density: density))
                .foregroundStyle(ink)
                .padding(.leading, tone == nil ? Theme.Space.inset : Theme.Space.gap)
                .padding(.trailing, Theme.Space.inset)
                .frame(minHeight: 36)
                .background(fill, in: Capsule())
                .frame(minHeight: Theme.controlSize)
                .contentShape(Rectangle())
            case .tile:
                VStack(spacing: Theme.Space.tight) {
                    if let systemImage {
                        Image(systemName: systemImage).font(.ui(19, .semibold, density: density)).tapMotion(.bounce)
                    }
                    Text(title).font(.ui(12, .semibold, density: density))
                }
                .foregroundStyle(ink)
                .frame(maxWidth: .infinity, minHeight: 56)
                .background(fill, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
            }
        }
        .buttonStyle(PressableStyle(.choice))
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}

/// Тег состояния (не нажимается): цвет и глиф по `Theme.Level`.
struct StatusTag: View {
    let title: String
    var level: Theme.Level = .neutral
    @Environment(\.typeDensity) private var density

    var body: some View {
        HStack(spacing: Theme.Space.tight) {
            if let glyph = Theme.symbol(level) { Image(systemName: glyph) }
            Text(title)
        }
        .font(.ui(12, .semibold, density: density))
        .foregroundStyle(Theme.role(level))
        .padding(.horizontal, Theme.Space.gap)
        .padding(.vertical, Theme.Space.tight)
        .background(Theme.quietFill, in: RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
    }
}
