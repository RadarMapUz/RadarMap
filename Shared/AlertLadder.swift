//
//  AlertLadder.swift
//  RadarMap
//
//  Лестница тревоги на всех поверхностях вне телефона — Live Activity,
//  Dynamic Island, часы: далеко — нейтральный, ближе — янтарь, у камеры —
//  красный. Одно правило, чтобы полоса не была красной вдали при синей
//  цифре (аудит D10) и часы не спорили с Live Activity на том же запястье.
//
//  Чистая логика — AlertLadderTests.
//

import Foundation

nonisolated enum AlertLadder {
    enum Tone: Equatable, Sendable {
        /// Камера впереди, но далеко (или тревоги нет): белый/графит.
        case neutral
        /// Ближе: янтарь.
        case near
        /// У камеры: красный.
        case atCamera
    }

    /// Уровень AlertEngine 0…3 → тон. Неизвестный — нейтральный: цвет не
    /// единственный носитель, расстояние говорит само.
    static func tone(level: Int?) -> Tone {
        switch level ?? 0 {
        case 3...: return .atCamera
        case 2: return .near
        default: return .neutral
        }
    }

    /// Цвет на всегда тёмной подложке (плашка, остров, часы) числом.
    static func darkHex(_ tone: Tone) -> UInt32 {
        switch tone {
        case .neutral: return WidgetPalette.primary.dark
        case .near: return WidgetPalette.warning.dark
        case .atCamera: return WidgetPalette.danger.dark
        }
    }
}
