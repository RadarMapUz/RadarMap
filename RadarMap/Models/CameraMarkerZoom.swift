//
//  CameraMarkerZoom.swift
//  RadarMap
//
//  Камера при приближении — одно правило для телефона и машины (план 09.12,
//  «красиво при приближении», шаг 1):
//    * ниже шва `seamZoom` — обзорная точка (camera-dot); к шву спокойная
//      дорастает ровно до растра-точки с её кантом — круг ⌀12,7 больше не
//      сменялся точкой 11 pt («щелчок» при приближении);
//    * с `glyphMinZoom` (телефон 16, машина 15) спокойная и своя камера —
//      диск с глифом вместо точки (свойства near/nearScale точки);
//    * на телефоне с cameraGrowFromZoom все значки растут до ×cameraGrowScale
//      одним множителем: тревога остаётся крупнее и сверху (sort-key не
//      меняется). В машине роста нет: её ореол — константа (EngineCarScale).
//      В машине рампа размера точки начинается со шва, и обзорная точка к шву
//      равна растру — переход без скачка на всех экранах.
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

    /// С какого зума спокойная камера — диск с глифом. `markers` < 1 — экран машины.
    static func glyphMinZoom(markers: Double) -> Double {
        markers < 1 ? AppConfig.carCalmGlyphMinZoom : AppConfig.phoneCalmGlyphMinZoom
    }

    /// Растут ли значки вблизи: только телефон.
    static func grows(markers: Double) -> Bool { markers >= 1 }

    /// Откуда множитель точки идёт к множителю диска: не раньше шва — ниже
    /// шва точку рисует camera-dot, и её размер на шве равен растру.
    static func scaleRampFrom(glyphFrom: Double) -> Double { max(seamZoom, glyphFrom - 1) }

    // MARK: - Обзорная точка

    struct Dot: Equatable {
        let radius: Double
        let stroke: Double
        let opacity: Double
    }

    /// Круг на `dotFromZoom` (`atSeam` = false) и на шве. Телефон: спокойная
    /// на виде района мельче, без канта и полупрозрачная (25.D), к шву — растр
    /// точки (`dotSide` вместе с кантом, непрозрачная). Машина (5.4): радиус
    /// множителем с пределом, кант по теме, непрозрачная всегда; спокойная к
    /// шву — ровно растр точки на её множителе (`Look.shownSide`).
    static func dot(calm: Bool, alert: Bool, atSeam: Bool, markers: Double = 1) -> Dot {
        let radius: Double
        let stroke: Double
        var opacity = 1.0
        if calm {
            radius = atSeam ? Look.dotSide / 2 - Look.discRimPoints : 3
            stroke = atSeam ? Look.discRimPoints : 0
            if !atSeam { opacity = 0.6 }
        } else {
            radius = atSeam ? 9 : 4
            stroke = alert ? 3 : 1.8
        }
        guard markers < 1 else { return Dot(radius: radius, stroke: stroke, opacity: opacity) }
        let carStroke = calm ? AppConfig.carCalmDotStrokePoints : stroke
        let carRadius = calm && atSeam
            ? Look.shownSide(.pin, tier: .calm, markers: markers) / 2 - carStroke
            : radius * markers
        return Dot(radius: max(carRadius, AppConfig.carMarkerDotRadiusMinPoints), stroke: carStroke, opacity: 1)
    }

    /// Неподтверждённая отметка водителей — призраком на любом зуме.
    static let ghostOpacity: Double = 0.55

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
    /// Кант спокойной — по теме (свойство `rim`: белый днём, тёмный ночью), как у растра.
    static let dotStrokeColor: [Any] = ["case", calm, ["coalesce", ["get", "rim"], "#FFFFFF"], "#FFFFFF"]

    // MARK: - Значок

    static func iconImage(glyphFrom: Double) -> [Any] {
        ["step", ["zoom"], ["get", "icon"], glyphFrom, ["coalesce", ["get", "near"], ["get", "icon"]]]
    }

    private static let baseScale: [Any] = ["coalesce", ["get", "iconScale"], 1]
    private static let nearScale: [Any] = ["coalesce", ["get", "nearScale"], baseScale]

    /// Множитель значка: свой у точки (`iconScale`), с `glyphFrom` — у диска
    /// (`nearScale`; на целом зуме, как icon-image), вблизи — рост (`grows`).
    /// Стопы по возрастанию: `glyphFrom` < `growFrom` (тест).
    static func iconSize(glyphFrom: Double, grows: Bool = true) -> [Any] {
        var out: [Any] = ["interpolate", ["linear"], ["zoom"],
                          scaleRampFrom(glyphFrom: glyphFrom), baseScale, glyphFrom, nearScale]
        if grows { out += [growFrom, nearScale, growTo, ["*", nearScale, growScale]] }
        return out
    }

    /// Пометка — множителем своего значка: icon-offset движок домножает на
    /// icon-size, и пометка остаётся на голове. У диска пометок нет.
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
    /// выше. Ступень диска — на целом зуме, как у icon-image GeoJSON.
    static func shownSide(_ figure: Look.Figure, tier: Look.Tier, markers: Double, zoom: Double) -> Double {
        if zoom < seamZoom {
            let isCalm = tier == .calm, isAlert = tier == .alert
            let far = dot(calm: isCalm, alert: isAlert, atSeam: false, markers: markers)
            let near = dot(calm: isCalm, alert: isAlert, atSeam: true, markers: markers)
            return 2 * lerp([(dotFromZoom, far.radius + far.stroke), (seamZoom, near.radius + near.stroke)], at: zoom)
        }
        let glyphFrom = glyphMinZoom(markers: markers)
        let hasDisc = figure == .pin && tier == .calm
        let base = Look.iconScale(figure, tier: tier, markers: markers)
        let disc = hasDisc ? Look.nearIconScale(markers: markers) : base
        var stops: [(zoom: Double, value: Double)] = [(scaleRampFrom(glyphFrom: glyphFrom), base), (glyphFrom, disc)]
        if grows(markers: markers) { stops += [(growFrom, disc), (growTo, disc * growScale)] }
        let scale = lerp(stops, at: zoom)
        let side = hasDisc && zoom.rounded(.down) >= glyphFrom ? Look.calmGlyphSide : Look.side(figure, tier: tier)
        return side * scale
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
