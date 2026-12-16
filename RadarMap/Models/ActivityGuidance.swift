//
//  ActivityGuidance.swift
//  RadarMap
//
//  Ведение по маршруту для плашки экрана блокировки и Dynamic Island (этап Д
//  плана 16.12): манёвр, ряд полос и полоса маршрута в виде, который влезает
//  в 4 КБ состояния ActivityKit. Раскладка полосы — та же, что у полосы хода
//  на телефоне (RouteProgressBar): пробки цветом, «нет данных» — серым, а не
//  зелёным; камеры маршрута — только те, что маршрут вправе назвать своими.
//
//  Чистая логика — покрыто LiveActivityGuidanceTests.
//

import Foundation

nonisolated enum ActivityGuidance {

    typealias Guidance = CameraActivityAttributes.Guidance

    /// Код стрелки манёвра: направление — номер `LaneGlyph.Direction`, кольцо
    /// и финиш — свои (`CameraActivityAttributes.Turn`); nil — вид неизвестен.
    static func turn(_ kind: ManeuverKind?) -> Int? {
        switch kind {
        case nil:         return nil
        case .roundabout: return CameraActivityAttributes.Turn.roundabout.rawValue
        case .arrive:     return CameraActivityAttributes.Turn.arrive.rawValue
        case let kind?:   return LaneArrow(rawValue: kind.rawValue)?.glyph.rawValue
        }
    }

    /// Доля в промилле.
    static func permille(_ fraction: Double) -> Int {
        Int((min(1, max(0, fraction)) * 1000).rounded())
    }

    /// Отрезки пробок в промилле, не больше `limit`: соседние одного уровня
    /// сливаются, затем самый короткий отрезок отдаётся более длинному соседу,
    /// пока не влезет. Весь путь без данных — nil (плашка рисует серую полосу).
    static func jams(_ segments: [RouteProgressBar.Segment], limit: Int) -> [Guidance.Jam]? {
        var jams = normalized(segments.filter { $0.to > $0.from }.map {
            Guidance.Jam(from: permille($0.from), level: $0.tone.rawValue)
        })
        guard jams.contains(where: { $0.level != RouteProgressBar.Tone.unknown.rawValue }) else { return nil }
        while jams.count > max(1, limit) {
            let lengths = jams.indices.map { (jams.indices.contains($0 + 1) ? jams[$0 + 1].from : 1000) - jams[$0].from }
            guard let shortest = lengths.indices.min(by: { lengths[$0] < lengths[$1] }) else { break }
            let before = shortest > 0 ? lengths[shortest - 1] : -1
            let after = shortest + 1 < lengths.count ? lengths[shortest + 1] : -1
            if after > before { jams[shortest + 1].from = jams[shortest].from }
            jams.remove(at: shortest)
            jams = normalized(jams)
        }
        return jams
    }

    /// Отрезок нулевой длины (после округления до промилле) уступает
    /// следующему, соседи одного уровня — один отрезок, первый — с нуля.
    private static func normalized(_ jams: [Guidance.Jam]) -> [Guidance.Jam] {
        var out: [Guidance.Jam] = []
        for jam in jams where jam.from < 1000 {
            if let last = out.last, last.from >= jam.from { out.removeLast() }
            if out.last?.level == jam.level { continue }
            out.append(jam)
        }
        if !out.isEmpty { out[0].from = 0 }
        return out
    }

    /// Камеры впереди «я» в промилле, первые `limit` по ходу; значки ближе
    /// `minGap` (доля пути) не рисуются поверх — остаётся первый.
    static func cameras(_ marks: [RouteProgressBar.CameraMark], done: Double, minGap: Double,
                        limit: Int) -> [Int]? {
        let ahead = RouteProgressBar.thinned(marks.filter { $0.fraction >= done }, minGap: minGap)
        let out = ahead.prefix(limit).map { permille($0.fraction) }
        return out.isEmpty ? nil : Array(out)
    }

    /// Улица короче предела: плашка в одну строку, а длинное имя съело бы
    /// и метры, и бюджет состояния.
    static func street(_ name: String?) -> String? {
        guard let name = name?.trimmingCharacters(in: .whitespaces), !name.isEmpty else { return nil }
        guard name.count > Guidance.maxStreet else { return name }
        return String(name.prefix(Guidance.maxStreet - 1)) + "…"
    }

    /// Состояние ведения. `street` — улица после манёвра уже на языке
    /// приложения, тем же именем, что карточка и голос
    /// (`RouteService.nextStepStreetName`), а не сырое имя OSM из шага.
    /// `layout` — раскладка полосы (может быть пустой, пока считается: тогда
    /// полоса серая и без камер); `progress` — метры от старта в той же мере,
    /// что раскладка.
    static func make(step: RouteStep?, street streetName: String?, stepMeters: Double,
                     layout: RouteProgressBar.Layout,
                     progress: Double, routeMeters: Double, leftMeters: Double, eta: Date?,
                     now: Date) -> Guidance {
        let length = layout.length > 0 ? layout.length : routeMeters
        let done = RouteProgressBar.fraction(progress: progress, length: length)
        let lanes = step.map { step in step.lanes.prefix(Guidance.maxLanes).map { $0.glyph(for: step.kind).raw } }
        return Guidance(turn: turn(step?.kind),
                        turnMeters: step == nil ? nil : max(0, stepMeters),
                        street: step == nil ? nil : street(streetName),
                        lanes: lanes?.isEmpty == false ? lanes : nil,
                        routeMeters: routeMeters, leftMeters: leftMeters,
                        done: permille(done), eta: eta, since: now,
                        jams: jams(layout.segments, limit: Guidance.maxJams),
                        cameras: cameras(layout.cameras, done: done,
                                         minGap: AppConfig.liveActivityCameraGap, limit: Guidance.maxCameras))
    }

    /// Шаг ведения сменился: другой манёвр, улица или ряд полос — отправить
    /// сразу, мимо интервала ступени.
    static func stepChanged(_ new: Guidance?, from old: Guidance?) -> Bool {
        switch (new, old) {
        case (nil, nil): return false
        case let (new?, old?):
            return new.turn != old.turn || new.street != old.street || new.lanes != old.lanes
                || abs(new.routeMeters - old.routeMeters) >= 1
        default: return true
        }
    }

    /// Есть ли повод будить плашку ради ведения: смена шага, ~250 м пути
    /// (`liveActivityRouteStepMeters`), прибытие сдвинулось на минуту. Время
    /// само по себе не повод — «я» на полосе едет сам; стоя — ничего.
    static func differs(_ new: Guidance?, from old: Guidance?) -> Bool {
        if stepChanged(new, from: old) { return true }
        guard let new, let old else { return false }
        if abs(new.leftMeters - old.leftMeters) >= AppConfig.liveActivityRouteStepMeters { return true }
        switch (new.eta, old.eta) {
        case let (now?, was?): return abs(now.timeIntervalSince(was)) >= AppConfig.liveActivityEtaStepSeconds
        case (nil, nil): return false
        default: return true
        }
    }
}
