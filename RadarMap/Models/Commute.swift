//
//  Commute.swift
//  RadarMap
//
//  Дорога на работу и домой — понятными словами, а не средними.
//
//  «Вышел в 8:22, доехал за 55 минут, на 12 минут дольше обычного; кто
//  выезжает в 7:45 — доезжает за 36». Это то, что человек хочет знать о своей
//  дороге, и всё это уже лежит в истории поездок: старт, финиш, время. Дом и
//  работа — выученные (FrequentPlaces) или заданные вручную.
//
//  Считается на телефоне и только здесь. Время выезда из дома и приезда на
//  работу — самые личные данные приложения: по ним восстанавливается, где
//  человек живёт и работает. Сервер видит только обезличенные скорости на
//  дорогах (пробки), а к своей дороге телефон прикладывает их сам.
//
//  Время в пути — без стоянок склейки (заезд в магазин по дороге домой —
//  не пробка): `movingDuration`. Остановки на светофорах и в заторе в него
//  входят — они и есть дорога.
//
//  Одна выборка на всё (разбор 10.11, docs/commute_review_2026-11-10.md):
//  «обычно», разброс, «последняя», неделя и совет считаются по поездкам
//  СВОЕГО окна времени (`routine`) — выезд домой в обед не та дорога, что
//  вечером, и в «обычно» не входит.
//
//  Дни недели: в какие дни правда ездят (`DayPattern` —
//  удалёнка по пятницам, суббота шестидневки) и какие дни заметно не похожи
//  на «обычно» (`WeekdayDelay` — «по пятницам дольше»).
//
//  Чистая логика, время — параметром; покрыто CommuteTests и LearnedRoutineTests.
//

import CoreLocation
import Foundation

