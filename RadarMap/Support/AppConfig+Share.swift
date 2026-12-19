//
//  AppConfig+Share.swift
//  RadarMap
//
//  Константы карточек «Поделиться».
//

import Foundation

extension AppConfig {

    // MARK: - Скорость в пути (SpeedBands, вид «Скорость»)

    /// Границы полос, км/ч: до 40 — пробки и дворы, 40–60 — город, 60–90 —
    /// проспекты и выезды, от 90 — трасса.
    nonisolated static let shareSpeedBandsKmh: [Double] = [40, 60, 90]
}
