//
//  SheetHeader.swift
//  RadarMap
//
//  Одна шапка у всех листов с карты (каркас «Листы с карты», 12–23):
//  заголовок 24 слева, под ним необязательная подпись 15, справа «…» листа
//  и «Готово» или крестик. До этого у каждого листа была своя: заголовок по
//  центру строки навигации, 20 pt слева, 12 серым — одно окно, пять обликов.
//

import SwiftUI

/// Чем лист закрывается справа: «Готово» — после выбора или чтения, крестик —
/// у коротких справок и меню.
enum SheetClose {
    case done
    case cross
}

struct SheetHeader<Accessory: View>: View {
    let title: Text
    var caption: Text? = nil
    var close: SheetClose = .done
    let onClose: () -> Void
    /// Слева от «Готово»: «…» листа (карты, координаты, номер).
    @ViewBuilder var accessory: Accessory

    var body: some View {
        HStack(alignment: .top, spacing: Theme.Space.gap) {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                title
                    .font(.ui(TypeRole.sheetTitle, .bold))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                if let caption {
                    caption
                        .font(.ui(15))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(.top, Theme.Space.tight)
            Spacer(minLength: Theme.Space.gap)
            accessory
            switch close {
            case .done:
                Button(action: onClose) {
                    Text("Готово")
                        .font(.ui(15, .semibold))
                        .foregroundStyle(Theme.accent)
                        .tapTarget()
                }
                .buttonStyle(PressableStyle(.cancel))
            case .cross:
                CloseButton(action: onClose)
            }
        }
    }
}

extension SheetHeader where Accessory == EmptyView {
    init(title: Text, caption: Text? = nil, close: SheetClose = .done, onClose: @escaping () -> Void) {
        self.init(title: title, caption: caption, close: close, onClose: onClose) { EmptyView() }
    }
}

/// Лист с карты: шапка `SheetHeader` и содержимое под ней на `Theme.background`.
/// `scrolls: false` — содержимое само прокручивается (`List`) или короткое.
struct SheetPage<Content: View, Accessory: View>: View {
    let title: Text
    var caption: Text? = nil
    var close: SheetClose = .done
    var scrolls = true
    /// nil — закрыть лист (`dismiss`).
    var onClose: (() -> Void)? = nil
    @ViewBuilder var accessory: Accessory
    @ViewBuilder var content: Content

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            SheetHeader(title: title, caption: caption, close: close,
                        onClose: { (onClose ?? { dismiss() })() }) { accessory }
                .padding(.leading, Theme.Space.edge)
                .padding(.trailing, Theme.Space.gap)
                .padding(.top, Theme.Space.edge)
                .padding(.bottom, Theme.Space.gap)
            if scrolls {
                ScrollView {
                    VStack(alignment: .leading, spacing: Theme.Space.edge) { content }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, Theme.Space.edge)
                        .padding(.top, Theme.Space.tight)
                        .padding(.bottom, Theme.Space.section)
                }
            } else {
                content
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(Theme.background)
        // Тот же сплошной фон и у самого листа: содержимое и так закрывает
        // его целиком, а системное стекло iOS 26 на `.medium` пересчитывало
        // бы размытие едущей под листом карты на каждом её кадре.
        .presentationBackground(Theme.background)
    }
}

extension SheetPage where Accessory == EmptyView {
    init(title: Text, caption: Text? = nil, close: SheetClose = .done, scrolls: Bool = true,
         onClose: (() -> Void)? = nil, @ViewBuilder content: () -> Content) {
        self.init(title: title, caption: caption, close: close, scrolls: scrolls, onClose: onClose,
                  accessory: { EmptyView() }, content: content)
    }
}
