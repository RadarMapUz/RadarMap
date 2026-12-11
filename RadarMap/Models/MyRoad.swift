//
//  MyRoad.swift
//  RadarMap
//
//  «Моя дорога» (план 19.10, 24.4): вариант маршрута домой и на работу тем
//  путём, которым водитель ездит сам. Владелец 21.10: «каждый день по своей
//  дороге возвращаюсь домой, а он предлагает другой вариант».
//
//  Почему так вышло: движок отдаёт два-три своих варианта, и привычного
//  среди них может не быть вовсе; «Знакомый» искался по трекам, а треки
//  живут неделю. Путь же водителя уже лежит на телефоне — линия варианта
//  CommuteProfile (45 дней, ≤ 600 вершин). Здесь из неё выбираются немногие
//  опорные точки (via) для обычного запроса к своему OSRM, и проверяется,
//  что вышедший маршрут — та же дорога, а не петля через опорную точку.
//
//  Правила:
//    * опорных точек немного (до 8): после поворотов линии, на отрезке, где
//      точка не ляжет на перекрёсток, и на длинных прямых — чтобы движок не
//      ушёл на параллельную улицу; не на коротких хвостах;
//    * ни одной опорной точки ближе `myRoadPrivacyMeters` к дому и к работе:
//      запрос к своему серверу маршрутов — тот же, что и всегда, но лишней
//      точки рядом с подъездом в нём быть не должно;
//    * маршрут длиннее линии на `myRoadMaxExtraShare` — отказ: так выглядит
//      разворот у опорной точки, легшей на встречную проезжую часть;
//    * вариант движка, уже идущий своей дорогой, помечается сам — второй
//      такой же не строится и не показывается;
//    * время — по своим поездкам этим путём в этот час (как у «призрака»),
//      плюс пробки толпы сверх своего обычного.
//
//  Чистая логика — MyRoadTests.
//

import CoreLocation
import Foundation
import simd

