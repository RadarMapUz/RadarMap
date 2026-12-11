//
//  FrequentPlaces.swift
//  RadarMap
//
//  «Дом» и «Работа», которые приложение выучивает само.
//
//  Раньше главный экран держал два пустых серых круга с плюсом: приложение
//  просило человека сделать работу, которую само знало лучше него. Машина
//  каждый вечер приезжает в одну точку и каждое утро буднего дня уезжает в
//  другую — это и есть дом с работой, и ничего вводить для этого не нужно.
//
//  Данные — только те, что уже лежат на диске (TripRecord): финиш поездки и
//  её время. Ни одного нового поля, ни байта наружу, всё считается локально.
//
//  Классификация опирается на РАСПОРЯДОК, а не на частоту:
//    дом    — куда приезжают вечером и откуда уезжают утром;
//    работа — куда приезжают утром буднего дня и откуда уезжают под вечер.
//  Частота одна ничего не значит: заправка у дома посещается чаще работы.
//
//  Уверенность считается в РАЗНЫХ ДНЯХ, а не в визитах: шесть заездов за одну
//  субботу — это не привычка, а один день. Пока разных дней меньше трёх,
//  места нет вовсе: ошибиться с «домом» хуже, чем промолчать.
//
//  Сменили работу — новое место вытесняет прежнее за неделю рабочих дней,
//  а не за месяц окна. Подсказка знает свой распорядок (Routine): праздник —
//  не рабочий день, суббота шестидневки — рабочий, удалёнка по пятницам — нет.
//  LearnedOverview — что выучено, для страницы «Приложение учится».
//
//  Чистая логика, покрыта FrequentPlacesTests и FrequentPlacesRoutineTests.
//

import CoreLocation
import Foundation

