//
//  CameraMarkerZoom.swift
//  RadarMap
//
//  Камера при приближении — одно правило для телефона и машины (план 09.12):
//    * ниже шва `seamZoom` — обзорная точка (camera-dot) в цвете значка; к шву
//      она дорастает ровно до растра с его кантом — без «щелчка»;
//    * с шва камера из базы — диск с глифом (09.12, «все камеры яркие»: до
//      этого спокойная до z16 на телефоне и z15 в машине была точкой без
//      глифа, и камера в центре перекрёстка не читалась камерой);
//    * на телефоне с cameraGrowFromZoom все значки растут до ×cameraGrowScale
//      одним множителем: тревога остаётся крупнее и сверху (sort-key не
//      меняется). В машине роста нет: её ореол — константа (EngineCarScale).
//  Только выражения стиля: источник камер на зум не пересобирается.
//
//  Чистая логика; CameraMarkerZoomTests.
//

import Foundation

nonisolated enum CameraMarkerZoom {

    typealias Look = CameraMarkerLook

    /// Шов «точка → значок»: camera-dot до него, camera-icons с него.
    static let seamZoom: Double = 14.5
    /// Зум, на котором обзорная точка мельче всего.
    static let dotFromZoom: Double = 12

    static let growFrom = AppConfig.cameraGrowFromZoom
    static let growTo = AppConfig.cameraGrowToZoom
    static let growScale = AppConfig.cameraGrowScale

    /// Растут ли значки вблизи: только телефон.
    static func grows(markers: Double) -> Bool { markers >= 1 }

    // MARK: - Обзорная точка

    struct Dot: Equatable {
        let radius: Double
        let stroke: Double
        let opacity: Double
    }

    /// Круг на `dotFromZoom` (`atSeam` = false) и на шве. Непрозрачный всегда
    /// и с белым кантом: камера из базы яркая и на виде района. Спокойная к шву
    /// — ровно диск-растр на множителе экрана (`Look.shownSide`); на пути и в
    /// тревоге — крупнее спокойной и на шве.
    static func dot(calm: Bool, alert: Bool, atSeam: Bool, markers: Double = 1) -> Dot {
        let car = markers < 1
        let disc = Look.shownSide(.pin, tier: .calm, markers: markers)
        if calm {
            let stroke = car ? AppConfig.carCalmDotStrokePoints : (atSeam ? Look.discRimPoints : 1)
            let radius = atSeam ? disc / 2 - stroke : 3 * min(1, markers)
            return Dot(radius: max(radius, car ? AppConfig.carMarkerDotRadiusMinPoints : 0), stroke: stroke, opacity: 1)
        }
        let stroke: Double = alert ? 3 : 1.8
        var radius = (atSeam ? 9 : 4) * min(1, markers)
        if car { radius = max(radius, AppConfig.carMarkerDotRadiusMinPoints) }
        if atSeam { radius = max(radius, disc / 2 + (alert ? 2 : 0) - stroke) }
        return Dot(radius: radius, stroke: stroke, opacity: 1)
    }

    /// Неподтверждённая отметка водителей — призраком на любом зуме.
    static let ghostOpacity: Double = Look.ghostOpacity

    private static let calm: [Any] = ["==", ["get", "tier"], "calm"]
    private static let alert: [Any] = ["get", "alert"]
    private static let ghost: [Any] = ["get", "unconfirmed"]

    private static func dotRamp(_ value: (Dot) -> Double, markers: Double, ghostOverride: Bool = false) -> [Any] {
        func stop(_ atSeam: Bool) -> [Any] {
            var out: [Any] = ["case"]
            if ghostOverride { out += [ghost, ghostOpacity] }
            out += [alert, value(dot(calm: false, alert: true, atSeam: atSeam, markers: markers)),
                    calm, value(dot(calm: true, alert: false, atSeam: atSeam, markers: markers)),
                    value(dot(calm: false, alert: false, atSeam: atSeam, markers: markers))]
            return out
        }
        return ["interpolate", ["linear"], ["zoom"], dotFromZoom, stop(false), seamZoom, stop(true)]
    }

    static func dotRadius(markers: Double = 1) -> [Any] { dotRamp(\.radius, markers: markers) }
    static func dotStroke(markers: Double = 1) -> [Any] { dotRamp(\.stroke, markers: markers) }
    static func dotOpacity(markers: Double = 1) -> [Any] { dotRamp(\.opacity, markers: markers, ghostOverride: true) }
    /// Кант обзорной точки — белый, как у растров.
    static let dotStrokeColor = "#FFFFFF"

    // MARK: - Значок

    private static let baseScale: [Any] = ["coalesce", ["get", "iconScale"], 1]

    /// Множитель значка: свой у облика (`iconScale`), вблизи — рост (`grows`).
    static func iconSize(grows: Bool = true) -> [Any] {
        var out: [Any] = ["interpolate", ["linear"], ["zoom"], seamZoom, baseScale, growFrom, baseScale]
        if grows { out += [growTo, ["*", baseScale, growScale]] }
        return out
    }

    /// Пометка — множителем своего значка: icon-offset движок домножает на
    /// icon-size, и пометка остаётся на голове.
    static func badgeSize(grows: Bool = true) -> [Any] { grows ? grown(baseScale) : baseScale }

    /// Сдвиг подписи под значком (em), растущий вместе со значком.
    static func grownOffset(_ x: Double, _ y: Double) -> [Any] {
        ["interpolate", ["linear"], ["zoom"],
         growFrom, ["literal", [x, y]], growTo, ["literal", [x * growScale, y * growScale]]]
    }

    /// Величина, растущая вблизи вместе со значками (радиус ореола).
    static func grown(_ value: Any) -> [Any] {
        let far: Any = (value as? Double).map { $0 * growScale } ?? ["*", value, growScale]
        return ["interpolate", ["linear"], ["zoom"], growFrom, value, growTo, far]
    }

    /// Сдвиг ореола булавки к её голове: на обзоре (точка) — без сдвига,
    /// вблизи голова растёт вместе с булавкой.
    static func haloTranslate(lift: Double) -> [Any] {
        ["interpolate", ["linear"], ["zoom"],
         seamZoom - 0.01, ["literal", [0.0, 0.0]], seamZoom, ["literal", [0.0, -lift]],
         growFrom, ["literal", [0.0, -lift]], growTo, ["literal", [0.0, -lift * growScale]]]
    }

    // MARK: - Модель (тесты)

    /// Сторона камеры на экране на зуме `zoom`, pt, — то, что нарисуют слои:
    /// диаметр обзорной точки с кантом ниже шва, сторона растра на множитель
    /// выше.
    static func shownSide(_ figure: Look.Figure, tier: Look.Tier, markers: Double, zoom: Double) -> Double {
        if zoom < seamZoom {
            let isCalm = tier == .calm, isAlert = tier == .alert
            let far = dot(calm: isCalm, alert: isAlert, atSeam: false, markers: markers)
            let near = dot(calm: isCalm, alert: isAlert, atSeam: true, markers: markers)
            return 2 * lerp([(dotFromZoom, far.radius + far.stroke), (seamZoom, near.radius + near.stroke)], at: zoom)
        }
        let base = Look.iconScale(figure, tier: tier, markers: markers)
        var stops: [(zoom: Double, value: Double)] = [(seamZoom, base), (growFrom, base)]
        if grows(markers: markers) { stops.append((growTo, base * growScale)) }
        return Look.side(figure, tier: tier) * lerp(stops, at: zoom)
    }

    /// Линейная интерполяция по стопам, за краями — значение крайнего (как у движка).
    static func lerp(_ stops: [(zoom: Double, value: Double)], at zoom: Double) -> Double {
        guard let first = stops.first, let last = stops.last else { return 0 }
        if zoom <= first.zoom { return first.value }
        if zoom >= last.zoom { return last.value }
        for (a, b) in zip(stops, stops.dropFirst()) where zoom <= b.zoom {
            let t = (zoom - a.zoom) / (b.zoom - a.zoom)
            return a.value + (b.value - a.value) * t
        }
        return last.value
    }
}
