//
//  CameraZone.swift
//  RadarMap
//
//  Зона замера камеры на карте (28.B, 23.10; с 10.12 — как у навигаторов).
//
//  С маршрутом — у КАЖДОЙ камеры, меряющей скорость (`recordsPasses`), на
//  линии маршрута и не доказанно чужой (встречный близнец, поперечная —
//  `CameraOnLine.Verdict.notOurs`), участок самой линии [along − 80 м,
//  along] красится красной жилой поверх тела (`routeZones` → `spans`;
//  рисует EngineRouteLine вместе с линией: пройденное режется тем же срезом
//  под значком). Цель (камера тревоги, иначе первая впереди) — жила шире и
//  непрозрачная, остальные — тоньше и полупрозрачные. Без ожидания тревоги и
//  без проверок профиля дороги: участок лежит на линии, по которой мы едем,
//  и доказательство «камера наша» — сам маршрут. До 10.12 зона была только у
//  одной камеры и только с тревоги — у сотен камер её не было никогда.
//
//  Без маршрута — одна пунктирная красная осевая на нашей половине дороги у
//  камеры-цели HUD (`band`), и только с доказательством — неизвестность
//  значит «не рисовать»:
//    • профиль дороги доверенный (`Camera.profileMayMute`);
//    • кусок дороги есть (RoadShape);
//    • камера меряет скорость (`recordsPasses`);
//    • наш курс известен и идёт ВДОЛЬ её дороги;
//    • у односторонней проезжей части (`dir`) курс с ней согласен.
//  У двусторонней дороги сторону выбирает наш курс, осевая — на середине
//  нашей половины. Видна с первой тревоги, пока камера — цель (`Latch`).
//  Участок кончается под значком (CameraOnLine.Display.points).
//
//  Длина — `cameraZoneMeters` = `passZoneMeters`: ровно там приложение само
//  пишет «скорость проезда».
//
//  ТОЛЬКО КАРТИНКА. Ни оповещения, ни гейты, ни проезды это не читают
//  (CameraZoneTests сверяет исходники). Источники пишутся на смене маршрута,
//  цели или заметном сдвиге осевой, а не на тике.
//
//  Чистая логика; CameraZoneTests.
//

import CoreLocation