nonisolated enum FrequentPlaces {

    enum Kind: String, Equatable, Codable {
        case home, work

        var title: String {
            switch self {
            case .home: return String(localized: "Дом")
            case .work: return String(localized: "Работа")
            }
        }

        /// Фраза предложения — «куда», а не «что»: на кнопке читается действие.
        var suggestionTitle: String {
            switch self {
            case .home: return String(localized: "Домой")
            case .work: return String(localized: "На работу")
            }
        }

        /// Вопрос баннера «куда едем?» в машине: одно «Домой» читалось как
        /// кнопка или подпись без смысла.
        var suggestionQuestion: String {
            switch self {
            case .home: return String(localized: "Едем домой?")
            case .work: return String(localized: "Едем на работу?")
            }
        }

        var symbol: String {
            switch self {
            case .home: return "house.fill"
            case .work: return "briefcase.fill"
            }
        }
    }

    /// Выученное место.
    struct Place: Equatable, Identifiable, Codable {
        var kind: Kind
        var lat: Double
        var lon: Double
        /// Сколько РАЗНЫХ дней подтверждают место.
        var days: Int

        var id: String { kind.rawValue }
        var coordinate: CLLocationCoordinate2D {
            CLLocationCoordinate2D(latitude: lat, longitude: lon)
        }
    }

    // MARK: - Обучение

    /// Что выучили по истории поездок. Пустой массив — данных пока мало.
    ///
    /// `now` параметром, а не `Date()` внутри: расчёт обязан быть
    /// воспроизводимым в тестах — то же правило, что у PeriodSummary.
    static func learn(history: [TripRecord], now: Date,
                      calendar: Calendar = .current,
                      windowDays: Int = AppConfig.placeLearningWindowDays,
                      minDays: Int = AppConfig.placeMinDistinctDays,
                      rejected: [Place] = []) -> [Place] {
        let scored = scoredClusters(history: history, now: now, calendar: calendar, windowDays: windowDays)
        var result: [Place] = []

        // Дом — сильнейший ночной кластер. Он же исключается из кандидатов на
        // работу: утренний отъезд из дома и утренний приезд на работу выглядят
        // одинаково, и без этого дом побеждал бы в обеих номинациях.
        // «Это не мой дом»: отвергнутая точка не возвращается ни в какой
        // роли — дом с вечерними выездами иначе всплыл бы «Работой», — а
        // кандидатом становится следующий кластер.
        func isRejected(_ cluster: Cluster) -> Bool {
            rejected.contains { place in
                GeoMath.fastDistance(place.lat, place.lon, cluster.lat, cluster.lon)
                    <= AppConfig.placeClusterMeters
            }
        }
        let home = scored
            .filter { !isRejected($0.cluster) }
            .filter { $0.homeScore > 0 && $0.days >= minDays }
            .max { $0.homeScore < $1.homeScore }
        if let home {
            result.append(Place(kind: .home, lat: home.cluster.lat,
                                lon: home.cluster.lon, days: home.days))
        }
        let workCandidates = scored
            .filter { $0.cluster.id != home?.cluster.id }
            .filter { !isRejected($0.cluster) }
            .filter { $0.workScore > 0 && $0.workDays >= minDays }
        var work = workCandidates.max { $0.workScore < $1.workScore }
        // Сменили работу: на прежней за две недели ни одного рабочего дня, на
        // новой — уже неделя. Иначе старая держалась бы, пока её визиты не
        // выйдут из окна, и «На работу» каждое утро вело бы не туда.
        if let current = work, current.recentWorkDays == 0,
           let fresh = workCandidates
            .filter({ $0.recentStayedDays >= AppConfig.placeShiftMinDays })
            .max(by: { $0.recentStayedDays < $1.recentStayedDays }) {
            work = fresh
        }
        if let work {
            result.append(Place(kind: .work, lat: work.cluster.lat,
                                lon: work.cluster.lon, days: work.workDays))
        }
        return result
    }

    /// Точки, которые закрываются от пробок: все места с распорядком дома
    /// или работы, а не только победители. Дача, вторая квартира, прежняя
    /// работа в первые недели после смены — такие же личные адреса, как дом,
    /// и подсказку они не выигрывают, а защиту — должны. Отвергнутые тоже:
    /// отказ — от подсказки, не от защиты.
    static func privateZones(history: [TripRecord], now: Date,
                             calendar: Calendar = .current,
                             windowDays: Int = AppConfig.placeLearningWindowDays,
                             minDays: Int = AppConfig.placeMinDistinctDays,
                             limit: Int = AppConfig.placePrivateZonesMax) -> [CLLocationCoordinate2D] {
        scoredClusters(history: history, now: now, calendar: calendar, windowDays: windowDays)
            .filter { ($0.homeScore > 0 && $0.days >= minDays) || ($0.workScore > 0 && $0.workDays >= minDays) }
            .sorted { ($0.homeScore + $0.workScore, -$0.cluster.id) > ($1.homeScore + $1.workScore, -$1.cluster.id) }
            .prefix(limit)
            .map { CLLocationCoordinate2D(latitude: $0.cluster.lat, longitude: $0.cluster.lon) }
    }

    private static func scoredClusters(history: [TripRecord], now: Date, calendar: Calendar,
                                       windowDays: Int) -> [Scored] {
        let since = now.addingTimeInterval(-Double(windowDays) * 86400)
        var clusters: [Cluster] = []

        let recent = history.filter { $0.endedAt >= since }
        // Следующая поездка по времени — для стоянки после приезда; порядок
        // самой истории для кластеров не меняем.
        let ordered = recent.sorted { $0.startedAt < $1.startedAt }
        var next: [Double: TripRecord] = [:]
        for (a, b) in zip(ordered, ordered.dropFirst()) { next[a.id] = b }
        for record in recent {
            // Приезд есть всегда: конечная точка хранится в самой записи.
            if let end = record.endCoordinate {
                add(Visit(coordinate: end, date: record.endedAt, isArrival: true,
                          stay: stay(at: end, after: record, next: next[record.id])),
                    to: &clusters)
            }
            // Отъезд — точка старта (хранится в записи с 12.10) или первая
            // точка трека (его вырезают через неделю). Добавочный сигнал, а не
            // обязательный: дом опознаётся и по одним вечерним приездам.
            if let start = record.startCoordinate {
                add(Visit(coordinate: start, date: record.startedAt, isArrival: false, stay: nil),
                    to: &clusters)
            }
        }
        let recentSince = now.addingTimeInterval(-Double(AppConfig.placeShiftRecentDays) * 86400)
        return clusters.map { Scored($0, calendar: calendar, recentSince: recentSince) }
    }

    // MARK: - Предложение «куда поедем»

    /// Распорядок работы из своей дороги (Commute): в какие дни недели
    /// человек правда ездит на работу и во сколько обычно выезжает. Пустой —
    /// знаем только часы по умолчанию (утро будней).
    struct Routine: Equatable, Sendable {
        /// Calendar.weekday (1 — воскресенье … 7 — суббота): доказанно ездят
        /// (шестидневка добавляет субботу).
        var workDays: Set<Int> = []
        /// Доказанно не ездят ни разу (удалёнка по пятницам, график 4/3).
        var offDays: Set<Int> = []
        /// Обычный выезд на работу, минуты от полуночи.
        var workDeparture: Int?

        init(workDays: Set<Int> = [], offDays: Set<Int> = [], workDeparture: Int? = nil) {
            self.workDays = workDays
            self.offDays = offDays
            self.workDeparture = workDeparture
        }

        /// Из сводок дороги; nil — дороги на работу ещё нет.
        init?(commute: [Commute.Summary]) {
            guard let toWork = commute.first(where: { $0.direction == .toWork }) else { return nil }
            let pattern = toWork.days
            self.init(workDays: pattern?.days ?? [],
                      offDays: Set((1...7).filter { pattern?.never(on: $0) == true }),
                      workDeparture: toWork.usualDepartureMinute)
        }

        /// Сейчас — в окне своего выезда на работу (по кругу суток).
        func isNearWorkDeparture(_ minute: Int) -> Bool {
            guard let workDeparture else { return false }
            let d = (minute - workDeparture + 1440) % 1440
            return d <= AppConfig.placeWorkWindowAfterMinutes || 1440 - d <= AppConfig.placeWorkWindowBeforeMinutes
        }
    }

    /// Что предложить прямо сейчас: nil — предлагать нечего, и строки на
    /// экране быть не должно.
    ///
    /// Правило простое и не пытается угадывать сверх очевидного: стоя дома
    /// утром рабочего дня человек едет на работу, стоя на работе — домой,
    /// вечером в любой точке города — домой. Место, в котором мы уже стоим,
    /// не предлагается никогда: это единственная гарантированно бесполезная
    /// подсказка.
    ///
    /// Рабочий день — не праздник (UzHolidays), а с распорядком `routine` —
    /// свой: суббота шестидневки — рабочая, пятница удалёнки — нет. И «На
    /// работу» звучит не только утром, но и у своего выезда второй смены;
    /// вне мест, когда вечер спорит с выездом на смену, — молчим.
    static func suggestion(places: [Place],
                           from coordinate: CLLocationCoordinate2D?,
                           now: Date,
                           routine: Routine? = nil,
                           calendar: Calendar = .current,
                           atRadius: CLLocationDistance = AppConfig.placeAtRadiusMeters) -> Place? {
        guard let coordinate else { return nil }
        let home = places.first { $0.kind == .home }
        let work = places.first { $0.kind == .work }
        let hour = calendar.component(.hour, from: now)
        let weekday = calendar.component(.weekday, from: now)
        let morning = hour >= 5 && hour < 12
        let evening = hour >= 16 || hour < 5
        let shift = routine?.isNearWorkDeparture(Commute.minuteOfDay(now, calendar: calendar)) == true
        let workday: Bool
        if UzHolidays.isHoliday(now, calendar: calendar) {
            workday = false
        } else if routine?.workDays.contains(weekday) == true {
            workday = true
        } else if routine?.offDays.contains(weekday) == true {
            workday = false
        } else {
            workday = weekday != 1 && weekday != 7
        }
        let toWork = workday && (morning || shift)

        func isAt(_ place: Place?) -> Bool {
            guard let place else { return false }
            return GeoMath.fastDistance(coordinate.latitude, coordinate.longitude,
                                        place.lat, place.lon) <= atRadius
        }

        if isAt(home) {
            // Из дома в рабочий день к своему выезду — на работу. В выходной
            // и вечером без смены человек дома не потому, что собрался ехать.
            return toWork ? work : nil
        }
        if isAt(work) { return home }
        if evening {
            // Вечер, но сейчас обычный выезд на смену: «Домой» или «На
            // работу» — не знаем, и лучше промолчать.
            return toWork ? nil : home
        }
        return toWork ? work : nil
    }

    // MARK: - Внутреннее

    private struct Visit {
        let coordinate: CLLocationCoordinate2D
        let date: Date
        let isArrival: Bool
        /// Сколько машина простояла после приезда; nil — неизвестно (поездка
        /// последняя или следующая началась в другом месте).
        let stay: TimeInterval?
    }

    /// Стоянка после приезда: до старта следующей поездки, если она начата
    /// там же (или её старт неизвестен).
    private static func stay(at end: CLLocationCoordinate2D, after record: TripRecord,
                             next: TripRecord?) -> TimeInterval? {
        guard let next else { return nil }
        if let start = next.startCoordinate,
           GeoMath.fastDistance(start.latitude, start.longitude, end.latitude, end.longitude)
            > AppConfig.placeClusterMeters { return nil }
        let gap = next.startedAt.timeIntervalSince(record.endedAt)
        return gap >= 0 ? gap : nil
    }

    /// Кластер визитов: центр — среднее, чтобы точка не прыгала за последним
    /// парковочным местом.
    private struct Cluster {
        let id: Int
        var lat: Double
        var lon: Double
        var visits: [Visit] = []

        mutating func append(_ visit: Visit) {
            visits.append(visit)
            let n = Double(visits.count)
            lat += (visit.coordinate.latitude - lat) / n
            lon += (visit.coordinate.longitude - lon) / n
        }
    }

    private static func add(_ visit: Visit, to clusters: inout [Cluster],
                            radius: CLLocationDistance = AppConfig.placeClusterMeters) {
        for index in clusters.indices {
            let distance = GeoMath.fastDistance(visit.coordinate.latitude,
                                                visit.coordinate.longitude,
                                                clusters[index].lat, clusters[index].lon)
            if distance <= radius {
                clusters[index].append(visit)
                return
            }
        }
        var fresh = Cluster(id: clusters.count,
                            lat: visit.coordinate.latitude,
                            lon: visit.coordinate.longitude)
        fresh.append(visit)
        clusters.append(fresh)
    }

    /// Оценки кластера по распорядку.
    private struct Scored {
        let cluster: Cluster
        /// Разных дней всего и разных БУДНИХ дней (знаменатель для работы).
        let days: Int
        let workDays: Int
        /// Рабочих дней за последние `placeShiftRecentDays` — смена работы:
        /// любых (прежняя работа ещё жива) и со стоянкой на день (новая).
        let recentWorkDays: Int
        let recentStayedDays: Int
        let homeScore: Int
        let workScore: Int

        init(_ cluster: Cluster, calendar: Calendar, recentSince: Date) {
            self.cluster = cluster
            var allDays: Set<Date> = []
            var weekdayDays: Set<Date> = []
            var stayedDays: Set<Date> = []
            var home = 0
            var work = 0
            for visit in cluster.visits {
                let day = calendar.startOfDay(for: visit.date)
                allDays.insert(day)
                let hour = calendar.component(.hour, from: visit.date)
                // Праздник — тоже выходной: в Навруз утром едут к родне, не на работу.
                let isWeekend = UzHolidays.isDayOff(visit.date, calendar: calendar)
                if visit.isArrival {
                    // Приехал вечером/ночью — здесь ночуют.
                    if hour >= 18 || hour < 5 { home += 1 }
                    // Приехал утром буднего дня — сюда ездят работать.
                    if !isWeekend, hour >= 6, hour < 12 {
                        work += 1
                        weekdayDays.insert(day)
                        // Для смены работы — только рабочий день целиком:
                        // утренний заезд в лагерь с ребёнком — не новая работа.
                        if (visit.stay ?? 0) >= AppConfig.placeShiftMinStayHours * 3600,
                           day >= calendar.startOfDay(for: recentSince) {
                            stayedDays.insert(day)
                        }
                    }
                } else {
                    // Уехал утром — отсюда выезжают на день.
                    if hour >= 5 && hour < 11 { home += 1 }
                    // Уехал под вечер буднего дня — отсюда возвращаются.
                    if !isWeekend, hour >= 14, hour < 22 {
                        work += 1
                        weekdayDays.insert(day)
                    }
                }
            }
            days = allDays.count
            workDays = weekdayDays.count
            recentWorkDays = weekdayDays.filter { $0 >= calendar.startOfDay(for: recentSince) }.count
            recentStayedDays = stayedDays.count
            homeScore = home
            workScore = work
        }
    }
}

