//
//  LocationService+Arrival.swift
//  RadarMap
//
//  Прибытие к цели маршрута по признакам парковки и закрытие поездки у неё.
//  Последние метры (ArrivalPhase): вышли из машины, заглушили её или долго
//  стоим в зоне цели — маршрут выполнен. После прибытия поездка закрывается
//  сама (ArrivalFinish). Решения — в чистых движках; здесь только факты и
//  таймер: на стоянке фиксов нет, и ждать их нельзя.
//

import Foundation
import CoreLocation
import os

extension LocationService {

    /// Маршрут выполнен (RouteService.onArrived): следить, когда встанем.
    /// Прибытие без поездки (открытый экран) и на её конце
    /// (finishIfNearDestination) сюда тоже приходит — закрывать там нечего.
    func watchArrival(_ summary: RouteService.ArrivalSummary?) {
        stopRouteParking()
        guard let summary, isTripActive else { return }
        var arrival = ArrivalFinish.Arrival(at: summary.at, destination: summary.destination,
                                            point: currentCoordinate.map(Self.point))
        arrival.provenParking = summary.reason.provesParking
        arrivalWatch = arrival
        if settings.workDriverMode {
            Log.trips.notice("прибытие к цели в смене (\(summary.reason.rawValue, privacy: .public)) — поездку не закрываем, закроет автостоп")
        } else {
            Log.trips.notice("прибытие к цели (\(summary.reason.rawValue, privacy: .public)) — поездка закроется сама на стоянке")
        }
        checkArrivalFinish()
    }

    /// CarPlay или магнитола отключились: в последних метрах и после
    /// прибытия это «заглушили машину».
    func noteCarDisconnected() {
        if let route, route.arrivalPhase == .lastMeters, let since = route.lastMetersSince {
            routeParking = (since, true)
            checkRouteParking()
        }
        guard arrivalWatch != nil else { return }
        arrivalWatch?.carDisconnected = true
        checkArrivalFinish()
    }

    /// CoreMotion: не в машине (MotionService.onOutOfCar).
    func noteOutOfCar() {
        if route?.arrivalPhase == .lastMeters || routeParking != nil { checkRouteParking() }
        if arrivalWatch != nil { checkArrivalFinish() }
    }


    /// Признаки парковки в последних метрах. Фикс зовёт её в конце тика —
    /// как и `checkArrivalFinish`.
    func checkRouteParking(now: Date = Date()) {
        guard let route, route.isActive, route.arrivalPhase == .lastMeters, let since = route.lastMetersSince else {
            stopRouteParking()
            return
        }
        if routeParking?.since != since { routeParking = (since, false) }
        let carOff = routeParking?.carOff ?? false
        let linked = isCarPlayConnected || (carLinked?() ?? false)
        let parking = ArrivalPhase.Parking(
            phase: route.arrivalPhase,
            isTripActive: isTripActive,
            destinationDistance: route.destinationDistance(from: currentCoordinate),
            speedKmh: speedKmh,
            standingSeconds: now.timeIntervalSince(max(since, lastMovementAt)),
            // Пешком — только начавшееся в последних метрах: не прошлое утро.
            leftCar: motion?.outOfCarSince.map { $0 >= since } ?? false,
            // Отключилась и не вернулась: обрыв Bluetooth на светофоре не прибытие.
            carOff: carOff && !linked,
            atKnownPlace: route.destinationIsKnownPlace,
            hasPendingStop: route.stop != nil)
        switch ArrivalPhase.parking(parking) {
        case .ignore:
            routeParkingRecheck?.cancel()
            routeParkingRecheck = nil
        case .wait(let recheckIn):
            guard routeParkingRecheck == nil else { return }
            routeParkingRecheck = Task { [weak self] in
                await Task.pause(seconds: recheckIn)
                guard !Task.isCancelled, let self else { return }
                self.routeParkingRecheck = nil
                self.checkRouteParking()
            }
        case .arrived(let reason):
            let stoodFor = Int(parking.standingSeconds)
            let meters = parking.destinationDistance.map { "\(Int($0)) м" } ?? "—"
            stopRouteParking()
            Log.route.notice("прибытие по парковке: \(reason.rawValue, privacy: .public); до цели \(meters, privacy: .public), стоим \(stoodFor, privacy: .public) с")
            route.arriveByParking(reason, here: currentCoordinate)
        }
    }

