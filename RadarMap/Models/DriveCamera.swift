//
//  DriveCamera.swift
//  RadarMap
//
//  Камера карты в поездке — одна для телефона и машины.
//
//  До 12.10 камера задавала ОХВАТ — сколько метров уложить по высоте экрана:
//  в машине 200–1100 м, на телефоне 420–1600 м. На экране машины высотой
//  382 точки это масштаб 14,3–16,8, на телефоне 15,3–16,7, а разметка полос
//  и стрелки полос в стиле начинаются с 17 (на 16-м пунктиры многополосной
//  улицы сливались в рябь). Итог: полосы, ради которых строили свои тайлы, в
//  поездке не были видны НИКОГДА («полосы не видны», владелец, 12.10). И чем
//  ниже экран, тем мельче всё на нём — широкий низкий экран машины показывал
//  ту же картинку, только меньше.
//
//  Теперь камера задаёт МАСШТАБ, как у больших навигаторов: полоса — одного
//  размера на любом экране, а большой экран показывает больше дороги, а не
//  ту же дорогу крупнее. Правило одно: самый крупный масштаб, при котором
//  впереди видно `lookahead` секунд пути, — но не мельче порога полос там,
//  где полосы решают (город, подъезд к развилке). Обзор на скорости даёт
//  прежде всего наклон (до 58° — см. AppConfig.engineMapPitchDegrees), и
//  только потом отдаление: так у Amap и Baidu, где водитель видит свою полосу.
//
//  Перед манёвром камера подтягивается к развилке: наклон уменьшается, порог
//  масштаба поднимается до стрелок полос, а требуемый обзор — ровно «до
//  развилки и чуть дальше», так что поворот остаётся в кадре, пока камера
//  приближается (прежняя стягивала охват, пока развилка была ЗА краем экрана).
//
//  Геометрия — та же, что у движка: вертикальный угол обзора MapLibre
//  (`fieldOfView`), камера смотрит в точку центра экрана. Отсюда и точное
//  место машины на наклонной карте (`centreAhead`): прежняя формула для вида
//  сверху на наклоне ставила машину на 5 % высоты выше задуманного.
//
//  Экран машины — свой профиль (18.10, «при езде нормального вида нет»):
//  порог полос z17 на всей городской скорости давал на экране машины 106 м
//  дороги впереди на 40 км/ч и 175 м на 60 — следующий перекрёсток за краем.
//  В машине впереди видно секунды пути, как у больших навигаторов (283 м на
//  40 км/ч, 403 м на 50, 442 м на 60 — с 29.11), полосы — стоя, ползком и на
//  подъезде к манёвру; телефон не меняется.
//
//  Чистая логика, время — параметром; покрыто DriveCameraTests.
//

import CoreLocation
import Foundation

