//
//  TripStatsSheet+Hero.swift
//  RadarMap
//
//  Итоги: строка окна под сегментом в цветной шапке — стрелки и белая дата
//  с ▾ (вход в календарь), подпись подменённого окна, начало «всего времени»
//  и пустые состояния. Итог периода — ItogiPeriodHero.
//

import SwiftUI

extension TripStatsSheet {

    // MARK: - Окно

    /// «‹ 30 ноя – 6 дек ▾ ›»: дата нажимается и открывает календарь;
    /// стрелки листают окна.
    var periodNavigator: some View {
        HStack(spacing: Theme.Space.gap) {
            navArrow("chevron.left", enabled: true) { step(-1) }
            Button { push(.calendar) } label: {
                HStack(spacing: Theme.Space.tight) {
                    Text(period.rangeTitle(containing: anchor))
                        .font(.ui(15, .semibold))
                        .contentTransition(.numericText())
                        .motionAnimation(Motion.quick, value: anchor)
                    Image(systemName: "chevron.down")
                        .font(.ui(12, .bold))
                        .accessibilityHidden(true)
                }
                .foregroundStyle(Theme.onAccentFill)
                .frame(maxWidth: .infinity, minHeight: Theme.controlSize)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityHint(Text("Открыть календарь поездок"))
            // Вперёд из текущего периода некуда: будущего в статистике нет.
            navArrow("chevron.right", enabled: period.canGoForward(from: anchor)) { step(1) }
        }
        .padding(.horizontal, Theme.Space.tight)
    }

    func navArrow(_ symbol: String, enabled: Bool,
                  action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.ui(15, .bold))
                .foregroundStyle(enabled ? Theme.onAccentFill : Theme.Band.inkMuted)
                .frame(width: Theme.controlSize, height: Theme.controlSize)
                .background(enabled ? Theme.Band.control : Color.clear, in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(PressableStyle())
        .disabled(!enabled)
        // Тернарник даёт String, и Text берёт НЕлокализующий инициализатор —
        // без явного String(localized:) подпись оставалась русской на узбекском.
        .accessibilityLabel(Text(symbol == "chevron.left"
                                 ? String(localized: "Предыдущий период")
                                 : String(localized: "Следующий период")))
    }

    func step(_ direction: Int) {
        guard direction < 0 || period.canGoForward(from: anchor) else { return }
        withMotion(Motion.standard) {
            autoShifted = false
            anchor = period.shifted(anchor, by: direction)
        }
    }

    /// «На этой неделе поездок ещё нет — показана прошлая»: при открытии
    /// пустое идущее окно молча менялось на прошлое, и чужие километры
    /// читались как эти (аудит 05.11). Строка живёт, пока водитель сам не
    /// листнул окно или не сменил период.
    @ViewBuilder var windowNotice: some View {
        if autoShifted, let text = ItogiWindow.notice(period: period, shown: anchor, now: Date()) {
            Text(text)
                .font(.ui(15))
                .foregroundStyle(Theme.Band.ink)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .center)
                .padding(.horizontal, Theme.Space.tight)
        }
    }

    /// «с 9 декабря 2025» — откуда считается «всё время».
    @ViewBuilder var lifetimeSince: some View {
        if let first = lifetimeFacts?.firstDay {
            Text(String(format: String(localized: "с %@"),
                        first.formatted(.dateTime.day().month(.wide).year().locale(Formatting.numberLocale))))
                .font(.ui(15, .semibold))
                .foregroundStyle(Theme.Band.ink)
                .frame(maxWidth: .infinity, minHeight: Theme.controlSize)
        }
    }

    // MARK: - Пустые состояния

    /// Первый запуск: значок, заголовок, одна строка — запись начнётся сама.
    var firstRunState: some View {
        EmptyState(symbol: Icon.trips,
                   title: String(localized: "Здесь появятся ваши поездки"),
                   message: firstRunText)
    }

    /// По режиму старта (Н13 плана 34): при «Авто» поездка начинается сама,
    /// и «нажмите» было неправдой о приложении.
    var firstRunText: String {
        let start: String
        switch env.settings.tripStartMode {
        case .auto, .smart:
            start = String(localized: "Поездка запишется сама, когда поедете")
        case .carOnly:
            start = String(localized: "Поездка запишется сама, когда телефон подключится к вашей машине.")
        case .manual:
            start = String(localized: "Нажмите «Поездка» внизу карты — поездка запишется")
        }
        return start + "\n" + String(localized: "После первой поездки здесь будут пробег, балл за вождение, проезды камер и штрафы.")
    }

    /// Поездки есть, но не в этом окне: ссылка на ближайшее окно с поездками.
    var emptyPeriodState: some View {
        let nearest = ItogiWindow.nearestAnchor(days: env.trip.days, period: period, anchor: anchor)
        return EmptyState(
            symbol: Icon.byDays,
            title: String(localized: "В этом периоде поездок не было"),
            actionTitle: nearest.map { LocalizedStringKey(String(format: String(localized: "Показать: %@"),
                                                                  period.rangeTitle(containing: $0))) },
            action: nearest.map { target in
                {
                    withMotion(Motion.standard) {
                        autoShifted = false
                        anchor = target
                    }
                }
            })
    }
}