nonisolated enum Commute {

    enum Direction: String, CaseIterable, Equatable, Sendable {
        case toWork, toHome

        var title: String {
            switch self {
            case .toWork: return String(localized: "Дорога на работу")
            case .toHome: return String(localized: "Дорога домой")
            }
        }

        var symbol: String {
            switch self {
            case .toWork: return "briefcase.fill"
            case .toHome: return "house.fill"
            }
        }
    }

    /// Одна поездка по направлению.
    struct Trip: Equatable, Identifiable, Sendable {
        let id: Double
        let direction: Direction
        let departure: Date
        let arrival: Date
        /// В пути, без стоянок склейки.
        let duration: TimeInterval
        let distanceMeters: Double
    }

    /// Окно выезда, в котором доезжают быстрее всего.
    struct BestWindow: Equatable, Sendable {
        /// Начало окна, минуты от полуночи.
        let startMinute: Int
        let medianDuration: TimeInterval
        /// Сколько экономит против «обычно».
        let saving: TimeInterval
        let trips: Int
    }

    /// Всё про одно направление за окно истории.
    struct Summary: Equatable, Identifiable, Sendable {
        let direction: Direction
        var id: String { direction.rawValue }
        /// Последняя поездка (новые первыми).
        let last: Trip
        /// Медиана времени в пути; nil — поездок меньше `commuteMinTrips`.
        let usual: TimeInterval?
        /// Обычное время выезда (медиана, минуты от полуночи); nil — мало поездок.
        let usualDepartureMinute: Int?
        /// Последняя минус обычная; nil — «обычно» ещё нет.
        let lastDelay: TimeInterval?
        let best: BestWindow?
        /// Поездки своего окна времени — выборка «обычно», новые первыми.
        let trips: [Trip]
        /// Неделя дороги (8.8.15): медиана за 7 дней против «обычно»; nil —
        /// за неделю меньше двух поездок или «обычно» ещё нет.
        var week: Week? = nil
        /// Поездки направления в другое время (обед, поручение), новые первыми:
        /// в «обычно» не входят.
        var other: [Trip] = []
        /// Обычный разброс — межквартильный размах (половина поездок); nil —
        /// поездок меньше `commuteRangeMinTrips`.
        var range: ClosedRange<TimeInterval>? = nil
        /// В какие дни недели правда ездят (все поездки направления, не только окна).
        var days: DayPattern? = nil
        /// Дни недели, заметно не похожие на «обычно» («по пятницам дольше»),
        /// самый заметный первым.
        var weekdays: [WeekdayDelay] = []

        var verdict: Verdict { Commute.verdict(last.duration, usual: usual, range: range) }
        /// Разница на экране — разность показанных минут: «58» и «обычно 52»
        /// дают «на 6 мин», а не «на 7».
        var shownDelay: Int? { usual.map { Commute.shownDelta(last.duration, $0) } }
        var lastIsSlower: Bool { verdict == .slower }
        var lastIsFaster: Bool { verdict == .faster }

        /// «Обычно» на этот день недели: медиана дня, если он заметно ДОЛЬШЕ,
        /// иначе общее. Быстрый день выезд позже не сдвигает: опоздать по
        /// нашей подсказке хуже, чем приехать на пять минут раньше.
        func usual(on weekday: Int) -> TimeInterval? {
            weekdays.first { $0.weekday == weekday && $0.delta > 0 }?.median ?? usual
        }

        /// Последний выезд направления — и в своём окне, и вне его.
        var latestDeparture: Date { ([last] + other).map(\.departure).max() ?? last.departure }
    }

    /// Поездка против обычного. Тревога — только за пределами обычного
    /// разброса И с заметной разницей: колебание в пределах половины всех
    /// поездок — это и есть «обычно».
    enum Verdict: Equatable, Sendable {
        case usual, slower, faster
    }

    static func verdict(_ duration: TimeInterval, usual: TimeInterval?,
                        range: ClosedRange<TimeInterval>?) -> Verdict {
        guard let usual else { return .usual }
        let delay = duration - usual
        let noticeable = AppConfig.commuteNoticeableDelaySeconds
        if delay >= noticeable, range.map({ duration > $0.upperBound }) ?? true { return .slower }
        if delay <= -noticeable, range.map({ duration < $0.lowerBound }) ?? true { return .faster }
        return .usual
    }

    /// Целые минуты так, как их пишет `Formatting.duration` (без округления вверх).
    static func wholeMinutes(_ seconds: TimeInterval) -> Int { Int(seconds.rounded()) / 60 }

    /// Разница двух длительностей в показанных минутах.
    static func shownDelta(_ a: TimeInterval, _ b: TimeInterval) -> Int { wholeMinutes(a) - wholeMinutes(b) }

    // MARK: - Поездки

    /// Поездки дом↔работа из истории (любой порядок на входе, новые первыми на
    /// выходе). Старт старой записи без точки и трека берётся из конца
    /// предыдущей поездки, если между ними — обычная стоянка, а не неделя.
    static func trips<Source: CommuteTripSource>(history: [Source],
                      home: CLLocationCoordinate2D,
                      work: CLLocationCoordinate2D,
                      radius: CLLocationDistance = AppConfig.commutePlaceRadiusMeters) -> [Trip] {
        // Слишком близкие дом и работа (соседние дома) — направления не
        // различить: любая поездка по кварталу стала бы «дорогой на работу».
        guard distance(home, work) > radius * 2 else { return [] }
        // Одна запись — одна поездка, даже если история пришла с повтором
        // (склейка при загрузке с диска): иначе медиана считала бы её дважды.
        var seen = Set<Double>()
        let ordered = history.filter { seen.insert($0.id).inserted }
            .sorted { $0.startedAt < $1.startedAt }
        var result: [Trip] = []
        // Старт — шире конца: автостарт CoreMotion ловит поездку уже на ходу,
        // в 400–1000 м от дома, и такие поездки в кармане «дорогой на работу»
        // не становились никогда (сценарий S20, 20.10). Не шире трети пути
        // дом–работа: иначе направления не различить.
        let startRadius = max(radius, min(AppConfig.commuteGhostStartRadiusMeters, distance(home, work) / 3))
        for (index, record) in ordered.enumerated() {
            guard let end = record.endCoordinate,
                  let start = record.startCoordinate
                    ?? chainedStart(of: record, previous: index > 0 ? ordered[index - 1] : nil)
            else { continue }
            let direction: Direction
            if distance(start, home) <= startRadius, distance(end, work) <= radius {
                direction = .toWork
            } else if distance(start, work) <= startRadius, distance(end, home) <= radius {
                direction = .toHome
            } else {
                continue
            }
            result.append(Trip(id: record.id, direction: direction,
                               departure: record.startedAt, arrival: record.endedAt,
                               duration: record.movingDuration,
                               distanceMeters: record.distanceMeters))
        }
        return result.reversed()
    }

    private static func chainedStart<Source: CommuteTripSource>(of record: Source,
                                                                previous: Source?) -> CLLocationCoordinate2D? {
        guard let previous, let end = previous.endCoordinate else { return nil }
        let gap = record.startedAt.timeIntervalSince(previous.endedAt)
        guard gap >= 0, gap <= AppConfig.commuteChainMaxGapSeconds else { return nil }
        return end
    }

    // MARK: - Сводка

    /// Неделя дороги: «за 7 дней обычно 61 мин — дольше обычного».
    struct Week: Equatable, Sendable {
        /// Медиана за 7 дней, с.
        let median: TimeInterval
        let trips: Int
        /// Медиана недели минус «обычно» (медиана 30 дней), с.
        let delta: TimeInterval
        /// Неделя вне обычного разброса — иначе строка ничего не добавляет.
        let isNoticeable: Bool
    }

    /// Неделя по поездкам окна: последние 7 суток до `now`, не меньше двух
    /// поездок, и «обычно» уже есть. Медиана, как и «обычно»: среднее
    /// скошенного вправо времени в пути всегда больше медианы, и неделя
    /// читалась «дольше обычного» на ровно таких же поездках (разбор 10.11).
    /// Заметна — вне разброса; пока разброса нет — дальше 2 мин от «обычно».
    static func week(_ window: [Trip], usual: TimeInterval?, range: ClosedRange<TimeInterval>? = nil,
                     now: Date) -> Week? {
        guard let usual else { return nil }
        let since = now.addingTimeInterval(-7 * 86_400)
        let recent = window.filter { $0.departure >= since && $0.departure <= now }
        guard recent.count >= AppConfig.commuteWeekMinTrips else { return nil }
        let value = median(recent.map(\.duration))
        let delta = value - usual
        let far = abs(delta) >= AppConfig.commuteWeekNoticeableSeconds
        return Week(median: value, trips: recent.count, delta: delta,
                    isNoticeable: far && !(range?.contains(value) ?? false))
    }

    /// Своё окно времени: поездки в ±`span` минут от типичного выезда — медоида
    /// по кругу суток (выезд в 23:50 и в 0:10 — соседи). Если таких не больше
    /// половины, выезды просто разбросаны, и окна нет — все поездки свои
    /// (то же правило, что у оси графика, CommuteChartAxis).
    static func routine(_ trips: [Trip], calendar: Calendar = .current,
                        span: Int = AppConfig.commuteRoutineSpanMinutes) -> (routine: [Trip], other: [Trip]) {
        guard trips.count >= 2 else { return (trips, []) }
        let minutes = trips.map { minuteOfDay($0.departure, calendar: calendar) }
        func gap(_ a: Int, _ b: Int) -> Int {
            let d = abs(a - b) % 1440
            return min(d, 1440 - d)
        }
        func cost(_ center: Int) -> Int { minutes.reduce(0) { $0 + gap($1, center) } }
        guard let center = minutes.min(by: { cost($0) < cost($1) }) else { return (trips, []) }
        var routine: [Trip] = [], other: [Trip] = []
        for (trip, minute) in zip(trips, minutes) {
            if gap(minute, center) <= span { routine.append(trip) } else { other.append(trip) }
        }
        guard routine.count * 2 > trips.count else { return (trips, []) }
        return (routine, other)
    }

    /// Сводка по направлению за окно. nil — поездок этого направления нет.
    static func summary(_ direction: Direction, trips: [Trip], now: Date,
                        calendar: Calendar = .current,
                        windowDays: Int = AppConfig.commuteWindowDays) -> Summary? {
        let since = now.addingTimeInterval(-Double(windowDays) * 86400)
        let all = trips
            .filter { $0.direction == direction && $0.departure >= since && $0.departure <= now }
            .sorted { $0.departure > $1.departure }
        let split = routine(all, calendar: calendar)
        let window = split.routine
        guard let last = window.first else { return nil }

        let enough = window.count >= AppConfig.commuteMinTrips
        let durations = window.map(\.duration)
        let usual = enough ? median(durations) : nil
        let range = window.count >= AppConfig.commuteRangeMinTrips
            ? quantile(durations, 0.25)...quantile(durations, 0.75)
            : nil
        let usualDeparture = enough
            ? Int(median(window.map { Double(minuteOfDay($0.departure, calendar: calendar)) }).rounded())
            : nil
        let best = (usual != nil && usualDeparture != nil)
            ? bestWindow(window, usual: usual!, usualDeparture: usualDeparture!, calendar: calendar)
            : nil
        return Summary(direction: direction, last: last, usual: usual,
                       usualDepartureMinute: usualDeparture,
                       lastDelay: usual.map { last.duration - $0 },
                       best: best, trips: window,
                       week: week(window, usual: usual, range: range, now: now),
                       other: split.other, range: range,
                       days: dayPattern(trips.filter { $0.direction == direction }, now: now,
                                        calendar: calendar, windowDays: windowDays),
                       weekdays: weekdayDelays(window, usual: usual, range: range, calendar: calendar))
    }

    // MARK: - Дни недели

    /// В какие дни недели ездят. Наблюдённым день считается, только если на
    /// его неделе была хоть одна поездка направления: неделя отпуска не
    /// превращает пятницы в «не езжу». Праздники и сегодняшний день не в счёт.
    struct DayPattern: Equatable, Sendable {
        /// Calendar.weekday (1 — воскресенье … 7 — суббота) → наблюдённых дат.
        let observed: [Int: Int]
        /// … → дат с поездкой.
        let went: [Int: Int]

        /// nil — наблюдали меньше `commuteDayMinObserved` раз и знать нечего;
        /// true — ездят в половине таких дней и чаще.
        func goes(on weekday: Int) -> Bool? {
            let seen = observed[weekday] ?? 0
            guard seen >= AppConfig.commuteDayMinObserved else { return nil }
            return Double(went[weekday] ?? 0) >= Double(seen) * AppConfig.commuteDayShare
        }

        /// Доказанно не ездят: наблюдали достаточно, и ни одной поездки.
        func never(on weekday: Int) -> Bool {
            (observed[weekday] ?? 0) >= AppConfig.commuteDayMinObserved && (went[weekday] ?? 0) == 0
        }

        /// Доказанные дни поездок.
        var days: Set<Int> { Set((1...7).filter { goes(on: $0) == true }) }
    }

    static func dayPattern(_ trips: [Trip], now: Date, calendar: Calendar = .current,
                           windowDays: Int = AppConfig.commuteWindowDays) -> DayPattern {
        let today = calendar.startOfDay(for: now)
        guard let first = calendar.date(byAdding: .day, value: -windowDays, to: today) else {
            return DayPattern(observed: [:], went: [:])
        }
        let recent = trips.filter { $0.departure >= first && $0.departure < today }
        let tripDays = Set(recent.map { calendar.startOfDay(for: $0.departure) })
        func weekStart(_ day: Date) -> Date? { calendar.dateInterval(of: .weekOfYear, for: day)?.start }
        let activeWeeks = Set(tripDays.compactMap(weekStart))
        var observed: [Int: Int] = [:], went: [Int: Int] = [:]
        var day = first
        while day < today {
            if let key = weekStart(day), activeWeeks.contains(key), !UzHolidays.isHoliday(day, calendar: calendar) {
                let weekday = calendar.component(.weekday, from: day)
                observed[weekday, default: 0] += 1
                if tripDays.contains(day) { went[weekday, default: 0] += 1 }
            }
            guard let next = calendar.date(byAdding: .day, value: 1, to: day) else { break }
            day = next
        }
        return DayPattern(observed: observed, went: went)
    }

    /// «по пятницам» — день недели во множественном: «по пятницам дольше».
    static func weekdayPhrase(_ weekday: Int) -> String {
        switch weekday {
        case 1: return String(localized: "по воскресеньям")
        case 2: return String(localized: "по понедельникам")
        case 3: return String(localized: "по вторникам")
        case 4: return String(localized: "по средам")
        case 5: return String(localized: "по четвергам")
        case 6: return String(localized: "по пятницам")
        default: return String(localized: "по субботам")
        }
    }

    /// День недели против «обычно»: «по пятницам обычно 58 мин».
    struct WeekdayDelay: Equatable, Sendable {
        /// Calendar.weekday: 1 — воскресенье … 7 — суббота.
        let weekday: Int
        let median: TimeInterval
        /// Медиана дня минус «обычно», с.
        let delta: TimeInterval
        let trips: Int
    }

    /// Дни недели, в которые дорога устойчиво не такая, как обычно: от трёх
    /// поездок, медиана дальше `commuteWeekdayNoticeableSeconds` и вне
    /// обычного разброса, и в ту же сторону — две поездки дня из трёх. Одна
    /// неудачная пятница — не «по пятницам дольше».
    static func weekdayDelays(_ window: [Trip], usual: TimeInterval?, range: ClosedRange<TimeInterval>?,
                              calendar: Calendar = .current) -> [WeekdayDelay] {
        guard let usual else { return [] }
        let groups = Dictionary(grouping: window) { calendar.component(.weekday, from: $0.departure) }
        let result = groups.compactMap { weekday, trips -> WeekdayDelay? in
            guard trips.count >= AppConfig.commuteWeekdayMinTrips, trips.count < window.count else { return nil }
            let durations = trips.map(\.duration)
            let value = median(durations)
            let delta = value - usual
            guard abs(delta) >= AppConfig.commuteWeekdayNoticeableSeconds,
                  !(range?.contains(value) ?? false) else { return nil }
            let sameSide = durations.filter { delta > 0 ? $0 > usual : $0 < usual }.count
            guard Double(sameSide) >= Double(trips.count) * AppConfig.commuteWeekdayConsistentShare else { return nil }
            return WeekdayDelay(weekday: weekday, median: value, delta: delta, trips: trips.count)
        }
        return result.sorted { (abs($0.delta), -$0.weekday) > (abs($1.delta), -$1.weekday) }
    }

    /// Обе сводки, по которым есть поездки. Порядок — по времени суток:
    /// утром первой «на работу», вечером — «домой».
    static func summaries(trips: [Trip], now: Date, calendar: Calendar = .current) -> [Summary] {
        let all = Direction.allCases.compactMap { summary($0, trips: trips, now: now, calendar: calendar) }
        let hour = calendar.component(.hour, from: now)
        return hour < 14 ? all : all.reversed()
    }

    /// Лучшее окно выезда: окна по четверти часа, медиана в каждом, 2+ поездки,
    /// не дальше полутора часов от обычного выезда, с заметной экономией и
    /// устойчивое — быстрее обычного хотя бы две поездки окна из трёх.
    /// Окно самого обычного выезда советом не считается — там человек и так.
    static func bestWindow(_ trips: [Trip], usual: TimeInterval, usualDeparture: Int,
                           calendar: Calendar = .current) -> BestWindow? {
        let size = AppConfig.commuteBucketMinutes
        var buckets: [Int: [TimeInterval]] = [:]
        for trip in trips {
            let minute = minuteOfDay(trip.departure, calendar: calendar)
            buckets[minute / size * size, default: []].append(trip.duration)
        }
        let usualBucket = usualDeparture / size * size
        let candidates = buckets.compactMap { start, durations -> BestWindow? in
            guard durations.count >= AppConfig.commuteBucketMinTrips,
                  start != usualBucket,
                  abs(start - usualDeparture) <= AppConfig.commuteAdviceSpanMinutes else { return nil }
            let med = median(durations)
            let saving = usual - med
            guard saving >= AppConfig.commuteMinSavingSeconds else { return nil }
            let faster = durations.filter { $0 < usual }.count
            guard Double(faster) >= Double(durations.count) * AppConfig.commuteBucketFasterShare else { return nil }
            return BestWindow(startMinute: start, medianDuration: med, saving: saving,
                              trips: durations.count)
        }
        // Больше экономия, при равенстве — ближе к обычному выезду.
        return candidates.min {
            ($0.saving, -abs($0.startMinute - usualDeparture)) > ($1.saving, -abs($1.startMinute - usualDeparture))
        }
    }

    // MARK: - Помощники

    static func minuteOfDay(_ date: Date, calendar: Calendar = .current) -> Int {
        let parts = calendar.dateComponents([.hour, .minute], from: date)
        return (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
    }

    static func median(_ values: [Double]) -> Double {
        let sorted = values.sorted()
        guard !sorted.isEmpty else { return 0 }
        let mid = sorted.count / 2
        return sorted.count % 2 == 0 ? (sorted[mid - 1] + sorted[mid]) / 2 : sorted[mid]
    }

    /// Квантиль с линейной интерполяцией между соседними значениями.
    static func quantile(_ values: [Double], _ q: Double) -> Double {
        let sorted = values.sorted()
        guard let first = sorted.first else { return 0 }
        guard sorted.count > 1 else { return first }
        let position = q * Double(sorted.count - 1)
        let low = Int(position.rounded(.down))
        let high = min(low + 1, sorted.count - 1)
        return sorted[low] + (sorted[high] - sorted[low]) * (position - Double(low))
    }

    private static func distance(_ a: CLLocationCoordinate2D, _ b: CLLocationCoordinate2D) -> Double {
        GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude)
    }
}

