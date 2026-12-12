//
//  WeatherMotion.swift
//  RadarMap
//
//  Чем оживает значок погоды на карточке: что падает под облаком и как
//  движется сам символ. Чистое правило — WeatherMotionTests.
//

import Foundation

nonisolated struct WeatherMotion: Equatable, Sendable {
    enum Falling: Equatable, Sendable { case snow, rain, storm }
    enum Effect: Equatable, Sendable { case none, rotate, breathe, wiggle }

    /// Что падает под облаком; nil — ничего.
    let falling: Falling?
    /// Как движется сам символ.
    let effect: Effect
    /// Символ на время движения: облако без своих нарисованных капель — их рисуем мы.
    let liveSymbol: String

    var isLive: Bool { falling != nil || effect != .none }

    init(symbol: String) {
        switch symbol {
        case "cloud.snow.fill", "cloud.sleet.fill":
            self.init(falling: .snow, effect: .none, liveSymbol: "cloud.fill")
        case "cloud.rain.fill", "cloud.heavyrain.fill", "cloud.drizzle.fill":
            self.init(falling: .rain, effect: .none, liveSymbol: "cloud.fill")
        case "cloud.bolt.rain.fill":
            self.init(falling: .storm, effect: .none, liveSymbol: "cloud.bolt.fill")
        case "sun.max.fill", "snowflake":
            self.init(falling: nil, effect: .rotate, liveSymbol: symbol)
        case "thermometer.sun.fill", "thermometer.snowflake", "cloud.fog.fill", "aqi.medium":
            self.init(falling: nil, effect: .breathe, liveSymbol: symbol)
        case "wind":
            self.init(falling: nil, effect: .wiggle, liveSymbol: symbol)
        default:
            self.init(falling: nil, effect: .none, liveSymbol: symbol)
        }
    }

    private init(falling: Falling?, effect: Effect, liveSymbol: String) {
        self.falling = falling
        self.effect = effect
        self.liveSymbol = liveSymbol
    }

    struct Drop: Equatable, Sendable {
        /// Доля ширины плитки.
        let x: Double
        /// Сдвиг по фазе падения, 0…1.
        let phase: Double
        /// Падений в секунду.
        let speed: Double
    }

    /// Неподвижный набор капель: одна и та же картинка при каждом показе.
    static func drops(for falling: Falling) -> [Drop] {
        let xs = [0.22, 0.38, 0.52, 0.66, 0.80, 0.30, 0.72]
        let phases = [0.0, 0.55, 0.25, 0.8, 0.4, 0.12, 0.68]
        let speed: Double = falling == .snow ? 0.55 : 1.6
        return zip(xs, phases).enumerated().map { index, pair in
            Drop(x: pair.0, phase: pair.1, speed: speed * (1 + Double(index % 3) * 0.12))
        }
    }

    /// Вспышка молнии: 0,08 с раз в 1,7 с.
    static func isFlash(time: TimeInterval) -> Bool {
        time.truncatingRemainder(dividingBy: 1.7) < 0.08
    }
}
