//
//  ArrivalFinish.swift
//  RadarMap
//
//  «Вы на месте!» — и поездка закрывается сама.
//
//  Поездка 21.10: доехали до цели, карточка «Вы на месте!» с кнопкой
//  «Завершить поездку», а дальше — ничего: шесть минут на стоянке, поездка
//  идёт, владелец закрыл её рукой. Прибытие само по себе поездку не трогало
//  (RouteService только снимал маршрут и говорил «Вы прибыли»), а единственный
//  автостоп — CoreMotion — ждёт три минуты устойчивого «не в машине», и любой
//  сэмпл «в машине» этот отсчёт сбрасывает. А сидя в стоящей машине с
//  работающим мотором CoreMotion так и говорит: automotive + stationary разом
//  (так описан и сам CMMotionActivity — «машина встала на светофоре»).
//  Пока водитель не вышел, автостоп не наступает; в режиме «Ручной» его нет
//  вовсе.
//
//  Здесь — когда закрывать поездку самим. После прибытия к цели маршрута —
//  по признакам парковки с весами (план 11.12: шлагбаум, очередь на въезд,
//  поиск места дольше полутора минут закрывали поездку до парковки):
//    * вышли из машины (CoreMotion «пешком») или заглушили её (CarPlay или
//      магнитола отключились) — сразу;
//    * само прибытие уже доказало стоянку (ArrivalPhase.Reason.provesParking) — сразу;
//    * просто стоим у цели (или у точки прибытия) — `arrivalAutoFinishSeconds`.
//  Никогда — на ходу, вдали от цели (уехали дальше — прибытие уже не про
//  эту поездку), если водитель поставил новую цель, и в смене таксиста: у
//  цели заказа высаживают пассажира, а поездку закроет обычный автостоп.
//  И только в режимах со стартом по движению: закрытую поездку там поднимет автостарт, если
//  поехали дальше (и склейка вернёт её в ту же запись), а в «Ручном» её
//  продолжение не записалось бы вовсе.
//
//  Закрытие — автоматическое, а не ручное: человек ничего не нажимал, и
//  ошибку автоматики (ждал пассажира у подъезда полторы минуты и поехал
//  дальше) должна чинить склейка. Но цель маршрута — это место, куда
//  ехали, а не «случайное место по пути»: склейка считает его как Дом и
//  Работу (TripMerge.Context.stopAtDestination) — короткая пауза ещё
//  заезд, долгая уже «приехали».
//
//  Чистая логика без Date.now; ArrivalFinishTests.
//

import Foundation

nonisolated enum ArrivalFinish {

    /// Точка на карте без CoreLocation — Equatable и Sendable.
    struct Point: Equatable, Sendable {
        let lat: Double
        let lon: Double
    }

    /// Прибытие, за которым следим: когда и где.
    struct Arrival: Equatable, Sendable {
        let at: Date
        /// Цель маршрута.
        let destination: Point?
        /// Где была машина, когда сработало прибытие: признак парковки
        /// снимает маршрут и в 300 м от точки цели (цель внутри квартала).
        let point: Point?
        /// Прибытие само доказало стоянку (вышли, заглушили, долго стояли).
        var provenParking = false
        /// CarPlay или магнитола отключились уже после прибытия. Защёлка:
        /// отключили, пока ещё катились по парковке, — встанем, и поездка
        /// закроется сразу.
        var carDisconnected = false
    }

    /// Всё, что известно о машине сейчас.
    struct Situation {
        let arrival: Arrival
        let now: Date
        let isTripActive: Bool
        /// Поездка может стартовать сама (режим «Авто» или «Умный»).
        let startsByItself: Bool
        /// Новая цель: маршрут есть или строится.
        let hasNewRoute: Bool
        /// Цифра спидометра, км/ч (на стоянке — ровно ноль, Standstill).
        let speedKmh: Double
        /// Когда машина последний раз двигалась (`movementSeenSpeedKmh`).
        let lastMovementAt: Date
        /// Где машина сейчас; nil — позиции нет.
        let here: Point?
        /// CoreMotion: пешком, не в машине.
        var outOfCar = false
        /// Режим «Работаю водителем».
        var workDriver = false
    }

    enum Reason: String, Equatable, Sendable {
        /// Простояли у цели `arrivalAutoFinishSeconds` или прибытие уже это доказало.
        case parked
        /// CarPlay или магнитола отключились у цели.
        case carDisconnected
        /// Вышли из машины у цели.
        case leftCar
    }

    enum Decision: Equatable, Sendable {
        /// Пока нет; проверить снова не позже чем через столько секунд —
        /// на стоянке фиксов нет (distanceFilter), и ждать их нельзя.
        case wait(recheckIn: TimeInterval)
        /// Закрыть поездку (автоматически).
        case finish(Reason)
        /// Прибытие больше не про эту поездку — перестать следить.
        case drop
    }

    static func decide(_ s: Situation) -> Decision {
        // Поездки нет (закрыли рукой, автостоп) — закрывать нечего.
        guard s.isTripActive else { return .drop }
        // В «Ручном» поездку открывает и закрывает только человек: закрытую
        // нами поездку там не поднял бы никто, и дорога дальше пропала бы.
        guard s.startsByItself else { return .drop }
        // Смена таксиста: у цели заказа — высадка, а не конец пути.
        guard !s.workDriver else { return .drop }
        // Новая цель — едем дальше, это уже другое ведение.
        guard !s.hasNewRoute else { return .drop }
        // Без позиции «у цели» не доказано — ждём фикса или таймера.
        guard let here = s.here, let meters = metersFromArrival(here, s.arrival) else {
            return .wait(recheckIn: AppConfig.arrivalAutoFinishRecheckSeconds)
        }
        // Уехали от цели — прибытие кончилось, поездка идёт как обычная
        // (её закроет автостоп, как любую другую).
        guard meters <= AppConfig.arrivalAutoFinishRadiusMeters else { return .drop }
        // На ходу — никогда: паркуемся, объезжаем квартал, светофор тронулся.
        guard s.speedKmh < AppConfig.movementSeenSpeedKmh else {
            return .wait(recheckIn: AppConfig.arrivalAutoFinishSeconds)
        }
        if s.outOfCar { return .finish(.leftCar) }
        if s.arrival.carDisconnected { return .finish(.carDisconnected) }
        // Стоим с прибытия или с последнего движения после него.
        let parked = s.now.timeIntervalSince(max(s.arrival.at, s.lastMovementAt))
        // Прибытие по стоянке уже отсчитало своё — второй раз не ждём; но
        // тронулись после него — снова обычный срок.
        if s.arrival.provenParking, s.lastMovementAt <= s.arrival.at { return .finish(.parked) }
        if parked >= AppConfig.arrivalAutoFinishSeconds { return .finish(.parked) }
        return .wait(recheckIn: max(1, AppConfig.arrivalAutoFinishSeconds - parked))
    }

    /// Расстояние до цели или до точки прибытия — что ближе. nil — ни той,
    /// ни другой не знаем.
    static func metersFromArrival(_ here: Point, _ arrival: Arrival) -> Double? {
        let distances = [arrival.destination, arrival.point].compactMap { point in
            point.map { GeoMath.fastDistance(here.lat, here.lon, $0.lat, $0.lon) }
        }
        return distances.min()
    }
}
