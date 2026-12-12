//
//  JunctionInset.swift
//  RadarMap
//
//  Врезка сложной развязки на подъезде (план 25.10, «Осталось»): узел сверху,
//  повёрнутый по ходу движения, с линией маршрута и стрелкой манёвра — как у
//  Яндекса и Google. Здесь только решения: какой узел сложный, когда врезку
//  показывать и убирать, какой кусок линии на ней рисовать и в каком масштабе.
//  Снимок делает движок (JunctionInsetSnapshot), показ — JunctionInsetSlot.
//
//  Правило данных то же, что у полос: нет данных — нет врезки. Узел сложный
//  только по тому, что маршрут о нём реально знает: тип шага OSRM, курсы дорог
//  узла, номер съезда с кольца и уровни дорог из своей сети. Обычный поворот
//  на крестовине и проезд прямо врезки не получают — картинка там не
//  добавляет ничего, кроме закрытой карты.
//

import CoreLocation
import MapKit

nonisolated enum JunctionInset {

    /// Почему узел сложный — от этого и масштаб снимка.
    enum Reason: String, Equatable, Sendable {
        /// Развилка, съезд с магистрали или въезд на неё.
        case ramp
        /// Многоуровневая развязка: у узла дороги на разных уровнях.
        case multiLevel
        /// Кольцо с тремя и больше съездами.
        case roundabout
        /// Перекрёсток с тремя и больше другими дорогами, манёвр неочевиден.
        case crossroads
    }

    /// Что маршрут знает об узле манёвра — из шага OSRM; уровни — из своей
    /// сети дорог, когда манёвр стал ближайшим (RouteService).
    struct Facts: Equatable, Sendable {
        /// Тип шага OSRM, как его говорим (`RouteService.spokenType`).
        let type: String
        /// Геометрия узла: наш выход и соперники от курса подъезда.
        let node: ManeuverRule.Node?
        /// Дорог в узле вместе с дорогой подъезда (`bearings`); nil — неизвестно.
        let roads: Int?
        /// Съездов с кольца не меньше этого (номер нашего съезда и узлы
        /// кольца в шаге); nil — не кольцо или неизвестно.
        var ringExits: Int? = nil
        /// Дороги у узла на разных уровнях; nil — своя сеть уровней не знает.
        var multiLevel: Bool? = nil
    }

    /// Сложный ли узел. nil — врезки нет: узел простой или о нём не знаем.
    static func reason(facts: Facts?, kind: ManeuverKind?) -> Reason? {
        guard let facts, let kind, kind != .arrive else { return nil }
        let turns = kind != .straight
        if facts.multiLevel == true, turns { return .multiLevel }
        switch facts.type {
        case "fork", "off ramp", "on ramp":
            // Развилка по определению — два близких выхода; съезд — уход с
            // магистрали, где промах стоит километров.
            return .ramp
        case "roundabout", "rotary":
            return (facts.ringExits ?? 0) >= AppConfig.junctionInsetRingExits ? .roundabout : nil
        default:
            break
        }
        guard turns, let roads = facts.roads, roads - 1 >= AppConfig.junctionInsetOtherRoads else { return nil }
        return isObvious(kind: kind, roads: roads, node: facts.node) ? nil : .crossroads
    }

    /// Очевидный поворот на перекрёстке: налево или направо на крестовине,
    /// где рядом с нашим выходом нет другой дороги. Узлов в пять и больше
    /// дорог, крутых, плавных поворотов и разворотов это не касается.
    static func isObvious(kind: ManeuverKind, roads: Int, node: ManeuverRule.Node?) -> Bool {
        guard kind == .left || kind == .right, roads - 1 < AppConfig.junctionInsetBusyOtherRoads else { return false }
        // Геометрии нет — соперника не докажем, а выдумывать сложность нельзя.
        guard let node else { return true }
        let closest = node.rivals.map { abs(ManeuverRule.signed($0 - node.deviation)) }.min() ?? .infinity
        return closest >= AppConfig.junctionInsetRivalDegrees
    }

    /// Съездов с кольца не меньше: номер нашего съезда и узлы кольца после
    /// въезда (у каждого есть съезд). Обе величины — нижние границы.
    static func ringExits(exit: Int?, ringNodes: Int) -> Int? {
        let known = max(exit ?? 0, ringNodes)
        return known > 0 ? known : nil
    }

    /// Многоуровневая ли развязка по дорогам у узла. nil — источник уровней
    /// не знает (индекс лимитов) или дорог нет: «нет» доказывают только
    /// подробные тайлы.
    static func multiLevel(roads: [RoadLine]) -> Bool? {
        let detailed = roads.filter(\.isDetailed)
        guard !detailed.isEmpty else { return nil }
        return Set(detailed.map(\.level)).count > 1
    }

    // MARK: - Когда показывать

    /// Что сейчас делать с врезкой ближайшего манёвра.
    enum Phase: Equatable, Sendable {
        case idle
        /// Скоро окно подъезда: снимок можно готовить, показывать рано.
        case prepare(Double)
        /// Показывать врезку манёвра (`distanceAlong` шага).
        case show(Double)

        var along: Double? {
            switch self {
            case .idle: nil
            case .prepare(let along), .show(let along): along
            }
        }
    }

    struct Input: Equatable, Sendable {
        /// Ближайший манёвр (`distanceAlong`); nil — манёвра нет.
        var stepAlong: Double?
        var reason: Reason?
        /// Метров до манёвра.
        var distance: Double
        var speedKmh: Double
        /// На линии и не перестраиваемся.
        var onRoute: Bool
        /// Телефон не греется (`PerformanceMode.full`).
        var cool: Bool
        /// Предупреждение о камере на экране — оно важнее.
        var alerting: Bool
        /// DEBUG `-demoJunction`: показать врезку ближайшего манёвра сразу.
        var forced = false
    }

    /// Показ с гистерезисом: вход — в окне подъезда (как у камеры поездки,
    /// `DriveCamera.maneuverWindow`) с опережением `junctionInsetShowLeadMeters`,
    /// не ближе `junctionInsetMinShowMeters`. Опережение — ради кадра: врезка
    /// входит в верхнюю стопку панелей, и камера поездки должна получить
    /// новую кромку ДО того, как с входа в окно перестанет отъезжать
    /// (DriveCamera.Director — на подъезде масштаб только растёт);
    /// показанная держится до прохождения узла (ближайшим стал другой шаг),
    /// схода с маршрута, нагрева или выхода за самое широкое окно. Скорость,
    /// упавшая на подъезде, окно сужает — но показанную врезку не гасит.
    static func next(_ phase: Phase, _ input: Input) -> Phase {
        guard let along = input.stepAlong, input.reason != nil || input.forced, input.onRoute else { return .idle }
        if input.forced { return .show(along) }
        guard input.cool, input.distance.isFinite, input.distance >= 0 else { return .idle }
        let window = DriveCamera.maneuverWindow(speedKmh: input.speedKmh)
        if phase == .show(along) {
            if input.distance > DriveCamera.maneuverWindowMax + AppConfig.junctionInsetExitMarginMeters { return .idle }
            return input.alerting ? .prepare(along) : .show(along)
        }
        if input.distance > window + AppConfig.junctionInsetPrepareLeadMeters { return .idle }
        if !input.alerting, input.distance <= window + AppConfig.junctionInsetShowLeadMeters,
           input.distance >= AppConfig.junctionInsetMinShowMeters {
            return .show(along)
        }
        return .prepare(along)
    }

    // MARK: - Картинка

    /// Высота полосы врезки под карточкой манёвра при ширине карточки.
    static func stripHeight(width: Double) -> Double {
        min(AppConfig.junctionInsetMaxHeight, max(AppConfig.junctionInsetMinHeight,
                                                  width * AppConfig.junctionInsetHeightShare))
    }

    /// Сколько метров от узла до верхнего края снимка — по типу узла:
    /// крестовина компактна, съезд и эстакада длинные.
    static func reach(_ reason: Reason?) -> Double {
        switch reason {
        case .crossroads, nil: AppConfig.junctionInsetReachCrossroads
        case .roundabout:      AppConfig.junctionInsetReachRoundabout
        case .ramp:            AppConfig.junctionInsetReachRamp
        case .multiLevel:      AppConfig.junctionInsetReachMultiLevel
        }
    }

    /// Масштаб движка (тайл 512), при котором `reach` метров ложатся в
    /// `halfHeight` точек на широте `latitude`, в пределах ступеней врезки.
    static func zoom(reach: Double, halfHeight: Double, latitude: Double,
                     minZoom: Double = AppConfig.junctionInsetMinZoom) -> Double {
        let metersPerPointAtZero = 40_075_016.686 * cos(latitude * .pi / 180) / 512
        guard reach > 0, halfHeight > 0, metersPerPointAtZero > 0 else { return AppConfig.junctionInsetMaxZoom }
        let zoom = log2(metersPerPointAtZero * halfHeight / reach)
        return min(AppConfig.junctionInsetMaxZoom, max(minZoom, zoom))
    }

    /// Узкая развилка: ветки расходятся на `divergence` градусов — меньше
    /// `junctionInsetNarrowForkDegrees`. Стрелка обычной длины кончалась
    /// раньше, чем ветки видимо разойдутся, и врезка у Навои → Беруни (10°)
    /// показывала стрелку прямо (снимок владельца 11.12). Здесь — сколько
    /// метров за узлом стрелка должна пройти, чтобы до соседней ветки было
    /// `junctionInsetForkSeparationMeters` вбок. nil — развилка не узкая.
    static func forkAhead(divergence: Double?) -> Double? {
        guard let divergence, divergence > 0, divergence < AppConfig.junctionInsetNarrowForkDegrees
        else { return nil }
        let ahead = AppConfig.junctionInsetForkSeparationMeters / sin(divergence * .pi / 180)
            + AppConfig.junctionInsetArrowAheadRampMeters
        return min(AppConfig.junctionInsetForkAheadMaxMeters, ahead)
    }

    /// Угол между нашим выходом и ближайшим соседним выходом узла, градусы.
    static func divergence(_ node: ManeuverRule.Node?) -> Double? {
        guard let node else { return nil }
        return node.rivals.map { abs(ManeuverRule.signed($0 - node.deviation)) }.min()
    }

    /// Линия маршрута у узла: узел, курс подъезда (верх картинки), кусок линии
    /// через узел и стрелка манёвра.
    struct Geometry: Sendable {
        let node: CLLocationCoordinate2D
        let course: Double
        let path: [CLLocationCoordinate2D]
        let arrow: [CLLocationCoordinate2D]
        /// Центр снимка; nil — узел. У узкой развилки центр вынесен вперёд:
        /// снизу виден подъезд, сверху — где ветки разошлись.
        var center: CLLocationCoordinate2D? = nil
        /// Метров от центра до края снимка; nil — по типу узла (`reach`).
        var reach: Double? = nil
        /// Нижняя граница масштаба; nil — обычная.
        var minZoom: Double? = nil
        /// Подписи веток развилки: наша — синим у острия стрелки, соседняя —
        /// серым на её дороге. Откуда и куда — словами прямо на схеме.
        var labels: [Label] = []
        /// Ряд полос манёвра (OSRM) — синей полосой под схемой, как у Baidu:
        /// откуда, куда и с какого ряда — одной картинкой. Пусто — без ряда.
        var lanes: [LaneHint] = []
        var kind: ManeuverKind? = nil
    }

    /// Высота полосы ряда под схемой, точки.
    static let laneBandHeight: Double = 40

    /// Ряд полос, который попадает во врезку: хоть одна верная и не больше восьми.
    static func insetLanes(_ lanes: [LaneHint]) -> [LaneHint] {
        lanes.count <= 8 && lanes.contains(where: \.isValid) ? lanes : []
    }

    struct Label: Sendable {
        let coordinate: CLLocationCoordinate2D
        let text: String
        /// Ветка маршрута.
        let ours: Bool
    }

    /// Геометрия узла в `along` метрах от старта линии `points` (кумулятив
    /// `cumulative`). nil — узла на линии нет или подъезд короче замера курса.
    static func geometry(along: Double, reason: Reason?, points: [MKMapPoint],
                         cumulative: [Double], divergence: Double? = nil) -> Geometry? {
        guard points.count >= 2, cumulative.count == points.count, let total = cumulative.last,
              along > 0, along < total else { return nil }
        let probe = AppConfig.junctionInsetCourseProbeMeters
        guard along >= probe / 2,
              let node = point(at: along, points, cumulative),
              let back = point(at: along - probe, points, cumulative),
              node.distance(to: back) >= probe / 4 else { return nil }
        let course = GeoMath.bearing(from: back.coordinate, to: node.coordinate)
        // Линия — с запасом за края снимка (диагональ полосы шире высоты).
        let fork = reason == .ramp ? forkAhead(divergence: divergence) : nil
        let span = max(reach(reason), fork ?? 0) * AppConfig.junctionInsetPathSpanFactor
        let ahead = fork ?? (reason == .ramp || reason == .multiLevel
            ? AppConfig.junctionInsetArrowAheadRampMeters : AppConfig.junctionInsetArrowAheadMeters)
        let path = slice(points, cumulative, from: along - span, to: along + span)
        // У узкой развилки стрелка начинается раньше: снизу виден подъезд —
        // откуда въезжаем, а не только куда уходим.
        let behind = fork == nil ? AppConfig.junctionInsetArrowBackMeters : AppConfig.junctionInsetForkArrowBackMeters
        let arrow = slice(points, cumulative, from: along - behind, to: along + ahead)
        guard path.count >= 2, arrow.count >= 2 else { return nil }
        var geometry = Geometry(node: node.coordinate, course: course,
                                path: path.map(\.coordinate), arrow: arrow.map(\.coordinate))
        if let fork, let center = point(at: along + fork * AppConfig.junctionInsetForkCenterShare, points, cumulative) {
            geometry.center = center.coordinate
            geometry.reach = fork * (1 - AppConfig.junctionInsetForkCenterShare) + AppConfig.junctionInsetForkHeadroomMeters
            geometry.minZoom = AppConfig.junctionInsetForkMinZoom
        }
        return geometry
    }

    /// Точка линии в `along` метрах от старта; вне линии — nil.
    static func point(at along: Double, _ points: [MKMapPoint], _ cumulative: [Double]) -> MKMapPoint? {
        let n = points.count
        guard n >= 2, cumulative.count == n, along >= 0, along <= cumulative[n - 1] else { return nil }
        var lo = 0, hi = n - 1
        while hi - lo > 1 {
            let mid = (lo + hi) / 2
            if cumulative[mid] <= along { lo = mid } else { hi = mid }
        }
        let span = cumulative[lo + 1] - cumulative[lo]
        let t = span > 0 ? (along - cumulative[lo]) / span : 0
        let a = points[lo], b = points[lo + 1]
        return MKMapPoint(x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t)
    }

    /// Кусок линии между `from` и `to` метрами (обрезается краями линии).
    static func slice(_ points: [MKMapPoint], _ cumulative: [Double], from: Double, to: Double) -> [MKMapPoint] {
        guard let total = cumulative.last, points.count == cumulative.count else { return [] }
        let a = max(0, from), b = min(total, to)
        guard b > a, let first = point(at: a, points, cumulative), let last = point(at: b, points, cumulative)
        else { return [] }
        var result = [first]
        for index in points.indices where cumulative[index] > a && cumulative[index] < b {
            result.append(points[index])
        }
        result.append(last)
        return result
    }

    // MARK: - Кэш

    /// Ключ снимка: узел, курс, тема и размер. Один снимок на узел — и тот же
    /// узел после перестроения маршрута снимка заново не просит.
    struct Key: Hashable, Sendable {
        let latitudeE5: Int
        let longitudeE5: Int
        let courseStep: Int
        let reason: String
        let daylight: Bool
        let width: Int
        let height: Int
        /// Узкая развилка снимается иначе (центр вперёд, свой масштаб, подписи).
        let reachMeters: Int
        let labels: String
        /// Ряд полос: стрелки и верность по полосам.
        let lanes: String

        /// Высота картинки: схема и, если есть ряд, полоса под ней.
        var totalHeight: Int { height + (lanes.isEmpty ? 0 : Int(JunctionInset.laneBandHeight)) }

        init(geometry: Geometry, reason: Reason?, daylight: Bool, width: Double, height: Double) {
            latitudeE5 = Int((geometry.node.latitude * 1e5).rounded())
            longitudeE5 = Int((geometry.node.longitude * 1e5).rounded())
            courseStep = Int((geometry.course / AppConfig.junctionInsetCourseStepDegrees).rounded())
            self.reason = reason?.rawValue ?? "-"
            self.daylight = daylight
            self.width = Int(width.rounded())
            self.height = Int(height.rounded())
            reachMeters = Int((geometry.reach ?? 0).rounded())
            labels = geometry.labels.map(\.text).joined(separator: "|")
            lanes = geometry.lanes.map { lane in
                lane.arrows.map(\.rawValue).joined(separator: "+") + (lane.isValid ? "!" : "")
            }.joined(separator: "|") + (geometry.lanes.isEmpty ? "" : "@\(geometry.kind?.rawValue ?? "-")")
        }
    }
}
