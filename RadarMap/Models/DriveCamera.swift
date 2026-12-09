//
//  DriveCamera.swift
//  RadarMap
//
//  Камера карты в поездке — одна для телефона, экрана машины и плитки.
//
//  Камера задаёт МАСШТАБ, а не охват (12.10): полоса — одного размера на
//  любом экране, большой экран показывает больше дороги, а не ту же дорогу
//  крупнее.
//
//  С 09.12 — как у профессиональных навигаторов (владелец: наклон
//  «непрофессиональный», на остановке карта сама отдаляется и приближается):
//  • наклон — один угол в ведении (AppConfig.driveFollowPitchDegrees, 55°),
//    в движении и стоя; горячий телефон и приборка — сверху;
//  • зум — три ступени по скорости (город, быстрая, магистраль), смена — по
//    выдержке и не чаще раза в 8 с (`TierTracker`), а не на каждом тике;
//  • стоянка (`Parking`) замораживает кадр целиком;
//  • манёвр только приближает и держит приближение до выхода из поворота;
//  • камера в кадре — только впереди; ради неё кадр отъезжает не больше чем
//    на ступень и держит это, пока камеру не проехали.
//  Состояние всего этого — `Director`; `target` — та же логика без памяти.
//
//  Геометрия — та же, что у движка: вертикальный угол обзора MapLibre
//  (`fieldOfView`), камера смотрит в точку центра экрана (`centreAhead`).
//
//  Чистая логика, время — параметром; покрыто DriveCameraTests.
//

import CoreLocation
import Foundation

