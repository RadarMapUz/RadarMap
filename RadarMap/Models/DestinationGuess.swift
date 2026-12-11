//
//  DestinationGuess.swift
//  RadarMap
//
//  «Куда едем?» — одна догадка для телефона и машины.
//
//  Решение «куда предложить» живёт в FrequentPlaces.suggestion (по
//  распорядку, а не по частоте). Здесь — то, что вокруг него: заданный рукой
//  адрес старше выученного (и делает подсказку возможной в первый же день),
//  «обычно 39 мин» — медиана своих поездок туда (Commute), без сети. Раньше
//  это было зашито во вью телефона, и машине пришлось бы повторить его — с
//  риском разойтись: в одной машине «Домой», на телефоне «На работу».
//
//  Маршрута на догадку нет и здесь: чтобы узнать время по дорогам, нужно
//  отправить на сервер дом и работу человека, которых он не просил строить.
//  Время с пробками он увидит, нажав «Поехали».
//
//  Свой распорядок (`FrequentPlaces.Routine`) — суббота шестидневки, пятница
//  удалёнки, выезд второй смены — сверх часов по умолчанию; праздник не
//  рабочий день и без него.
//
//  Пока своих поездок меньше трёх, «обычно» берётся у водителей (8.8.16):
//  своя линия пути, сложенная на телефоне с обычными скоростями чужих
//  поездок в этот час (TypicalTraffic) — «обычно ~35 мин (по водителям)».
//  Своё «обычно» всегда старше.
//

import CoreLocation
import Foundation

struct DestinationGuess: Equatable {
    let kind: FrequentPlaces.Kind
    let coordinate: CLLocationCoordinate2D
    /// Адрес, заданный рукой; у выученного места адреса нет — и врать о нём
    /// не надо.
    let placeTitle: String?
    /// Медиана своих поездок туда за 30 дней; nil — истории мало.
    let usual: TimeInterval?
    /// Обычное время по водителям (8.8.16) — только пока своего `usual` нет.
    var crowdUsual: TimeInterval? = nil
    /// При выезде сейчас (8.8.6): медиана на этот час по профилю пути плюс
    /// сегодняшние пробки сверх обычного. Только когда мы стоим у начала этой
    /// дороги (у дома — «на работу», у работы — «домой»): из ресторана в 15 км
    /// профиль «работа → дом» про «сейчас» не говорит ничего. nil — тогда
    /// честное «обычно» за месяц.
    var estimate: CommuteEstimate.Estimate?

    static func == (a: DestinationGuess, b: DestinationGuess) -> Bool {
        a.kind == b.kind && a.placeTitle == b.placeTitle && a.usual == b.usual && a.estimate == b.estimate
            && a.crowdUsual == b.crowdUsual
            && a.coordinate.latitude == b.coordinate.latitude
            && a.coordinate.longitude == b.coordinate.longitude
    }

    /// «сейчас ~52 мин, пробки +8 мин» — если есть оценка на этот час, иначе
    /// «обычно 39 мин», а без своей истории — «обычно ~35 мин (по водителям)».
    /// Пробки — только заметные (от 3 мин): меньше — шум, и строка не должна
    /// прыгать каждые две минуты вместе с now.json.
    var usualText: String? {
        if let estimate {
            let head = String(format: String(localized: "сейчас ~%@"),
                              Formatting.unbreakable(Formatting.duration(estimate.seconds)))
            let jam = Int((estimate.jamSeconds / 60).rounded())
            guard jam >= AppConfig.commuteJamShowMinutes else { return head }
            return head + ", " + String(localized: "пробки +\(jam) мин")
        }
        if let usual {
            return String(format: String(localized: "обычно %@"),
                          Formatting.unbreakable(Formatting.duration(usual)))
        }
        return crowdUsual.map { Self.crowdText($0) }
    }

