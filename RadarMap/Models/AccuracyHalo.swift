//
//  AccuracyHalo.swift
//  RadarMap
//
//  Ореол точности GPS вокруг значка «я»: мягкий круг только когда положение
//  неточное, радиус — настоящая погрешность в метрах на земле (с потолком, чтобы
//  не закрыть экран). Хороший фикс — без ореола. Чистая функция — AccuracyHaloTests.
//

import CoreGraphics
import Foundation

nonisolated enum AccuracyHalo {

    /// Радиус ореола в точках экрана; nil — ореола нет (точность хорошая или неизвестна).
    static func radiusPoints(accuracyMeters: Double, metersPerPoint: Double) -> CGFloat? {
        guard accuracyMeters > AppConfig.accuracyHaloThresholdMeters, metersPerPoint > 0 else { return nil }
        let points = min(accuracyMeters, AppConfig.accuracyHaloMaxMeters) / metersPerPoint
        let clamped = min(max(points, Double(AppConfig.accuracyHaloMinPoints)), Double(AppConfig.accuracyHaloMaxPoints))
        return CGFloat(clamped)
    }
}
