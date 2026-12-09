//
//  AccuracyHalo.swift
//  RadarMap
//
//  Ореол точности GPS вокруг значка «я»: мягкий круг только когда положение
//  неточное, радиус — погрешность в метрах на земле (с потолком, чтобы не закрыть
//  экран). Хороший фикс — без ореола. Чистые функции — AccuracyHaloTests.
//

import CoreGraphics
import Foundation

nonisolated enum AccuracyHalo {

    /// Погрешность для ореола, м; nil — ореола нет. `allowed` — поверхность (телефон,
    /// полный экран машины; плитка и приборка — нет). Грубая точка несёт погрешность
    /// отброшенного фикса, устаревшая — потолок: точка не должна выглядеть точной.
    static func meters(allowed: Bool, fixAccuracy: Double, isCoarse: Bool, coarseAccuracy: Double,
                       isStale: Bool) -> Double? {
        guard allowed else { return nil }
        if isStale { return AppConfig.accuracyHaloMaxMeters }
        let accuracy = isCoarse ? coarseAccuracy : fixAccuracy
        guard accuracy > AppConfig.accuracyHaloThresholdMeters else { return nil }
        return min(accuracy, AppConfig.accuracyHaloMaxMeters)
    }

    /// Во сколько раз изменить эллипс, у которого длинная ось `longestPoints`, чтобы
    /// она легла между минимумом и потолком по экрану.
    static func scale(longestPoints: CGFloat) -> CGFloat {
        guard longestPoints > 0 else { return 1 }
        return min(max(longestPoints, AppConfig.accuracyHaloMinPoints), AppConfig.accuracyHaloMaxPoints) / longestPoints
    }
}