    /// `usualText` для VoiceOver (14.6): то же решение, но словами — «сейчас
    /// около 52 минут, пробки плюс 8 минут», без тильды и «мин».
    var spokenUsualText: String? {
        if let estimate {
            let head = String(format: String(localized: "сейчас около %@"),
                              SpokenUnits.duration(estimate.seconds))
            let jam = Int((estimate.jamSeconds / 60).rounded())
            guard jam >= AppConfig.commuteJamShowMinutes else { return head }
            return head + ", " + String(format: String(localized: "пробки плюс %@"), SpokenUnits.minutes(jam))
        }
        if let usual {
            return String(format: String(localized: "обычно %@"), SpokenUnits.duration(usual))
        }
        return crowdUsual.map {
            String(format: String(localized: "обычно около %@, по данным водителей"), SpokenUnits.duration($0))
        }
    }

    /// «обычно ~35 мин (по водителям)» — источник назван: это чужие поездки,
    /// не своя история, и выдавать их за своё «обычно» нельзя.
    static func crowdText(_ seconds: TimeInterval) -> String {
        String(format: String(localized: "обычно ~%@ (по водителям)"),
               Formatting.unbreakable(Formatting.duration(seconds)))
    }

    /// Строка под заголовком: время и адрес, что есть. Время — первым: строка
    /// в одну линию, и на узком экране обрезаться должен адрес, а не «пробки +8».
    var subtitle: String {
        let parts = [usualText, placeTitle].compactMap { $0 }
        guard !parts.isEmpty else { return String(localized: "Ваш обычный маршрут") }
        let line = parts.joined(separator: " · ")
        return line.prefix(1).uppercased() + line.dropFirst()
    }

    /// Что предложить сейчас; nil — нечего.
    /// - Parameters:
    ///   - manual: заданные рукой Дом/Работа («Мои места»).
    ///   - usual: медиана поездок по направлению (Commute), nil — нет данных.
    ///   - crowd: обычное время по водителям (8.8.16); берётся, только если
    ///     своего `usual` нет.
    ///   - routine: свой распорядок работы (`FrequentPlaces.Routine(commute:)`):
    ///     суббота шестидневки, пятница удалёнки, выезд второй смены.
    static func make(learned: [FrequentPlaces.Place],
                     manual: (FrequentPlaces.Kind) -> SavedPlace?,
                     usual: (Commute.Direction) -> TimeInterval?,
                     crowd: (Commute.Direction) -> TimeInterval? = { _ in nil },
                     estimate: (Commute.Direction) -> CommuteEstimate.Estimate? = { _ in nil },
                     routine: FrequentPlaces.Routine? = nil,
                     from coordinate: CLLocationCoordinate2D?,
                     now: Date,
                     calendar: Calendar = .current) -> DestinationGuess? {
        var places = learned
        for kind in [FrequentPlaces.Kind.home, .work] {
            guard let place = manual(kind) else { continue }
            places.removeAll { $0.kind == kind }
            places.append(FrequentPlaces.Place(kind: kind, lat: place.lat, lon: place.lon,
                                               days: AppConfig.placeMinDistinctDays))
        }
        guard let place = FrequentPlaces.suggestion(places: places, from: coordinate, now: now,
                                                    routine: routine, calendar: calendar) else { return nil }
        let direction: Commute.Direction = place.kind == .work ? .toWork : .toHome
        let typical = usual(direction)
        // «Сейчас» — только от начала этой дороги: у дома, если едем на работу,
        // у работы — если домой.
        let origin = places.first { $0.kind == (place.kind == .work ? .home : .work) }
        let atOrigin = zip2(coordinate, origin).map {
            GeoMath.fastDistance($0.latitude, $0.longitude, $1.lat, $1.lon)
                <= AppConfig.commuteGhostStartRadiusMeters
        } ?? false
        let forNow = atOrigin ? estimate(direction) : nil
        // Своё «обычно» старше чужого: с третьей поездки «по водителям» уходит.
        let fromCrowd = typical == nil ? crowd(direction) : nil
        if let hand = manual(place.kind) {
            return DestinationGuess(kind: place.kind, coordinate: hand.coordinate,
                                    placeTitle: PlaceName.shown(hand.title), usual: typical, crowdUsual: fromCrowd,
                                    estimate: forNow)
        }
        return DestinationGuess(kind: place.kind, coordinate: place.coordinate,
                                placeTitle: nil, usual: typical, crowdUsual: fromCrowd, estimate: forNow)
    }

