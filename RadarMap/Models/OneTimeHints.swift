//
//  OneTimeHints.swift
//  RadarMap
//
//  Жесты главного экрана, о которых можно не узнать никогда: жёлтая кнопка —
//  отметить радар, строка «Звук и сигнал» в «…» — быстрые переключатели.
//  Туториал-простыня — худший способ это рассказать: её пролистывают.
//
//  Подсказки про спидометр здесь нет: он убран совсем. Переключатели с
//  10.12 открываются только строкой «…» (docs/design_language.md, дубль 11):
//  касания прибора и долгого нажатия на звук больше нет.
//  Однострочные подсказки, каждая показывается ОДИН раз за
//  жизнь приложения и не больше ОДНОЙ за запуск — чтобы новичка не заваливало.
//
//  Здесь только чистое решение «какую показать»; хранение — в Storage,
//  показ — в MapScreen. Покрыто OneTimeHintsTests.
//

import Foundation

nonisolated enum OneTimeHints {

    /// Порядок объявления = порядок показа. Радар первым (40D): подсказка за
    /// запуск одна, и переключатели, показанные до поездки, уносили с собой
    /// подсказку про жёлтую кнопку на следующий запуск — а она уже на экране.
    enum Hint: CaseIterable, Equatable {
        case radar
        case toggles
        /// Появляется, только когда первая камера уже стала «своей»: объяснять
        /// тишину заранее нечего, а вот когда голос впервые пропал — нужно.
        case smartSilence
        /// «Только в машине» (26.2) — тем, у кого CarPlay уже подключался и
        /// кто ещё не ответил на предложение в настройках. Сама подсказка
        /// режим не меняет: только говорит, где его включить.
        case carOnlyOffer

        var text: String {
            switch self {
            case .toggles:
                return String(localized: "Звук и сигнал — в меню «…»")
            case .radar:
                // С ситуации, а не с определения (маркетолог, 02.11): веера
                // больше нет, выбор встаёт сам после касания.
                return String(localized: "Увидели треногу — жмите «Радар!». Через 3 с уйдёт сама")
            case .smartSilence:
                return String(localized: "Знакомые камеры больше не называю вслух — вы их знаете")
            case .carOnlyOffer:
                return String(localized: "Поездка может начинаться только в машине — Настройки → Поездка")
            }
        }
    }

    /// Какую подсказку показать сейчас. `radarVisible` — жёлтая кнопка на
    /// экране (режим карты её прячет вне поездки): подсказывать про кнопку,
    /// которой не видно, значит путать, а не помогать. `hasDriven` — поездки
    /// уже были: до первой переключатели ждут, чтобы запуск первой поездки
    /// достался «Радар!». `hasFamiliarCameras` — то же правило для умной
    /// тишины: пока своих камер нет, объяснять нечего.
    static func next(shown: Set<Hint>, radarVisible: Bool, hasDriven: Bool = true,
                     hasFamiliarCameras: Bool = false, offersCarOnly: Bool = false) -> Hint? {
        for hint in Hint.allCases where !shown.contains(hint) {
            if hint == .radar, !radarVisible { continue }
            if hint == .toggles, !hasDriven, !shown.contains(.radar) { continue }
            if hint == .smartSilence, !hasFamiliarCameras { continue }
            if hint == .carOnlyOffer, !offersCarOnly { continue }
            return hint
        }
        return nil
    }
}
