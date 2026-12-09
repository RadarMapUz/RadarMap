//
//  StopView.swift
//  RadarMap
//
//  «Стоим» для деталей карты (29.D, владелец 25.10: «при остановке
//  показать нужные детали… умный»): встали — карта показывает окрестность
//  (MapDetailPolicy, 29.H), здесь — гистерезис «стоим», круг у машины, где
//  значков нет, и конец пробки на пути. Кадр это не трогает: до 09.12 стоя
//  он отъезжал к развилке и к концу пробки («само отдаляется на
//  остановке»), теперь стоя кадр заморожен (DriveCamera.Parking).
//
//  Гистерезис: встали — это `stopViewEnterSeconds` подряд не быстрее
//  `stopViewEnterKmh` (пауза в 2 с ничего не меняет); тронулись — проехали
//  `stopViewExitMeters` без новой остановки или разогнались до
//  `stopViewExitKmh` (рывки пробки по 10–20 м — всё ещё «стоим»); снова
//  встать — не раньше `stopViewReenterSeconds` после старта.
//
//  Только картинка: ни оповещения, ни гейты, ни маршрут отсюда не читают.
//  Чистая логика, время — параметром; покрыто StopViewTests.
//

import CoreLocation
import Foundation

nonisolated enum StopView {

    /// Гистерезис «стоим».
    struct Tracker: Equatable, Sendable {
        private(set) var standing = false
        private var slowSince: Date?
        private var leftAt: Date?
        private var lastAt: Date?
        /// Сколько проехали с последней настоящей остановки, м.
        private var moved = 0.0

        /// - Parameter active: поездка идёт (вне поездки — обзор города, деталей стоя нет).
        /// - Returns: стоим ли (с гистерезисом).
        @discardableResult
        mutating func update(speedKmh: Double, active: Bool, at now: Date) -> Bool {
            guard active else {
                self = Tracker()
                return false
            }
            let speed = speedKmh.isFinite ? max(0, speedKmh) : 0
            let dt = lastAt.map { min(AppConfig.stopViewMaxStepSeconds, max(0, now.timeIntervalSince($0))) } ?? 0
            lastAt = now
            if standing {
                // Стоим снова (≤ порога входа) — счёт пути сначала: рывки
                // пробки по 10–20 м не складываются в «тронулись».
                moved = speed <= AppConfig.stopViewEnterKmh ? 0 : moved + speed / 3.6 * dt
                if speed >= AppConfig.stopViewExitKmh || moved >= AppConfig.stopViewExitMeters {
                    standing = false
                    leftAt = now
                    slowSince = nil
                    moved = 0
                }
            } else if speed <= AppConfig.stopViewEnterKmh {
                let since = slowSince ?? now
                slowSince = since
                let rested = leftAt.map { now.timeIntervalSince($0) >= AppConfig.stopViewReenterSeconds } ?? true
                if now.timeIntervalSince(since) >= AppConfig.stopViewEnterSeconds, rested {
                    standing = true
                }
            } else {
                slowSince = nil
            }
            return standing
        }
    }

    // MARK: - Пробка

    /// Где кончается пробка на пути вперёд, м (предложение выбора маршрута в
    /// машине — «стоим в пробке на своём пути») — если машина в ней или она
    /// начинается не дальше `stopViewJamStartMeters` и тянется не меньше
    /// `stopViewJamMinMeters`. Путь проходится шагом `RouteTraffic.stepMeters`
    /// (как у линии маршрута), `level(точка, курс)` — уровень ребра пробок
    /// (2 — медленно, 3 — стоим), nil — данных нет. Разрыв короче
    /// `stopViewJamGapMeters` пробку не делит. Пробка до конца пути — длина пути.
    static func jamEnd(path: [CLLocationCoordinate2D],
                       level: (CLLocationCoordinate2D, Double) -> Int?) -> Double? {
        guard path.count >= 2 else { return nil }
        let step = RouteTraffic.stepMeters
        var walked = 0.0
        var start: Double?
        var end = 0.0
        for (p, q) in zip(path, path.dropFirst()) {
            let length = GeoMath.fastDistance(p.latitude, p.longitude, q.latitude, q.longitude)
            guard length > 0.5 else { continue }
            let course = GeoMath.bearing(from: p, to: q)
            let steps = max(1, Int((length / step).rounded(.up)))
            for s in 0..<steps {
                let t0 = Double(s) / Double(steps), t1 = Double(s + 1) / Double(steps)
                let mid = CLLocationCoordinate2D(latitude: p.latitude + (q.latitude - p.latitude) * (t0 + t1) / 2,
                                                 longitude: p.longitude + (q.longitude - p.longitude) * (t0 + t1) / 2)
                let from = walked + length * t0, to = walked + length * t1
                let slow = (level(mid, course) ?? 0) >= 2
                if slow {
                    if start == nil {
                        guard from <= AppConfig.stopViewJamStartMeters else { return nil }
                        start = from
                    }
                    end = to
                } else if let start {
                    if from - end >= AppConfig.stopViewJamGapMeters {
                        return end - start >= AppConfig.stopViewJamMinMeters ? end : nil
                    }
                } else if from > AppConfig.stopViewJamStartMeters {
                    return nil
                }
            }
            walked += length
        }
        guard let start, end - start >= AppConfig.stopViewJamMinMeters else { return nil }
        return end
    }

    // MARK: - Детали

    /// Круг у машины, в котором значков нет: «я» и кольцо компаса — виды
    /// поверх карты, и движок положил бы подпись прямо под них.
    static func carClearRing(center: CLLocationCoordinate2D, radius: Double,
                             sides: Int = 16) -> [CLLocationCoordinate2D] {
        let k = cos(center.latitude * .pi / 180) * 111_320
        let n = max(3, sides)
        let ring = (0..<n).map { i -> CLLocationCoordinate2D in
            let a = Double(i) / Double(n) * 2 * .pi
            return CLLocationCoordinate2D(latitude: center.latitude + radius * cos(a) / 111_320,
                                          longitude: center.longitude + radius * sin(a) / k)
        }
        return ring + [ring[0]]
    }

    /// Переписать фильтр круга: появился, пропал или машина сдвинулась
    /// дальше `stopViewCarClearRewriteMeters` (шум позиции стоя — нет).
    static func carClearNeedsRewrite(_ old: CLLocationCoordinate2D?, _ new: CLLocationCoordinate2D?) -> Bool {
        switch (old, new) {
        case (nil, nil): return false
        case let (a?, b?):
            return GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude)
                > AppConfig.stopViewCarClearRewriteMeters
        default: return true
        }
    }
}
