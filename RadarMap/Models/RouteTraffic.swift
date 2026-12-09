//
//  RouteTraffic.swift
//  RadarMap
//
//  Пробки НА ЛИНИИ маршрута (25.D, 21.10): участки «медленно» и «стоим»
//  перекрашивают саму линию, как у навигаторов, а не лежат рядом тонкой
//  ниткой. Совпадение — то же, что у времени в пути (TrafficSnapshot.delay):
//  место ≤ 18 м и направление ≤ 35°, поэтому пробка на встречной полосе
//  проспекта нашу линию не красит. Свободное ребро линию не трогает: маршрут
//  остаётся синим (Theme.route), а зелёный — «в норме», не «твой путь».
//
//  Шаг — 25 м, как у задержки; участок короче `minMeters` отбрасывается —
//  одиночное медленное ребро на перекрёстке мигало бы пятном.
//
//  Покрытие (6.3, docs/traffic_coverage_2026-12-04.md): цвет линии зависит
//  от того, какую долю маршрута покрыли живые рёбра now.json. ≥ 60 % — как
//  было; 20–60 % — живые «медленно»/«стоим» и бледное «обычно в этот час»
//  там, где живых нет; < 20 % — только живое «стоим» и бледное «обычно».
//  «Нет данных» — отдельное состояние шага, и оно никогда не «свободно»:
//  свободный живой шаг не берёт «обычно» поверх, а шаг без данных — берёт.
//  С 09.12 линия маршрута зовёт без «обычно» (usual: nil): бурый участок на
//  синем читался пробкой; «обычно» осталось на улицах обзора.
//
//  Только картинка: ни предупреждения, ни ETA отсюда не читаются.
//  Чистая логика, покрыта RouteTrafficTests и RouteTrafficCoverageTests.
//

import CoreLocation
import Foundation