    /// Что известно о посадке — откуда гадать (`origin`).
    struct Boarding {
        var isTripActive = false
        /// Первая точка трека: при автостарте — уже в сотнях метров от места.
        var tripStart: CLLocationCoordinate2D?
        var tripStartedAt: Date?
        /// Последняя остановка склеенной поездки (заезд в магазин).
        var lastStop: CLLocationCoordinate2D?
        /// Конец прошлой поездки — где стояла машина.
        var previousEnd: CLLocationCoordinate2D?
        /// Машина: точка первого точного фикса после подключения.
        var seatedAt: CLLocationCoordinate2D?
        var connectedAt: Date?
        var current: CLLocationCoordinate2D?
    }

    /// Откуда гадать — «где сели», а не нынешняя точка: вечером в 300 м от
    /// дома машина уже «не у дома», и догадка предложила бы «Домой» тому, кто
    /// только что из дома выехал. Первая точка трека для этого тоже не годится:
    /// автостарт ловит движение в сотнях метров от подъезда. По порядку:
    /// последняя остановка склеенной поездки; точка подключения машины, если
    /// подключились до старта; конец прошлой поездки, если старт рядом с ним;
    /// начало поездки. Без поездки — точка подключения или нынешняя.
    static func origin(_ b: Boarding,
                       previousEndRadius: CLLocationDistance = AppConfig.destinationPreviousEndRadiusMeters)
        -> CLLocationCoordinate2D? {
        guard b.isTripActive else { return b.seatedAt ?? b.current }
        if let stop = b.lastStop { return stop }
        if let seat = b.seatedAt, let connected = b.connectedAt,
           connected <= (b.tripStartedAt ?? .distantFuture) { return seat }
        if let start = b.tripStart ?? b.current, let end = b.previousEnd,
           GeoMath.fastDistance(start.latitude, start.longitude, end.latitude, end.longitude) <= previousEndRadius {
            return end
        }
        return b.tripStart ?? b.seatedAt ?? b.current
    }

    /// Точка подключения машины — только с точного фикса, принятого после
    /// подключения: кэш прошлого часа или грубая точка из паркинга — не «где сели».
    static func seatFixUsable(isCoarse: Bool, lastAcceptedAt: Date?, connectedAt: Date?) -> Bool {
        guard !isCoarse, let accepted = lastAcceptedAt, let connected = connectedAt else { return false }
        return accepted > connected
    }

    /// Уже у места догадки (доехали, поездка ещё не кончилась) — предлагать нечего.
    func isReached(from current: CLLocationCoordinate2D?,
                   radius: CLLocationDistance = AppConfig.placeAtRadiusMeters) -> Bool {
        guard let current else { return false }
        return GeoMath.fastDistance(current.latitude, current.longitude,
                                    coordinate.latitude, coordinate.longitude) <= radius
    }

    /// Время чипа дока: одна цифра из `Commute` — та же, что «обычно» в поиске
    /// (docs/design_language.md, 4.11, дубль 16); без своей истории — по
    /// водителям. Оценка «сейчас» сюда не идёт: две разные цифры одного пути
    /// на двух экранах читались как ошибка.
    var commuteSeconds: TimeInterval? { usual ?? crowdUsual }

    /// `commuteSeconds` для VoiceOver: «обычно 39 минут».
    var spokenCommuteText: String? {
        if let usual { return String(format: String(localized: "обычно %@"), SpokenUnits.duration(usual)) }
        return crowdUsual.map {
            String(format: String(localized: "обычно около %@, по данным водителей"), SpokenUnits.duration($0))
        }
    }

    /// Минуты для строки поездки: оценка на сейчас, своё «обычно», «по водителям».
    var minutes: Int? {
        (estimate?.seconds ?? usual ?? crowdUsual).map { max(1, Int(($0 / 60).rounded())) }
    }

    private static func zip2<A, B>(_ a: A?, _ b: B?) -> (A, B)? {
        guard let a, let b else { return nil }
        return (a, b)
    }
}