nonisolated enum CameraZone {

    /// Осевая зоны без маршрута для источника движка.
    struct Band: Equatable, Sendable {
        let cameraID: Int
        /// Точки по ходу движения: от начала зоны к камере (последняя — под значком).
        let points: [CameraOnLine.Point]
        /// Сдвиг осевой вправо по ходу, м: у двусторонней дороги — середина
        /// нашей половины; у односторонней — 0.
        let offsetMeters: Double

        var latitude: Double { points.last?.latitude ?? 0 }
    }

    // MARK: - Какая камера

    /// Камера, к которой едем.
    /// - Parameters:
    ///   - route: камеры маршрута и метры от старта по линии.
    ///   - spots: точки маршрута (`CameraOnLine.routeSpots`): доказанно не
    ///     наша (`notOurs`) не цель.
    ///   - progress: где мы на линии; nil — маршрута нет.
    ///   - passedSlack: сколько метров позади камера ещё цель (GPS отстаёт
    ///     от значка; зона позади нас уже не нужна — запас короче, чем у цвета).
    ///   - nearest: ближайшая наша камера HUD (без маршрута).
    static func target(route: [(id: Int, along: Double)], spots: [Int: CameraOnLine.Spot],
                       progress: Double?, passedSlack: Double = AppConfig.cameraZonePassedMeters,
                       nearest: Int?) -> Int? {
        guard let progress else { return nearest }
        var best: (id: Int, along: Double)?
        for camera in route where camera.along >= progress - passedSlack
            && spots[camera.id]?.verdict != .notOurs {
            if best.map({ camera.along < $0.along }) ?? true { best = camera }
        }
        return best?.id
    }

    // MARK: - Зоны на линии маршрута

    /// Участок линии маршрута перед камерой, метры от старта.
    struct RouteZone: Equatable, Sendable {
        let cameraID: Int
        let from: Double
        /// Место камеры на линии — конец участка.
        let to: Double
    }

    /// Камера маршрута для зоны: место на линии, меряет ли скорость и
    /// доказанно ли встречная (RouteService.RouteCamera.provenOncoming).
    struct RouteCameraInput: Sendable {
        let id: Int
        let along: Double
        let recordsPasses: Bool
        let oncoming: Bool
    }

    /// Зоны всех камер маршрута, меряющих скорость и не доказанно чужих, —
    /// по месту камеры на линии. Раз на маршрут (вариант), не на тике.
    static func routeZones(_ cameras: [RouteCameraInput], spots: [Int: CameraOnLine.Spot],
                           length: Double = AppConfig.cameraZoneMeters) -> [RouteZone] {
        cameras
            .filter { $0.recordsPasses && !$0.oncoming && spots[$0.id]?.verdict != .notOurs && $0.along > 0 }
            .map { RouteZone(cameraID: $0.id, from: max(0, $0.along - length), to: $0.along) }
            .sorted { $0.to < $1.to }
    }

    /// Цель на линии: камера тревоги, если её зона на линии и ещё не позади;
    /// иначе первая впереди (с запасом `passedSlack` позади — фикс отстаёт
    /// от значка).
    static func routeTarget(_ zones: [RouteZone], progress: Double, alert: Int?,
                            passedSlack: Double = AppConfig.cameraZonePassedMeters) -> Int? {
        // На каждом применении — без промежуточных массивов.
        var first: RouteZone?
        for zone in zones where zone.to >= progress - passedSlack {
            if zone.cameraID == alert { return zone.cameraID }
            if first.map({ zone.to < $0.to }) ?? true { first = zone }
        }
        return first?.cameraID
    }

    /// Отрезок жилы на линии: метры от старта и цель ли это.
    struct RouteSpan: Equatable, Sendable {
        var from: Double
        var to: Double
        var target: Bool
    }

    /// Жила для отрисовки: без наложений (камеры ближе 80 м друг к другу
    /// дали бы двойную полупрозрачность), участок цели — поверх соседних,
    /// смежные отрезки одного вида слиты. По возрастанию места.
    static func spans(_ zones: [RouteZone], target: Int?) -> [RouteSpan] {
        guard !zones.isEmpty else { return [] }
        var edges = Set<Double>()
        for zone in zones where zone.to > zone.from {
            edges.insert(zone.from)
            edges.insert(zone.to)
        }
        let points = edges.sorted()
        // Проход по местам: открытых зон в точке — единицы (зона 80 м).
        let byStart = zones.filter { $0.to > $0.from }.sorted { $0.from < $1.from }
        var next = 0
        var open: [RouteZone] = []
        var out: [RouteSpan] = []
        for (lo, hi) in zip(points, points.dropFirst()) {
            let middle = (lo + hi) / 2
            while next < byStart.count, byStart[next].from <= middle {
                open.append(byStart[next])
                next += 1
            }
            open.removeAll { $0.to < middle }
            guard !open.isEmpty else { continue }
            let isTarget = open.contains { $0.cameraID == target }
            if var last = out.last, last.to == lo, last.target == isTarget {
                last.to = hi
                out[out.count - 1] = last
            } else {
                out.append(RouteSpan(from: lo, to: hi, target: isTarget))
            }
        }
        return out
    }

    // MARK: - Лента

    /// Осевая зоны без маршрута или nil — доказательства нет (см. шапку файла).
    /// - Parameters:
    ///   - heading: наш курс подъезда к камере (по маршруту — у камеры; без
    ///     маршрута — по дороге под машиной); < 0 — неизвестен.
    ///   - anchor: где нарисован значок, если не на своей координате.
    static func band(camera: Camera, heading: Double, anchor: CLLocationCoordinate2D? = nil,
                     length: Double = AppConfig.cameraZoneMeters,
                     minLength: Double = AppConfig.cameraZoneMinMeters) -> Band? {
        guard heading >= 0, camera.kind.recordsPasses, camera.profileMayMute,
              let shape = RoadShape(camera: camera) else { return nil }
        // Плоские метры вокруг камеры: кусок дороги — сотни метров.
        let origin = camera.coordinate
        let metersPerLon = 111_320.0 * cos(origin.latitude * .pi / 180)
        let flat = shape.points.map { point -> (x: Double, y: Double) in
            ((point.longitude - origin.longitude) * metersPerLon, (point.latitude - origin.latitude) * 111_320.0)
        }
        // Проекция камеры на свой кусок дороги и пройденное до неё.
        var cumulative = [0.0]
        for index in 1..<flat.count {
            cumulative.append(cumulative[index - 1]
                              + hypot(flat[index].x - flat[index - 1].x, flat[index].y - flat[index - 1].y))
        }
        var best = Double.greatestFiniteMagnitude
        var cameraAlong = 0.0
        var segment = -1
        for index in 1..<flat.count {
            let a = flat[index - 1], b = flat[index]
            let dx = b.x - a.x, dy = b.y - a.y
            let len2 = dx * dx + dy * dy
            guard len2 > 0 else { continue }
            let t = max(0, min(1, (-a.x * dx - a.y * dy) / len2))
            let distance = hypot(a.x + t * dx, a.y + t * dy)
            if distance < best {
                best = distance
                segment = index - 1
                cameraAlong = cumulative[index - 1] + t * len2.squareRoot()
            }
        }
        guard segment >= 0 else { return nil }
        // Курс дороги у камеры (по порядку точек куска).
        let roadBearing = GeoMath.bearing(from: shape.points[segment], to: shape.points[segment + 1])
        // Едем вдоль её дороги, а не поперёк (мост, поперечная улица развязки).
        guard GeoMath.axisDifference(course: heading, axis: roadBearing.truncatingRemainder(dividingBy: 180))
                <= AppConfig.cameraZoneMaxAxisDegrees else { return nil }
        // Односторонняя проезжая часть — только по ходу её движения.
        if let direction = camera.dir,
           GeoMath.angleDifference(heading, Double(direction)) > AppConfig.cameraZoneMaxAxisDegrees {
            return nil
        }
        // Сторона подъезда: едем по порядку точек — зона раньше камеры по
        // куску, против — позже.
        let forward = GeoMath.angleDifference(heading, roadBearing) <= 90
        let total = cumulative[cumulative.count - 1]
        let available = forward ? cameraAlong : total - cameraAlong
        let span = min(length, available)
        guard span >= minLength else { return nil }
        let from = forward ? cameraAlong - span : cameraAlong + span
        let pieces = slice(flat, cumulative: cumulative, from: from, to: cameraAlong)
        guard pieces.count >= 2 else { return nil }
        // Конец ленты — под значком: кусок сдвигается туда, где тот нарисован.
        let end = pieces[pieces.count - 1]
        let target = anchor ?? origin
        let shiftX = (target.longitude - origin.longitude) * metersPerLon - end.x
        let shiftY = (target.latitude - origin.latitude) * 111_320.0 - end.y
        let points = pieces.map { piece in
            CameraOnLine.Point(latitude: origin.latitude + (piece.y + shiftY) / 111_320.0,
                               longitude: origin.longitude + (piece.x + shiftX) / metersPerLon)
        }
        // Проезжая часть камеры (та же мера, что у «я на этой дороге», без
        // запаса на неточность координаты). Двусторонняя — середина нашей половины.
        let carriageway = 2 * (RoadGeometry.halfWidth(lanes: camera.lanes, roadClass: camera.roadClass)
                               - AppConfig.roadPositionSlackMeters)
        return Band(cameraID: camera.id, points: points, offsetMeters: camera.dir != nil ? 0 : carriageway / 4)
    }

    /// Участок ломаной между местами `from` и `to` (в любом порядке, точки —
    /// в порядке от `from` к `to`).
    static func slice(_ flat: [(x: Double, y: Double)], cumulative: [Double],
                      from: Double, to: Double) -> [(x: Double, y: Double)] {
        guard flat.count >= 2 else { return [] }
        func point(at along: Double) -> (x: Double, y: Double) {
            let clamped = min(max(0, along), cumulative[cumulative.count - 1])
            var index = 1
            while index < cumulative.count - 1, cumulative[index] < clamped { index += 1 }
            let a = flat[index - 1], b = flat[index]
            let length = cumulative[index] - cumulative[index - 1]
            let t = length > 0 ? (clamped - cumulative[index - 1]) / length : 0
            return (a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
        }
        let lo = min(from, to), hi = max(from, to)
        var out = [point(at: lo)]
        for index in cumulative.indices where cumulative[index] > lo && cumulative[index] < hi {
            out.append(flat[index])
        }
        out.append(point(at: hi))
        return from <= to ? out : out.reversed()
    }

    // MARK: - Когда показывать

    /// Что карта знает о зоне на этом применении. Без маршрута — цель HUD
    /// (nil — нет) и осевая, если доказательство есть; с маршрутом — зоны
    /// всех камер линии (`route`), цель среди них выбирает карта по прогрессу
    /// и тревоге (`routeTarget`).
    struct Shot: Equatable, Sendable {
        var target: Int?
        var band: Band?
        var route: [RouteZone] = []

        static let none = Shot(target: nil, band: nil)
    }

    /// Осевая без маршрута видна с первой тревоги по камере и держится, пока камера остаётся
    /// целью (не пройдена, не сменилась): в пробке `isApproachingCamera`
    /// гаснет ниже скорости направленных гейтов, и зона мигала бы. Пропавшее
    /// на тике доказательство (курс стоя неизвестен) показанную ленту не
    /// снимает. До тревоги — ничего.
    struct Latch: Equatable, Sendable {
        private(set) var camera: Int?
        private(set) var band: Band?

        mutating func update(_ shot: Shot, alertCameraID: Int?) -> Band? {
            if shot.target == nil || shot.target != camera {
                camera = nil
                band = nil
            }
            if let alertCameraID, alertCameraID == shot.target { camera = alertCameraID }
            guard let camera else { return nil }
            if let fresh = shot.band, fresh.cameraID == camera { band = fresh }
            return band
        }
    }

    // MARK: - Когда переписывать источник

    /// Источник осевой переписывается при смене камеры или стороны и при
    /// сдвиге ленты заметнее `cameraZoneRewriteMeters` (значок без маршрута
    /// ездит за осью нашей дороги на доли метра каждый фикс — каждый такой
    /// сдвиг будил бы перетайливание).
    static func needsRewrite(_ old: Band?, _ new: Band?,
                             tolerance: Double = AppConfig.cameraZoneRewriteMeters) -> Bool {
        guard let old, let new else { return (old == nil) != (new == nil) }
        guard old.cameraID == new.cameraID, old.points.count == new.points.count,
              old.offsetMeters == new.offsetMeters else { return true }
        for (a, b) in zip(old.points, new.points)
        where GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude) > tolerance {
            return true
        }
        return false
    }

    // MARK: - Цвет

    /// Один красный на все типы, а не цвет типа: радар — янтарь, и янтарная
    /// осевая на жёлто-оранжевой магистрали (палитра 28.A) пропала бы ровно
    /// там, где радаров больше всего; красный читается на белой улице, на
    /// магистрали, на графите ночи и на синем теле линии маршрута. Тип и так
    /// виден по значку на конце. Осевая без маршрута — по теме асфальта
    /// (`colorJSON`), жила на линии — по теме линии (RouteCut.Colours).
    /// Проверено CameraZoneTests (ΔE на полотне всех классов и на теле линии
    /// в обеих темах; зона ≠ линия маршрута и ≠ пробка на ней).
    enum Colors {
        static let day: (hex: UInt32, alpha: Double) = (CameraGlyph.camera.fillRGB, 0.9)
        static let night: (hex: UInt32, alpha: Double) = (0xFF5A4E, 0.9)

        static func pick(daylight: Bool) -> (hex: UInt32, alpha: Double) { daylight ? day : night }

        /// Цвет осевой выражением стиля по теме полотна (ступень по масштабу
        /// у поездки телефона днём). Цвет строкой — только внутри выражения.
        static func colorJSON(_ surface: DriveAsphalt.SurfaceTheme) -> Any {
            DriveAsphalt.byZoom(surface) { String(format: "#%06x", pick(daylight: $0).hex) }
        }

        static func opacityJSON(_ surface: DriveAsphalt.SurfaceTheme) -> Any {
            DriveAsphalt.byZoom(surface) { pick(daylight: $0).alpha }
        }
    }

    /// Жила зоны на линии маршрута: доля ширины тела и непрозрачность — у цели
    /// и у остальных камер маршрута (AppConfig.cameraZoneRoute…).
    enum RouteLook {
        static func widthShare(target: Bool) -> Double {
            target ? AppConfig.cameraZoneRouteWidthShare.target : AppConfig.cameraZoneRouteWidthShare.other
        }

        static func opacity(target: Bool) -> Double {
            target ? AppConfig.cameraZoneRouteOpacity.target : AppConfig.cameraZoneRouteOpacity.other
        }
    }

    // MARK: - Ширина на экране

    /// Метров на точку экрана на масштабе 0 у этой широты (мир движка — 512 точек).
    static func metersPerPointAtZoomZero(latitude: Double) -> Double {
        40_075_016.686 / 512 * cos(latitude * .pi / 180)
    }
}
