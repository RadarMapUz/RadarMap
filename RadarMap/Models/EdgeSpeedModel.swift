//
//  EdgeSpeedModel.swift
//  RadarMap
//
//  Одна модель времени (план 03.12, М1): время маршрута — сумма по рёбрам OSM
//  из аннотаций OSRM, скорость ребра — одна формула со сглаживанием к опорной:
//
//    v = (n·v_набл + k·v_опорн) / (n + k)
//
//  n — вес живого наблюдения now.json: `edgeLiveWeight` × exp(−возраст / 10 мин),
//  где возраст — на момент, когда до ребра доедем (живое через полчаса пути —
//  почти опорная). Опорная — час недели из profile.json, без него — файл
//  «обычно» часа, без него — скорость графа по аннотации. Время ребра —
//  длина / v: сумма времён и есть гармоническое среднее скоростей.
//
//  Пробка ищется по паре узлов: концы отрезка геометрии OSRM, округлённые до
//  1e-5° так же, как сервер пишет now.json (round(x, 5)), направленно u→v.
//  Нет точного совпадения — прежнее правило места и курса (≤ 18 м, ≤ 35°).
//
//  Опорная берётся по часу недели в момент проезда ребра (t₀ + накопленное
//  время), а не по часу выезда (М5): путь 7:40–8:20 во второй половине едет
//  по слоту 8:00. «Выехать в…» — тот же проход с другим t₀; рёбра наборов от
//  t₀ не зависят и ищутся один раз (`Matches`).
//
//  Чистая логика, время — параметром; покрыто EdgeSpeedModelTests.
//

import CoreLocation
import Foundation