// MARK: - Что приложение выучило

/// Сводка для страницы «Приложение учится»: места и дорога — что известно и
/// насколько уверенно. Адрес выученного места страница берёт сама (свой
/// AddressBook): здесь только координата, и наружу ничего не уходит.
/// Заданное рукой старше выученного — как везде.
struct LearnedOverview: Equatable {

    enum Source: Equatable, Sendable { case manual, learned }

    struct PlaceItem: Equatable, Identifiable {
        let kind: FrequentPlaces.Kind
        let source: Source
        let lat: Double
        let lon: Double
        /// Адрес, заданный рукой; у выученного — nil.
        let title: String?
        /// Разных дней, подтвердивших место; у заданного рукой — nil.
        let days: Int?
        /// Задано рукой или выучено за `placeConfidentDays` дней и больше.
        let isConfident: Bool
        /// «По будням, выезд около 8:40» — у работы, когда распорядок виден.
        let schedule: String?

        var id: String { kind.rawValue }

        /// «Задано вами» / «Выучено уверенно» / «Пока догадка».
        var status: String {
            switch (source, isConfident) {
            case (.manual, _): return String(localized: "Задано вами")
            case (.learned, true): return String(localized: "Выучено уверенно")
            case (.learned, false): return String(localized: "Пока догадка")
            }
        }
    }