nonisolated enum DriveCamera {

    /// Чей экран: у машины свой масштаб ступеней — обзор впереди важнее разметки.
    enum Screen: Sendable {
        case phone, car
    }

    /// Итог для движка.
    struct Frame: Equatable, Sendable {
        var zoom: Double
        var pitchDegrees: Double
        var carShare: Double
    }

    /// Что обязано быть в кадре (ближайшая камера): смещение от машины в
    /// метрах, в осях экрана — вперёд (к верху) и вправо. `anyDirection` —
    /// поворот карты неизвестен (стоим без курса, карта держит прежний):
    /// тогда точка обязана влезть в любую сторону. `id` — чья точка: по нему
    /// удержание отъезда узнаёт, что камеру сменила другая.
    struct Keep: Equatable, Sendable {
        var forward: Double
        var right: Double
        var anyDirection = false
        var id: Int?

        var distance: Double { (forward * forward + right * right).squareRoot() }

        /// Смещение `point` от машины при повороте карты `bearing` (куда
        /// смотрит верх экрана, градусы); nil или отрицательный — неизвестен.
        static func offset(from car: CLLocationCoordinate2D, to point: CLLocationCoordinate2D,
                           bearing: Double?, id: Int? = nil) -> Keep {
            let k = cos(car.latitude * .pi / 180) * 111_320
            let east = (point.longitude - car.longitude) * k
            let north = (point.latitude - car.latitude) * 111_320
            guard let bearing, bearing.isFinite, bearing >= 0 else {
                return Keep(forward: (east * east + north * north).squareRoot(), right: 0, anyDirection: true, id: id)
            }
            let a = bearing * .pi / 180
            return Keep(forward: east * sin(a) + north * cos(a), right: east * cos(a) - north * sin(a), id: id)
        }
    }

    /// Где на экране карта не закрыта: доли высоты под верхней и нижней
    /// панелями и точки по бокам под кнопками. Ширина 0 — сбоку не меряем.
    struct Clear: Equatable, Sendable {
        var top = 0.0
        var bottom = 0.0
        var width = 0.0
        var side = 0.0
        /// Запас над удерживаемой точкой — точки экрана В ЕЁ СТРОКЕ; 0 — прежний
        /// запас в метрах центра экрана (телефон, приборка). На наклоне у
        /// верхней кромки метр мельче в разы: от задуманных 28 оставалось 7–9
        /// точек, и значок 38 уходил наполовину под бар (владелец, 09.11).
        var topKeepPoints = 0.0
        /// Нижние панели в строке машины (29.11): справа — прибор плитки или
        /// док машины, слева — плашка улицы. Верхняя кромка — доля высоты,
        /// ширины — точки от своего края; 0 — панели нет. Точка, чей значок с
        /// запасом заходит в их строки, держится между ними.
        var cornerTop = 0.0
        var cornerWidth = 0.0
        var cornerLeftWidth = 0.0

        /// Заходит ли значок точки в строке `row` (доля ниже центра) в строки
        /// нижних панелей.
        func inCorner(row: Double, viewHeight: Double) -> Bool {
            (cornerWidth > 0 || cornerLeftWidth > 0)
                && (0.5 + row) * viewHeight + DriveCamera.keepMarginPoints >= cornerTop * viewHeight
        }
    }

    /// Вертикальный угол обзора MapLibre Native (util::DEFAULT_FOV).
    static let fieldOfView = 0.6435011087932844
    /// Масштаб, с которого стиль рисует разметку и стрелки полос
    /// (make_style.LANE_MARKINGS_FROM).
    static let laneZoom = 17.0
    /// Где машина по высоте свободной полосы экрана телефона (вид телефона
    /// ставит её сам — MapViewport.meY — и долю не читает).
    static let phoneCarShare = 0.72

    // MARK: - Ступени зума

    /// Ступень зума по скорости: город (полосы видны), быстрая дорога, магистраль.
    enum Tier: Int, Comparable, CaseIterable, Sendable {
        case city, fast, highway

        static func < (a: Tier, b: Tier) -> Bool { a.rawValue < b.rawValue }

        /// Выше этой скорости — уже эта ступень, км/ч.
        var enterKmh: Double {
            switch self {
            case .city: 0
            case .fast: AppConfig.driveTierFastKmh
            case .highway: AppConfig.driveTierHighwayKmh
            }
        }

        var faster: Tier? { Tier(rawValue: rawValue + 1) }
        var slower: Tier? { Tier(rawValue: rawValue - 1) }

        /// Ступень по скорости без памяти: первый кадр поездки и `target`.
        static func plain(speedKmh: Double) -> Tier {
            let v = speedKmh.isFinite ? speedKmh : 0
            return Tier.allCases.last { v > $0.enterKmh || $0 == .city } ?? .city
        }
    }

    /// Масштаб ступени — один на экран этого вида, а не по высоте: полоса
    /// одного размера на любом экране, больший экран видит дальше.
    static func zoom(_ tier: Tier, screen: Screen) -> Double {
        let z = screen == .car ? AppConfig.driveTierZoomCar : AppConfig.driveTierZoomPhone
        switch tier {
        case .city: return z.city
        case .fast: return z.fast
        case .highway: return z.highway
        }
    }

    /// Мельче этого ради камеры кадр не уходит — ступень дальше своей.
    static func keepFloor(_ tier: Tier, screen: Screen) -> Double {
        if let out = tier.faster { return zoom(out, screen: screen) }
        return 2 * zoom(.highway, screen: screen) - zoom(.fast, screen: screen)
    }

    /// Самый мелкий масштаб удержания на любом экране — строка точки сбоку
    /// меряется на нём (`maxZoom(keeping:)`).
    static var lowestKeepZoom: Double {
        min(keepFloor(.highway, screen: .phone), keepFloor(.highway, screen: .car))
    }

    /// Смена ступени (09.12): вверх — когда скорость выше порога ступени
    /// `driveTierDwellSeconds` подряд, вниз — ниже порога на
    /// `driveTierDownHysteresisKmh` столько же; не чаще раза в
    /// `driveTierMinIntervalSeconds`. Сразу через ступень — если условие
    /// выдержано и для неё. Стоянка ступень не трогает: кадр заморожен, а
    /// скорость стоя честно «ниже порога» (тронулись — сразу на свою ступень).
    struct TierTracker: Sendable {
        private(set) var tier: Tier?
        /// Сколько раз ступень сменилась.
        private(set) var changes = 0
        private var changedAt: Date?
        /// С какого момента скорость подряд выше порога ступени (по `rawValue`).
        private var aboveSince: [Date?] = [nil, nil, nil]
        /// С какого момента подряд ниже порога ступени минус гистерезис.
        private var belowSince: [Date?] = [nil, nil, nil]

        @discardableResult
        mutating func update(speedKmh: Double, at now: Date) -> Tier {
            let v = speedKmh.isFinite ? max(0, speedKmh) : 0
            for t in Tier.allCases where t != .city {
                aboveSince[t.rawValue] = v > t.enterKmh ? (aboveSince[t.rawValue] ?? now) : nil
                belowSince[t.rawValue] = v < t.enterKmh - AppConfig.driveTierDownHysteresisKmh
                    ? (belowSince[t.rawValue] ?? now) : nil
            }
            guard let current = tier else {
                let first = Tier.plain(speedKmh: v)
                tier = first
                return first
            }
            func held(_ since: Date?) -> Bool {
                since.map { now.timeIntervalSince($0) >= AppConfig.driveTierDwellSeconds } ?? false
            }
            var wanted = current
            for t in Tier.allCases where t > current && held(aboveSince[t.rawValue]) { wanted = t }
            if wanted == current {
                // Вниз до самой медленной ступени, порог над которой выдержан.
                var t = current
                while let down = t.slower, held(belowSince[t.rawValue]) { t = down }
                wanted = t
            }
            let rested = changedAt.map { now.timeIntervalSince($0) >= AppConfig.driveTierMinIntervalSeconds } ?? true
            if wanted != current, rested {
                tier = wanted
                changedAt = now
                changes += 1
            }
            return tier ?? current
        }
    }

    // MARK: - Манёвр

    /// Развилка: с какого времени до неё камера начинает подтягиваться, и
    /// не дальше/не ближе каких расстояний.
    static let maneuverLeadSeconds = 15.0
    static let maneuverWindowMin = 150.0
    static let maneuverWindowMax = 450.0

    static func maneuverWindow(speedKmh: Double) -> Double {
        let mps = max(0, speedKmh.isFinite ? speedKmh : 0) / 3.6
        return min(maneuverWindowMax, max(maneuverWindowMin, mps * maneuverLeadSeconds))
    }

    /// У самой развилки.
    static let maneuverCloseMeters = 80.0
    /// Порог масштаба у развилки (стрелки полос) и запас обзора за ней.
    static let maneuverMinZoom = 17.3
    static let maneuverMarginMeters = 40.0

    // MARK: - Поправка водителя

    /// Шаг поправки «+ / −» в пределах `limit`. Окно поворота её не трогает
    /// (09.12): что выбрал водитель, то и держится.
    static func steppedBias(_ bias: Double, zoomIn: Bool, limit: Double) -> Double {
        min(limit, max(-limit, bias + (zoomIn ? 1 : -1)))
    }

    /// Поправку «+ / −» снимает только новая поездка: держится до её конца,
    /// и ни маршрут, ни поворот её не сбрасывают (09.12). До 08.12 она жила
    /// до конца подключения — «−», нажатый вчера на трассе, мельчил сегодняшний город.
    static func biasResets(wasTrip: Bool, isTrip: Bool) -> Bool {
        isTrip && !wasTrip
    }

    // MARK: - Камера в кадре

    /// Дальше этого «держать в кадре» не действует.
    static let keepAheadMaxMeters = 500.0
    /// Запас вокруг удерживаемой точки, точки экрана: значок тревоги — 38.
    static let keepMarginPoints = 28.0

    /// Камеру уже проехали или она сбоку: курс известен, а точка не в конусе
    /// `driveKeepMovingConeDegrees` впереди. Такую не держим ни на какой
    /// скорости (09.12): ради камеры позади на 3 км/ч кадр уходил в район.
    /// Без курса сторона неизвестна — держим.
    static func isPassed(_ keep: Keep) -> Bool {
        guard !keep.anyDirection else { return false }
        let cone = tan(AppConfig.driveKeepMovingConeDegrees * .pi / 180)
        return keep.forward <= 0 || abs(keep.right) > keep.forward * cone
    }

    /// Что держать в кадре: ближайшую камеру — кроме своей. Своя камера
    /// (CameraFamiliarity, «без голоса») знакома водителю, о ней молчит голос,
    /// и тянуть ради неё кадр незачем (снимок 63, 21.10).
    static func keep(camera id: Int, at point: CLLocationCoordinate2D, familiar: Set<Int>,
                     from car: CLLocationCoordinate2D, bearing: Double?) -> Keep? {
        guard !familiar.contains(id) else { return nil }
        return Keep.offset(from: car, to: point, bearing: bearing, id: id)
    }

    // MARK: - Кадр

    /// Разбор кадра без памяти: из чего он складывается.
    struct Plan: Equatable, Sendable {
        /// Масштаб ступени.
        var base: Double
        /// Масштаб ради удерживаемых точек (≤ base, ≥ keepFloor); nil — держать нечего.
        var keepZoom: Double?
        /// Масштаб подъезда к развилке; nil — не в окне.
        var approachZoom: Double?
        /// У самой развилки (`maneuverCloseMeters`): стрелки полос старше камеры.
        var atTurn = false
        var pitch: Double
        var share: Double

        /// Кадр без удержаний. В окне подъезда камера впереди держит кадр,
        /// пока развилка не вплотную, — иначе кадр отъехал бы ради камеры и
        /// через секунды снова приблизился к развилке; у развилки — полосы.
        var zoom: Double {
            guard let approachZoom else { return keepZoom ?? base }
            if let keepZoom, !atTurn { return keepZoom }
            return max(keepZoom ?? base, approachZoom)
        }
    }

    /// - Parameters:
    ///   - tier: ступень; nil — по скорости без памяти (`Tier.plain`).
    ///   - framesManeuver: в окне подъезда; nil — по окну скорости.
    ///   - maneuverDistance: метров по маршруту до следующего манёвра, nil — нет.
    ///   - viewHeight: высота вида карты, точки.
    ///   - carY: где машина по высоте вида (0 — верх, 1 — низ) при данной доле.
    ///   - keep: ближайшая камера; `alsoKeep` — цель и парковки у неё (29.H).
    ///   - clear: незакрытая часть экрана: «видно» — до нижней кромки
    ///     верхней панели, до верхней кромки нижней и до кнопок сбоку.
    static func plan(tier: Tier? = nil, speedKmh: Double, maneuverDistance: Double?,
                     framesManeuver: Bool? = nil, pitchAllowed: Bool,
                     maxPitch: Double = AppConfig.engineMapPitchDegrees, screen: Screen = .phone,
                     keep: Keep? = nil, alsoKeep: [Keep] = [],
                     viewHeight: Double, latitude: Double, clear: Clear = Clear(),
                     carY: (Double) -> Double) -> Plan {
        let tier = tier ?? .plain(speedKmh: speedKmh)
        let pitch = pitchAllowed ? min(max(0, maxPitch), AppConfig.driveFollowPitchDegrees) : 0
        let base = zoom(tier, screen: screen)
        let keeps = ([keep].compactMap { $0 } + alsoKeep).filter {
            $0.distance.isFinite && $0.distance <= keepAheadMaxMeters && !isPassed($0)
        }
        // Машина внизу (экран машины и плитка, 29.11): без курса точка рядом
        // держится в любую сторону, а позади машины места нет — машина выше,
        // пока курса нет; появился курс — плавно вниз (Smoother).
        var share = screen == .car ? AppConfig.carPlayMeShare : phoneCarShare
        if screen == .car, keeps.contains(where: \.anyDirection) {
            share = min(share, AppConfig.carPlayNoCourseMeShare)
        }
        let y = carY(share)

        // Камера: кадр отъезжает, только если на ступень дальше она уже
        // видна, — отъезд, который её не покажет, только мельчит карту.
        let floor = keepFloor(tier, screen: screen)
        var keepZoom: Double?
        for point in keeps {
            let cap = maxZoom(keeping: point, pitchDegrees: pitch, viewHeight: viewHeight, carY: y,
                              latitude: latitude, clear: clear)
            guard cap >= floor - 1e-9 else { continue }
            keepZoom = min(keepZoom ?? base, base, max(floor, cap))
        }

        // Развилка в окне подъезда: обзор до неё с запасом, к ней — стрелки
        // полос; только крупнее ступени, мельче — никогда.
        var approachZoom: Double?
        var atTurn = false
        if let d = maneuverDistance, d.isFinite, d >= 0,
           framesManeuver ?? (d < maneuverWindow(speedKmh: speedKmh)) {
            let showing = zoomShowing(d + maneuverMarginMeters, pitchDegrees: pitch, viewHeight: viewHeight,
                                      carY: y, latitude: latitude, clearTop: clear.top)
            approachZoom = min(max(base, maneuverMinZoom), showing)
            atTurn = d <= maneuverCloseMeters
        }
        return Plan(base: base, keepZoom: keepZoom, approachZoom: approachZoom, atTurn: atTurn,
                    pitch: pitch, share: share)
    }

    /// Целевой кадр без памяти (ступень по скорости, без удержаний) — для
    /// снимков, тестов и расчётов «что будет на этой скорости».
    static func target(tier: Tier? = nil, speedKmh: Double, maneuverDistance: Double?, pitchAllowed: Bool,
                       maxPitch: Double = AppConfig.engineMapPitchDegrees,
                       screen: Screen = .phone,
                       keep: Keep? = nil, alsoKeep: [Keep] = [],
                       viewHeight: Double, latitude: Double, clear: Clear = Clear(),
                       carY: (Double) -> Double) -> Frame {
        let p = plan(tier: tier, speedKmh: speedKmh, maneuverDistance: maneuverDistance,
                     pitchAllowed: pitchAllowed, maxPitch: maxPitch, screen: screen, keep: keep,
                     alsoKeep: alsoKeep, viewHeight: viewHeight, latitude: latitude, clear: clear, carY: carY)
        return Frame(zoom: p.zoom, pitchDegrees: p.pitch, carShare: p.share)
    }

    // MARK: - Геометрия движка

    /// Метров на точку в центре экрана при масштабе `zoom` (тайл MapLibre —
    /// 512 точек).
    static func metersPerPoint(zoom: Double, latitude: Double) -> Double {
        40_075_016.686 * cos(latitude * .pi / 180) / (512 * pow(2, zoom))
    }

    /// Охват по высоте вида для движка (EngineMapView считает масштаб из
    /// охвата той же формулой — круг замкнут).
    static func span(zoom: Double, viewHeight: Double, latitude: Double) -> Double {
        metersPerPoint(zoom: zoom, latitude: latitude) * max(1, viewHeight)
    }

    /// Сколько метров земли от точки центра экрана до точки, лежащей на
    /// `share` высоты вида ниже центра (share > 0 — к зрителю), при наклоне.
    /// На наклоне 0 это `span · share` — прежняя формула вида сверху.
    static func groundOffset(spanMeters: Double, share: Double, pitchDegrees: Double) -> Double {
        let half = tan(fieldOfView / 2)
        let distance = spanMeters / 2 / half          // камера → центр
        let p = pitchDegrees * .pi / 180
        let angle = atan(2 * share * half)            // луч к точке от оси взгляда
        // Горизонт: выше него земли нет — ограничиваем «очень далеко».
        let below = p - angle
        guard below < .pi / 2 - 0.01 else { return -distance * 50 }
        return distance * (sin(p) - cos(p) * tan(below))
    }

    /// На сколько метров центр экрана впереди машины, чтобы машина стояла на
    /// `anchorY` высоты вида.
    static func centreAhead(spanMeters: Double, anchorY: Double, pitchDegrees: Double) -> Double {
        groundOffset(spanMeters: spanMeters, share: anchorY - 0.5, pitchDegrees: pitchDegrees)
    }

    /// Сколько метров дороги видно от машины до верхнего края вида или — с
    /// `clearTop` — до нижней кромки верхней панели.
    static func visibleAhead(zoom: Double, pitchDegrees: Double, viewHeight: Double,
                             carY: Double, latitude: Double, clearTop: Double = 0) -> Double {
        let span = span(zoom: zoom, viewHeight: viewHeight, latitude: latitude)
        // Кромка ниже машины — не обзор: панель не бывает выше «я».
        let top = min(max(0, clearTop), max(0, carY - 0.05))
        let toTop = -groundOffset(spanMeters: span, share: top - 0.5, pitchDegrees: pitchDegrees)
        return toTop + centreAhead(spanMeters: span, anchorY: carY, pitchDegrees: pitchDegrees)
    }

    /// Сколько метров видно от машины назад, до верхней кромки нижней
    /// панели; 0 — панель выше машины.
    static func visibleBehind(zoom: Double, pitchDegrees: Double, viewHeight: Double,
                              carY: Double, latitude: Double, clearBottom: Double = 0) -> Double {
        let bottom = 1 - min(max(0, clearBottom), 1)
        guard bottom > carY + 0.02 else { return 0 }
        let span = span(zoom: zoom, viewHeight: viewHeight, latitude: latitude)
        return groundOffset(spanMeters: span, share: bottom - 0.5, pitchDegrees: pitchDegrees)
            - groundOffset(spanMeters: span, share: carY - 0.5, pitchDegrees: pitchDegrees)
    }

    /// В какой строке вида (доля высоты ниже центра; меньше нуля — выше)
    /// лежит точка в `forward` метрах впереди машины (назад — меньше нуля),
    /// машина — на `carY`. Обратная к `groundOffset`; на наклоне 0 — линейно.
    static func rowShare(forward: Double, zoom: Double, pitchDegrees: Double, viewHeight: Double,
                         carY: Double, latitude: Double) -> Double {
        let span = span(zoom: zoom, viewHeight: viewHeight, latitude: latitude)
        let half = tan(fieldOfView / 2)
        let distance = span / 2 / half
        let p = pitchDegrees * .pi / 180
        // От центра к зрителю: машина ниже центра, точка — на `forward` дальше.
        let toward = centreAhead(spanMeters: span, anchorY: carY, pitchDegrees: pitchDegrees) - forward
        let below = atan((sin(p) - toward / distance) / cos(p))
        return tan(p - below) / (2 * half)
    }

    /// Метров на точку поперёк экрана в строке `share` ниже центра, к
    /// метрам на точку в центре: на наклоне ближние строки мельче.
    static func lateralScale(share: Double, pitchDegrees: Double) -> Double {
        let a = atan(2 * share * tan(fieldOfView / 2))
        let p = pitchDegrees * .pi / 180
        let ratio = cos(p) * cos(a) / cos(p - a)
        return ratio.isFinite && ratio > 0 ? ratio : 1
    }

    /// Самый крупный масштаб, при котором `keep` в незакрытой части экрана с
    /// запасом `keepMarginPoints`. Обзор в любую сторону ∝ 2^-zoom, запас —
    /// в точках, поэтому решение в одну строку на каждую сторону.
    static func maxZoom(keeping keep: Keep, pitchDegrees: Double, viewHeight: Double,
                        carY: Double, latitude: Double, clear: Clear) -> Double {
        let reference = 17.0
        let margin = keepMarginPoints * metersPerPoint(zoom: reference, latitude: latitude)
        var cap = Double.infinity
        /// `seen` — обзор в эту сторону на эталонном масштабе, `need` — метров до точки.
        func limit(_ seen: Double, _ need: Double) {
            guard seen > margin, need > 0 else { return }
            cap = min(cap, reference - log2(need / (seen - margin)))
        }
        // Запас в точках строки: кромка опущена на него, а метровый запас
        // возвращён — `limit` его вычтет. Обзор до кромки ∝ 2^-zoom, решение точное.
        let ahead = clear.topKeepPoints > 0
            ? visibleAhead(zoom: reference, pitchDegrees: pitchDegrees, viewHeight: viewHeight, carY: carY,
                           latitude: latitude, clearTop: clear.top + clear.topKeepPoints / max(1, viewHeight)) + margin
            : visibleAhead(zoom: reference, pitchDegrees: pitchDegrees, viewHeight: viewHeight,
                           carY: carY, latitude: latitude, clearTop: clear.top)
        let behind = visibleBehind(zoom: reference, pitchDegrees: pitchDegrees, viewHeight: viewHeight,
                                   carY: carY, latitude: latitude, clearBottom: clear.bottom)
        let usable = clear.width / 2 - clear.side
        let perPoint = metersPerPoint(zoom: reference, latitude: latitude)
        func half(atShare share: Double) -> Double {
            usable > 0 ? perPoint * usable * lateralScale(share: share, pitchDegrees: pitchDegrees) : 0
        }
        if keep.anyDirection {
            // Сторона неизвестна — точка обязана влезть в самую короткую.
            let sides = [ahead, behind, half(atShare: carY - 0.5)].filter { $0 > margin }
            if let shortest = sides.min() { limit(shortest, keep.distance) }
            return cap
        }
        if keep.forward >= 0 {
            limit(ahead, keep.forward)
            // Вбок — мерка строки самой точки, но не щедрее центра. Выше центра
            // строки крупнее, и мерка центра там — запас; а между машиной и
            // центром мельче: на наклоне мерка центра обещала на 10 % больше
            // места, чем есть. Строка зависит от масштаба, масштаб — от
            // строки: несколько шагов, каждый только ужимает (отдаление
            // опускает точку к строке машины, где мельче).
            // Справа в строках нижней панели — только до её левой кромки (29.11).
            // Строка — на самом мелком масштабе удержания: отдаление опускает
            // точку к строке машины, и потолок обязан держать и там.
            let right = abs(keep.right)
            let lowest = rowShare(forward: keep.forward, zoom: lowestKeepZoom,
                                  pitchDegrees: pitchDegrees, viewHeight: viewHeight, carY: carY, latitude: latitude)
            let corner = keep.right > 0 ? clear.cornerWidth : clear.cornerLeftWidth
            let room = clear.inCorner(row: lowest, viewHeight: viewHeight)
                ? min(usable, clear.width / 2 - corner) : usable
            if right > 0, room > 0 {
                var scale = 1.0
                for _ in 0..<5 {
                    let seen = perPoint * room * scale
                    guard seen > margin else { break }
                    let zoom = reference - log2(right / (seen - margin))
                    cap = min(cap, zoom)
                    let row = rowShare(forward: keep.forward, zoom: zoom, pitchDegrees: pitchDegrees,
                                       viewHeight: viewHeight, carY: carY, latitude: latitude)
                    let next = min(1, lateralScale(share: row, pitchDegrees: pitchDegrees))
                    guard next < scale - 1e-6 else { break }
                    scale = next
                }
            }
        } else {
            limit(behind, -keep.forward)
            // Позади — самая мелкая строка, нижняя кромка.
            limit(half(atShare: 0.5 - min(max(0, clear.bottom), 1)), abs(keep.right))
        }
        return cap
    }

    /// Масштаб, при котором впереди видно ровно `meters`. Обзор обратно
    /// пропорционален 2^zoom при том же наклоне — решается в одну строку.
    static func zoomShowing(_ meters: Double, pitchDegrees: Double, viewHeight: Double,
                            carY: Double, latitude: Double, clearTop: Double = 0) -> Double {
        let reference = 17.0
        let seen = visibleAhead(zoom: reference, pitchDegrees: pitchDegrees, viewHeight: viewHeight,
                                carY: carY, latitude: latitude, clearTop: clearTop)
        guard seen > 0, meters > 0 else { return reference }
        return reference + log2(seen / meters)
    }

    // MARK: - Стоянка

    /// «Стоим» для кадра (85, «при остановке болтается»; с 09.12 кадр стоя
    /// заморожен целиком — `Director`): встали — `driveParkEnterSeconds` не
    /// быстрее `driveParkEnterKmh`; тронулись — `driveParkExitSeconds` не
    /// медленнее `driveParkExitKmh` или один фикс с `driveParkExitFastKmh`.
    /// Поворот карты стоя — последний курс до остановки.
    struct Parking: Sendable {
        private(set) var parked = false
        /// Поворот карты стоя — последний курс до остановки; −1 — движок держит свой.
        private(set) var heldCourse: Double = -1
        private var lastCourse: Double = -1
        private var slowSince: Date?
        private var fastSince: Date?

        mutating func update(speedKmh: Double, course: Double, at now: Date) {
            let v = speedKmh.isFinite ? max(0, speedKmh) : 0
            if parked {
                if v >= AppConfig.driveParkExitFastKmh {
                    leave()
                } else if v >= AppConfig.driveParkExitKmh {
                    let since = fastSince ?? now
                    fastSince = since
                    if now.timeIntervalSince(since) >= AppConfig.driveParkExitSeconds { leave() }
                } else {
                    fastSince = nil
                }
                return
            }
            guard v <= AppConfig.driveParkEnterKmh else {
                if course.isFinite, course >= 0 { lastCourse = course }
                slowSince = nil
                return
            }
            let since = slowSince ?? now
            slowSince = since
            if now.timeIntervalSince(since) >= AppConfig.driveParkEnterSeconds {
                parked = true
                heldCourse = lastCourse
                fastSince = nil
            }
        }

        func course(_ live: Double) -> Double { parked ? heldCourse : live }

        private mutating func leave() {
            parked = false
            slowSince = nil
            fastSince = nil
        }
    }

    // MARK: - Ведение кадра

    /// Кадр поездки с памятью — одна на карту (телефон, экран машины, плитка).
    /// Порядок решений на тике:
    /// 1. стоим (`Parking`) — кадр как был: ни ступень, ни развилка, ни
    ///    камера его не трогают; горячий телефон — только наклон к нулю;
    /// 2. ступень по скорости (`TierTracker`);
    /// 3. камера впереди — отъезд не больше ступени, и самый дальний за её
    ///    подъезд держится, пока её не проехали (ни шаг расстояния, ни шум
    ///    позиции не качают кадр обратно);
    /// 4. развилка — с входа в окно подъезда масштаб только растёт (не мельче
    ///    показанного; камера впереди держит его, пока развилка не вплотную)
    ///    и держится до выхода из поворота (расстояние выросло — это уже
    ///    следующий); удержание камеры после него начинается заново;
    /// 5. сглаживание (`Smoother`).
    struct Director: Sendable {
        private(set) var parking = Parking()
        private(set) var tiers = TierTracker()
        private var smoother = Smoother()
        /// Кадр стоянки.
        private var frozen: Frame?
        /// Подъезд к развилке: последнее расстояние и самый крупный масштаб.
        private var approach: (distance: Double, zoom: Double)?
        /// Отъезд ради камеры: чья точка, её расстояние вперёд, самый мелкий
        /// масштаб и когда её видели.
        private var hold: (id: Int?, forward: Double, zoom: Double, at: Date)?

        var parked: Bool { parking.parked }
        var tier: Tier? { tiers.tier }
        var inApproach: Bool { approach != nil }

        /// Стоянка по скорости; курс для поворота карты (стоя — последний до остановки).
        mutating func observe(speedKmh: Double, course: Double, at now: Date) -> Double {
            parking.update(speedKmh: speedKmh, course: course, at: now)
            return parking.course(course)
        }

        /// Цель и сглаженный кадр. `observe` — раньше на том же тике.
        mutating func step(speedKmh: Double, maneuverDistance: Double?, pitchAllowed: Bool,
                           maxPitch: Double = AppConfig.engineMapPitchDegrees, screen: Screen = .phone,
                           keep: Keep? = nil, alsoKeep: [Keep] = [],
                           viewHeight: Double, latitude: Double, clear: Clear = Clear(),
                           carY: (Double) -> Double, at now: Date) -> (target: Frame, frame: Frame) {
            let tier = tiers.update(speedKmh: speedKmh, at: now)
            if parking.parked, let still = frozen ?? smoother.frame {
                if frozen == nil {
                    frozen = still
                    smoother.settle()
                }
                var target = still
                if !pitchAllowed { target.pitchDegrees = 0 }
                return (target, smoother.step(toward: target, at: now))
            }
            if frozen != nil {
                // Тронулись: от кадра стоянки — плавно, а не прыжком после паузы рендера.
                frozen = nil
                smoother.touch(at: now)
            }
            let d = maneuverDistance.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
            if let a = approach, d.map({ $0 > a.distance + AppConfig.driveManeuverExitRiseMeters }) ?? true {
                approach = nil
                // Удержание камеры после поворота — заново, а не прежний
                // отъезд, когда камера уже рядом и видна.
                hold = nil
            }
            let framing = approach != nil || d.map { $0 < maneuverWindow(speedKmh: speedKmh) } ?? false
            let p = plan(tier: tier, speedKmh: speedKmh, maneuverDistance: d, framesManeuver: framing,
                         pitchAllowed: pitchAllowed, maxPitch: maxPitch, screen: screen, keep: keep,
                         alsoKeep: alsoKeep, viewHeight: viewHeight, latitude: latitude, clear: clear, carY: carY)
            var zoom = p.base
            var held = p
            if let k = p.keepZoom {
                let id = keep?.id, forward = keep?.forward ?? 0
                if let h = hold, h.id == id, forward <= h.forward + AppConfig.driveKeepSwitchMeters {
                    // Ступень сменилась вниз — удержание не дальше ступени от новой.
                    hold = (id, forward, max(min(h.zoom, k), keepFloor(tier, screen: screen)), now)
                } else {
                    hold = (id, forward, k, now)
                }
                zoom = hold?.zoom ?? k
                held.keepZoom = zoom
            } else if var h = hold {
                // Камеры в кадре нет (ниже 10 км/ч «ближайшей» становится
                // камера соседней улицы, её не держим), а удерживаемую ещё не
                // проехали — по пройденному пути: иначе кадр приближался бы и
                // отъезжал на каждом пороге скорости (замер 21.10).
                let dt = min(AppConfig.driveKeepCoastStepSeconds, max(0, now.timeIntervalSince(h.at)))
                h.forward -= max(0, speedKmh) / 3.6 * dt
                h.at = now
                if h.forward > 0 {
                    hold = h
                    zoom = max(h.zoom, keepFloor(tier, screen: screen))
                    held.keepZoom = min(zoom, p.base)
                    zoom = held.keepZoom ?? zoom
                } else {
                    hold = nil
                }
            }
            if held.approachZoom != nil, let d {
                // С входа в окно — только крупнее и не мельче показанного:
                // кадр мог ещё отъезжать ради камеры.
                zoom = max(approach?.zoom ?? smoother.frame?.zoom ?? -.infinity, held.zoom)
                approach = (d, zoom)
            }
            let target = Frame(zoom: zoom, pitchDegrees: p.pitch, carShare: p.share)
            return (target, smoother.step(toward: target, at: now))
        }

        mutating func reset() {
            self = Director()
        }
    }

    // MARK: - Плавность

    /// Сглаживание во времени: кадр подходит к цели экспоненциально (τ 2 с),
    /// не быстрее `driveZoomOutLevelsPerSecond` на отъезд и
    /// `driveZoomInLevelsPerSecond` на приближение. Гистерезиса здесь нет: с
    /// 09.12 цель и так меняется только по событиям (`Director`), а мёртвые
    /// зоны и выдержки прежнего сглаживания задерживали честные переходы и
    /// оставляли кадр в десятой уровня от цели.
    struct Smoother: Sendable {
        private(set) var frame: Frame?
        private var time: Date?
        /// Масштаб без округления: округлённый шаг на частых вызовах (кадр
        /// SwiftUI, а не фикс) был бы нулём, и кадр стоял бы.
        private var exact = 0.0

        /// Постоянная времени, с.
        static let tau = 2.0
        /// После паузы дольше этого — сразу к цели (вернулись к карте).
        static let maxGap = 5.0
        /// Ближе этого к цели — уже у цели (шаг округления ×2).
        static let snap = 0.02

        mutating func step(toward target: Frame, at now: Date) -> Frame {
            defer { time = now }
            guard var current = frame, let last = time else { return jump(to: target) }
            let dt = now.timeIntervalSince(last)
            guard dt >= 0, dt <= Self.maxGap else { return jump(to: target) }
            let k = 1 - exp(-dt / Self.tau)
            exact = glide(exact, toward: target.zoom, k: k, dt: dt)
            // Движку — с шагом 0,01: не новая анимация на каждую тысячную.
            current.zoom = exact == target.zoom ? exact : (exact / 0.01).rounded() * 0.01
            current.pitchDegrees = approach(current.pitchDegrees, target.pitchDegrees, k, snap: 0.5, step: 0.5)
            current.carShare = approach(current.carShare, target.carShare, k, snap: 0.004, step: 0.002)
            frame = current
            return current
        }

        /// Кадр стоит там, где показан: точный масштаб — равный показанному.
        mutating func settle() {
            if let frame { exact = frame.zoom }
        }

        /// Отсчёт времени заново: следующий шаг — плавно, даже после долгой паузы.
        mutating func touch(at now: Date) {
            if frame != nil { time = now }
        }

        mutating func reset() {
            self = Smoother()
        }

        private mutating func jump(to target: Frame) -> Frame {
            frame = target
            exact = target.zoom
            return target
        }

        /// Ход масштаба к цели: экспонента, но не быстрее предела стороны.
        private func glide(_ value: Double, toward target: Double, k: Double, dt: Double) -> Double {
            let delta = (target - value) * k
            let limited = min(AppConfig.driveZoomInLevelsPerSecond * dt,
                              max(-AppConfig.driveZoomOutLevelsPerSecond * dt, delta))
            let next = value + limited
            return abs(target - next) < Self.snap ? target : next
        }

        /// Шаг к цели, округлённый: движок не получает новую анимацию на
        /// каждую тысячную долю.
        private func approach(_ value: Double, _ target: Double, _ k: Double,
                              snap: Double, step: Double) -> Double {
            let next = value + (target - value) * k
            if abs(target - next) < snap { return target }
            return (next / step).rounded() * step
        }
    }
}