nonisolated enum EdgeSpeedModel {

    /// Направленное ребро: концы в целых 1e-5°.
    struct Key: Hashable, Sendable {
        let from: Int64
        let to: Int64
    }

    static func key(_ a: CLLocationCoordinate2D, _ b: CLLocationCoordinate2D) -> Key {
        Key(from: node(a), to: node(b))
    }

    static func node(_ c: CLLocationCoordinate2D) -> Int64 {
        grid(c.longitude) << 32 | (grid(c.latitude) & 0xFFFF_FFFF)
    }

    /// Целые 1e-5° так же, как Python round(x, 5): по точному двоичному
    /// значению. Почти ровная половина решается печатью (printf округляет точно).
    static func grid(_ value: Double) -> Int64 {
        let scaled = value * 1e5
        guard abs(scaled - scaled.rounded(.down) - 0.5) < 1e-6 else { return Int64(scaled.rounded()) }
        let text = String(format: "%.5f", value).replacingOccurrences(of: ".", with: "")
        return Int64(text) ?? Int64(scaled.rounded())
    }

    /// Скорость ребра по формуле, м/с (или км/ч — единицы как на входе).
    static func speed(observed: Double?, weight n: Double, reference: Double,
                      k: Double = AppConfig.edgeReferenceWeight) -> Double {
        guard let observed, n > 0 else { return reference }
        return (n * observed + k * reference) / (n + k)
    }

    /// Вес живого ребра возраста `age` секунд.
    static func liveWeight(age: TimeInterval) -> Double {
        AppConfig.edgeLiveWeight * exp(-max(0, age) / AppConfig.edgeLiveDecaySeconds)
    }

    // MARK: - Маршрут по рёбрам

    /// Отрезки геометрии маршрута с длиной и временем графа из `annotation`.
    struct Route: Sendable {
        let points: [CLLocationCoordinate2D]
        let keys: [Key]
        let lengths: [Double]
        let graphSeconds: [Double]
        /// Штрафы узлов графа (повороты, светофоры): `duration` маршрута минус
        /// сумма рёбер — в аннотациях их нет.
        let nodeSeconds: Double
        let totalLength: Double
        let totalGraph: Double

        /// nil — аннотаций нет или их число не сходится с геометрией.
        init?(points: [CLLocationCoordinate2D], distances: [Double], durations: [Double], duration: Double) {
            guard points.count >= 2, distances.count == points.count - 1, durations.count == distances.count,
                  duration.isFinite, duration >= 0 else { return nil }
            var keys: [Key] = []
            keys.reserveCapacity(distances.count)
            let nodes = points.map(EdgeSpeedModel.node)
            for i in 0..<distances.count {
                guard distances[i].isFinite, distances[i] >= 0, durations[i].isFinite, durations[i] >= 0 else { return nil }
                keys.append(Key(from: nodes[i], to: nodes[i + 1]))
            }
            self.points = points
            self.keys = keys
            self.lengths = distances
            self.graphSeconds = durations
            let graph = durations.reduce(0, +)
            self.totalGraph = graph
            self.totalLength = distances.reduce(0, +)
            self.nodeSeconds = max(0, duration - graph)
        }

        /// Отрезок и доля его остатка после `traveled` метров по линии длиной
        /// `lineLength` (длины линии и аннотаций чуть расходятся — по доле).
        func position(traveled: Double, lineLength: Double) -> (index: Int, rest: Double) {
            guard totalLength > 0, lineLength > 0 else { return (0, 1) }
            let target = min(max(0, traveled / lineLength), 1) * totalLength
            var acc = 0.0
            for i in lengths.indices {
                let next = acc + lengths[i]
                if next > target {
                    return (i, lengths[i] > 0 ? (next - target) / lengths[i] : 1)
                }
                acc = next
            }
            return (lengths.count, 0)
        }
    }

    /// Откуда скорости: только свежие наборы (проверяет вызывающий).
    struct Sources: Sendable {
        var live: TrafficSnapshot?
        var profile: TrafficProfile?
        var typical: [TypicalTraffic.Bucket: TrafficSnapshot] = [:]
        var calendar = TypicalTraffic.tashkent
    }

    struct Estimate: Equatable, Sendable {
        /// Время остатка без темпа: рёбра + штрафы узлов, с.
        let seconds: Double
        /// Часть, к которой прикладывается личный темп: опорная доля рёбер и узлы.
        let pacedSeconds: Double
        /// Время графа той же части пути (рёбра + узлы), с.
        let graphSeconds: Double
        /// Сколько изменили живые наблюдения против опорной, с.
        let liveSeconds: Double
        /// Метры в живом горизонте и из них — под живым ребром.
        let liveSpan: Double
        let liveMeasured: Double
        let usedLive: Bool
        let usedReference: Bool
        /// Отрезков, совпавших с живым ребром по ключу и по месту.
        let liveByKey: Int
        let liveByPlace: Int
    }

    /// Номера рёбер профиля и живого набора по отрезкам маршрута, -1 — нет.
    /// Годны только для тех же `Sources`, с которыми найдены.
    struct Matches: Sendable {
        let profile: [Int32]
        let live: [Int32]
        let liveByKey: [Bool]
    }

    static func matches(_ route: Route, sources: Sources) -> Matches {
        let count = route.lengths.count
        var profile = [Int32](repeating: -1, count: count)
        var live = [Int32](repeating: -1, count: count)
        var liveByKey = [Bool](repeating: false, count: count)
        for i in 0..<count {
            if let snapshot = sources.profile?.snapshot, let hit = lookup(route, snapshot, i) {
                profile[i] = Int32(hit.index)
            }
            if let snapshot = sources.live, let hit = lookup(route, snapshot, i) {
                live[i] = Int32(hit.index)
                liveByKey[i] = hit.byKey
            }
        }
        return Matches(profile: profile, live: live, liveByKey: liveByKey)
    }

    /// Ребро набора под отрезком `i`: по паре узлов, иначе по месту и курсу.
    private static func lookup(_ route: Route, _ snapshot: TrafficSnapshot, _ i: Int) -> (index: Int, byKey: Bool)? {
        if let index = snapshot.index(of: route.keys[i]) { return (index, true) }
        let p = route.points[i], q = route.points[i + 1]
        let middle = CLLocationCoordinate2D(latitude: (p.latitude + q.latitude) / 2,
                                            longitude: (p.longitude + q.longitude) / 2)
        return snapshot.matchingIndex(at: middle, course: GeoMath.bearing(from: p, to: q)).map { ($0, false) }
    }

    /// Время пути от отрезка `start` (его доля `rest`) до конца, выезд `departure`.
    /// `matches` — найденные заранее рёбра тех же `sources` (несколько t₀ подряд).
    static func estimate(_ route: Route, start: Int = 0, rest: Double = 1, departure: Date, now: Date,
                         sources: Sources, matches: Matches? = nil) -> Estimate {
        let k = AppConfig.edgeReferenceWeight
        let live = sources.live
        let liveAge = live.map { now.timeIntervalSince($0.generated) } ?? 0
        let start0 = departure.timeIntervalSince1970, nowT = now.timeIntervalSince1970
        let horizon = nowT + AppConfig.trafficTimeAheadLiveSeconds
        let zone = Double(sources.calendar.timeZone.secondsFromGMT(for: departure))
        var slotCache: (hour: TimeInterval, mix: (Int, Int))?
        func mix(at t: TimeInterval) -> TrafficProfile.Mix {
            let hour = ((t + zone) / 3600).rounded(.down) * 3600 - zone
            if slotCache?.hour != hour {
                slotCache = (hour, (TrafficProfile.weekSlot(Date(timeIntervalSince1970: hour), calendar: sources.calendar),
                                    TrafficProfile.weekSlot(Date(timeIntervalSince1970: hour + 3600),
                                                            calendar: sources.calendar)))
            }
            return TrafficProfile.Mix(current: slotCache!.mix.0, next: slotCache!.mix.1, alpha: (t - hour) / 3600)
        }
        var typicalCache: (until: Date, file: TrafficSnapshot?)?
        func typicalFile(at moment: Date) -> TrafficSnapshot? {
            if let typicalCache, moment < typicalCache.until { return typicalCache.file }
            let file = sources.typical[TypicalTraffic.bucket(for: moment, calendar: sources.calendar)]
            let until = sources.calendar.dateInterval(of: .hour, for: moment)?.end ?? moment.addingTimeInterval(3600)
            typicalCache = (until, file)
            return file
        }
        let cached = matches.flatMap { $0.profile.count == route.lengths.count ? $0 : nil }
        let cachedProfile = cached?.profile, cachedLive = cached?.live, cachedByKey = cached?.liveByKey
        func lookup(_ snapshot: TrafficSnapshot, _ i: Int, byKey: inout Bool) -> Int? {
            guard let hit = Self.lookup(route, snapshot, i) else { return nil }
            byKey = hit.byKey
            return hit.index
        }
        func profileIndex(_ profile: TrafficProfile, _ i: Int) -> Int? {
            guard let cachedProfile else { var key = false; return lookup(profile.snapshot, i, byKey: &key) }
            return cachedProfile[i] >= 0 ? Int(cachedProfile[i]) : nil
        }
        func liveIndex(_ live: TrafficSnapshot, _ i: Int, byKey: inout Bool) -> Int? {
            guard let cachedLive, let cachedByKey else { return lookup(live, i, byKey: &byKey) }
            byKey = cachedByKey[i]
            return cachedLive[i] >= 0 ? Int(cachedLive[i]) : nil
        }

        var elapsed = 0.0, seconds = 0.0, paced = 0.0, graph = 0.0, liveDelta = 0.0
        var liveSpan = 0.0, liveMeasured = 0.0, byKey = 0, byPlace = 0
        var usedReference = false
        let nodeShare = route.totalGraph > 0 ? route.nodeSeconds / route.totalGraph : 0
        let first = max(0, start)
        let lengths = route.lengths, graphSeconds = route.graphSeconds
        let profile = sources.profile
        let minSpeed = AppConfig.edgeMinKmh / 3.6, minWeight = AppConfig.edgeLiveMinWeight
        for i in first..<lengths.count {
            let share = i == first ? min(max(rest, 0), 1) : 1
            let length = lengths[i] * share
            let g = graphSeconds[i] * share
            graph += g
            guard length > 0.5, g > 0 else {
                seconds += g; paced += g; elapsed += g * (1 + nodeShare)
                continue
            }
            let moment = start0 + elapsed
            let graphSpeed = length / g
            var reference = graphSpeed
            var key = false
            if let profile {
                usedReference = true
                if let index = profileIndex(profile, i) {
                    reference = profile.speed(edge: index, mix: mix(at: moment)) / 3.6
                }
            } else if !sources.typical.isEmpty, let file = typicalFile(at: Date(timeIntervalSince1970: moment)) {
                usedReference = true
                if let index = lookup(file, i, byKey: &key) { reference = file.edges[index].kmh / 3.6 }
            }
            reference = min(max(reference, minSpeed), graphSpeed)
            var weight = 0.0, observed: Double?
            if let live {
                let ahead = moment - nowT
                if moment <= horizon { liveSpan += length }
                let mayMatch = cachedLive.map { $0[i] >= 0 } ?? true
                let n = mayMatch ? liveWeight(age: liveAge + max(0, ahead)) : 0
                if n >= minWeight, let index = liveIndex(live, i, byKey: &key) {
                    weight = n
                    observed = max(live.edges[index].kmh / 3.6, minSpeed)
                    if key { byKey += 1 } else { byPlace += 1 }
                    if moment <= horizon { liveMeasured += length }
                }
            }
            // Быстрее графа не едем: свободное ребро ETA не ускоряет (как и до М1).
            let v = min(speed(observed: observed, weight: weight, reference: reference, k: k), graphSpeed)
            let t = length / v
            seconds += t
            paced += t * k / (weight + k)
            liveDelta += t - length / reference
            elapsed += t + g * nodeShare
        }
        let nodes = graph * nodeShare
        return Estimate(seconds: seconds + nodes, pacedSeconds: paced + nodes, graphSeconds: graph + nodes,
                        liveSeconds: liveDelta, liveSpan: liveSpan, liveMeasured: liveMeasured,
                        usedLive: live != nil, usedReference: usedReference, liveByKey: byKey, liveByPlace: byPlace)
    }
}

extension EdgeSpeedModel.Estimate {
    /// Разница с графом `graph` в виде задержки пробками (подпись и цвет варианта).
    func delay(graph: TimeInterval) -> TrafficForecast.Delay? {
        let source: TrafficForecast.Source
        switch (usedLive, usedReference) {
        case (true, true): source = .mixed
        case (true, false): source = .live
        case (false, true): source = .typical
        case (false, false): return nil
        }
        return TrafficForecast.Delay(seconds: seconds - graph, source: source, liveSeconds: liveSeconds,
                                     liveMeasuredShare: TrafficForecast.share(measured: liveMeasured, of: liveSpan))
    }
}
