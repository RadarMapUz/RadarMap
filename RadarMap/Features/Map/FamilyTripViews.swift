//
//  FamilyTripViews.swift
//  RadarMap
//
//  «Близкие видят прибытие» в поездке (22.1): значок-глаз в панели поездки
//  (пауза — в «…») и тихая строка «Мама увидит, что вы едете домой» (раз в
//  день, в начале поездки домой).
//

import SwiftUI

/// Близкие видят прибытие — значок-глаз в панели поездки, у времени
/// прибытия (10.12). До этого — капсула «Видят: Мама» с паузой над панелью:
/// третий слой внизу закрывал дорогу за машиной. Пауза — строкой «…»
/// (TripMenuSlots.Action.pauseFamily); кому видно, говорит VoiceOver.
struct FamilyWatchMark: View {
    @Environment(AppEnvironment.self) private var env
    /// Капсулой в строке под манёвром — когда панели поездки нет или она
    /// стала вопросом/карточкой прибытия (TripScreenLayout.familyMarkOnTop).
    var chip = false
    /// Меню «…» (в нём пауза) на экране: колонка скрыта под прибытием и при
    /// добавлении камеры — тогда подпись про паузу не обещает невидимого.
    var menuReachable = true

    var body: some View {
        let names = liveNames
        if !names.isEmpty {
            let eye = Image(systemName: "eye.fill")
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.accent)
            Group {
                if chip { eye.mapChip() } else { eye }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(menuReachable
                ? String(format: String(localized: "Время прибытия видят: %@. Пауза — в меню «…»."),
                         names.joined(separator: ", "))
                : String(format: String(localized: "Время прибытия видят: %@"), names.joined(separator: ", "))))
            .transition(.opacity)
        }
    }

    /// Кому видна поездка; пусто — значка нет.
    private var liveNames: [String] {
        let names = env.family.liveNames
        if !names.isEmpty { return names }
        return Self.showsDemo ? ["Мама", "Dilnoza opa"] : []
    }

    /// Скриншот-хук `-demoFamilyLive` (DEBUG): значок без живой ссылки.
    /// Сам значок — только в панели поездки (`radarmap://start-trip`).
    static var showsDemo: Bool {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains("-demoFamilyLive")
        #else
        false
        #endif
    }
}

/// «Мама увидит, что вы едете домой» — тихо, под HUD, на несколько секунд.
/// VoiceOver проговаривает её: незрячий водитель тоже должен знать, кому
/// видно.
struct FamilyNoticeChip: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        if let text = env.family.notice ?? (env.location.isTripActive ? Self.demoText : nil) {
            HStack(spacing: 8) {
                Image(systemName: "house.fill")
                    .font(.dense(12, .bold))
                    .accessibilityHidden(true)
                Text(text)
                    .font(.dense(15, .semibold))
                    .fixedSize(horizontal: false, vertical: true)
            }
            .foregroundStyle(Theme.accent)
            .padding(.vertical, 6)
            .mapChip()
            .transition(.move(edge: .top).combined(with: .opacity))
            .accessibilityElement(children: .combine)
            .onAppear {
                AccessibilityNotification.Announcement(text).post()
            }
        }
    }

    /// Скриншот-хук `-demoFamilyNotice` (DEBUG) — как и настоящая строка,
    /// только в поездке.
    private static var demoText: String? {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains("-demoFamilyNotice")
            ? FamilyShare.noticeText(names: ["Мама"]) : nil
        #else
        nil
        #endif
    }
}
