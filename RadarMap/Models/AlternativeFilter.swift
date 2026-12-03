//
//  AlternativeFilter.swift
//  RadarMap
//
//  Какие варианты маршрута вообще показывать (М3, план 03.12): допуск по
//  Abraham, Delling, Goldberg, Werneck («Alternative routes in road
//  networks») и фронт Парето. Чистая логика — покрыта AlternativeFilterTests.
//

import CoreLocation

nonisolated enum AlternativeFilter {

    struct Candidate: Sendable {
        let path: [CLLocationCoordinate2D]
        /// Время с пробками — то же, по которому судит RouteChoice.
        let travelTime: TimeInterval
        /// nil — типы манёвров неизвестны (MKDirections).
        var hardManeuvers: Int?
        /// Где развороты, метры от старта.
        var uturns: [CLLocationDistance] = []
        /// Свои камеры (без доказанно встречных).
        var cameras = 0
        var overspeedCameras = 0
        var familiarShare = 0.0
        var closures = 0
        /// «Моя дорога» — выбор водителя: допуск мягче, фронт её не убирает.
        var isPersonal = false
    }

    enum Refusal: Equatable, Sendable {
        case slow(extra: TimeInterval)
        case overlap(share: Double, with: Int)
        case detour(ratio: Double, length: CLLocationDistance)
        case uturn(at: CLLocationDistance)
        case dominated(by: Int)

        var logText: String {
            switch self {
            case .slow(let extra): "дольше лучшего на \(Int(extra)) с"
            case .overlap(let share, let other): "общая с \(other) часть \(Int(share * 100)) %"
            case .detour(let ratio, let length): "крюк \(Int(length)) м, в \(String(format: "%.2f", ratio)) раза длиннее прямой"
            case .uturn(let at): "разворот на отличающейся части, \(Int(at)) м"
            case .dominated(let other): "проигрывает \(other) по всем осям"
            }
        }
    }

    struct Outcome: Equatable, Sendable {
        /// Допущенные индексы по возрастанию.
        let kept: [Int]
        let refused: [Int: Refusal]
    }

    static func filter(_ candidates: [Candidate]) -> Outcome {
        guard candidates.count > 1,
              let best = candidates.indices.min(by: { (candidates[$0].travelTime, $0) < (candidates[$1].travelTime, $1) })
        else { return Outcome(kept: Array(candidates.indices), refused: [:]) }
        let origin = candidates[best].path.first ?? CLLocationCoordinate2D(latitude: 0, longitude: 0)
        let plane = Plane(origin: origin)
        let lines = candidates.map { Line($0.path, plane: plane) }
        let bestTime = candidates[best].travelTime

        let bestIndex = SegmentIndex(lines[best])

        var refused: [Int: Refusal] = [:]
        var admitted = [best]
        // Своя дорога — сразу за лучшим: двойник её среди вариантов движка отсеивается, а не она.
        let order = candidates.indices.filter { $0 != best }.sorted {
            (candidates[$0].isPersonal ? 0 : 1, candidates[$0].travelTime, $0)
                < (candidates[$1].isPersonal ? 0 : 1, candidates[$1].travelTime, $1)
        }
        for i in order {
            let candidate = candidates[i]
            let extra = candidate.travelTime - bestTime
            if candidate.isPersonal {
                if candidate.travelTime > bestTime * AppConfig.routeAltPersonalTimeFactor
                    + AppConfig.routeAltPersonalTimeExtraSeconds {
                    refused[i] = .slow(extra: extra)
                } else {
                    admitted.append(i)
                }
                continue
            }
            guard candidate.travelTime <= bestTime * AppConfig.routeAltTimeFactor + AppConfig.routeAltTimeExtraSeconds else {
                refused[i] = .slow(extra: extra)
                continue
            }
            let line = lines[i]
            let hits = bestIndex.covers(line.samples)
            let share = fraction(hits)
            guard share <= AppConfig.routeAltMaxSharedShare else {
                refused[i] = .overlap(share: share, with: best)
                continue
            }
            if let refusal = localRefusal(line: line, hits: hits, uturns: candidate.uturns) {
                refused[i] = refusal
                continue
            }
            admitted.append(i)
        }

        // Фронт: лучший и своя дорога остаются всегда; убирается только тот, кого бьёт член фронта.
        let exempt = Set(admitted.filter { $0 == best || candidates[$0].isPersonal })
        let beaten = Set(admitted.filter { b in
            admitted.contains { a in a != b && beats(candidates[a], candidates[b]) }
        })
        let front = admitted.filter { exempt.contains($0) || !beaten.contains($0) }
        for b in admitted where !exempt.contains(b) && beaten.contains(b) {
            if let a = front.first(where: { $0 != b && beats(candidates[$0], candidates[b]) }) {
                refused[b] = .dominated(by: a)
            }
        }
        return Outcome(kept: admitted.filter { refused[$0] == nil }.sorted(), refused: refused)
    }

    /// `a` не хуже `b` ни по одной оси (время и манёвры — с допуском) и лучше
    /// сверх допуска хотя бы по ДВУМ: вариант, который только медленнее, —
    /// честная альтернатива и остаётся; взаимного «бьёт» не бывает.
    static func beats(_ a: Candidate, _ b: Candidate) -> Bool {
        let slack = AppConfig.routeAltParetoTimeSlackSeconds
        guard a.travelTime <= b.travelTime + slack, a.cameras <= b.cameras,
              a.familiarShare >= b.familiarShare, a.closures <= b.closures,
              a.overspeedCameras <= b.overspeedCameras else { return false }
        var axes = [a.travelTime < b.travelTime - slack, a.cameras < b.cameras,
                    a.familiarShare > b.familiarShare, a.closures < b.closures,
                    a.overspeedCameras < b.overspeedCameras].filter { $0 }.count
        switch (a.hardManeuvers, b.hardManeuvers) {
        case let (x?, y?):
            let maneuverSlack = AppConfig.routeAltParetoManeuverSlack
            guard x <= y + maneuverSlack else { return false }
            if x < y - maneuverSlack { axes += 1 }
        case (nil, nil):
            break
        default:
            // Сложность одного неизвестна — превосходство не доказано.
            return false
        }
        return axes >= 2
    }

    /// Локальная оптимальность без графа: на каждом отличающемся от лучшего
    /// куске короче `routeAltDetourMaxPieceMeters` нет крюка и разворота.
    private static func localRefusal(line: Line, hits: [Bool], uturns: [CLLocationDistance]) -> Refusal? {
        let samples = line.samples
        var start: Int?
        for k in 0...samples.count {
            let shared = k == samples.count || hits[k]
            if !shared {
                if start == nil { start = k }
                continue
            }
            guard let first = start else { continue }
            start = nil
            let from = samples[max(first - 1, 0)]
            let to = samples[min(k, samples.count - 1)]
            let length = to.along - from.along
            for at in uturns where at >= from.along && at <= to.along
                && at >= AppConfig.routeAltUturnEdgeMeters
                && at <= line.length - AppConfig.routeAltUturnEdgeMeters {
                return .uturn(at: at)
            }
            guard length >= AppConfig.routeAltDetourMinPieceMeters,
                  length < AppConfig.routeAltDetourMaxPieceMeters else { continue }
            let straight = ((to.x - from.x) * (to.x - from.x) + (to.y - from.y) * (to.y - from.y)).squareRoot()
            if length > straight * AppConfig.routeAltDetourMaxRatio {
                return .detour(ratio: straight > 0 ? length / straight : .infinity, length: length)
            }
        }
        return nil
    }

    /// Пустой путь — отличий не доказано: считаем его общим целиком.
    private static func fraction(_ hits: [Bool]) -> Double {
        guard !hits.isEmpty else { return 1 }
        return Double(hits.lazy.filter { $0 }.count) / Double(hits.count)
    }

    // MARK: - Геометрия

    /// Равноугольная плоскость в метрах вокруг старта.
    struct Plane {
        let lat0: Double
        let lon0: Double
        let metersPerLon: Double
        let metersPerLat = 111_320.0

        init(origin: CLLocationCoordinate2D) {
            lat0 = origin.latitude
            lon0 = origin.longitude
            metersPerLon = 111_320.0 * cos(origin.latitude * .pi / 180)
        }

        func project(_ c: CLLocationCoordinate2D) -> Point {
            Point(x: (c.longitude - lon0) * metersPerLon, y: (c.latitude - lat0) * metersPerLat)
        }
    }

    /// Простая пара, не SIMD2: в отладочной сборке SIMD в разы медленнее.
    struct Point {
        let x: Double
        let y: Double
    }

    struct Sample {
        let x: Double
        let y: Double
        let along: Double
    }

    /// Путь в метрах и его точки шагом `routeAltSampleMeters` (концы включительно).
    struct Line {
        let points: [Point]
        let samples: [Sample]
        let length: Double

        init(_ path: [CLLocationCoordinate2D], plane: Plane) {
            points = path.map(plane.project)
            let step = AppConfig.routeAltSampleMeters
            var samples: [Sample] = []
            samples.reserveCapacity(points.count * 2)
            var along = 0.0
            var next = 0.0
            if let first = points.first { samples.append(Sample(x: first.x, y: first.y, along: 0)); next = step }
            var a = points.first ?? Point(x: 0, y: 0)
            for i in 1..<max(points.count, 1) {
                let b = points[i]
                defer { a = b }
                let span = ((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y)).squareRoot()
                while span > 0, next <= along + span {
                    let t = (next - along) / span
                    samples.append(Sample(x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t, along: next))
                    next += step
                }
                along += span
            }
            if let last = points.last, points.count > 1, let tail = samples.last, along - tail.along > 1 {
                samples.append(Sample(x: last.x, y: last.y, along: along))
            }
            self.samples = samples
            length = along
        }
    }

    /// Отрезки линии по клеткам в два буфера: точка в буфере ищется в
    /// четырёх клетках вокруг себя — точное расстояние до отрезка, без
    /// растра. Клетки — своя хеш-таблица со списками на массивах, не словарь
    /// массивов: в отладочной сборке разница в разы.
    struct SegmentIndex {
        private let points: [Point]
        private let cell = AppConfig.routeAltBufferMeters * 2
        private var keys: [Int64] = []
        private var heads: [Int32] = []
        private var next: [Int32] = []
        private var segments: [Int32] = []
        private var shift: UInt64 = 64
        private static let empty = Int64.min

        init(_ line: Line) {
            points = line.points
            guard points.count >= 2 else { return }
            var cellOf: [Int64] = []
            var segmentOf: [Int32] = []
            cellOf.reserveCapacity(points.count * 2)
            segmentOf.reserveCapacity(points.count * 2)
            for s in 0..<(points.count - 1) {
                Self.walk(points[s], points[s + 1], cell: cell, into: &cellOf)
                while segmentOf.count < cellOf.count { segmentOf.append(Int32(s)) }
            }
            var bits = 4
            while 1 << bits < cellOf.count * 2 { bits += 1 }
            let shift = UInt64(64 - bits)
            var keys = [Int64](repeating: Self.empty, count: 1 << bits)
            var heads = [Int32](repeating: -1, count: 1 << bits)
            var next = [Int32](repeating: -1, count: cellOf.count)
            for k in cellOf.indices {
                let slot = Self.slot(of: cellOf[k], in: keys, shift: shift)
                keys[slot] = cellOf[k]
                next[k] = heads[slot]
                heads[slot] = Int32(k)
            }
            self.keys = keys
            self.heads = heads
            self.next = next
            self.shift = shift
            segments = segmentOf
        }

        /// Для каждой точки — лежит ли она в буфере линии.
        func covers(_ samples: [Sample]) -> [Bool] {
            var result = [Bool](repeating: false, count: samples.count)
            guard !keys.isEmpty else { return result }
            let keys = keys, heads = heads, next = next, segments = segments, points = points
            let shift = shift, cell = cell
            let r2 = AppConfig.routeAltBufferMeters * AppConfig.routeAltBufferMeters
            for i in 0..<samples.count {
                let p = Point(x: samples[i].x, y: samples[i].y)
                let fx = p.x / cell, fy = p.y / cell
                let cx = Int(fx.rounded(.down)), cy = Int(fy.rounded(.down))
                let nx = fx - Double(cx) < 0.5 ? cx - 1 : cx + 1
                let ny = fy - Double(cy) < 0.5 ? cy - 1 : cy + 1
                var hit = false
                var q = 0
                while !hit, q < 4 {
                    let key = Self.key(q & 1 == 0 ? cx : nx, q < 2 ? cy : ny)
                    q += 1
                    let slot = Self.slot(of: key, in: keys, shift: shift)
                    guard keys[slot] == key else { continue }
                    var k = Int(heads[slot])
                    while k >= 0 {
                        let s = Int(segments[k])
                        if Self.distanceSquared(p, points[s], points[s + 1]) <= r2 {
                            hit = true
                            break
                        }
                        k = Int(next[k])
                    }
                }
                result[i] = hit
            }
            return result
        }

        /// Слот клетки (линейное пробирование): её собственный или первый пустой.
        private static func slot(of key: Int64, in keys: [Int64], shift: UInt64) -> Int {
            let mask = keys.count - 1
            var slot = Int((UInt64(bitPattern: key) &* 0x9E37_79B9_7F4A_7C15) >> shift)
            while keys[slot] != key, keys[slot] != empty { slot = (slot + 1) & mask }
            return slot
        }

        /// Все клетки, которые задевает отрезок (обход Amanatides–Woo).
        private static func walk(_ from: Point, _ to: Point, cell: Double, into cells: inout [Int64]) {
            let a = Point(x: from.x / cell, y: from.y / cell)
            let b = Point(x: to.x / cell, y: to.y / cell)
            var x = Int(a.x.rounded(.down)), y = Int(a.y.rounded(.down))
            let ex = Int(b.x.rounded(.down)), ey = Int(b.y.rounded(.down))
            guard x != ex || y != ey else {
                cells.append(key(x, y))
                return
            }
            let dx = b.x - a.x, dy = b.y - a.y
            let stepX = dx > 0 ? 1 : -1, stepY = dy > 0 ? 1 : -1
            var tMaxX = dx != 0 ? ((dx > 0 ? Double(x + 1) : Double(x)) - a.x) / dx : .infinity
            var tMaxY = dy != 0 ? ((dy > 0 ? Double(y + 1) : Double(y)) - a.y) / dy : .infinity
            let tDeltaX = dx != 0 ? 1 / abs(dx) : .infinity
            let tDeltaY = dy != 0 ? 1 / abs(dy) : .infinity
            cells.append(key(x, y))
            var left = abs(ex - x) + abs(ey - y)
            while left > 0 {
                if tMaxX < tMaxY { x += stepX; tMaxX += tDeltaX } else { y += stepY; tMaxY += tDeltaY }
                cells.append(key(x, y))
                left -= 1
            }
        }

        private static func key(_ x: Int, _ y: Int) -> Int64 {
            (Int64(y) << 32) | (Int64(x) & 0xFFFF_FFFF)
        }

        private static func distanceSquared(_ p: Point, _ a: Point, _ b: Point) -> Double {
            let abx = b.x - a.x, aby = b.y - a.y, apx = p.x - a.x, apy = p.y - a.y
            let len = abx * abx + aby * aby
            let t = len > 0 ? min(1, max(0, (apx * abx + apy * aby) / len)) : 0
            let dx = apx - abx * t, dy = apy - aby * t
            return dx * dx + dy * dy
        }
    }
}
