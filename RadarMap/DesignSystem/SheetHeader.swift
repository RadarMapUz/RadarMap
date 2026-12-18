//
//  SheetHeader.swift
//  RadarMap
//
//  Лист с карты (`SheetPage`) и общий облик модальных листов. Шапка —
//  цветная `BandHeader` (BandHeader.swift).
//

import SwiftUI

/// Чем лист закрывается справа: «Готово» — после выбора или чтения, крестик —
/// у коротких справок и меню.
enum SheetClose: Equatable {
    case done
    case cross
}

extension View {
    /// Единый облик любого модального листа: сплошной фон `Theme.background`
    /// (без серой подложки листа iOS 26) и ручка перетягивания сверху.
    func sheetChrome() -> some View {
        self
            .presentationBackground(Theme.background)
            .presentationDragIndicator(.visible)
    }
}

/// Лист с карты: цветная шапка (`BandHeader`) и содержимое под ней на
/// `Theme.background`. `scrolls: false` — содержимое само прокручивается
/// (`List`) или короткое. `tint` — цвет раздела; nil — от родителя (синий).
struct SheetPage<Content: View, Accessory: View>: View {
    let title: Text
    var caption: Text? = nil
    var close: SheetClose = .done
    var scrolls = true
    var tint: Color? = nil
    /// nil — закрыть лист (`dismiss`).
    var onClose: (() -> Void)? = nil
    /// Положение прокрутки, когда хозяину листа нужно вернуть её к началу.
    var scrollPosition: Binding<ScrollPosition>? = nil
    @ViewBuilder var accessory: Accessory
    @ViewBuilder var content: Content

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let closeAction = { (onClose ?? { dismiss() })() }
        let nav: BandNav = close == .done ? .done(closeAction) : .close(closeAction)
        Group {
            if scrolls {
                if let scrollPosition {
                    scroller.scrollPosition(scrollPosition)
                } else {
                    scroller
                }
            } else {
                content
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            }
        }
        .bandChrome(title, caption: caption, nav: nav, tint: tint) { accessory }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        // Тот же сплошной фон и у самого листа: содержимое и так закрывает
        // его целиком, а системное стекло iOS 26 на `.medium` пересчитывало
        // бы размытие едущей под листом карты на каждом её кадре.
        .sheetChrome()
    }

    private var scroller: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Theme.Space.edge) { content }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, Theme.Space.edge)
                .padding(.bottom, Theme.Space.section)
        }
    }
}

extension SheetPage where Accessory == EmptyView {
    init(title: Text, caption: Text? = nil, close: SheetClose = .done, scrolls: Bool = true,
         tint: Color? = nil, onClose: (() -> Void)? = nil, @ViewBuilder content: () -> Content) {
        self.init(title: title, caption: caption, close: close, scrolls: scrolls, tint: tint, onClose: onClose,
                  accessory: { EmptyView() }, content: content)
    }
}
