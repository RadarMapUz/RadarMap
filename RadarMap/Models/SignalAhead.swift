//
//  SignalAhead.swift
//  RadarMap
//
//  Светофор впереди по маршруту (разбор Amap, 12.12): «🚦 240 м» у самого
//  светофора на карте. Списка светофоров у телефона нет — их знают только
//  тайлы; берём те, что карта уже нарисовала в кадре, и ставим на линию
//  маршрута. Нет в кадре — нет подписи: обратного отсчёта и догадок нет,
//  циклов светофоров у нас нет. Чистое правило — SignalAheadTests.
//

import CoreGraphics
import CoreLocation

nonisolated enum SignalAhead {
    struct Hit: Equatable, Sendable {
        let coordinate: CLLocationCoordinate2D
        /// Метров от старта маршрута до проекции светофора.
        let along: Double

        static func == (a: Hit, b: Hit) -> Bool {
            a.along == b.along && a.coordinate.latitude == b.coordinate.latitude
                && a.coordinate.longitude == b.coordinate.longitude
        }
    }

    /// Ближайший светофор впереди: проекция на маршрут в `[progress + skip,
    /// progress + ahead]` и не дальше `lateral` от линии.
    static func next(signals: [CLLocationCoordinate2D], route: [CLLocationCoordinate2D], cumulative: [Double],
                     progress: Double, lateral: Double = AppConfig.signalAheadLateralMeters,
                     skip: Double = AppConfig.signalAheadSkipMeters,
                     ahead: Double = AppConfig.signalAheadMaxMeters) -> Hit? {
        guard route.count >= 2, cumulative.count == route.count else { return nil }
        let from = progress + skip
        let to = progress + ahead
        var best: Hit?
        for signal in signals {
            let cosLat = cos(signal.latitude * .pi / 180)
            let metersLat = 111_320.0
            let metersLon = 111_320.0 * cosLat
            for index in 0..<(route.count - 1) where cumulative[index + 1] >= from && cumulative[index] <= to {
                let a = route[index], b = route[index + 1]
                let ax = (a.longitude - signal.longitude) * metersLon, ay = (a.latitude - signal.latitude) * metersLat
                let bx = (b.longitude - signal.longitude) * metersLon, by = (b.latitude - signal.latitude) * metersLat
                let dx = bx - ax, dy = by - ay
                let length2 = dx * dx + dy * dy
                let t = length2 > 0 ? min(1, max(0, -(ax * dx + ay * dy) / length2)) : 0
                let px = ax + t * dx, py = ay + t * dy
                guard (px * px + py * py).squareRoot() <= lateral else { continue }
                let along = cumulative[index] + t * (cumulative[index + 1] - cumulative[index])
                guard along >= from, along <= to else { continue }
                if best == nil || along < best!.along {
                    best = Hit(coordinate: signal, along: along)
                }
            }
        }
        return best
    }

    /// Округление подписи: ближе 100 м — до 10 м, дальше — до 50 м. Подпись
    /// и точка на карте меняются раз в несколько секунд, а не на каждом фиксе.
    static func rounded(_ distance: Double) -> Int {
        let step = distance < 100 ? 10.0 : 50.0
        return Int((distance / step).rounded() * step)
    }

    /// Плашка слева от светофора, когда он в правой части кадра: там колонка
    /// кнопок телефона, и «250 м» уходило под кнопку звука (поездка 18.12).
    static func pillOnLeft(screenX: Double, width: Double) -> Bool {
        width > 0 && screenX > width * 0.55
    }

    /// Светофор у самого манёвра: перекрёсток уже отмечен выноской манёвра
    /// с её метрами, а «100 m» светофора рядом со «140 m» поворота путает
    /// (поездка 19.12). Значок светофора остаётся, подпись — нет.
    static func isAtManeuver(signalAlong: Double, maneuverAlong: Double?) -> Bool {
        guard let maneuverAlong else { return false }
        return abs(signalAlong - maneuverAlong) <= AppConfig.signalAheadNearManeuverMeters
    }

    /// Сторона плашки (true — слева от светофора), при которой она целиком в
    /// свободной части кадра `clear` (безопасная зона карты); сначала —
    /// сторона `pillOnLeft`. nil — не помещается ни с одной: подпись
    /// снимается. В машине безопасная зона кончается у системной карточки
    /// манёвра, и «500 m» до 19.12 наполовину пряталось под ней.
    static func pillSide(at point: CGPoint, pill: CGSize, offset: CGFloat,
                         viewWidth: Double, clear: CGRect) -> Bool? {
        let preferLeft = pillOnLeft(screenX: Double(point.x), width: viewWidth)
        func fits(_ left: Bool) -> Bool {
            let x = left ? point.x - offset - pill.width : point.x + offset
            return clear.contains(CGRect(x: x, y: point.y - pill.height / 2,
                                         width: pill.width, height: pill.height))
        }
        if fits(preferLeft) { return preferLeft }
        if fits(!preferLeft) { return !preferLeft }
        return nil
    }
}