    struct RoadItem: Equatable, Identifiable {
        let direction: Commute.Direction
        /// nil — поездок меньше `commuteMinTrips`.
        let usual: TimeInterval?
        let usualDepartureMinute: Int?
        /// Поездок своего окна за `commuteWindowDays`.
        let trips: Int
        /// Самый заметный день недели («по пятницам дольше»).
        let weekday: Commute.WeekdayDelay?
        let best: Commute.BestWindow?
        /// Готовые строки по порядку: «Обычно 34 мин, выезд около 8:20»,
        /// «По пятницам дольше на 9 мин», «Выезд в 7:45 — на 11 мин быстрее».
        let lines: [String]

        var id: String { direction.rawValue }
    }

    let places: [PlaceItem]
    let roads: [RoadItem]

    var isEmpty: Bool { places.isEmpty && roads.isEmpty }

    /// - Parameters:
    ///   - learned: выученные места (без отвергнутых).
    ///   - manual: заданные рукой Дом/Работа.
    ///   - commute: сводки дороги (`Commute.summaries`).
    static func make(learned: [FrequentPlaces.Place],
                     manual: (FrequentPlaces.Kind) -> SavedPlace?,
                     commute: [Commute.Summary],
                     calendar: Calendar = .current) -> LearnedOverview {
        let toWork = commute.first { $0.direction == .toWork }
        let places: [PlaceItem] = [FrequentPlaces.Kind.home, .work].compactMap { kind -> PlaceItem? in
            let schedule = kind == .work ? toWork.flatMap { workSchedule($0, calendar: calendar) } : nil
            if let hand = manual(kind) {
                return PlaceItem(kind: kind, source: .manual, lat: hand.lat, lon: hand.lon,
                                 title: PlaceName.shown(hand.title), days: nil, isConfident: true,
                                 schedule: schedule)
            }
            guard let place = learned.first(where: { $0.kind == kind }) else { return nil }
            return PlaceItem(kind: kind, source: .learned, lat: place.lat, lon: place.lon, title: nil,
                             days: place.days, isConfident: place.days >= AppConfig.placeConfidentDays,
                             schedule: schedule)
        }
        let roads = Commute.Direction.allCases.compactMap { direction -> RoadItem? in
            guard let summary = commute.first(where: { $0.direction == direction }) else { return nil }
            return RoadItem(direction: direction, usual: summary.usual,
                            usualDepartureMinute: summary.usualDepartureMinute,
                            trips: summary.trips.count, weekday: summary.weekdays.first, best: summary.best,
                            lines: roadLines(summary, calendar: calendar))
        }
        return LearnedOverview(places: places, roads: roads)
    }

