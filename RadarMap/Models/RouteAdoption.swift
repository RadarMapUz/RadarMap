//
//  RouteAdoption.swift
//  RadarMap
//
//  Дорога водителя вместо перестроения (план 29.11, 3.6–3.8).
//
//  Водитель едет своей дорогой, а линия маршрута — другой: уход от линии,
//  перестроение быстрым вариантом сервера, снова уход — и линия на экране
//  мигает каждые 20 секунд (механизм М1). Между тем дорога, которой он едет,
//  часто уже посчитана: это другой вариант того же построения или линия его
//  пути из профиля дом↔работа. Здесь решается, когда машина ДОКАЗАННО едет
//  по такой линии, — тогда маршрут тихо переходит на неё вместо
//  перестроения.
//
//  Правила:
//    * доказательство — `routeAdoptTicks` фиксов подряд у одной линии
//      кандидата (ближе `routeAdoptNearMeters`, курс совпадает в пределах
//      `routeAdoptCourseDegrees`) и дальше `routeAdoptLeaveMeters` от
//      текущей: параллельная улица со встречным курсом не принимается
//      никогда, без курса — тоже (нет доказательства стороны);
//    * перестроение, с линии которого ушли быстрее `rerouteLoopQuickSeconds`,
//      удваивает паузу до следующего (20 → 40 → 80, потолок 120 с), три
//      минуты на линии — снова обычная пауза (`LoopGuard`).
//
//  Время — параметром. Чистая логика — RouteAdoptionTests.
//

import CoreLocation
import Foundation
import simd