    func stopRouteParking() {
        routeParking = nil
        routeParkingRecheck?.cancel()
        routeParkingRecheck = nil
    }

    /// Проверка: на фиксе, по таймеру, на отключении машины и выходе из неё.
    /// Фикс зовёт её последней в тике: закрытая посреди тика поездка оставила
    /// бы его хвост работать по уже закрытой.
    func checkArrivalFinish(now: Date = Date()) {
        guard let arrival = arrivalWatch else { return }
        var situation = ArrivalFinish.Situation(
            arrival: arrival, now: now,
            isTripActive: isTripActive,
            startsByItself: settings.tripStartMode.usesMotion,
            hasNewRoute: route?.isActive == true || route?.isBuilding == true,
            speedKmh: speedKmh,
            lastMovementAt: lastMovementAt,
            here: currentCoordinate.map(Self.point))
        // «Вышли» — только после прибытия: старая отметка (ложное «пешком» на
        // светофоре, старт без сэмпла «в машине») закрыла бы поездку на первой остановке.
        situation.outOfCar = motion?.outOfCarSince.map { $0 >= arrival.at } ?? false
        situation.workDriver = settings.workDriverMode
        switch ArrivalFinish.decide(situation) {
        case .wait(let recheckIn):
            // Таймер — только запасной путь без фиксов: срок лишь отодвигается
            // (движение после прибытия), и ранний таймер просто проверит снова.
            guard arrivalRecheck == nil else { return }
            arrivalRecheck = Task { [weak self] in
                await Task.pause(seconds: recheckIn)
                guard !Task.isCancelled, let self else { return }
                self.arrivalRecheck = nil
                self.checkArrivalFinish()
            }
        case .drop:
            stopArrivalWatch()
        case .finish(let reason):
            stopArrivalWatch()
            let stoodFor = Int(now.timeIntervalSince(max(arrival.at, lastMovementAt)))
            Log.trips.notice("поездка закрыта у цели сама: \(reason.rawValue, privacy: .public), стоим \(stoodFor, privacy: .public) с")
            // Где стоит машина — последняя точка за рулём: «вышли» подтверждается
            // с задержкой, и нынешняя точка уже пешеходная.
            let car = lastDrivenFix.flatMap { $0.isPrecise ? CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) : nil }
            if settings.parkedCarHint, let destination = arrival.destination, let here = car ?? currentCoordinate {
                Self.noteArrivalSpot(destination: destination, here: here, at: now)
            }
            endTrip(auto: true, atDestination: true)
            // CoreMotion, скорее всего, так и считает, что мы «в машине»
            // (стоим с мотором) — иначе автостоп успел бы раньше. Поехали
            // дальше — новый старт по первому настоящему движению, а не по
            // следующему сэмплу «в машине, стоим», который поднял бы поездку
            // тут же, на стоянке.
            motion?.rearmAfterArrival()
        }
    }

    /// Где встали у цели — в память мест стоянки (на телефоне, вне сервера).
    static func noteArrivalSpot(destination: ArrivalFinish.Point, here: CLLocationCoordinate2D, at now: Date) {
        var memory = Storage.decoded(ArrivalMemory.self, for: .arrivalMemory) ?? ArrivalMemory()
        memory.note(destination: .init(lat: destination.lat, lon: destination.lon),
                    parked: .init(lat: here.latitude, lon: here.longitude), at: now)
        Storage.encode(memory, for: .arrivalMemory)
    }

    func stopArrivalWatch() {
        arrivalWatch = nil
        arrivalRecheck?.cancel()
        arrivalRecheck = nil
    }

    private static func point(_ coordinate: CLLocationCoordinate2D) -> ArrivalFinish.Point {
        ArrivalFinish.Point(lat: coordinate.latitude, lon: coordinate.longitude)
    }
}