    /// «По будням, выезд около 8:40»; nil — ни дней, ни времени ещё не видно.
    static func workSchedule(_ summary: Commute.Summary, calendar: Calendar = .current) -> String? {
        var parts: [String] = []
        let days = summary.days?.days ?? []
        if days == [2, 3, 4, 5, 6] {
            parts.append(String(localized: "по будням"))
        } else if days == [2, 3, 4, 5, 6, 7] {
            parts.append(String(localized: "по будням и субботам"))
        } else if !days.isEmpty {
            let symbols = Formatting.weekdaySymbols(calendar: calendar)
            // С понедельника: воскресенье — последним.
            parts.append(days.sorted { ($0 + 5) % 7 < ($1 + 5) % 7 }.map { symbols[$0 - 1] }
                .joined(separator: ", "))
        }
        if let minute = summary.usualDepartureMinute {
            parts.append(String(format: String(localized: "выезд около %@"),
                                Formatting.clock(minuteOfDay: minute, calendar: calendar)))
        }
        guard !parts.isEmpty else { return nil }
        return capitalized(parts.joined(separator: ", "))
    }

    static func roadLines(_ summary: Commute.Summary, calendar: Calendar = .current) -> [String] {
        guard let usual = summary.usual else {
            return [String(localized: "Пока мало поездок — «обычно» появится с третьей")]
        }
        let duration = Formatting.unbreakable(Formatting.duration(usual))
        var lines: [String] = []
        if let minute = summary.usualDepartureMinute {
            lines.append(String(format: String(localized: "Обычно %1$@, выезд около %2$@"), duration,
                                Formatting.clock(minuteOfDay: minute, calendar: calendar)))
        } else {
            lines.append(String(format: String(localized: "Обычно %@"), duration))
        }
        if let day = summary.weekdays.first {
            let delta = Formatting.unbreakable(Formatting.duration(abs(day.delta)))
            let phrase = Commute.weekdayPhrase(day.weekday)
            lines.append(capitalized(day.delta > 0
                ? String(format: String(localized: "%1$@ дольше на %2$@"), phrase, delta)
                : String(format: String(localized: "%1$@ быстрее на %2$@"), phrase, delta)))
        }
        if let best = summary.best {
            lines.append(String(format: String(localized: "Выезд в %1$@ — на %2$@ быстрее"),
                                Formatting.clock(minuteOfDay: best.startMinute, calendar: calendar),
                                Formatting.unbreakable(Formatting.duration(best.saving))))
        }
        return lines
    }

    private static func capitalized(_ text: String) -> String {
        text.prefix(1).uppercased() + text.dropFirst()
    }
}
