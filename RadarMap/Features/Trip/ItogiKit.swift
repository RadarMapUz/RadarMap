//
//  ItogiKit.swift
//  RadarMap
//
//  Мелкие общие детали «Итогов» (аудит 05.11, вариант A): облик трёх
//  состояний проезда и точка легенды.
//  Раньше легенду рисовали три файла по-своему (10, 11 pt, свой кружок), а
//  «чисто / с превышением» знали только два состояния из трёх.
//

import SwiftUI

// MARK: - Облик состояния проезда

extension PassVerdict {
    /// Цвет — через `Theme.role`: одно правило с HUD и CarPlay.
    var level: Theme.Level {
        switch self {
        case .clean:   return .normal
        case .edge:    return .attention
        case .over:    return .alarm
        case .unknown: return .neutral
        }
    }

    var tint: Color { self == .unknown ? Theme.textTertiary : Theme.role(level) }

    /// `tint` для формы — точка легенды, метка на карте, ячейка недели: «на грани»
    /// днём светлым янтарём (`Theme.warningMark`). Текст и глифы — `tint`.
    var mark: Color { self == .edge ? Theme.warningMark : tint }

    /// Глиф — второй носитель состояния (Theme.symbol): круг — «на грани»,
    /// треугольник — штраф, у нормы — галочка в строках, где её ждут.
    var symbol: String {
        switch self {
        case .clean:   return "checkmark.circle.fill"
        case .edge:    return Theme.symbol(.attention) ?? "exclamationmark.circle.fill"
        case .over:    return Theme.symbol(.alarm) ?? "exclamationmark.triangle.fill"
        case .unknown: return "questionmark.circle"
        }
    }

    /// Слово для легенд и чипов.
    var word: String {
        switch self {
        case .clean:   return String(localized: "в лимите")
        case .edge:    return String(localized: "на грани")
        case .over:    return String(localized: "превышение")
        case .unknown: return String(localized: "лимит неизвестен")
        }
    }
}

// MARK: - Легенда

/// Точка легенды — одна на все графики и карты раздела.
struct ItogiLegendDot: View {
    let color: Color
    let title: String

    var body: some View {
        ChartLegendItem.dot(color, title)
    }
}

// MARK: - Балл одной записью

/// «86 · хорошо» — балл поездки и рейтинг периода записываются одинаково:
/// число цветом ступени (`Theme.score`) и слово уровня тише.
struct ScoreWord: View {
    let score: Int
    var size: CGFloat = TypeRole.body

    var body: some View {
        (Text(verbatim: "\(score)")
            .font(.ui(size, .bold).monospacedDigit())
            .foregroundStyle(Theme.score(score))
         + Text(verbatim: " · " + ItogiRating.Level(rating: score).title)
            .font(.ui(size))
            .foregroundStyle(Theme.textSecondary))
            .accessibilityLabel(Text(String(format: String(localized: "Балл поездки: %lld"), score)))
    }
}

extension TripRecord {
    /// Вердикт поездки у камер той же формулировкой, что в «Итогах» и виджете.
    var cameraVerdict: CameraVerdict? {
        let tally = cameraTally
        return CameraVerdict.of(judged: tally.judged, over: tally.over)
    }
}