nonisolated enum RouteTraffic {

    /// Кусок линии с уровнем: 2 — медленно, 3 — пробка.
    struct Piece: Equatable, Sendable {
        let level: Int
        var coordinates: [CLLocationCoordinate2D]
        /// Где кусок лежит на линии: метры от её начала (27.A — краска
        /// окна у машины берёт пробки по месту на линии, а не по точкам).
        var from: Double = 0
        var to: Double = 0
        /// «Обычно в этот час» (профиль), а не живые данные: бледнее.
        var usual = false

        static func == (l: Piece, r: Piece) -> Bool {
            l.level == r.level && l.usual == r.usual && l.coordinates.count == r.coordinates.count
                && zip(l.coordinates, r.coordinates).allSatisfy {
                    $0.latitude == $1.latitude && $0.longitude == $1.longitude
                }
        }
    }

    static let stepMeters = 25.0

    // MARK: - Покрытие (6.3)

    /// Насколько маршрут покрыт живыми данными.
    enum Coverage: Equatable, Sendable {
        /// ≥ `routeTrafficFullCoverage`: как до 6.3 — только живые.
        case full
        /// Между порогами: живые и бледное «обычно» там, где живых нет.
        case partial
        /// < `routeTrafficPartialCoverage`: живое «стоим» и бледное «обычно».
        case sparse

        static func of(liveShare: Double) -> Coverage {
            if liveShare >= AppConfig.routeTrafficFullCoverage { return .full }
            if liveShare >= AppConfig.routeTrafficPartialCoverage { return .partial }
            return .sparse
        }
    }

    /// Цвет пробок у времени прибытия (Е.4): только при покрытии живыми не
    /// ниже нижнего порога — «обычно» по догадке модели не красит время.
    static func tintsTime(liveCoverage: Double?) -> Bool {
        Coverage.of(liveShare: liveCoverage ?? 0) != .sparse
    }

    /// Что известно о шаге линии.
    enum Step: Equatable, Sendable {
        /// Ни живых, ни «обычно» — линия своего цвета. Не «свободно».
        case noData
        /// Живое ребро: едут свободно — линия своего цвета.
        case free
        /// Живое «медленно» (2) или «стоим» (3).
        case live(Int)
        /// «Обычно в этот час» (2 или 3), живых нет.
        case usual(Int)

        /// Кусок линии с этим шагом: уровень и «обычно»; nil — линию не красит.
        var paint: (level: Int, usual: Bool)? {
            switch self {
            case .noData, .free: return nil
            case .live(let level): return (level, false)
            case .usual(let level): return (level, true)
            }
        }
    }

    /// Правило 6.3 для одного шага. `live`/`usual` — уровень совпавшего ребра
    /// (1…3) или nil, если ребра нет.
    static func step(live: Int?, usual: Int?, coverage: Coverage) -> Step {
        if let live {
            switch live {
            case 3: return .live(3)
            case 2: return coverage == .sparse ? .free : .live(2)
            default: return .free
            }
        }
        guard coverage != .full, let usual, (2...3).contains(usual) else { return .noData }
        return .usual(usual)
    }

    /// Пробки линии маршрута по правилу 6.3 и доля линии под живыми рёбрами.
    /// `usual` — рёбра «обычно в этот час» (TrafficLines.edges(usual:)).
    static func linePieces(along route: [CLLocationCoordinate2D], live: TrafficSnapshot?,
                           usual: TrafficSnapshot?,
                           minMeters: Double = AppConfig.routeTrafficMinMeters,
                           cumulative: [Double]? = nil) -> (pieces: [Piece], liveShare: Double) {
        let liveEdges = live.flatMap { $0.edges.isEmpty ? nil : $0 }
        let usualEdges = usual.flatMap { $0.edges.isEmpty ? nil : $0 }
        guard route.count >= 2, liveEdges != nil || usualEdges != nil else { return ([], 0) }
        let measured = cumulative.flatMap { $0.count == route.count ? $0 : nil }

        struct Sample {
            let a: CLLocationCoordinate2D, b: CLLocationCoordinate2D, mid: CLLocationCoordinate2D
            let course: Double, from: Double, to: Double, length: Double
            let live: Int?
        }
        var samples: [Sample] = []
        var total = 0.0, covered = 0.0, walked = 0.0
        for (i, (p, q)) in zip(route, route.dropFirst()).enumerated() {
            let length = GeoMath.fastDistance(p.latitude, p.longitude, q.latitude, q.longitude)
            let start = measured?[i] ?? walked
            let span = measured.map { $0[i + 1] - $0[i] } ?? length
            walked += length
            guard length > 0.5 else { continue }
            let course = GeoMath.bearing(from: p, to: q)
            let steps = max(1, Int((length / stepMeters).rounded(.up)))
            func at(_ t: Double) -> CLLocationCoordinate2D {
                CLLocationCoordinate2D(latitude: p.latitude + (q.latitude - p.latitude) * t,
                                       longitude: p.longitude + (q.longitude - p.longitude) * t)
            }
            let step = length / Double(steps)
            for s in 0..<steps {
                let t0 = Double(s) / Double(steps), t1 = Double(s + 1) / Double(steps)
                let mid = at((t0 + t1) / 2)
                let level = liveEdges?.matchingEdge(at: mid, course: course)?.level
                total += step
                if level != nil { covered += step }
                samples.append(Sample(a: at(t0), b: at(t1), mid: mid, course: course,
                                      from: start + span * t0, to: start + span * t1, length: step, live: level))
            }
        }
        let share = total > 0 ? covered / total : 0
        let coverage = Coverage.of(liveShare: share)

        var out: [Piece] = []
        var current: Piece?
        var currentLength = 0.0
        func close() {
            if let piece = current, piece.coordinates.count >= 2, currentLength >= minMeters {
                out.append(piece)
            }
            current = nil
            currentLength = 0
        }
        for sample in samples {
            // «Обычно» спрашиваем только там, где живые шаг не решили.
            let usualLevel = sample.live == nil && coverage != .full
                ? usualEdges?.matchingEdge(at: sample.mid, course: sample.course)?.level : nil
            let paint = step(live: sample.live, usual: usualLevel, coverage: coverage).paint
            if paint?.level != current?.level || paint?.usual != current?.usual { close() }
            guard let paint else { continue }
            if current == nil {
                current = Piece(level: paint.level, coordinates: [sample.a], from: sample.from, usual: paint.usual)
            }
            current?.coordinates.append(sample.b)
            current?.to = sample.to
            currentLength += sample.length
        }
        close()
        return (out, share)
    }

    /// `cumulative` — пройденное по линии до каждой точки (длины
    /// EngineMapPresentation.RouteIndex): с ним `from`/`to` кусков — в той же
    /// мере, что и срез линии у машины; без него — своя быстрая оценка.
    /// `levels` — какие уровни собирать: линия маршрута — только «медленно»
    /// и «стоим» (свободно её не трогает); полоса хода маршрута (29.B) —
    /// и «свободно», чтобы отличить зелёное от «данных нет».
    static func pieces(along route: [CLLocationCoordinate2D], snapshot: TrafficSnapshot,
                       minMeters: Double = AppConfig.routeTrafficMinMeters,
                       cumulative: [Double]? = nil,
                       levels: ClosedRange<Int> = 2...3) -> [Piece] {
        guard route.count >= 2, !snapshot.edges.isEmpty else { return [] }
        let measured = cumulative.flatMap { $0.count == route.count ? $0 : nil }
        var out: [Piece] = []
        var current: Piece?
        var currentLength = 0.0

        func close() {
            if let piece = current, piece.coordinates.count >= 2, currentLength >= minMeters {
                out.append(piece)
            }
            current = nil
            currentLength = 0
        }

        var walked = 0.0
        for (i, (p, q)) in zip(route, route.dropFirst()).enumerated() {
            let length = GeoMath.fastDistance(p.latitude, p.longitude, q.latitude, q.longitude)
            let start = measured?[i] ?? walked
            let span = measured.map { $0[i + 1] - $0[i] } ?? length
            walked += length
            guard length > 0.5 else { continue }
            let course = GeoMath.bearing(from: p, to: q)
            let steps = max(1, Int((length / stepMeters).rounded(.up)))
            func at(_ t: Double) -> CLLocationCoordinate2D {
                CLLocationCoordinate2D(latitude: p.latitude + (q.latitude - p.latitude) * t,
                                       longitude: p.longitude + (q.longitude - p.longitude) * t)
            }
            for s in 0..<steps {
                let t0 = Double(s) / Double(steps), t1 = Double(s + 1) / Double(steps)
                let level = snapshot.matchingEdge(at: at((t0 + t1) / 2), course: course)
                    .map(\.level).flatMap { levels.contains($0) ? $0 : nil }
                if level != current?.level { close() }
                guard let level else { continue }
                if current == nil {
                    current = Piece(level: level, coordinates: [at(t0)], from: start + span * t0)
                }
                current?.coordinates.append(at(t1))
                current?.to = start + span * t1
                currentLength += length / Double(steps)
            }
        }
        close()
        return out
    }
}