nonisolated enum DriveCamera {

    /// Чей экран: у машины свой профиль — обзор впереди важнее разметки.
    enum Screen: Sendable {
        case phone, car
    }

    /// Что задаёт скорость: наклон, нужный обзор и пределы масштаба.
    struct Profile: Equatable, Sendable {
        let pitchDegrees: Double
        /// Секунд пути, которые обязаны быть видны впереди машины.
        let lookaheadSeconds: Double
        let minZoom: Double
        let maxZoom: Double
        /// Где машина по высоте свободной полосы экрана (0 — верх, 1 — низ).
        let carShare: Double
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
    /// тогда точка обязана влезть в любую сторону.
    struct Keep: Equatable, Sendable {
        var forward: Double
        var right: Double
        var anyDirection = false

        var distance: Double { (forward * forward + right * right).squareRoot() }

        /// Смещение `point` от машины при повороте карты `bearing` (куда
        /// смотрит верх экрана, градусы); nil или отрицательный — неизвестен.
        static func offset(from car: CLLocationCoordinate2D, to point: CLLocationCoordinate2D,
                           bearing: Double?) -> Keep {
            let k = cos(car.latitude * .pi / 180) * 111_320
            let east = (point.longitude - car.longitude) * k
            let north = (point.latitude - car.latitude) * 111_320
            guard let bearing, bearing.isFinite, bearing >= 0 else {
                return Keep(forward: (east * east + north * north).squareRoot(), right: 0, anyDirection: true)
            }
            let a = bearing * .pi / 180
            return Keep(forward: east * sin(a) + north * cos(a), right: east * cos(a) - north * sin(a))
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

    /// Наклон стоя и ползком (до 10 км/ч), градусы — см. `pitched` (27.L).
    static let standingPitch = 35.0

    private struct Knot {
        let kmh, pitch, seconds, minZoom, maxZoom, share: Double
    }

    /// С наклоном. Стоя и ползком (0–10 км/ч: стоянка, светофор, шум GPS на
    /// месте) — лёгкий наклон `standingPitch` (35°, 27.L, 22.10): вид строго
    /// сверху на стоянке читался чертежом, а машина в CarPlay — с наклоном,
    /// и владелец видел на телефоне плоскую карту («наклон в CarPlay есть, а
    /// на телефоне нет»). 35° — а не 50, как на ходу: перекрёсток впереди
    /// остаётся крупным (стрелки полос в 60 м — z17,9 на телефоне, z17,06 в
    /// машине 382 pt), а дорога уже уходит вдаль. Вид сверху (20°) — только
    /// вплотную у манёвра (окно поворота ниже). Узлы 0, 5 и 10 км/ч — одно
    /// значение: остановка у светофора (5 ↔ 12 км/ч) не «кланяется» туда-сюда,
    /// подъём начинается после 10 км/ч и идёт к таблице 25.D (50–58°) — без
    /// отдельного гистерезиса по скорости: полка шире шума скорости, а
    /// остаток гладит Smoother. До 22.10 сверху было до 5 км/ч, до 21.10 —
    /// до 15. В движок наклон идёт не круче `maxPitch`
    /// (AppConfig.engineMapPitchDegrees, 58°); горячий телефон — плоская
    /// таблица. Обзор при меньшем наклоне добирает масштаб. В городе порог
    /// масштаба — полосы; на трассе ниже: на прямой важнее видеть дальше, а
    /// у съезда камера и так вернётся к полосам (манёвр).
    /// Узлы 5 и 10 км/ч лежат на прямой 0…15 по всем столбцам, кроме наклона, —
    /// масштаб, обзор и место машины от него не меняются (их ведёт 25.A).
    private static let pitched: [Knot] = [
        Knot(kmh: 0, pitch: standingPitch, seconds: 0, minZoom: 17.0, maxZoom: 18.0, share: 0.62),
        Knot(kmh: 5, pitch: standingPitch, seconds: 8.0 / 3, minZoom: 17.0, maxZoom: 18.0, share: 0.62),
        Knot(kmh: 10, pitch: standingPitch, seconds: 16.0 / 3, minZoom: 17.0, maxZoom: 18.0, share: 0.62),
        Knot(kmh: 15, pitch: 40, seconds: 8, minZoom: 17.0, maxZoom: 18.0, share: 0.62),
        Knot(kmh: 30, pitch: 50, seconds: 9, minZoom: 17.0, maxZoom: 17.9, share: 0.66),
        Knot(kmh: 50, pitch: 54, seconds: 10, minZoom: 17.0, maxZoom: 17.7, share: 0.70),
        Knot(kmh: 70, pitch: 56, seconds: 11, minZoom: 17.0, maxZoom: 17.5, share: 0.72),
        Knot(kmh: 90, pitch: 57, seconds: 13, minZoom: 16.4, maxZoom: 17.4, share: 0.74),
        Knot(kmh: 110, pitch: 58, seconds: 14, minZoom: 16.1, maxZoom: 17.3, share: 0.75),
        Knot(kmh: 130, pitch: 58, seconds: 15, minZoom: 15.9, maxZoom: 17.2, share: 0.75),
    ]

    /// Плоско (горячий телефон, «3D» выключено): без наклона обзор даёт
    /// только отдаление, и порог полос на скорости уступает обзору.
    private static let flat: [Knot] = [
        Knot(kmh: 0, pitch: 0, seconds: 0, minZoom: 17.0, maxZoom: 18.0, share: 0.62),
        Knot(kmh: 15, pitch: 0, seconds: 8, minZoom: 17.0, maxZoom: 18.0, share: 0.62),
        Knot(kmh: 40, pitch: 0, seconds: 9, minZoom: 16.4, maxZoom: 17.8, share: 0.68),
        Knot(kmh: 70, pitch: 0, seconds: 10, minZoom: 15.8, maxZoom: 17.4, share: 0.72),
        Knot(kmh: 100, pitch: 0, seconds: 11, minZoom: 15.3, maxZoom: 17.0, share: 0.74),
        Knot(kmh: 130, pitch: 0, seconds: 12, minZoom: 15.0, maxZoom: 16.8, share: 0.75),
    ]

    /// Экран машины с наклоном. Стоя и ползком (0–10 км/ч) — лёгкий наклон
    /// `standingPitch` на полосах (z17,2, около 110 м вперёд; сверху — только у
    /// манёвра, 27.L); дальше — наклон 25.D, как у Яндекса в той же машине; с 30 км/ч впереди 20–29 секунд пути, как у
    /// Apple и Яндекса на том же экране: на 40 км/ч — 283 м, на 50 — 403 м, на 60 — 442 м
    /// (382 pt, расчёт DriveCameraTests). Разметка полос с z17 на ходу в
    /// городе не видна — её возвращает подъезд к манёвру (порог z17.3).
    private static let carPitched: [Knot] = [
        Knot(kmh: 0, pitch: standingPitch, seconds: 0, minZoom: 17.0, maxZoom: 17.2, share: AppConfig.carPlayMeShare),
        Knot(kmh: 5, pitch: standingPitch, seconds: 10.0 / 3, minZoom: 17.0, maxZoom: 17.2, share: AppConfig.carPlayMeShare),
        Knot(kmh: 10, pitch: standingPitch, seconds: 20.0 / 3, minZoom: 17.0, maxZoom: 17.2, share: AppConfig.carPlayMeShare),
        Knot(kmh: 15, pitch: 38, seconds: 10, minZoom: 17.0, maxZoom: 17.2, share: AppConfig.carPlayMeShare),
        // Потолок 17,3, а не 17,4: под наклоном 25.D обзор добирается
        // ближе, кадр упирался в потолок, и размах в городе выходил за 1,8
        // уровня (DriveCameraBreathTests); 17,3 — порог стрелок у развилки.
        Knot(kmh: 30, pitch: 48, seconds: 22, minZoom: 16.4, maxZoom: 17.3, share: AppConfig.carPlayMeShare),
        // 29 с, а не 25 (29.11): на 50 км/ч впереди 403 м, а не 347 — как у Яндекса на плитке.
        Knot(kmh: 50, pitch: 53, seconds: 29, minZoom: 16.0, maxZoom: 17.2, share: AppConfig.carPlayMeShare),
        Knot(kmh: 70, pitch: 55, seconds: 24, minZoom: 15.7, maxZoom: 17.0, share: AppConfig.carPlayMeShare),
        Knot(kmh: 90, pitch: 57, seconds: 22, minZoom: 15.5, maxZoom: 16.8, share: AppConfig.carPlayMeShare),
        Knot(kmh: 110, pitch: 58, seconds: 21, minZoom: 15.3, maxZoom: 16.6, share: AppConfig.carPlayMeShare),
        Knot(kmh: 130, pitch: 58, seconds: 20, minZoom: 15.1, maxZoom: 16.4, share: AppConfig.carPlayMeShare),
    ]

    /// Экран машины плоско (горячий телефон): обзор — только отдалением.
    private static let carFlat: [Knot] = [
        Knot(kmh: 0, pitch: 0, seconds: 0, minZoom: 17.0, maxZoom: 17.2, share: AppConfig.carPlayMeShare),
        Knot(kmh: 15, pitch: 0, seconds: 10, minZoom: 17.0, maxZoom: 17.2, share: AppConfig.carPlayMeShare),
        Knot(kmh: 40, pitch: 0, seconds: 18, minZoom: 16.0, maxZoom: 17.2, share: AppConfig.carPlayMeShare),
        Knot(kmh: 70, pitch: 0, seconds: 18, minZoom: 15.4, maxZoom: 16.8, share: AppConfig.carPlayMeShare),
        Knot(kmh: 100, pitch: 0, seconds: 16, minZoom: 15.0, maxZoom: 16.4, share: AppConfig.carPlayMeShare),
        Knot(kmh: 130, pitch: 0, seconds: 15, minZoom: 14.8, maxZoom: 16.2, share: AppConfig.carPlayMeShare),
    ]

    /// Обзор впереди не короче этого и стоя.
    static let minLookaheadMeters = 60.0
    /// На экране машины стоя — перекрёсток впереди целиком, а не 60 м.
    static let carMinLookaheadMeters = 100.0

    static func minLookahead(_ screen: Screen) -> Double {
        screen == .car ? carMinLookaheadMeters : minLookaheadMeters
    }

    /// Обзор впереди стоя без развилки в кадре (StopView, 29.D).
    static func stopLookahead(_ screen: Screen) -> Double {
        screen == .car ? AppConfig.stopViewLookaheadCar : AppConfig.stopViewLookaheadPhone
    }

    /// Мельче этого вид на остановке не уходит — ни к дальней развилке, ни к
    /// концу пробки (удерживаемая камера — может: она старше).
    static func stopMinZoom(_ screen: Screen) -> Double {
        screen == .car ? AppConfig.stopViewMinZoomCar : AppConfig.stopViewMinZoomPhone
    }
    /// Развилка: с какого времени до неё камера начинает подтягиваться, и
    /// не дальше/не ближе каких расстояний.
    static let maneuverLeadSeconds = 15.0
    static let maneuverWindowMin = 150.0
    static let maneuverWindowMax = 450.0
    /// Поправка водителя «+ / −» поверх автозума. В окне подъезда к развилке
    /// «−» не действует: подъезд и так держит развилку в кадре, а «−» опускал
    /// его ниже стрелок полос — ради них окно и есть (аудит 08.12). «+»
    /// остаётся: крупнее полосы видно лучше.
    static func effectiveBias(_ bias: Double, speedKmh: Double, maneuverDistance: Double?) -> Double {
        guard bias < 0, let d = maneuverDistance, d.isFinite, d >= 0 else { return bias }
        let mps = max(speedKmh, 0) / 3.6
        let window = min(maneuverWindowMax, max(maneuverWindowMin, mps * maneuverLeadSeconds))
        return d < window ? 0 : bias
    }

    /// Шаг поправки по «+ / −». В окне подъезда шагаем от действующего
    /// значения: «−» там не уходит ниже автозума (иначе после развилки карта
    /// прыгала на два уровня мельче), но снимает свой «+»; «+» с отрицательной
    /// поправки виден с первого нажатия (ревью 08.12).
    static func steppedBias(_ bias: Double, zoomIn: Bool, inApproach: Bool, limit: Double) -> Double {
        if inApproach {
            return zoomIn ? min(limit, max(bias, 0) + 1) : max(0, max(bias, 0) - 1)
        }
        return min(limit, max(-limit, bias + (zoomIn ? 1 : -1)))
    }

    /// Поправку «+ / −» снимаем, когда начинается новое: поездка или маршрут.
    /// До 08.12 она жила до конца подключения — «−», нажатый вчера на трассе,
    /// мельчил сегодняшний город.
    static func biasResets(wasTrip: Bool, isTrip: Bool, wasRoute: Bool, isRoute: Bool) -> Bool {
        (isTrip && !wasTrip) || (isRoute && !wasRoute)
    }

    /// У самой развилки (ближе этого — вид развилки целиком).
    static let maneuverCloseMeters = 80.0
    /// Вид развилки: наклон, порог масштаба (стрелки полос) и запас обзора за ней.
    static let maneuverPitch = 20.0
    /// Наклон уходит к виду развилки только на этой доле окна подъезда:
    /// раньше он съедал обзор, пока развилка ещё далеко.
    static let maneuverPitchShare = 0.6
    /// Но не короче этого, метров (27.L): на малой скорости окно — 150 м, и
    /// доля давала спуск наклона 35° → 20° на 90…80 м, десять метров. Стоя у
    /// светофора в 85 м до поворота шум позиции ±5 м качал карту на всю
    /// разницу; на 40 м спуска — меньше чем на 2°.
    static let maneuverPitchRampMinMeters = 40.0
    /// Дальше этого «держать в кадре» не действует: плитка не отъезжает до
    /// масштаба района ради камеры в километре.
    static let keepAheadMaxMeters = 500.0
    /// Запас вокруг удерживаемой точки, точки экрана: значок тревоги — 38.
    static let keepMarginPoints = 28.0
    static let maneuverMinZoom = 17.3
    static let maneuverMarginMeters = 40.0

    static func profile(speedKmh: Double, pitchAllowed: Bool,
                        maxPitch: Double = AppConfig.engineMapPitchDegrees,
                        screen: Screen = .phone) -> Profile {
        let knots = switch screen {
        case .phone: pitchAllowed ? pitched : flat
        case .car:   pitchAllowed ? carPitched : carFlat
        }
        let v = max(0, speedKmh.isFinite ? speedKmh : 0)
        func value(_ key: (Knot) -> Double) -> Double {
            guard let first = knots.first, let last = knots.last else { return 0 }
            if v <= first.kmh { return key(first) }
            if v >= last.kmh { return key(last) }
            for (a, b) in zip(knots, knots.dropFirst()) where v <= b.kmh {
                let t = b.kmh > a.kmh ? (v - a.kmh) / (b.kmh - a.kmh) : 0
                return key(a) + (key(b) - key(a)) * t
            }
            return key(last)
        }
        return Profile(pitchDegrees: min(max(0, maxPitch), value(\.pitch)), lookaheadSeconds: value(\.seconds),
                       minZoom: value(\.minZoom), maxZoom: value(\.maxZoom), carShare: value(\.share))
    }

    /// Целевой кадр.
    /// - Parameters:
    ///   - maneuverDistance: метров по маршруту до следующего манёвра, nil — нет.
    ///   - viewHeight: высота вида карты, точки.
    ///   - carY: где машина по высоте вида (0 — верх, 1 — низ) при данной
    ///     доле (`Profile.carShare`, без курса у камеры на экране машины —
    ///     не ниже `carPlayNoCourseMeShare`) — раскладку экрана знает только вид.
    ///   - keep: что обязано быть в кадре (ближайшая камера) — в любую
    ///     сторону, не только вперёд: стоя курса нет, и камера «136 м» сбоку
    ///     за краем экрана — та же пропажа, что впереди (12.10); дальше
    ///     `keepAheadMaxMeters` не учитывается.
    ///   - alsoKeep: что ещё держать в кадре по тому же правилу — цель и
    ///     ближайшие парковки у неё в режиме прибытия (29.H).
    ///   - clear: незакрытая часть экрана. «Видно» считается до нижней кромки
    ///     верхней панели (HUD телефона, бар машины): камера под плашкой
    ///     «377 м до радара» в кадре только формально (12.10), — до верхней
    ///     кромки нижней и до кнопок сбоку.
    ///   - stop: вид на остановке (StopView, 29.D): стоим — окно развилки
    ///     шире, без развилки — обзор перекрёстка или пробки впереди.
    ///   - jamEnd: метров до конца пробки на маршруте впереди (StopView.jamEnd),
    ///     учитывается только стоя.
    static func target(speedKmh: Double, maneuverDistance: Double?, pitchAllowed: Bool,
                       maxPitch: Double = AppConfig.engineMapPitchDegrees,
                       screen: Screen = .phone,
                       keep: Keep? = nil,
                       stop: StopView.State = .moving, jamEnd: Double? = nil,
                       alsoKeep: [Keep] = [],
                       viewHeight: Double, latitude: Double, clear: Clear = Clear(),
                       carY: (Double) -> Double) -> Frame {
        let profile = profile(speedKmh: speedKmh, pitchAllowed: pitchAllowed, maxPitch: maxPitch,
                              screen: screen)
        let mps = max(0, speedKmh.isFinite ? speedKmh : 0) / 3.6
        var pitch = profile.pitchDegrees
        var minZoom = profile.minZoom
        let nearest = minLookahead(screen)
        var lookahead = max(nearest, mps * profile.lookaheadSeconds)

        // Развилка в окне подъезда: обзор — ровно до неё с запасом (поворот
        // обязан быть в кадре, пока камера приближается), наклон уходит к
        // виду развилки во второй половине подъезда, порог масштаба растёт
        // к стрелкам полос — но никогда не выталкивает развилку за край.
        var visibilityCap = Double.infinity
        var framesManeuver = false
        var stopFloor: Double?
        if let d = maneuverDistance, d.isFinite, d >= 0 {
            // Стоя (и по пути к развилке, взятой стоя) окно шире: поворот в
            // 200 м от светофора был за краем экрана (29.D).
            let moving = min(maneuverWindowMax, max(maneuverWindowMin, mps * maneuverLeadSeconds))
            let window = max(moving, stop.maneuverWindow ?? 0)
            if d < window {
                framesManeuver = true
                // Развилка дальше обычного окна — только ради остановки: порог
                // масштаба не ниже `stopFloor` (экран машины низкий — 250 м
                // там z15,8, район вместо перекрёстка).
                if d >= moving { stopFloor = stopMinZoom(screen) }
                let w = ramp(d, from: window, to: maneuverCloseMeters)
                // Наклон — по обычному окну: внутри него остановка кадр не меняет.
                let late = ramp(d, from: max(moving * maneuverPitchShare,
                                             maneuverCloseMeters + maneuverPitchRampMinMeters),
                                to: maneuverCloseMeters)
                pitch += (min(pitch, maneuverPitch) - pitch) * late
                minZoom += (max(minZoom, maneuverMinZoom) - minZoom) * w
                lookahead = max(nearest, d + maneuverMarginMeters)
                visibilityCap = lookahead
            }
        }

        // Стоим без развилки в кадре: перекрёсток, светофор и переход впереди
        // (не мельче полос — порог профиля), а в пробке на маршруте — до её
        // конца, с порогом масштаба пониже (29.D).
        if stop.standing, !framesManeuver {
            lookahead = max(lookahead, stopLookahead(screen))
            if let jam = jamEnd, jam.isFinite, jam > 0 {
                let wanted = min(AppConfig.stopViewJamMaxMeters, jam + AppConfig.stopViewJamMarginMeters)
                if wanted > lookahead {
                    lookahead = wanted
                    stopFloor = stopMinZoom(screen)
                }
            }
        }

        // Машина внизу (экран машины и плитка, 29.11): без курса камера рядом
        // держится в любую сторону, а позади машины места нет — машина на
        // прежней доле, пока курса нет; появился курс — плавно вниз (Smoother).
        var share = profile.carShare
        if screen == .car, ([keep].compactMap({ $0 }) + alsoKeep).contains(where: {
            $0.anyDirection && $0.distance.isFinite && $0.distance <= keepAheadMaxMeters
        }) {
            share = min(share, AppConfig.carPlayNoCourseMeShare)
        }
        let y = carY(share)
        let lowCar = screen == .car && y >= AppConfig.carPlayLowCarY
        var zoom = zoomShowing(lookahead, pitchDegrees: pitch, viewHeight: viewHeight,
                               carY: y, latitude: latitude, clearTop: clear.top)
        // Пробка: порог полос уступает обзору до её конца, но не мельче `stopFloor`.
        if let stopFloor, !framesManeuver { minZoom = max(stopFloor, min(minZoom, zoom)) }
        // Порог полос не крупнее масштаба, при котором развилка ещё в кадре.
        if visibilityCap.isFinite {
            minZoom = min(minZoom, zoomShowing(visibilityCap, pitchDegrees: pitch,
                                               viewHeight: viewHeight, carY: y, latitude: latitude,
                                               clearTop: clear.top))
            if let stopFloor { minZoom = max(stopFloor, minZoom) }
        }
        // Камера, которая обязана быть видна: масштаб не крупнее того, при
        // котором она в кадре, и порог полос ей уступает — в приложении о
        // камерах камера на карте важнее разметки. Развилка при этом тоже в
        // кадре: из двух потолков берётся меньший.
        //
        // Два предела (21.10, «то уменьшается, то увеличивается»): камера
        // позади или в стороне на ходу не держится вовсе — её проехали, а
        // «ближайшей» она остаётся ещё 60 м по маршруту (на экране машины до
        // дока позади «я» 50 точек, и ради неё кадр уходил до z10,6); и потолок не мельче
        // `keepMinZoom` — камера в 400 м на 10 км/ч уводила кадр в район (z15).
        // Цель и парковки у неё в режиме прибытия (MapDetailPolicy, 29.H) —
        // по тому же правилу и вместе с камерой: из потолков берётся меньший.
        var laneKept = zoom
        for original in [keep].compactMap({ $0 }) + alsoKeep
        where original.distance.isFinite && original.distance <= keepAheadMaxMeters
            && !isPassed(original, speedKmh: speedKmh) {
            var keep = original
            // Машина внизу, курс известен, точка позади: позади видно 18–50 м,
            // и ради неё карта отъезжала до района (29.11). Держим, только если
            // она и так в открытой части позади (до нижних плашек), — тогда
            // вбок, в строке машины; машина в строке плашек — не держим вовсе.
            // Но точка в строке машины — сбоку, а не позади («136 м до камеры»
            // стоя, 12.10): не дальше половины значка позади и не меньше 15 м —
            // держится вбок, между нижними плашками (`Clear.corner…`).
            if lowCar, !keep.anyDirection, keep.forward < 0 {
                let beside = max(AppConfig.driveKeepBesideBehindMeters,
                                 AppConfig.driveKeepBesideIconHalfPoints * metersPerPoint(zoom: zoom, latitude: latitude))
                if -keep.forward > beside {
                    let seen = visibleBehind(zoom: zoom, pitchDegrees: pitch, viewHeight: viewHeight,
                                             carY: y, latitude: latitude, clearBottom: clear.bottom)
                    guard seen > 0, -keep.forward <= seen else { continue }
                }
                keep = Keep(forward: 0, right: keep.right)
            }
            func capped(_ clear: Clear) -> Double {
                max(keepMinZoom(speedKmh: speedKmh),
                    DriveCamera.maxZoom(keeping: keep, pitchDegrees: pitch, viewHeight: viewHeight,
                                        carY: y, latitude: latitude, clear: clear))
            }
            var cap = capped(clear)
            // Порог полос у развилки запасу значка не уступает: ради него
            // стрелки полос не пропадают — кадр у манёвра как до 09.11.
            var laneCap = cap
            if framesManeuver {
                var lanes = clear
                lanes.topKeepPoints = 0
                laneCap = capped(lanes)
            }
            // Стоим, а точка ПОЗАДИ (её проехали): ради неё вид остановки не
            // уходит мельче своего пола. Позади «я» на экране машины ~25 %
            // высоты, и камера в 40 м сзади уводила кадр к z15,5 — перекрёсток
            // впереди мельчал до района (29.F/29.H, 26.10). Сбоку и впереди
            // точка держится по-прежнему — до минимально нужного отъезда:
            // «136 м до камеры» сбоку стоя обязана быть видна (12.10).
            // По исходной точке: схлопнутая вбок (выше) позади уже не числится.
            if stop.standing, isBehind(original) {
                cap = max(cap, stopMinZoom(screen))
                laneCap = max(laneCap, stopMinZoom(screen))
            }
            zoom = min(zoom, cap)
            minZoom = min(minZoom, laneCap)
            laneKept = min(laneKept, laneCap)
        }
        if framesManeuver { zoom = max(zoom, min(laneZoom, laneKept)) }
        // Порог развилки (стрелки полос) старше потолка скорости.
        let maxZoom = max(profile.maxZoom, minZoom)
        return Frame(zoom: min(maxZoom, max(minZoom, zoom)),
                     pitchDegrees: pitch, carShare: share)
    }

    /// Мельче этого масштаба удерживаемая камера кадр не уводит: в городе —
    /// городской предел, на скорости — трассовый (AppConfig.driveKeep…).
    static func keepMinZoom(speedKmh: Double) -> Double {
        let v = speedKmh.isFinite ? speedKmh : 0
        let t = min(1, max(0, (v - AppConfig.driveKeepTownKmh)
                           / (AppConfig.driveKeepRoadKmh - AppConfig.driveKeepTownKmh)))
        return AppConfig.driveKeepMinZoomTown
            + (AppConfig.driveKeepMinZoomRoad - AppConfig.driveKeepMinZoomTown) * t
    }

    /// Машина едет, а камера позади (её уже проехали) или далеко в стороне
    /// от хода — вне конуса `driveKeepMovingConeDegrees`. Медленнее 10 км/ч
    /// гейты направления выключены, и «ближайшей» становится камера соседней
    /// улицы в 140 м сбоку; на 10 км/ч — снова наша впереди: кадр прыгал
    /// между ними на каждом пороге (замер 21.10). Стоя держим любую — курса
    /// нет, и камера «136 м» сбоку обязана быть видна (12.10).
    static func isPassed(_ keep: Keep, speedKmh: Double) -> Bool {
        guard !keep.anyDirection, speedKmh > AppConfig.driveKeepBehindMaxKmh else { return false }
        let cone = tan(AppConfig.driveKeepMovingConeDegrees * .pi / 180)
        return keep.forward < 0 || abs(keep.right) > keep.forward * cone
    }

    /// Точка позади машины: в заднем конусе ±45° (поворот карты известен).
    /// Сбоку и при неизвестном повороте — не «позади».
    static func isBehind(_ keep: Keep) -> Bool {
        !keep.anyDirection && keep.forward < 0 && abs(keep.right) < -keep.forward
    }

    /// Что держать в кадре: ближайшую камеру — кроме своей. Своя камера
    /// (CameraFamiliarity, «без голоса») знакома водителю, о ней молчит голос,
    /// и тянуть ради неё кадр в район незачем (снимок 63, 21.10: своя камера в
    /// 403 м на 10 км/ч уводила карту машины к z15).
    static func keep(camera id: Int, at point: CLLocationCoordinate2D, familiar: Set<Int>,
                     from car: CLLocationCoordinate2D, bearing: Double?) -> Keep? {
        guard !familiar.contains(id) else { return nil }
        return Keep.offset(from: car, to: point, bearing: bearing)
    }

    /// 0 на `from`, 1 на `to` и ближе (from > to), линейно между.
    private static func ramp(_ d: Double, from: Double, to: Double) -> Double {
        guard from > to else { return d <= to ? 1 : 0 }
        return min(1, max(0, (from - d) / (from - to)))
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
            // центром мельче: камера сбоку «136 м» стоя лежит в строке машины,
            // и на наклоне стоя (27.L, 35°) мерка центра обещала на 10 % больше
            // места, чем есть. Строка зависит от масштаба, масштаб — от
            // строки: несколько шагов, каждый только ужимает (отдаление
            // опускает точку к строке машины, где мельче).
            // Справа в строках нижней панели — только до её левой кромки (29.11).
            // Строка — на самом мелком масштабе удержания: отдаление опускает
            // точку к строке машины, и потолок обязан держать и там.
            let right = abs(keep.right)
            let lowest = rowShare(forward: keep.forward, zoom: AppConfig.driveKeepMinZoomRoad,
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

    /// Кадр стоя замирает (85, «при остановке болтается»): входы кадра держатся, пока не ушли дальше шума GPS.
    struct Parking: Sendable {
        /// Что кадр берёт из конвейера на тике.
        struct Inputs: Equatable, Sendable {
            var speedKmh: Double
            var maneuverDistance: Double?
            var keep: Keep?
            var alsoKeep: [Keep] = []
            var jamEnd: Double?
        }

        private(set) var parked = false
        /// Поворот карты стоя — последний курс до остановки; −1 — движок держит свой.
        private(set) var heldCourse: Double = -1
        private var lastCourse: Double = -1
        private var slowSince: Date?
        private var fastSince: Date?
        private var held: Inputs?
        /// С какого момента живое значение поля дальше удержанного: развилка, камера, точки цели, пробка.
        private var away: [Date?] = [nil, nil, nil, nil]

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

        mutating func inputs(_ live: Inputs, at now: Date) -> Inputs {
            guard parked else {
                held = nil
                away = [nil, nil, nil, nil]
                return live
            }
            guard var next = held else {
                var first = live
                first.speedKmh = 0
                held = first
                return first
            }
            let slack = AppConfig.driveParkManeuverSlackMeters
            if accept(0, Self.gap(next.maneuverDistance, live.maneuverDistance), slack: slack, at: now) {
                next.maneuverDistance = live.maneuverDistance
            }
            if accept(1, Self.gap(next.keep, live.keep), slack: AppConfig.driveParkKeepSlackMeters, at: now) {
                next.keep = live.keep
            }
            let also = next.alsoKeep.count == live.alsoKeep.count
                ? zip(next.alsoKeep, live.alsoKeep).map { Self.gap($0, $1) }.max() ?? 0 : .infinity
            if accept(2, also, slack: AppConfig.driveParkKeepSlackMeters, at: now) { next.alsoKeep = live.alsoKeep }
            if accept(3, Self.gap(next.jamEnd, live.jamEnd), slack: AppConfig.driveParkJamSlackMeters, at: now) {
                next.jamEnd = live.jamEnd
            }
            held = next
            return next
        }

        /// Дальше тройного шума — сразу (другой маршрут, другая камера), дальше шума — если держится.
        private mutating func accept(_ field: Int, _ gap: Double, slack: Double, at now: Date) -> Bool {
            guard gap > slack else {
                away[field] = nil
                return false
            }
            let since = away[field] ?? now
            let take = gap > 3 * slack || now.timeIntervalSince(since) >= AppConfig.driveParkConfirmSeconds
            away[field] = take ? nil : since
            return take
        }

        private mutating func leave() {
            parked = false
            slowSince = nil
            fastSince = nil
            held = nil
            away = [nil, nil, nil, nil]
        }

        private static func gap(_ a: Double?, _ b: Double?) -> Double {
            switch (a, b) {
            case (nil, nil): 0
            case let (a?, b?): abs(a - b).isFinite ? abs(a - b) : .infinity
            default: .infinity
            }
        }

        private static func gap(_ a: Keep?, _ b: Keep?) -> Double {
            switch (a, b) {
            case (nil, nil): return 0
            case let (a?, b?):
                guard a.anyDirection == b.anyDirection else { return .infinity }
                let d = ((a.forward - b.forward) * (a.forward - b.forward)
                         + (a.right - b.right) * (a.right - b.right)).squareRoot()
                return d.isFinite ? d : .infinity
            default: return .infinity
            }
        }
    }

    // MARK: - Плавность

    /// Сглаживание во времени: кадр подходит к цели экспоненциально, а не
    /// ступенями. Ступени прежней камеры (охват по 30 м) на скорости у
    /// границы ступени «дышали» — то ближе, то дальше на каждом фиксе, — а
    /// после манёвра вид отпрыгивал назад одним рывком.
    ///
    /// Масштаб, кроме того, идёт через гистерезис (21.10, «то уменьшается, то
    /// увеличивается»): экспонента гладила переход, но повторяла каждый скачок
    /// цели — разгон и остановка в пробке, смена ближайшей камеры у порога
    /// 10 км/ч, поворот. Теперь:
    /// - продолжать в ту же сторону можно сразу; сменить направление — только
    ///   когда цель ушла за полосу гистерезиса и держится там (приближение
    ///   ждёт `driveZoomInDwell`, отъезд — `driveZoomOutConfirm`), и не
    ///   раньше `driveZoomReversalLock` после прошлой смены (обходного пути для
    ///   «срочного» отъезда нет: отъезд и так не быстрее уровня за 8 с, а
    ///   обход ломал ровность на каждой камере сбоку стоя — замер 21.10);
    /// - пока смена не разрешена, кадр не продолжает идти «не туда», а стоит;
    /// - скорость: отъезд не быстрее `driveZoomOutLevelsPerSecond`,
    ///   приближение не быстрее `driveZoomInLevelsPerSecond`.
    /// Наклон и место машины — прежняя экспонента (наклон — по таблице 25.D).
    struct Smoother: Sendable {
        private(set) var frame: Frame?
        private var time: Date?
        /// Куда сейчас идёт масштаб (уже принятое решение).
        private var goal = 0.0
        /// Масштаб без округления: округлённый шаг на частых вызовах (кадр
        /// SwiftUI, а не фикс) был бы нулём, и кадр стоял бы.
        private var exact = 0.0
        /// Последнее направление хода масштаба: +1 приближение, −1 отъезд, 0 — ещё не было.
        private var direction = 0
        /// Когда это направление началось.
        private var directionSince: Date?
        /// Цель за полосой гистерезиса в обратную сторону: с какого момента и
        /// самое осторожное её значение за это время.
        private var pendingSince: Date?
        private var pendingZoom = 0.0

        /// Постоянная времени, с.
        static let tau = 2.0
        /// После паузы дольше этого — сразу к цели (вернулись к карте).
        static let maxGap = 5.0
        /// Ближе этого к цели — уже у цели (шаг округления ×2).
        static let snap = 0.02

        mutating func step(toward target: Frame, at now: Date) -> Frame {
            defer { time = now }
            guard var current = frame, let last = time else { return jump(to: target, at: now) }
            let dt = now.timeIntervalSince(last)
            guard dt >= 0, dt <= Self.maxGap else { return jump(to: target, at: now) }
            let k = 1 - exp(-dt / Self.tau)
            decide(target.zoom, from: exact, at: now)
            let zoom = glide(exact, toward: goal, k: k, dt: dt)
            if abs(zoom - exact) > 1e-9 {
                let moved = zoom > exact ? 1 : -1
                if moved != direction {
                    direction = moved
                    directionSince = now
                }
            }
            exact = zoom
            // Движку — с шагом 0,01: не новая анимация на каждую тысячную.
            current.zoom = zoom == goal ? zoom : (zoom / 0.01).rounded() * 0.01
            current.pitchDegrees = approach(current.pitchDegrees, target.pitchDegrees, k, snap: 0.5, step: 0.5)
            current.carShare = approach(current.carShare, target.carShare, k, snap: 0.004, step: 0.002)
            frame = current
            return current
        }

        mutating func reset() {
            self = Smoother()
        }

        private mutating func jump(to target: Frame, at now: Date) -> Frame {
            self = Smoother()
            frame = target
            goal = target.zoom
            exact = target.zoom
            return target
        }

        /// Решение о цели масштаба: та же сторона — сразу, обратная — через
        /// гистерезис, выдержку и запрет частой смены.
        private mutating func decide(_ wanted: Double, from zoom: Double, at now: Date) {
            guard wanted != zoom else {
                goal = wanted
                pendingSince = nil
                return
            }
            let wantsIn = wanted > zoom
            if direction == 0 || direction == (wantsIn ? 1 : -1) {
                // Та же сторона (или первый ход) — без задержек.
                goal = wanted
                pendingSince = nil
                return
            }
            // Обратная сторона: пока не разрешено — стоим, а не идём «не туда».
            goal = zoom
            let band = wantsIn ? AppConfig.driveZoomInDeadband : AppConfig.driveZoomOutDeadband
            guard abs(wanted - zoom) > band else {
                pendingSince = nil
                return
            }
            if let since = pendingSince {
                // Принимаем самое осторожное значение за выдержку.
                pendingZoom = wantsIn ? min(pendingZoom, wanted) : max(pendingZoom, wanted)
                let hold = wantsIn ? AppConfig.driveZoomInDwell : AppConfig.driveZoomOutConfirm
                let unlocked = directionSince.map { now.timeIntervalSince($0) >= AppConfig.driveZoomReversalLock } ?? true
                if now.timeIntervalSince(since) >= hold, unlocked {
                    goal = pendingZoom
                    pendingSince = nil
                }
            } else {
                pendingSince = now
                pendingZoom = wanted
            }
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
        /// каждую тысячную долю масштаба.
        private func approach(_ value: Double, _ target: Double, _ k: Double,
                              snap: Double, step: Double) -> Double {
            let next = value + (target - value) * k
            if abs(target - next) < snap { return target }
            return (next / step).rounded() * step
        }
    }
}
