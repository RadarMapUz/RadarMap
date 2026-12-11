//
//  Dusk.swift
//  RadarMap
//
//  Сумерки карты в «Авто»: подложка не щёлкает днём в ночь на закате, а
//  перетекает за AppConfig.duskWindowSeconds. Середина окна — ровно восход и
//  закат, там же, где Sun.isDaytime меняет панели, CarPlay и всё остальное.
//  Перекраску ведёт DuskBlend, движок — EngineDusk. Покрыто DuskTests.
//

import CoreLocation
import Foundation

nonisolated enum Dusk {

    /// Доля ночи внутри сумерек (0 — день, 1 — ночь, сглажено); nil — вне сумерек.
    static func ramp(at coordinate: CLLocationCoordinate2D?, now: Date,
                     window: TimeInterval = AppConfig.duskWindowSeconds,
                     calendar: Calendar = .current) -> Double? {
        guard window > 0, let coordinate,
              let sun = Sun.daylight(at: coordinate, on: now, calendar: calendar) else { return nil }
        let evening = now.timeIntervalSince(sun.sunset) / window + 0.5
        if evening > 0, evening < 1 { return eased(evening) }
        let morning = sun.sunrise.timeIntervalSince(now) / window + 0.5
        if morning > 0, morning < 1 { return eased(morning) }
        return nil
    }

    /// Доля ночи всегда: в сумерках — по окну, иначе 0 днём и 1 ночью.
    static func nightShare(at coordinate: CLLocationCoordinate2D?, now: Date,
                           window: TimeInterval = AppConfig.duskWindowSeconds,
                           calendar: Calendar = .current) -> Double {
        ramp(at: coordinate, now: now, window: window, calendar: calendar)
            ?? (Sun.isDaytime(at: coordinate, now: now, calendar: calendar) ? 0 : 1)
    }

    /// Ступень доли для карты: сотые — запись реже, чем каждый пересчёт.
    static func quantized(_ share: Double) -> Double {
        (min(1, max(0, share)) * 100).rounded() / 100
    }

    /// Через сколько секунд пересчитать тему: в сумерках — шаг перекраски,
    /// иначе обычный такт, но не позже начала ближайших сумерек.
    static func secondsToNextRefresh(at coordinate: CLLocationCoordinate2D?, now: Date, auto: Bool,
                                     window: TimeInterval = AppConfig.duskWindowSeconds,
                                     regular: TimeInterval = AppConfig.interfaceThemeRefreshSeconds,
                                     step: TimeInterval = AppConfig.duskStepSeconds,
                                     calendar: Calendar = .current) -> TimeInterval {
        guard auto, let coordinate, window > 0 else { return regular }
        if ramp(at: coordinate, now: now, window: window, calendar: calendar) != nil { return min(step, regular) }
        guard let sun = Sun.daylight(at: coordinate, on: now, calendar: calendar) else { return regular }
        let starts = [sun.sunset, sun.sunrise].flatMap { event in
            [-86_400.0, 0, 86_400].map { event.addingTimeInterval($0 - window / 2) }
        }
        guard let next = starts.filter({ $0 > now }).min() else { return regular }
        return min(regular, max(1, next.timeIntervalSince(now) + 1))
    }

    /// Настоящий стиль новой темы — сейчас или позже. После сумерек карта уже
    /// перекрашена, и перезагрузка (линия маршрута и значки на миг гаснут)
    /// ждёт, когда её не видно или не жалко: карта накрыта, или стоим без маршрута.
    static func handoverNow(ramping: Bool, covered: Bool, routeActive: Bool, speedKmh: Double) -> Bool {
        if ramping { return false }
        if covered { return true }
        return !routeActive && !(speedKmh >= AppConfig.styleReloadStopKmh)
    }

    private static func eased(_ x: Double) -> Double {
        x * x * (3 - 2 * x)
    }
}