nonisolated enum MyRoad {

    /// Привязка опорной точки к оси реальной дороги (через `LimitIndex` на
    /// телефоне): сырая точка GPS со сдвигом в сторону двора садится прямо на
    /// ось проспекта с его курсом, а дворовые проезды (`.service`/`.pedestrian`)
    /// отбрасываются.
    typealias RoadSnap = @Sendable (CLLocationCoordinate2D, Double)
        -> (coordinate: CLLocationCoordinate2D, bearing: Int, cls: RoadClass)?

    /// Куда OSRM реально привязал точку запроса (`waypoints` в ответе).
    struct SnappedWaypoint: Equatable, Sendable {
        let name: String
        let distance: Double
    }

    /// Опорная точка запроса: где и в какую сторону по ней ехать.
    struct Via: Equatable, Sendable {
        let latitude: Double
        let longitude: Double
        /// Курс по линии, 0–359°: OSRM берёт дорогу этого направления, а не
        /// встречную проезжую часть того же проспекта.
        let bearing: Int
        /// Метров по остатку линии от точки старта.
        let along: Double
        /// Точка уже посажена на ось реальной дороги через `RoadSnap` — OSRM
        /// получает тесный радиус (`myRoadViaSnappedRadiusMeters`).
        var isSnapped: Bool = false

        var coordinate: CLLocationCoordinate2D {
            CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
        }
    }

    /// Что нужно для «Моей дороги» к этой цели.
    struct Plan: Sendable {
        let direction: Commute.Direction
        let variant: CommuteProfile.Variant
        /// Где на линии варианта начинается сегодняшний путь (проекция старта), м.
        let fromAlong: Double
        /// Насколько старт в стороне от линии, м (подъезд к ней).
        let startOffset: Double
        /// Остаток линии от проекции старта до конца.
        let line: [CLLocationCoordinate2D]
        let lineLength: Double
        let via: [Via]
        /// Сдвиг журнала точности направления (CommuteAccuracy.biasFactor,
        /// 24.2) — тот же, что у призрака в пути: «Моя дорога 26 мин» на
        /// плашке и прибытие по дороге не должны расходиться.
        var bias: Double = 1
        /// Остальные годные пути этого направления (3.6): машина может поехать
        /// любым из них, и это её дорога, а не повод перестраиваться.
        var siblings: [CommuteProfile.Variant] = []
        /// Цель и места, от которых опорные точки держатся на
        /// `myRoadPrivacyMeters` (3.6, 3.7: план заново от машины). Только в
        /// памяти телефона — в запрос уходят одни опорные точки.
        var destination: CLLocationCoordinate2D?
        var avoid: [CLLocationCoordinate2D] = []
        /// Привязка опорных точек к оси дороги для повторного планирования (`replan`).
        var snap: RoadSnap? = nil

        /// Поездок этим путём в профиле (45 дней).
        var trips: Int { variant.rows.count }
        /// Все пути направления: выбранный первым.
        var lines: [CommuteProfile.Variant] { [variant] + siblings }
    }

    /// Почему своей дороги нет или маршрут через опорные точки не принят —
    /// для строки журнала (3.4): тихий отказ «просто быстрый» не разобрать.
    enum Refusal: Error, Equatable, Sendable {
        /// Ни у одного пути направления нет `myRoadMinRows` поездок.
        case fewRows(Int)
        /// Пути есть, но ни один не кончается у цели.
        case notToDestination
        /// Старт дальше `myRoadStartMeters` от ближайшего пути, м.
        case farFromLine(Double)
        /// Остаток пути от старта короче `myRoadMinLineMeters`.
        case shortLine(Double)
        /// Маршрут длиннее линии больше чем на `myRoadMaxExtraShare` (доля).
        case tooLong(Double)
        /// Перекрытие с линией (туда, обратно) меньше `commuteRouteOverlap`.
        case overlap(Double, Double)
        /// Петля / объезд квартала (путь вернулся к себе через `length` м).
        case loop(length: Double, latitude: Double, longitude: Double)
        /// Непрерывный съезд с линии водителя (например, объезд через махаллю).
        case excursion(length: Double, latitude: Double, longitude: Double)

        var logText: String {
            switch self {
            case .fewRows(let rows): return "строк меньше \(AppConfig.myRoadMinRows) (\(rows))"
            case .notToDestination: return "ни один путь не кончается у цели"
            case .farFromLine(let meters): return "далеко от линии: \(Int(meters)) м"
            case .shortLine(let meters): return "остаток линии \(Int(meters)) м"
            case .tooLong(let share): return String(format: "длиннее линии на %.0f %%", share * 100)
            case .overlap(let there, let back): return String(format: "перекрытие %.2f / %.2f", there, back)
            case .loop(let length, _, _): return "петля \(Int(length)) м"
            case .excursion(let length, _, _): return "съезд с линии \(Int(length)) м"
            }
        }
    }

    /// Время своей дорогой «сейчас»: обычное в этот час плюс пробки сверх него.
    struct Estimate: Equatable, Sendable {
        let seconds: TimeInterval
        let jamSeconds: TimeInterval
    }

    // MARK: - Цель

    /// Цель — дом или работа: ближе `myRoadPlaceMeters` к одному из них.
    /// Оба рядом — тот, что ближе.
    static func direction(destination: CLLocationCoordinate2D,
                          home: CLLocationCoordinate2D, work: CLLocationCoordinate2D) -> Commute.Direction? {
        let toHome = GeoMath.fastDistance(destination.latitude, destination.longitude, home.latitude, home.longitude)
        let toWork = GeoMath.fastDistance(destination.latitude, destination.longitude, work.latitude, work.longitude)
        let limit = AppConfig.myRoadPlaceMeters
        if toHome <= limit, toHome <= toWork { return .toHome }
        if toWork <= limit { return .toWork }
        return nil
    }

    // MARK: - План

    /// План для маршрута `source → destination` по вариантам ОДНОГО
    /// направления: вариант с `myRoadMinRows` поездками, кончающийся у цели,
    /// со стартом не дальше `myRoadStartMeters` от линии. Из нескольких —
    /// по `pick` (тот, которым ездят в этот час; без `now` — где поездок
    /// больше). `preferring` — этот путь первым (машина уже едет им, 3.6).
    /// nil — своей дороги нет.
    static func plan(variants: [CommuteProfile.Variant], direction: Commute.Direction,
                     source: CLLocationCoordinate2D, destination: CLLocationCoordinate2D,
                     home: CLLocationCoordinate2D, work: CLLocationCoordinate2D,
                     now: Date? = nil, calendar: Calendar = .current,
                     preferring: UUID? = nil, snap: RoadSnap? = nil) -> Plan? {
        if case .success(let plan) = attempt(variants: variants, direction: direction, source: source,
                                             destination: destination, home: home, work: work,
                                             now: now, calendar: calendar, preferring: preferring, snap: snap) {
            return plan
        }
        return nil
    }

    /// То же, что `plan`, но с причиной отказа — для журнала (3.4).
    static func attempt(variants: [CommuteProfile.Variant], direction: Commute.Direction,
                        source: CLLocationCoordinate2D, destination: CLLocationCoordinate2D,
                        home: CLLocationCoordinate2D, work: CLLocationCoordinate2D,
                        now: Date? = nil, calendar: Calendar = .current,
                        preferring: UUID? = nil, snap: RoadSnap? = nil) -> Result<Plan, Refusal> {
        let driven = variants.filter { $0.rows.count >= AppConfig.myRoadMinRows && $0.line.count >= 4 }
        guard !driven.isEmpty else { return .failure(.fewRows(variants.map(\.rows.count).max() ?? 0)) }
        let usable = driven.filter { variant in
            guard let end = variant.coordinates.last else { return false }
            return GeoMath.fastDistance(end.latitude, end.longitude, destination.latitude, destination.longitude)
                <= AppConfig.commuteRouteFinishMeters
        }
        guard !usable.isEmpty else { return .failure(.notToDestination) }
        var ordered = pick(usable, now: now, calendar: calendar)
        if let preferring, let index = ordered.firstIndex(where: { $0.id == preferring }) {
            ordered.insert(ordered.remove(at: index), at: 0)
        }
        var refusal = Refusal.farFromLine(.infinity)
        for variant in ordered {
            let coordinates = variant.coordinates
            let frame = CommuteProfile.Frame(latitude: coordinates[0].latitude)
            let xy = coordinates.map { frame.xy($0.latitude, $0.longitude) }
            let start = project(frame.xy(source.latitude, source.longitude), onto: xy)
            guard start.offset <= AppConfig.myRoadStartMeters else {
                if case .farFromLine(let best) = refusal, start.offset < best { refusal = .farFromLine(start.offset) }
                continue
            }
            let rest = tail(of: xy, from: start)
            let length = CommuteProfile.Geometry.length(rest)
            guard length >= AppConfig.myRoadMinLineMeters else {
                refusal = .shortLine(length)
                continue
            }
            let avoid = [home, work].map { frame.xy($0.latitude, $0.longitude) }
            let via = viaPoints(rest, avoid: avoid, frame: frame, snap: snap)
            var plan = Plan(direction: direction, variant: variant, fromAlong: start.along,
                            startOffset: start.offset, line: rest.map(frame.coordinate),
                            lineLength: length, via: via)
            plan.siblings = ordered.filter { $0.id != variant.id }
            plan.destination = destination
            plan.avoid = [home, work]
            plan.snap = snap
            return .success(plan)
        }
        return .failure(refusal)
    }

    /// План заново от машины по путям плана (3.6, 3.7): тот же отбор опорных
    /// точек от проекции машины, те же места в стороне. `along` — только
    /// этот путь (машина уже едет им); nil — любой путь направления,
    /// `preferring` первым. nil — отсюда не годится ни один (дальше
    /// `myRoadStartMeters`, остаток короткий).
    static func replan(_ plan: Plan, along variant: UUID? = nil, preferring: UUID? = nil,
                       from source: CLLocationCoordinate2D) -> Plan? {
        guard let destination = plan.destination, plan.avoid.count == 2 else { return nil }
        let lines = variant.map { id in plan.lines.filter { $0.id == id } } ?? plan.lines
        guard !lines.isEmpty,
              var fresh = MyRoad.plan(variants: lines, direction: plan.direction, source: source,
                                      destination: destination, home: plan.avoid[0], work: plan.avoid[1],
                                      preferring: preferring ?? plan.variant.id, snap: plan.snap)
        else { return nil }
        fresh.siblings = plan.lines.filter { $0.id != fresh.variant.id }
        fresh.bias = plan.bias
        return fresh
    }

    /// Порядок путей направления (3.2): первым — тот, которым чаще ездят в
    /// этот час: больше строк в окне ±`myRoadPickWindowMinutes` от `now` в
    /// тот же класс дня (будни / выходные), не меньше `myRoadPickMinRows`;
    /// иначе — где строк больше всего; при равенстве — последний
    /// использованный. Утром на работу через центр, вечером домой по кольцу —
    /// у каждого направления и часа своя дорога. `now` nil — без часа.
    static func pick(_ variants: [CommuteProfile.Variant], now: Date?,
                     calendar: Calendar = .current) -> [CommuteProfile.Variant] {
        func inWindow(_ variant: CommuteProfile.Variant) -> Int {
            guard let now else { return 0 }
            let dayOff = UzHolidays.isDayOff(now, calendar: calendar)
            let minute = CommuteProfile.minuteOfDay(now, calendar: calendar)
            let count = variant.rows.filter { row in
                guard row.weekend == dayOff else { return false }
                let diff = abs(CommuteProfile.minuteOfDay(row.departure, calendar: calendar) - minute)
                return min(diff, 1440 - diff) <= AppConfig.myRoadPickWindowMinutes
            }.count
            return count >= AppConfig.myRoadPickMinRows ? count : 0
        }
        let window = Dictionary(variants.map { ($0.id, inWindow($0)) }, uniquingKeysWith: max)
        return variants.sorted { a, b in
            let wa = window[a.id] ?? 0, wb = window[b.id] ?? 0
            if wa != wb { return wa > wb }
            if a.rows.count != b.rows.count { return a.rows.count > b.rows.count }
            return a.lastUsed > b.lastUsed
        }
    }

    /// Ближайшая точка линии: пройденное по ней, отклонение и сегмент.
    static func project(_ p: SIMD2<Double>, onto line: [SIMD2<Double>])
        -> (along: Double, offset: Double, segment: Int, point: SIMD2<Double>) {
        var best = (along: 0.0, offset: Double.infinity, segment: 0, point: line.first ?? p)
        var walked = 0.0
        for i in 0..<max(0, line.count - 1) {
            let (q, f) = CommuteProfile.Geometry.nearest(p, line[i], line[i + 1])
            let step = simd_distance(line[i], line[i + 1])
            let offset = simd_distance(p, q)
            if offset < best.offset { best = (walked + f * step, offset, i, q) }
            walked += step
        }
        return best
    }

    /// Линия от проекции старта до конца.
    static func tail(of line: [SIMD2<Double>],
                     from start: (along: Double, offset: Double, segment: Int, point: SIMD2<Double>))
        -> [SIMD2<Double>] {
        guard line.count >= 2 else { return line }
        var rest = [start.point]
        for p in line[(start.segment + 1)...] where simd_distance(p, rest[rest.count - 1]) > 0.5 {
            rest.append(p)
        }
        return rest
    }

    // MARK: - Перестроение

    /// Своя дорога для перестроения (ревью 24.4): ушли с маршрута, выбранного
    /// как «Моя дорога», — новый маршрут ведёт через ОСТАВШИЕСЯ впереди
    /// опорные точки той же линии, а не движком, который и вёл бы по дороге,
    /// на которую жаловались. Пройденные по проекции точки отброшены;
    /// ближайшая впереди — тоже, если до неё меньше `myRoadRerouteSkipMeters`
    /// (на неё уже не успеть вырулить без петли) или она позади по курсу.
    /// nil — точек не осталось или машина ушла от линии дальше
    /// `myRoadStartMeters`: тогда перестраивает движок.
    static func remaining(_ plan: Plan, from position: CLLocationCoordinate2D,
                          course: CLLocationDirection = -1) -> Plan? {
        guard plan.line.count >= 2 else { return nil }
        let frame = CommuteProfile.Frame(latitude: plan.line[0].latitude)
        let xy = plan.line.map { frame.xy($0.latitude, $0.longitude) }
        let car = frame.xy(position.latitude, position.longitude)
        let here = project(car, onto: xy)
        guard here.offset <= AppConfig.myRoadStartMeters else { return nil }
        var ahead = plan.via.filter { $0.along > here.along }
        if let first = ahead.first {
            let toVia = frame.xy(first.latitude, first.longitude) - car
            let close = simd_length(toVia) < AppConfig.myRoadRerouteSkipMeters
            var behind = false
            if course >= 0, course.isFinite, simd_length(toVia) > 0 {
                let diff = abs((Double(bearing(toVia)) - course + 540).truncatingRemainder(dividingBy: 360) - 180)
                behind = diff > AppConfig.myRoadRerouteBehindDegrees
            }
            if close || behind { ahead.removeFirst() }
        }
        guard !ahead.isEmpty else { return nil }
        let rest = tail(of: xy, from: here)
        var next = Plan(direction: plan.direction, variant: plan.variant, fromAlong: plan.fromAlong + here.along,
                        startOffset: here.offset, line: rest.map(frame.coordinate),
                        lineLength: CommuteProfile.Geometry.length(rest),
                        via: ahead.map { Via(latitude: $0.latitude, longitude: $0.longitude,
                                             bearing: $0.bearing, along: $0.along - here.along,
                                             isSnapped: $0.isSnapped) })
        next.bias = plan.bias
        next.siblings = plan.siblings
        next.destination = plan.destination
        next.avoid = plan.avoid
        next.snap = plan.snap
        return next
    }

    // MARK: - Опорные точки

    /// Опорные точки на линии (в метрах плоской проекции), по ходу движения.
    ///
    /// Кандидаты двух родов. После поворота линии (`myRoadViaTurnDegrees`) —
    /// на `myRoadViaAfterTurnMeters` дальше вершины, на отрезке не короче
    /// `myRoadViaMinLegMeters`: сама вершина — перекрёсток, и точка на нём
    /// легла бы на поперечную улицу. На длинной прямой — посередине: иначе
    /// между поворотами движок волен уйти на параллельную улицу. Отбор —
    /// сначала самые крутые повороты, затем самые длинные прямые, с
    /// интервалом `myRoadViaSpacingMeters` и не больше `myRoadViaMax`.
    static func viaPoints(_ raw: [SIMD2<Double>], avoid: [SIMD2<Double>])
        -> [(point: SIMD2<Double>, bearing: Int, along: Double)] {
        rawViaCandidates(raw, avoid: avoid).map { ($0.point, $0.bearing, $0.along) }
    }

    /// Опорные точки с привязкой к реальным магистралям (`snap`): сырая GPS-точка
    /// со сдвигом в сторону двора садится на ось проспекта, а кандидаты,
    /// попавшие только в дворовой проезд (`isMinor`), пропускаются.
    static func viaPoints(_ raw: [SIMD2<Double>], avoid: [SIMD2<Double>],
                          frame: CommuteProfile.Frame, snap: RoadSnap?) -> [Via] {
        let candidates = rawViaCandidates(raw, avoid: avoid, keepAll: snap != nil)
        guard let snap else {
            return candidates.map { c in
                let coord = frame.coordinate(c.point)
                return Via(latitude: coord.latitude, longitude: coord.longitude,
                           bearing: c.bearing, along: c.along)
            }
        }
        struct Resolved {
            let coordinate: CLLocationCoordinate2D
            let bearing: Int
            let along: Double
            let rank: Double
            let isSnapped: Bool
        }
        var resolved: [Resolved] = []
        for c in candidates {
            let rawCoord = frame.coordinate(c.point)
            if let hit = snap(rawCoord, Double(c.bearing)) {
                // Дворовой проезд / пешеходная зона — пропускаем, чтобы не
                // затащить маршрут в махаллю или двор.
                if hit.cls == .service || hit.cls == .pedestrian { continue }
                let bonus: Double = (hit.cls == .residential || hit.cls == .unknown) ? 0 : 500
                resolved.append(Resolved(coordinate: hit.coordinate, bearing: hit.bearing,
                                         along: c.along, rank: c.rank + bonus, isSnapped: true))
            } else {
                resolved.append(Resolved(coordinate: rawCoord, bearing: c.bearing,
                                         along: c.along, rank: c.rank, isSnapped: false))
            }
        }
        var picked: [Resolved] = []
        for item in resolved.sorted(by: { $0.rank > $1.rank }) {
            guard picked.count < AppConfig.myRoadViaMax else { break }
            guard picked.allSatisfy({ abs($0.along - item.along) >= AppConfig.myRoadViaSpacingMeters })
            else { continue }
            picked.append(item)
        }
        return picked.sorted { $0.along < $1.along }.map {
            Via(latitude: $0.coordinate.latitude, longitude: $0.coordinate.longitude,
                bearing: $0.bearing, along: $0.along, isSnapped: $0.isSnapped)
        }
    }

    private struct ViaCandidate {
        let point: SIMD2<Double>
        let bearing: Int
        let along: Double
        let rank: Double
    }

    private static func rawViaCandidates(_ raw: [SIMD2<Double>], avoid: [SIMD2<Double>],
                                         keepAll: Bool = false) -> [ViaCandidate] {
        let line = CommuteProfile.Geometry.simplify(raw, tolerance: AppConfig.myRoadViaSimplifyMeters,
                                                    maxPoints: AppConfig.commuteProfileMaxVertices)
        guard line.count >= 2 else { return [] }
        var cumulative: [Double] = [0]
        for (a, b) in zip(line, line.dropFirst()) { cumulative.append(cumulative[cumulative.count - 1] + simd_distance(a, b)) }
        let total = cumulative[cumulative.count - 1]
        let startEdge = AppConfig.myRoadViaEdgeMeters
        // На путях от 1,8 км оставляем последние 600 м свободными — без опорной
        // точки рядом с финишем OSRM спокойно делает чистый разворот к нужной стороне.
        let finishEdge = total >= AppConfig.myRoadViaFinishEdgeMeters * 3
            ? AppConfig.myRoadViaFinishEdgeMeters : startEdge

        func allowed(_ p: SIMD2<Double>, _ along: Double) -> Bool {
            along >= startEdge && along <= total - finishEdge
                && avoid.allSatisfy { simd_distance($0, p) >= AppConfig.myRoadPrivacyMeters }
        }

        // Повороты: ранг — угол (до 180), выше любой прямой.
        var turns: [ViaCandidate] = []
        for i in 1..<max(1, line.count - 1) {
            let incoming = line[i] - line[i - 1], outgoing = line[i + 1] - line[i]
            let outLength = simd_length(outgoing)
            guard simd_length(incoming) > 0, outLength >= AppConfig.myRoadViaMinLegMeters else { continue }
            let turn = abs(angle(incoming, outgoing))
            guard turn >= AppConfig.myRoadViaTurnDegrees else { continue }
            let shift = min(AppConfig.myRoadViaAfterTurnMeters, outLength / 2)
            let point = line[i] + outgoing / outLength * shift
            let along = cumulative[i] + shift
            guard allowed(point, along) else { continue }
            turns.append(ViaCandidate(point: point, bearing: bearing(outgoing), along: along, rank: 1000 + turn))
        }
        // Длинные прямые: середина отрезка, ранг — длина.
        var straights: [ViaCandidate] = []
        for i in 0..<(line.count - 1) {
            let segment = line[i + 1] - line[i]
            let length = simd_length(segment)
            guard length >= AppConfig.myRoadViaStraightMeters else { continue }
            let point = line[i] + segment * 0.5
            let along = cumulative[i] + length / 2
            guard allowed(point, along) else { continue }
            straights.append(ViaCandidate(point: point, bearing: bearing(segment), along: along, rank: length))
        }

        let all = (turns + straights).sorted { $0.rank > $1.rank }
        if keepAll { return all }
        var picked: [ViaCandidate] = []
        for candidate in all {
            guard picked.count < AppConfig.myRoadViaMax else { break }
            guard picked.allSatisfy({ abs($0.along - candidate.along) >= AppConfig.myRoadViaSpacingMeters })
            else { continue }
            picked.append(candidate)
        }
        return picked.sorted { $0.along < $1.along }
    }

    /// Поворот от `a` к `b`, градусы со знаком (−180…180].
    static func angle(_ a: SIMD2<Double>, _ b: SIMD2<Double>) -> Double {
        let cross = a.x * b.y - a.y * b.x
        let dot = simd_dot(a, b)
        return atan2(cross, dot) * 180 / .pi
    }

    /// Курс вектора плоской проекции (x — восток, y — север), 0–359°.
    static func bearing(_ v: SIMD2<Double>) -> Int {
        let degrees = atan2(v.x, v.y) * 180 / .pi
        return (Int(degrees.rounded()) % 360 + 360) % 360
    }

    // MARK: - Тот же путь

    /// Маршрут через опорные точки годится: не длиннее линии (с подъездом)
    /// больше чем на `myRoadMaxExtraShare` — иначе это разворот или петля у
    /// опорной точки — и идёт по ней в обе стороны (`commuteRouteOverlap`).
    static func accepts(distance: CLLocationDistance, path: [CLLocationCoordinate2D], plan: Plan) -> Bool {
        acceptance(distance: distance, path: path, plan: plan) == nil
    }

    /// nil — принят; иначе почему нет (строка журнала, 3.4).
    static func acceptance(distance: CLLocationDistance, path: [CLLocationCoordinate2D], plan: Plan) -> Refusal? {
        let expected = plan.lineLength + plan.startOffset
        guard expected > 0 else { return .shortLine(0) }
        let maxExtra = min(expected * AppConfig.myRoadMaxExtraShare, AppConfig.myRoadMaxExtraMeters)
        guard distance <= expected + maxExtra else {
            return .tooLong(distance / expected - 1)
        }
        let there = overlap(path, with: plan.line)
        let back = overlap(plan.line, with: path)
        guard there >= AppConfig.commuteRouteOverlap, back >= AppConfig.commuteRouteOverlap else {
            return .overlap(there, back)
        }
        if let loop = findLoop(in: path, ignoring: plan.line) {
            return .loop(length: loop.length, latitude: loop.latitude, longitude: loop.longitude)
        }
        if let excursion = findExcursion(path: path, line: plan.line, startOffset: plan.startOffset) {
            return .excursion(length: excursion.length, latitude: excursion.latitude, longitude: excursion.longitude)
        }
        return nil
    }

    /// Равномерная выборка точек ломаной с шагом `step` за один проход O(N + M).
    private static func samplePolyline(_ poly: [SIMD2<Double>], step: Double) -> [SIMD2<Double>] {
        guard let first = poly.first, poly.count >= 2, step > 0 else { return [] }
        var out: [SIMD2<Double>] = [first]
        var walked = 0.0
        var nextAt = step
        var prev = first
        for cur in poly.dropFirst() {
            let seg = simd_distance(prev, cur)
            if seg > 0 {
                while walked + seg >= nextAt {
                    let t = (nextAt - walked) / seg
                    out.append(prev + (cur - prev) * t)
                    nextAt += step
                }
                walked += seg
            }
            prev = cur
        }
        return out
    }

    /// Поиск петли / объезда квартала на маршруте: путь уходит на 350…3 000 м
    /// и возвращается ближе 70 м к точке, где уже был, при размахе ≥ 90 м.
    /// Если передан `ignoring` (`plan.line`), петля, по которой водитель реально
    /// ездит сам (вершина петли лежит на его линии), не отвергается.
    /// Возвращает точку входа/выхода петли на магистрали — именно рядом с ней
    /// обычно лежит «виновная» опорная точка.
    static func findLoop(in path: [CLLocationCoordinate2D],
                         ignoring line: [CLLocationCoordinate2D]? = nil)
        -> (length: Double, latitude: Double, longitude: Double)? {
        guard let first = path.first, path.count >= 2 else { return nil }
        let frame = CommuteProfile.Frame(latitude: first.latitude)
        let poly = path.map { frame.xy($0.latitude, $0.longitude) }
        let step = AppConfig.myRoadLoopSampleMeters
        let samples = samplePolyline(poly, step: step)
        guard Double(max(0, samples.count - 1)) * step >= AppConfig.myRoadLoopMinMeters,
              samples.count >= 4 else { return nil }

        let minGap = max(2, Int((AppConfig.myRoadLoopMinMeters / step).rounded(.up)))
        let maxGap = Int((AppConfig.myRoadLoopMaxMeters / step).rounded(.down))
        let closeSq = AppConfig.myRoadLoopCloseMeters * AppConfig.myRoadLoopCloseMeters
        let spanSq = AppConfig.myRoadLoopSpanMeters * AppConfig.myRoadLoopSpanMeters
        let lineXY = line.map { $0.map { frame.xy($0.latitude, $0.longitude) } }

        for i in 0 ..< samples.count {
            let startJ = i + minGap
            guard startJ < samples.count else { break }
            let endJ = min(samples.count - 1, i + maxGap)
            let p = samples[i]
            for j in startJ ... endJ {
                guard simd_distance_squared(p, samples[j]) <= closeSq else { continue }
                // Самая дальняя точка петли: убеждаемся, что объезд реально
                // ушёл в сторону от магистрали и не лежит на линии водителя.
                var apex = samples[(i + j) / 2]
                var apexDistSq = 0.0
                for k in (i + 1) ..< j {
                    let d = min(simd_distance_squared(samples[k], p),
                                simd_distance_squared(samples[k], samples[j]))
                    if d > apexDistSq { apexDistSq = d; apex = samples[k] }
                }
                guard apexDistSq >= spanSq else { continue }
                if let lineXY, lineXY.count >= 2,
                   CommuteProfile.Geometry.distance(from: apex, to: lineXY) <= AppConfig.myRoadOverlapMeters {
                    continue
                }
                // Точка замыкания на проспекте — рядом с ней сидит проблемная via.
                let closure = frame.coordinate((p + samples[j]) * 0.5)
                return (Double(j - i) * step, closure.latitude, closure.longitude)
            }
        }
        return nil
    }

    /// Непрерывный съезд маршрута с линии водителя (дальше `myRoadOverlapMeters`):
    /// ловит 600–1500 м объезд через махаллю, который теряется в общем 80 %
    /// перекрытии длинной поездки. Начальный подъезд (`startOffset`) пропускается.
    static func findExcursion(path: [CLLocationCoordinate2D], line: [CLLocationCoordinate2D],
                              startOffset: Double)
        -> (length: Double, latitude: Double, longitude: Double)? {
        guard let first = path.first, path.count >= 2, line.count >= 2 else { return nil }
        let frame = CommuteProfile.Frame(latitude: first.latitude)
        let poly = path.map { frame.xy($0.latitude, $0.longitude) }
        let ref = line.map { frame.xy($0.latitude, $0.longitude) }
        let step = AppConfig.myRoadLoopSampleMeters
        let samples = samplePolyline(poly, step: step)
        guard Double(max(0, samples.count - 1)) * step >= AppConfig.myRoadExcursionDetourMinMeters,
              samples.count >= 2 else { return nil }

        // Манхэттенский подъезд к своей линии после объезда квартала может
        // быть до ~1,6× от прямого смещения `startOffset`.
        let approachSkip = startOffset * 1.6 + 100
        let tolerance = AppConfig.myRoadOverlapMeters

        var offStart: (index: Int, point: SIMD2<Double>)?
        var lastOff: (index: Int, point: SIMD2<Double>)?
        var maxOffDist = 0.0
        var apex = poly[0]

        func checkRun() -> (length: Double, latitude: Double, longitude: Double)? {
            guard let start = offStart, let end = lastOff else { return nil }
            let runLength = Double(end.index - start.index + 1) * step
            let chord = simd_distance(start.point, end.point)
            let tooFar = runLength >= AppConfig.myRoadMaxExcursionMeters
            let detour = runLength >= AppConfig.myRoadExcursionDetourMinMeters
                && (chord < 1 || runLength / chord >= AppConfig.myRoadExcursionDetourRatio)
            guard tooFar || detour else { return nil }
            let c = frame.coordinate(apex)
            return (runLength, c.latitude, c.longitude)
        }

        for (index, p) in samples.enumerated() {
            let at = Double(index) * step
            guard at > approachSkip else { continue }
            let dist = CommuteProfile.Geometry.distance(from: p, to: ref)
            if dist > tolerance {
                if offStart == nil {
                    offStart = (index, p)
                    maxOffDist = dist
                    apex = p
                } else if dist > maxOffDist {
                    maxOffDist = dist
                    apex = p
                }
                lastOff = (index, p)
            } else {
                if let found = checkRun() { return found }
                offStart = nil
                lastOff = nil
                maxOffDist = 0
            }
        }
        return checkRun()
    }

    /// Попробовать «вылечить» план после отказа OSRM (петля, съезд, лишняя длина):
    /// находит и убирает ОДНУ проблемную опорную точку (`via`) для единственной
    /// повторной попытки. nil — убрать нечего или точек не останется.
    static func planWithoutCulprit(_ plan: Plan, refusal: Refusal,
                                   waypoints: [SnappedWaypoint] = []) -> Plan? {
        guard plan.via.count >= 2 else { return nil }
        var culprit: Int?

        // 1) При петле/съезде — ближайшая к месту петли опорная точка.
        let problemPoint: CLLocationCoordinate2D? = switch refusal {
        case .loop(_, let lat, let lon), .excursion(_, let lat, let lon):
            CLLocationCoordinate2D(latitude: lat, longitude: lon)
        default: nil
        }
        if let problemPoint {
            let distances = plan.via.enumerated().map { idx, v in
                (idx, GeoMath.fastDistance(v.latitude, v.longitude, problemPoint.latitude, problemPoint.longitude))
            }
            if let nearest = distances.min(by: { $0.1 < $1.1 }),
               nearest.1 <= AppConfig.myRoadCulpritSearchMeters {
                culprit = nearest.0
            } else if let end = plan.line.last,
                      GeoMath.fastDistance(problemPoint.latitude, problemPoint.longitude,
                                           end.latitude, end.longitude) <= AppConfig.myRoadCulpritFinishMeters {
                // Петля в финишной зоне — виновата последняя опорная точка.
                culprit = plan.via.count - 1
            }
        }

        // 2) Если OSRM вернул waypoints — ищем промежуточную точку, севшую на
        //    безымянный проезд или далеко от запроса (waypoints = [start, via..., dest]).
        if culprit == nil, waypoints.count == plan.via.count + 2 {
            let mids = Array(waypoints[1 ..< waypoints.count - 1])
            if let badUnnamed = mids.enumerated()
                .filter({ $0.element.name.isEmpty && $0.element.distance > 12 })
                .max(by: { $0.element.distance < $1.element.distance }) {
                culprit = badUnnamed.offset
            } else if let farthest = mids.enumerated().max(by: { $0.element.distance < $1.element.distance }),
                      farthest.element.distance > 25 {
                culprit = farthest.offset
            }
        }

        // 3) При переборе длины без точной координаты — снимаем последнюю точку
        //    (чаще всего именно она конфликтует с разворотом у цели).
        if culprit == nil, case .tooLong = refusal {
            culprit = plan.via.count - 1
        }

        guard let drop = culprit else { return nil }
        var trimmed = plan.via
        trimmed.remove(at: drop)
        guard !trimmed.isEmpty else { return nil }
        var healed = Plan(direction: plan.direction, variant: plan.variant, fromAlong: plan.fromAlong,
                          startOffset: plan.startOffset, line: plan.line, lineLength: plan.lineLength,
                          via: trimmed, bias: plan.bias, siblings: plan.siblings,
                          destination: plan.destination, avoid: plan.avoid, snap: plan.snap)
        healed.bias = plan.bias
        return healed
    }

    /// Вариант движка, который и так идёт своей дорогой (перекрытие в обе
    /// стороны не меньше `commuteRouteOverlap`): помечаем его, второй не
    /// строим. Несколько — где перекрытие больше.
    static func matching(_ paths: [[CLLocationCoordinate2D]], plan: Plan) -> Int? {
        var best: (index: Int, score: Double)?
        for (index, path) in paths.enumerated() {
            let there = overlap(path, with: plan.line)
            guard there >= AppConfig.commuteRouteOverlap else { continue }
            let back = overlap(plan.line, with: path)
            guard back >= AppConfig.commuteRouteOverlap else { continue }
            if best.map({ there + back > $0.score }) ?? true { best = (index, there + back) }
        }
        return best?.index
    }

    static func follows(_ path: [CLLocationCoordinate2D], _ line: [CLLocationCoordinate2D]) -> Bool {
        overlap(path, with: line) >= AppConfig.commuteRouteOverlap
            && overlap(line, with: path) >= AppConfig.commuteRouteOverlap
    }

    /// Доля точек `path` (через `commuteProfileSampleMeters`) не дальше
    /// `myRoadOverlapMeters` от `line` — коридором профиля дороги (3.4).
    static func overlap(_ path: [CLLocationCoordinate2D], with line: [CLLocationCoordinate2D],
                        tolerance: Double = AppConfig.myRoadOverlapMeters) -> Double {
        guard let first = path.first, line.count >= 2 else { return 0 }
        let frame = CommuteProfile.Frame(latitude: first.latitude)
        let a = path.map { frame.xy($0.latitude, $0.longitude) }
        let b = line.map { frame.xy($0.latitude, $0.longitude) }
        let total = CommuteProfile.Geometry.length(a)
        guard total > 0 else { return 0 }
        // Рамка линии с запасом: точка вне неё заведомо далеко, без перебора.
        var low = b[0], high = b[0]
        for p in b { low = simd_min(low, p); high = simd_max(high, p) }
        low -= SIMD2(repeating: tolerance)
        high += SIMD2(repeating: tolerance)
        let step = AppConfig.commuteProfileSampleMeters
        var near = 0, all = 0
        var at = 0.0
        while at <= total {
            let p = CommuteProfile.Geometry.point(on: a, at: at)
            all += 1
            if p.x >= low.x, p.y >= low.y, p.x <= high.x, p.y <= high.y,
               CommuteProfile.Geometry.distance(from: p, to: b) <= tolerance { near += 1 }
            at += step
        }
        return all > 0 ? Double(near) / Double(all) : 0
    }

    /// Мест для вариантов `myRoadMaxVariants`: своя дорога встаёт на место
    /// самого долгого из вариантов движка (`times` — с пробками). nil —
    /// место есть, вытеснять никого не нужно.
    static func slotToFree(times: [TimeInterval], limit: Int = AppConfig.myRoadMaxVariants) -> Int? {
        guard times.count >= limit, let slowest = times.indices.max(by: { times[$0] < times[$1] }) else { return nil }
        return slowest
    }

    // MARK: - Время

    /// Своя дорога от точки старта «сейчас»: своё время этим путём в этот
    /// час — та же база, что у призрака в пути и «сейчас ~44 мин» (24.2:
    /// строки по близости выезда, поправка на светофоры, наклон по выезду,
    /// сдвиг журнала `plan.bias`; медиана всего дня в три ночи — не
    /// «сейчас»), плюс пробки толпы заметно хуже своей медианы и подъезд к
    /// линии медленным ходом. nil — у часа нет трёх поездок.
    static func estimate(_ plan: Plan, now: Date, snapshot: TrafficSnapshot?,
                         calendar: Calendar = .current) -> Estimate? {
        let variant = plan.variant
        guard let selected = CommuteGhost.select(variant.rows, weekend: UzHolidays.isDayOff(now, calendar: calendar),
                                                 departure: now, calendar: calendar),
              selected.tier < .allDay,
              let base = CommuteGhost.calibratedBaseline(variant, selection: selected, bias: plan.bias)
        else { return nil }
        var jam = 0.0
        if let snapshot, snapshot.isFresh(now: now) {
            let crowd = CommuteEstimate.crowdSeconds(line: variant.coordinates, base: base, snapshot: snapshot)
            jam = CommuteEstimate.jamExtra(base, crowd: crowd, from: base.locate(plan.fromAlong).segment)
        }
        let approach = plan.startOffset / AppConfig.myRoadApproachSpeedMps
        return Estimate(seconds: base.usualRemaining(at: plan.fromAlong) + jam + approach, jamSeconds: jam)
    }
}