// MARK: - Источник поездок и журнал

/// Что «дороге» нужно знать о поездке. Запись истории — один источник,
/// журнал (`CommuteLedger`) — второй: история держит 50 записей, а при
/// трёх-четырёх поездках в день «медиана за 30 дней» на ней считалась за
/// 12–17 дней (аудит 19.10).
nonisolated protocol CommuteTripSource {
    var id: Double { get }
    var startedAt: Date { get }
    var endedAt: Date { get }
    var movingDuration: TimeInterval { get }
    var distanceMeters: Double { get }
    var startCoordinate: CLLocationCoordinate2D? { get }
    var endCoordinate: CLLocationCoordinate2D? { get }
}

extension TripRecord: CommuteTripSource {}

/// Журнал поездок для «дороги»: только концы, время и длина, 45 дней.
/// Без трека, проездов и баллов — то, что нужно медиане, и ничего больше.
/// Хранится там же, где профиль участков (CommuteProfileStore): на телефоне,
/// вне резервной копии.
nonisolated enum CommuteLedger {

    struct Entry: Codable, Equatable, Sendable, CommuteTripSource {
        let id: Double
        let startedAt: Date
        let endedAt: Date
        let movingDuration: TimeInterval
        let distanceMeters: Double
        let startLat: Double?
        let startLon: Double?
        let endLat: Double?
        let endLon: Double?

        init(_ record: some CommuteTripSource) {
            id = record.id
            startedAt = record.startedAt
            endedAt = record.endedAt
            movingDuration = record.movingDuration
            distanceMeters = record.distanceMeters
            startLat = record.startCoordinate?.latitude
            startLon = record.startCoordinate?.longitude
            endLat = record.endCoordinate?.latitude
            endLon = record.endCoordinate?.longitude
        }

        var startCoordinate: CLLocationCoordinate2D? {
            guard let startLat, let startLon else { return nil }
            return CLLocationCoordinate2D(latitude: startLat, longitude: startLon)
        }
        var endCoordinate: CLLocationCoordinate2D? {
            guard let endLat, let endLon else { return nil }
            return CLLocationCoordinate2D(latitude: endLat, longitude: endLon)
        }
    }

    /// Журнал после новой истории: запись истории главнее (склейка поменяла
    /// длину и финиш), старше окна — вон, новые первыми, не больше потолка.
    static func updated(_ entries: [Entry], with history: [some CommuteTripSource], now: Date,
                        keepDays: Double = AppConfig.commuteLedgerKeepDays,
                        maxEntries: Int = AppConfig.commuteLedgerMaxEntries) -> [Entry] {
        var byID = Dictionary(entries.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        for record in history { byID[record.id] = Entry(record) }
        let oldest = now.addingTimeInterval(-keepDays * 86_400)
        return Array(byID.values.filter { $0.startedAt >= oldest }
            .sorted { $0.startedAt > $1.startedAt }
            .prefix(maxEntries))
    }
}

extension Commute {
    /// «Время в пути» на карточке «Поделиться»: эта поездка против обычной
    /// по тому же направлению. Только для поездки, вошедшей в выборку
    /// «обычно» своего направления: обед или поручение со своим «обычно» не
    /// сравниваются.
    struct ShareTime: Equatable, Sendable {
        let usual: TimeInterval
        let actual: TimeInterval
        /// Разница показанных минут: плюс — дольше обычного.
        var delta: Int { Commute.shownDelta(actual, usual) }
    }

    static func shareTime(tripID: Double, in summaries: [Summary]) -> ShareTime? {
        for summary in summaries {
            guard let usual = summary.usual,
                  let trip = summary.trips.first(where: { $0.id == tripID }) else { continue }
            return ShareTime(usual: usual, actual: trip.duration)
        }
        return nil
    }
}
