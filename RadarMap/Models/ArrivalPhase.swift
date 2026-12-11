//
//  ArrivalPhase.swift
//  RadarMap
//
//  Прибытие — три фазы, а не одно событие (план 11.12, «при приезде рано
//  завершается»). Линия OSRM кончается у бордюра улицы, а цель — во дворе,
//  за шлагбаумом, в глубине ЖК: «проехали финиш по линии» снимало маршрут и
//  говорило «Вы прибыли» на проспекте.
//
//    * approaching — обычное ведение;
//    * lastMeters — линия кончилась или до цели меньше `arrivalZoneMeters`:
//      маршрут остаётся, ведение — к самой точке (ArrivalDoor);
//    * arrived — доказано: у точки (ArrivalReached), признак парковки в зоне
//      (вышли из машины, машина отключилась, долгая стоянка) или ручной конец.
//
//  Асимметрия: лучше позже сказать «приехали», чем раньше. Проехали цель —
//  не прибытие; остановка по пути — не прибытие; стоянка на ходу не бывает.
//  Чистая логика, время — параметром; ArrivalPhaseTests.
//

import CoreLocation

nonisolated enum ArrivalPhase: Equatable, Sendable {
    case approaching
    case lastMeters
    case arrived

    /// Почему решили «приехали» — для журнала и для закрытия поездки.
    enum Reason: String, Equatable, Sendable {
        case near = "у точки"
        case leftCar = "вышли из машины"
        case carOff = "машина отключена"
        case parked = "долгая стоянка"
        case knownPlace = "стоянка у дома/работы"
        case tripEnd = "автоконец поездки"
        case manualEnd = "ручной конец у цели"

        /// Сама стоянка уже доказана — поездку можно закрывать сразу (ArrivalFinish).
        var provesParking: Bool {
            switch self {
            case .leftCar, .carOff, .parked, .knownPlace: return true
            case .near, .tripEnd, .manualEnd: return false
            }
        }
    }

    enum LastMetersCause: String, Equatable, Sendable {
        case lineEnded = "линия кончилась"
        case close = "цель рядом"
    }

    enum Event: Equatable, Sendable {
        case lastMeters(LastMetersCause)
        /// Проехали цель и удаляемся — не прибытие, ведение остаётся.
        case passed
        /// Уехали из зоны — снова обычное ведение.
        case left
        case arrived(Reason)
    }

    /// Фазы одного маршрута к одной цели. Перестроение к той же цели фазу не
    /// сбрасывает (`resetFixes`), новая цель — новый трекер.
    struct Tracker: Equatable, Sendable {
        private(set) var phase: ArrivalPhase = .approaching
        /// Были дальше зоны: последние метры «по близости» — только для тех,
        /// кто к цели приехал, а не построил маршрут в 200 м от неё.
        private(set) var sawOutside = false
        private(set) var closest: CLLocationDistance = .infinity
        private(set) var passedNoted = false
        /// «Ещё не приехал» нажали в стольких метрах от цели: прибытие у
        /// точки — только заметно ближе (`arrivalResumeCloserMeters`).
        private(set) var resumedAt: CLLocationDistance?
        private var watch = ArrivalReached.Watch()

        init() {}

        /// После «Ещё не приехал»: снова последние метры к той же цели.
        init(resumedAt distance: CLLocationDistance) {
            phase = .lastMeters
            sawOutside = true
            closest = distance
            resumedAt = distance
        }

        mutating func observe(_ fix: ArrivalReached.Fix) -> Event? {
            guard phase != .arrived else { return nil }
            let distance = fix.destinationDistance
            if distance > AppConfig.arrivalZoneMeters {
                sawOutside = true
                resumedAt = nil
            }
            if watch.observe(fix) != nil, ArrivalPhase.nearCounts(distance, resumedAt: resumedAt) {
                phase = .arrived
                return .arrived(.near)
            }
            switch phase {
            case .approaching:
                guard let cause = ArrivalPhase.lastMetersCause(fix, sawOutside: sawOutside) else { return nil }
                phase = .lastMeters
                closest = distance
                passedNoted = false
                return .lastMeters(cause)
            case .lastMeters:
                closest = min(closest, distance)
                if distance > AppConfig.arrivalZoneLeaveMeters {
                    phase = .approaching
                    return .left
                }
                // Развернулись и снова у ближайшей точки — опять «подъезжаем».
                if passedNoted, distance <= closest + AppConfig.arrivalPassedMarginMeters / 3 { passedNoted = false }
                if !passedNoted, distance > closest + AppConfig.arrivalPassedMarginMeters,
                   fix.speedKmh >= AppConfig.movementSeenSpeedKmh {
                    passedNoted = true
                    return .passed
                }
                return nil
            case .arrived:
                return nil
            }
        }

        /// Новая линия к той же цели: счётчик фиксов мимо линии — заново.
        mutating func resetFixes() { watch.reset() }
    }

    /// Когда начинаются последние метры. «Линия кончилась» — прежняя ветка
    /// (Б) снятия маршрута; «цель рядом» — только у конца линии, а не на
    /// петле развязки, проходящей мимо цели за километр до неё по линии.
    static func lastMetersCause(_ fix: ArrivalReached.Fix, sawOutside: Bool) -> LastMetersCause? {
        guard sawOutside else { return nil }
        if ArrivalReached.lineEnded(fix) { return .lineEnded }
        if fix.destinationDistance <= AppConfig.arrivalZoneMeters,
           fix.remainingAlong <= AppConfig.arrivalZoneAlongMeters { return .close }
        return nil
    }

    static func nearCounts(_ distance: CLLocationDistance, resumedAt: CLLocationDistance?) -> Bool {
        guard let resumedAt else { return true }
        return distance <= max(AppConfig.arrivalResumeMinMeters, resumedAt - AppConfig.arrivalResumeCloserMeters)
    }

    // MARK: - Признаки парковки

    /// Всё, что известно о машине в последних метрах.
    struct Parking: Equatable, Sendable {
        var phase: ArrivalPhase
        var isTripActive: Bool
        /// До цели по прямой; nil — позиции нет.
        var destinationDistance: CLLocationDistance?
        var speedKmh: Double
        /// Стоим столько — от входа в последние метры или последнего движения.
        var standingSeconds: TimeInterval
        /// CoreMotion: пешком, не в машине.
        var leftCar = false
        /// CarPlay или магнитола отключились в последних метрах и не вернулись.
        var carOff = false
        /// Цель — Дом или Работа: зона выучена, шлагбаума ждать нечего.
        var atKnownPlace = false
        /// Остановка по пути ещё впереди — едем к ней, не к цели.
        var hasPendingStop = false
    }

    enum ParkingDecision: Equatable, Sendable {
        case arrived(Reason)
        /// Проверить снова не позже чем через столько — на стоянке фиксов нет.
        case wait(recheckIn: TimeInterval)
        /// Не про прибытие — следить незачем.
        case ignore
    }

    static func parking(_ p: Parking) -> ParkingDecision {
        // Без поездки никто не едет: маршрут на экране — ещё выбор.
        guard p.isTripActive, p.phase == .lastMeters, !p.hasPendingStop else { return .ignore }
        guard let distance = p.destinationDistance else {
            return .wait(recheckIn: AppConfig.arrivalAutoFinishRecheckSeconds)
        }
        // Заправка в 600 м от цели — остановка по пути, не парковка у цели.
        guard distance <= AppConfig.arrivalZoneMeters else { return .ignore }
        // На ходу — никогда: ищем место, объезжаем квартал, светофор тронулся.
        guard p.speedKmh < AppConfig.movementSeenSpeedKmh else {
            return .wait(recheckIn: AppConfig.arrivalAutoFinishRecheckSeconds)
        }
        if p.leftCar { return .arrived(.leftCar) }
        if p.carOff { return .arrived(.carOff) }
        let known = p.atKnownPlace && distance <= AppConfig.arrivalKnownPlaceMeters
        let needed = known ? AppConfig.arrivalKnownPlaceStandSeconds : AppConfig.arrivalAutoFinishSeconds
        if p.standingSeconds >= needed { return .arrived(known ? .knownPlace : .parked) }
        return .wait(recheckIn: max(1, needed - p.standingSeconds))
    }
}
