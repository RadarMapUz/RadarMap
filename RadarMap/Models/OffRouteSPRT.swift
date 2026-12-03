//
//  OffRouteSPRT.swift
//  RadarMap
//
//  Сход с линии маршрута по критерию Вальда (М6): «едем по линии» (H0, боковое
//  отклонение ~ N(0, σ²)) против «едем по другой дороге» (H1, ~ N(D, σ²) по |d|).
//  Каждый фикс на ходу добавляет логарифм отношения правдоподобия; решение —
//  при пересечении верхнего порога. Чистая логика — OffRouteSPRTTests.
//

import Foundation

nonisolated struct OffRouteSPRT {
    struct Params: Equatable {
        var sigmaMin: Double
        var shift: Double
        var clip: Double
        var fixMax: Double
        var alpha: Double
        var beta: Double
        var minSpeedKmh: Double
        var courseScale: Double

        static let standard = Params(sigmaMin: AppConfig.offRouteSigmaMinMeters,
                                     shift: AppConfig.offRouteShiftMeters,
                                     clip: AppConfig.offRouteClip,
                                     fixMax: AppConfig.offRouteFixMax,
                                     alpha: AppConfig.offRouteAlpha,
                                     beta: AppConfig.offRouteBeta,
                                     minSpeedKmh: AppConfig.offRouteMinSpeedKmh,
                                     courseScale: AppConfig.offRouteCourseScaleDegrees)

        /// Порог «сошли»: A = ln((1−β)/α).
        var upper: Double { log((1 - beta) / alpha) }
        /// Порог «на линии»: B = ln(β/(1−α)).
        var lower: Double { log(beta / (1 - alpha)) }
    }

    /// Фикс без отклонения: точность (nil — не знаем, берём σ min), скорость и
    /// ошибка курса к ветке линии (0–180°, nil — курсу или ветке не верим).
    struct Motion: Equatable {
        var accuracy: Double?
        var speedKmh: Double
        var courseError: Double?
    }

    let params: Params
    private(set) var score: Double

    init(params: Params = .standard) {
        self.params = params
        score = params.lower
    }

    var isOff: Bool { score >= params.upper }

    /// Фикс; true — сошли. Ниже `minSpeedKmh` сумма заморожена: не растёт и не
    /// сбрасывается (стоим у светофора — ни за линию, ни против).
    @discardableResult
    mutating func note(deviation: Double, motion: Motion) -> Bool {
        guard motion.speedKmh >= params.minSpeedKmh, deviation.isFinite else { return isOff }
        // Пол B, а не 0 (CUSUM): час на линии не прячет сход, а лишний фикс от B — запас на заниженный шум.
        score = max(params.lower, score + Self.evidence(deviation: deviation, motion: motion, params: params))
        return isOff
    }

    mutating func reset() { score = params.lower }

    static func sigma(accuracy: Double?, params: Params) -> Double {
        guard let accuracy, accuracy.isFinite else { return params.sigmaMin }
        return max(accuracy, params.sigmaMin)
    }

    /// Вклад бокового отклонения: (|d|·D − D²/2)/σ². Снизу обрезан −clip, сверху
    /// clip·|d|/D, но не меньше clip и не больше `fixMax`: дальше «другой дороги»
    /// фикс весит больше — 50+ м решается за три фикса, а не за четыре.
    static func lateral(deviation: Double, sigma: Double, params: Params) -> Double {
        let d = abs(deviation), shift = params.shift
        let raw = (d * shift - shift * shift / 2) / (sigma * sigma)
        let cap = min(params.fixMax, params.clip * max(1, d / shift))
        return min(cap, max(-params.clip, raw))
    }

    /// Вклад курса: ln(f₁/f₀), H0 — экспонента по |ошибке| с масштабом
    /// `courseScale`, H1 — равномерно на 0–180°. Только ≥ 0: параллельная улица
    /// идёт тем же курсом, и согласие курса о линии ничего не доказывает.
    static func course(error: Double, params: Params) -> Double {
        guard error.isFinite else { return 0 }
        let e = min(180, abs(error)), scale = params.courseScale
        return min(params.clip, max(0, log(scale / 180) + e / scale))
    }

    /// Сумма за фикс. Курс — только когда боковое ещё не упёрлось в «на линии»
    /// (в повороте по маршруту курс отстаёт от ветки, а машина — на линии), и
    /// вся сумма не больше `fixMax`: прыжок фикса уводит и курс по двум точкам.
    static func evidence(deviation: Double, motion: Motion, params: Params) -> Double {
        let side = lateral(deviation: deviation, sigma: sigma(accuracy: motion.accuracy, params: params),
                           params: params)
        guard let error = motion.courseError, side > -params.clip else { return side }
        return min(params.fixMax, side + course(error: error, params: params))
    }
}
