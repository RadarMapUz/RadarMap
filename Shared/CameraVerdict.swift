//
//  CameraVerdict.swift
//  RadarMap
//
//  Вердикт периода у камер одной строкой — одна формулировка в «Итогах»,
//  «Поездка сохранена», виджетах и Live Activity (docs/design_language.md,
//  4.9–4.10): «Без превышений у камер» или «Штрафуемых превышений: 2».
//  Деньги здесь не говорятся: сумма — только в «Итогах», строкой «Деньги».
//  Камер по пути не было — вердикта нет, судить не о чем.
//

import Foundation

nonisolated enum CameraVerdict: Equatable, Sendable {
    case clean
    case over(Int)

    /// `judged` — проезды камер с известным исходом (в лимите + превышения),
    /// `over` — штрафуемые из них. «На грани» штрафа не даёт — это `clean`.
    static func of(judged: Int, over: Int) -> CameraVerdict? {
        if over > 0 { return .over(over) }
        return judged > 0 ? .clean : nil
    }

    var isClean: Bool { self == .clean }

    var title: String {
        switch self {
        case .clean:
            return String(localized: "Без превышений у камер")
        case .over(let count):
            return String(format: String(localized: "Штрафуемых превышений: %lld"), count)
        }
    }

    /// Коротко — для узкой колонки виджета рядом с героем: «Без превышений»,
    /// «Превышений: 2». Полная фраза — где строка во всю ширину.
    var shortTitle: String {
        switch self {
        case .clean:
            return String(localized: "Без превышений")
        case .over(let count):
            return String(format: String(localized: "Превышений: %lld"), count)
        }
    }

    /// Второй носитель смысла рядом с цветом: галочка — норма, треугольник —
    /// штраф (как `Theme.symbol(.alarm)` в приложении).
    var symbol: String {
        switch self {
        case .clean: return "checkmark.circle.fill"
        case .over:  return "exclamationmark.triangle.fill"
        }
    }
}