nonisolated enum RouteAdoption {

    /// Линия-кандидат в плоских метрах одной рамки (CommuteProfile.Frame).
    struct Candidate: Sendable {
        let id: Int
        let points: [SIMD2<Double>]
        /// Рамка линии с запасом `routeAdoptNearMeters`: фикс вне неё —
        /// заведомо не на ней, без перебора отрезков.
        let low: SIMD2<Double>
        let high: SIMD2<Double>
        /// Рамки кусков по `chunk` отрезков (с тем же запасом): перебор идёт
        /// только по кускам рядом с машиной.
        let chunks: [(low: SIMD2<Double>, high: SIMD2<Double>)]
        static let chunk = 32

        init(id: Int, points: [SIMD2<Double>]) {
            self.id = id
            self.points = points
            let margin = SIMD2<Double>(repeating: AppConfig.routeAdoptNearMeters)
            var low = points.first ?? .zero, high = low
            for p in points { low = simd_min(low, p); high = simd_max(high, p) }
            self.low = low - margin
            self.high = high + margin
            var chunks: [(low: SIMD2<Double>, high: SIMD2<Double>)] = []
            var start = 0
            while start < points.count - 1 {
                let end = min(points.count - 1, start + Self.chunk)
                var a = points[start], b = a
                for p in points[start...end] { a = simd_min(a, p); b = simd_max(b, p) }
                chunks.append((a - margin, b + margin))
                start = end
            }
            self.chunks = chunks
        }

        init(id: Int, coordinates: [CLLocationCoordinate2D], frame: CommuteProfile.Frame) {
            self.init(id: id, points: coordinates.map { frame.xy($0.latitude, $0.longitude) })
        }

        func contains(_ p: SIMD2<Double>) -> Bool {
            p.x >= low.x && p.y >= low.y && p.x <= high.x && p.y <= high.y
        }
    }

    /// Фикс глазами правила: где машина, её курс (−1 — неизвестен) и
    /// отклонение от текущей линии маршрута.
    struct Fix: Sendable {
        let point: SIMD2<Double>
        let course: Double
        let deviation: Double
    }

    /// Ближайшая точка линии не дальше `radius`: отклонение и курс её
    /// отрезка (0–360°). nil — такой нет (или в линии меньше двух точек).
    /// Отрезок, чья рамка дальше `radius`, отбрасывается двумя сравнениями:
    /// проверка идёт на каждом фиксе вне линии по всем кандидатам.
    static func probe(_ p: SIMD2<Double>, on line: [SIMD2<Double>],
                      within radius: Double = .infinity) -> (offset: Double, course: Double)? {
        guard line.count >= 2 else { return nil }
        var bestSquared = radius.isFinite ? radius * radius : Double.infinity
        var best = -1
        for i in 0..<(line.count - 1) {
            let a = line[i], b = line[i + 1]
            let reach = bestSquared.squareRoot()
            if p.x < min(a.x, b.x) - reach || p.x > max(a.x, b.x) + reach
                || p.y < min(a.y, b.y) - reach || p.y > max(a.y, b.y) + reach { continue }
            let ab = b - a
            let lengthSquared = simd_dot(ab, ab)
            guard lengthSquared > 0 else { continue }
            let t = max(0, min(1, simd_dot(p - a, ab) / lengthSquared))
            let d = p - (a + ab * t)
            let squared = simd_dot(d, d)
            if squared <= bestSquared {
                bestSquared = squared
                best = i
            }
        }
        guard best >= 0 else { return nil }
        let v = line[best + 1] - line[best]
        var course = atan2(v.x, v.y) * 180 / .pi
        if course < 0 { course += 360 }
        return (bestSquared.squareRoot(), course)
    }

    /// `probe` по кускам кандидата: куски, чья рамка не накрывает машину, —
    /// мимо (на 25 км линии это ~80 сравнений вместо 2500 отрезков).
    static func probe(_ p: SIMD2<Double>, on candidate: Candidate) -> (offset: Double, course: Double)? {
        var best: (offset: Double, course: Double)?
        for (index, chunk) in candidate.chunks.enumerated() {
            guard p.x >= chunk.low.x, p.y >= chunk.low.y, p.x <= chunk.high.x, p.y <= chunk.high.y else { continue }
            let start = index * Candidate.chunk
            let end = min(candidate.points.count - 1, start + Candidate.chunk)
            guard let found = probe(p, on: Array(candidate.points[start...end]),
                                    within: best?.offset ?? AppConfig.routeAdoptNearMeters) else { continue }
            if best.map({ found.offset < $0.offset }) ?? true { best = found }
        }
        return best
    }

    /// Разница курсов, 0–180°.
    static func courseDifference(_ a: Double, _ b: Double) -> Double {
        let d = abs(a - b).truncatingRemainder(dividingBy: 360)
        return d > 180 ? 360 - d : d
    }

    /// Машина на этой линии в этот фикс: близко и в ту же сторону.
    /// Возвращает отклонение от линии; nil — не на ней.
    static func offset(of fix: Fix, on candidate: Candidate) -> Double? {
        guard fix.course >= 0, fix.course.isFinite, candidate.contains(fix.point),
              let probe = probe(fix.point, on: candidate),
              courseDifference(probe.course, fix.course) <= AppConfig.routeAdoptCourseDegrees
        else { return nil }
        return probe.offset
    }

    /// Счёт фиксов подряд у одной линии.
    struct Tracker: Sendable {
        private(set) var candidateID: Int?
        private(set) var ticks = 0

        /// Фикс. Вернул id — машина доказанно едет этой линией: переходить
        /// (счёт уже сброшен). На текущей линии (ближе `routeAdoptLeaveMeters`),
        /// без курса или ни у одной линии — счёт с нуля.
        mutating func note(_ fix: Fix, candidates: [Candidate]) -> Int? {
            guard fix.deviation > AppConfig.routeAdoptLeaveMeters, fix.course >= 0, fix.course.isFinite else {
                reset()
                return nil
            }
            var best: (id: Int, offset: Double)?
            for candidate in candidates {
                guard let offset = RouteAdoption.offset(of: fix, on: candidate) else { continue }
                if best.map({ offset < $0.offset }) ?? true { best = (candidate.id, offset) }
            }
            guard let best else {
                reset()
                return nil
            }
            if best.id == candidateID {
                ticks += 1
            } else {
                candidateID = best.id
                ticks = 1
            }
            guard ticks >= AppConfig.routeAdoptTicks else { return nil }
            reset()
            return best.id
        }

        mutating func reset() {
            candidateID = nil
            ticks = 0
        }
    }

    // MARK: - Против цикла (3.8)

    /// Пауза между перестроениями, растущая, пока водитель уходит с каждой
    /// новой линии почти сразу.
    struct LoopGuard: Sendable {
        /// 0 — обычная пауза, каждая ступень вдвое дольше.
        private(set) var level = 0
        private var rebuiltAt: Date?
        /// Уход с этой линии уже учтён.
        private var leftCounted = true
        private var onLineSince: Date?

        /// Пауза до следующего перестроения, с.
        var pause: TimeInterval {
            min(AppConfig.rerouteLoopMaxPauseSeconds, AppConfig.rerouteCooldownSeconds * pow(2, Double(level)))
        }

        /// Новая линия после перестроения легла на карту.
        mutating func rebuilt(at now: Date) {
            rebuiltAt = now
            leftCounted = false
            onLineSince = now
        }

        /// Фикс: на линии ли машина и подтверждён ли съезд (`RerouteGate.observe`).
        mutating func note(onLine: Bool, confirmedOff: Bool, now: Date) {
            if confirmedOff, !leftCounted, let rebuiltAt {
                leftCounted = true
                if now.timeIntervalSince(rebuiltAt) < AppConfig.rerouteLoopQuickSeconds, pause < AppConfig.rerouteLoopMaxPauseSeconds {
                    level += 1
                }
            }
            guard onLine else {
                onLineSince = nil
                return
            }
            let since = onLineSince ?? now
            onLineSince = since
            if now.timeIntervalSince(since) >= AppConfig.rerouteLoopResetSeconds { level = 0 }
        }

        mutating func reset() { self = LoopGuard() }
    }
}
