//
//  EraseHistorySheet.swift
//  RadarMap
//
//  Подтверждение «Удалить всю историю» (15.6) — лист, а не системный
//  confirmationDialog: в iOS 26 подтверждение с длинным сообщением — узкое
//  высокое облачко у кнопки, сплошной абзац, в котором не найти, что
//  сотрётся, а что останется. Здесь два коротких списка со значками и одна
//  строка о том, что вернуть нельзя. Один лист на оба места: Настройки →
//  «История поездок» и «Очистить историю» в меню «Итогов».
//

import SwiftUI

struct EraseHistorySheet: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    /// Месту, откуда открыли: удаление прошло (подпись «История удалена»).
    var onErased: () -> Void = {}

    @State private var detent: PresentationDetent = .medium

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Theme.Space.section) {
                header
                group(String(localized: "Удалится"), env.erasedLinesNow, tint: Theme.danger)
                group(String(localized: "Останется"), AppEnvironment.keptLines, tint: Theme.success)
            }
            .padding(.horizontal, Theme.Space.edge)
            .padding(.top, Theme.Space.section)
            .padding(.bottom, Theme.Space.inset)
        }
        .scrollBounceBehavior(.basedOnSize)
        .defaultScrollAnchor(Self.opensAtEnd ? .bottom : nil)
        // Кнопки — внизу всегда, как у «Стереть iPhone»: четырнадцать строк
        // списков не должны стоять между человеком и «Отменой».
        .safeAreaInset(edge: .bottom) {
            actions
                .padding(.horizontal, Theme.Space.edge)
                .padding(.top, Theme.Space.inset)
                .padding(.bottom, Theme.Space.edge)
                // Сплошной цвет края градиента (как в «Что нового»): радиальный
                // фон начался бы заново от верха полосы светлой ступенью.
                .background(Theme.background)
                // Строки уходят под полосу плавно — видно, что список длиннее,
                // а не обрезан посреди слова.
                .background(alignment: .top) {
                    LinearGradient(colors: [Theme.background.opacity(0), Theme.background],
                                   startPoint: .top, endPoint: .bottom)
                        .frame(height: 24)
                        .offset(y: -24)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
        }
        .background(Theme.background)
        .presentationDetents([.medium, .large], selection: $detent)
        .presentationDragIndicator(.visible)
        .onAppear {
            // С крупным шрифтом половина экрана — это заголовок и кнопки без
            // единой строки списка: сразу во весь рост.
            if typeSize >= .xxLarge { detent = .large }
            #if DEBUG
            // `-confirmErase -eraseSheetLarge` — во весь рост на снимок.
            if ProcessInfo.processInfo.arguments.contains("-eraseSheetLarge") { detent = .large }
            #endif
        }
    }

    /// DEBUG `-eraseSheetEnd` — список прокручен до «Останется», на снимок.
    #if DEBUG
    private static let opensAtEnd = ProcessInfo.processInfo.arguments.contains("-eraseSheetEnd")
    #else
    private static let opensAtEnd = false
    #endif

    private var header: some View {
        HStack(spacing: Theme.Space.inset) {
            IconBadge(symbol: "trash", size: 44)
            Text("Удалить всю историю?")
                .font(.ui(24, .bold))
                .foregroundStyle(Theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
        }
    }

    /// Список под заголовком. Для VoiceOver — группа: заголовок (ротор
    /// «Заголовки» прыгает по ним), за ним строки по одной; значок — только
    /// для глаза, цвет списка уже сказан заголовком.
    private func group(_ title: String, _ lines: [AppEnvironment.ErasureLine],
                       tint: Color) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            GroupTitle(title: title)
            RowGroup(items: lines.map { ListRowItem(id: $0.id, symbol: $0.symbol, tint: tint, title: $0.text) })
        }
        .accessibilityElement(children: .contain)
    }

    private var actions: some View {
        VStack(spacing: Theme.Space.inset) {
            Text("Вернуть удалённое нельзя.")
                .font(.ui(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity)
            // Красная заливка под белым текстом — dangerFill (≥ 4,9:1 в обеих
            // темах, PaletteTests); жёлтый остаётся за главным действием
            // поездки, а не за удалением.
            PrimaryButton(title: "Удалить всю историю", systemImage: "trash", tint: Theme.dangerFill) {
                env.deleteAllHistory()
                onErased()
                dismiss()
            }
            SecondaryButton(title: "Отмена", touch: .cancel) { dismiss() }
        }
    }
}
