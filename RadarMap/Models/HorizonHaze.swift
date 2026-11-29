//
//  HorizonHaze.swift
//  RadarMap
//
//  Дымка у дальнего края наклонной карты (29.F).
//
//  Неба у MapLibre Native 6.31 нет, и под наклоном 45–58° верх кадра — это
//  сжатые в полоску дальние тайлы: мелкая рябь домов и дорог, обрезанная
//  краем экрана, «пустой горизонт». У Amap, Яндекса и Apple дальний план
//  тонет в воздухе. Здесь то же самое дёшево: градиент поверх карты и под
//  интерфейсом, высота и сила — от наклона. Днём — светлая голубоватая
//  дымка, ночью — тёмно-синяя с лёгким свечением у горизонта.
//
//  Решение — чистое (HorizonHazeTests): у верхнего края не плотнее
//  `AppConfig.hazeTopAlpha`, к середине высоты дымки — вдвое прозрачнее,
//  чтобы камера у верхнего края не тонула (дымка — над картой, значит, и
//  над маркерами). Плоская карта (горячий телефон, обзор сверху) — без дымки.
//
//  Только картинка.
//

import Foundation

nonisolated enum HorizonHaze {

    /// Как рисовать дымку при данном наклоне.
    struct Look: Equatable, Sendable {
        /// Доля высоты вида сверху, которую занимает градиент.
        var heightShare: Double
        /// Общая непрозрачность слоя (0 — дымки нет).
        var opacity: Double
    }

    static func look(pitchDegrees: Double) -> Look {
        let start = AppConfig.hazeStartPitch, full = AppConfig.hazeFullPitch
        let low = AppConfig.hazeMinHeightShare, high = AppConfig.hazeMaxHeightShare
        guard pitchDegrees > start else { return Look(heightShare: low, opacity: 0) }
        let t = min(1, (pitchDegrees - start) / (full - start))
        let eased = t * t * (3 - 2 * t)
        return Look(heightShare: low + (high - low) * eased, opacity: eased)
    }

    /// Ступень градиента: доля высоты дымки (0 — верхний край) и цвет RGBA.
    struct Stop: Equatable, Sendable {
        var at: Double
        var rgb: UInt32
        var alpha: Double
    }

    /// Земля «Вождения 3D» — копия make_style (test_make_style сверяет).
    /// Единственная точка варианта: при выборе Б (D3_VARIANT) правится `day`,
    /// промежуточные ступени дымки выводятся из неё.
    static let drive3DGround = (day: UInt32(0xEFEDE8), night: UInt32(0x0F1215))

    /// Ступени дымки темы: днём — воздух светлее земли, ночью — тёмно-синий
    /// с тонкой светлой полосой у горизонта (город светится в небо).
    /// `drive3D` — к низу дымка уходит в землю «Вождения 3D» (план 29.11, 5.4):
    /// воздух у края тот же, ступени ниже — смесь воздуха с землёй 3D.
    static func stops(daylight: Bool, drive3D: Bool = false) -> [Stop] {
        if drive3D {
            if daylight {
                let air: UInt32 = 0xDCE6F2, ground = drive3DGround.day
                return [Stop(at: 0, rgb: air, alpha: AppConfig.hazeTopAlpha),
                        Stop(at: 0.35, rgb: mix(air, ground, 0.45), alpha: 0.5),
                        Stop(at: 0.7, rgb: mix(air, ground, 0.8), alpha: 0.14),
                        Stop(at: 1, rgb: ground, alpha: 0)]
            }
            let glow: UInt32 = 0x1A2436, ground = drive3DGround.night
            return [Stop(at: 0, rgb: 0x0A0F18, alpha: AppConfig.hazeTopAlpha),
                    Stop(at: 0.3, rgb: glow, alpha: 0.55),
                    Stop(at: 0.62, rgb: mix(glow, ground, 0.5), alpha: 0.16),
                    Stop(at: 1, rgb: ground, alpha: 0)]
        }
        if daylight {
            return [Stop(at: 0, rgb: 0xDCE6F2, alpha: AppConfig.hazeTopAlpha),
                    Stop(at: 0.35, rgb: 0xE4EBF4, alpha: 0.5),
                    Stop(at: 0.7, rgb: 0xEEF2F7, alpha: 0.14),
                    Stop(at: 1, rgb: 0xF2F4F7, alpha: 0)]
        }
        return [Stop(at: 0, rgb: 0x0A0F18, alpha: AppConfig.hazeTopAlpha),
                Stop(at: 0.3, rgb: 0x1A2436, alpha: 0.55),
                Stop(at: 0.62, rgb: 0x182030, alpha: 0.16),
                Stop(at: 1, rgb: 0x16181C, alpha: 0)]
    }

    /// Смесь двух цветов: `share` — доля второго (0 — первый, 1 — второй).
    static func mix(_ a: UInt32, _ b: UInt32, _ share: Double) -> UInt32 {
        func channel(_ shift: UInt32) -> UInt32 {
            let x = Double((a >> shift) & 0xFF), y = Double((b >> shift) & 0xFF)
            return UInt32((x + (y - x) * share).rounded()) << shift
        }
        return channel(16) | channel(8) | channel(0)
    }
}
