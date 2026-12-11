//
//  LearnedRoutineTests.swift
//  RadarMapTests
//
//  «Приложение учится» — места и дорога по своему распорядку. Главное, что
//  нельзя сломать: удалёнка по пятницам не будит будильником, праздник — не
//  рабочий день, одна неудачная пятница — не «по пятницам дольше», утренний
//  заезд в лагерь с ребёнком не становится новой работой, а дача — закрыта
//  от пробок, хотя домом не названа.
//

import CoreLocation
import XCTest
@testable import RadarMap

@MainActor
final class LearnedRoutineTests: XCTestCase {

    private let calendar: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Asia/Tashkent")!
        return c
    }()

    /// Понедельник, 30.11.2026, 12:00 по Ташкенту; в окне 30 дней праздников нет.
    private var now: Date { date(2026, 11, 30, 12) }

    private func date(_ y: Int, _ m: Int, _ d: Int, _ h: Int, _ min: Int = 0) -> Date {
        calendar.date(from: DateComponents(year: y, month: m, day: d, hour: h, minute: min))!
    }

    private func at(daysAgo: Int, _ hour: Int, _ minute: Int = 0) -> Date {
        let day = calendar.date(byAdding: .day, value: -daysAgo, to: now)!
        return calendar.date(bySettingHour: hour, minute: minute, second: 0, of: day)!
    }

    /// Дни назад из `range`, чей день недели (1 — вс … 7 — сб) входит в `weekdays`.
    private func days(_ range: ClosedRange<Int>, weekdays: Set<Int> = [2, 3, 4, 5, 6]) -> [Int] {
        range.filter { weekdays.contains(calendar.component(.weekday, from: at(daysAgo: $0, 12))) }
    }

    /// Поездки на работу в 8:20; длительность — по дню недели.
    private func toWork(_ daysAgo: [Int], minutes: (Int) -> Double = { _ in 40 }) -> [Commute.Trip] {
        daysAgo.map { ago in
            let departure = at(daysAgo: ago, 8, 20)
            let weekday = calendar.component(.weekday, from: departure)
            let duration = minutes(weekday) * 60
            return Commute.Trip(id: departure.timeIntervalSince1970, direction: .toWork, departure: departure,
                                arrival: departure.addingTimeInterval(duration), duration: duration,
                                distanceMeters: 12_000)
        }
    }

    private func summary(_ trips: [Commute.Trip], at moment: Date? = nil) -> Commute.Summary {
        Commute.summary(.toWork, trips: trips, now: moment ?? now, calendar: calendar)!
    }

    // MARK: - Дни недели дороги

    func testRemoteFridaysAreProvenOff() {
        let pattern = summary(toWork(days(1...28, weekdays: [2, 3, 4, 5]))).days
        XCTAssertEqual(pattern?.goes(on: 6), false)
        XCTAssertEqual(pattern?.never(on: 6), true)
        XCTAssertEqual(pattern?.goes(on: 2), true)
        XCTAssertEqual(pattern?.days, [2, 3, 4, 5])
    }

    /// Неделя отпуска — не «по пятницам не езжу»: недели без единой поездки
    /// не наблюдаются вовсе.
    func testVacationWeekDoesNotCountAgainstTheDays() {
        let trips = toWork(days(1...7) + days(15...28))
        XCTAssertEqual(summary(trips).days?.goes(on: 6), true)
    }

    func testTwoWeeksAreNotEnoughToKnowADay() {
        let pattern = summary(toWork(days(1...13, weekdays: [2, 3, 4, 5]))).days
        XCTAssertNil(pattern?.goes(on: 6), "две пятницы — ещё не знание")
        XCTAssertEqual(pattern?.never(on: 6), false)
    }

    func testSlowFridaysAreNoticed() throws {
        let s = summary(toWork(days(1...28)) { $0 == 6 ? 55 : 40 })
        let friday = try XCTUnwrap(s.weekdays.first)
        XCTAssertEqual(friday.weekday, 6)
        XCTAssertEqual(friday.median, 55 * 60)
        XCTAssertEqual(s.usual(on: 6), 55 * 60)
        XCTAssertEqual(s.usual(on: 2), s.usual)
    }

    /// Одна неудачная пятница среди обычных — не закономерность.
    func testOneBadFridayIsNotAPattern() {
        var bad = false
        let s = summary(toWork(days(1...28)) { weekday in
            guard weekday == 6 else { return 40 }
            defer { bad = true }
            return bad ? 42 : 75
        })
        XCTAssertTrue(s.weekdays.isEmpty, "\(s.weekdays)")
    }

    /// Быстрый день выезд позже не сдвигает: опоздать по подсказке хуже.
    func testFastDayDoesNotMoveTheUsual() {
        let s = summary(toWork(days(1...28)) { $0 == 2 ? 30 : 45 })
        XCTAssertEqual(s.weekdays.first?.weekday, 2)
        XCTAssertEqual(s.usual(on: 2), s.usual)
    }

    // MARK: - Напоминание о выезде

    func testNoReminderOnAProvenRemoteFriday() {
        let s = summary(toWork(days(1...28, weekdays: [2, 3, 4, 5])))
        let plan = DepartureReminder.plan(summary: s, target: ArrivalTarget(minute: 9 * 60),
                                          now: date(2026, 11, 30, 6), calendar: calendar)
        XCTAssertEqual(plan.count, 4, "пн–чт, пятница удалёнки — без будильника")
        XCTAssertFalse(plan.contains { calendar.component(.weekday, from: $0.fire) == 6 })
    }

    /// Суббота, отмеченная в сроке рукой, выученным не отменяется.
    func testChosenSaturdayStaysEvenIfNeverDriven() {
        var target = ArrivalTarget(minute: 9 * 60)
        target.saturday = true
        let s = summary(toWork(days(1...28)))
        let plan = DepartureReminder.plan(summary: s, target: target, now: date(2026, 11, 30, 6),
                                          calendar: calendar)
        XCTAssertTrue(plan.contains { calendar.component(.weekday, from: $0.fire) == 7 })
    }

    func testSlowFridayLeavesEarlier() throws {
        let s = summary(toWork(days(1...28)) { $0 == 6 ? 55 : 40 })
        let plan = DepartureReminder.plan(summary: s, target: ArrivalTarget(minute: 9 * 60),
                                          now: date(2026, 11, 30, 6), calendar: calendar)
        let monday = try XCTUnwrap(plan.first { calendar.component(.weekday, from: $0.fire) == 2 })
        let friday = try XCTUnwrap(plan.first { calendar.component(.weekday, from: $0.fire) == 6 })
        // 9:00 − 40 − 5 = 8:15, будильник 8:05; пятница: 9:00 − 55 − 5 = 8:00, будильник 7:50.
        XCTAssertEqual(monday.fire, date(2026, 11, 30, 8, 5))
        XCTAssertEqual(friday.fire, date(2026, 12, 4, 7, 50))
        XCTAssertNotEqual(monday.body, friday.body)
        XCTAssertTrue(friday.body.contains("55"), friday.body)
    }

    /// Выехали сегодня в 5:30 — вне своего окна, — «Выезжайте к 8:15» уже не нужно.
    func testEarlyTripOutsideTheWindowCountsAsDrivenToday() {
        let usualTrip = toWork([3])[0]
        let early = Commute.Trip(id: 99, direction: .toWork, departure: date(2026, 11, 30, 5, 30),
                                 arrival: date(2026, 11, 30, 6, 5), duration: 35 * 60, distanceMeters: 12_000)
        let s = Commute.Summary(direction: .toWork, last: usualTrip, usual: 40 * 60,
                                usualDepartureMinute: 8 * 60 + 20, lastDelay: 0, best: nil,
                                trips: [usualTrip], other: [early])
        let plan = DepartureReminder.plan(summary: s, target: ArrivalTarget(minute: 9 * 60),
                                          now: date(2026, 11, 30, 6, 10), calendar: calendar)
        XCTAssertFalse(plan.contains { calendar.isDate($0.fire, inSameDayAs: date(2026, 11, 30, 12)) })
        XCTAssertFalse(plan.isEmpty, "завтрашние остаются")
    }

    // MARK: - Места

    private let home = CLLocationCoordinate2D(latitude: 41.3110, longitude: 69.2790)
    private let oldWork = CLLocationCoordinate2D(latitude: 41.3400, longitude: 69.3300)
    private let newWork = CLLocationCoordinate2D(latitude: 41.2800, longitude: 69.2100)
    private let camp = CLLocationCoordinate2D(latitude: 41.3600, longitude: 69.2500)
    private let dacha = CLLocationCoordinate2D(latitude: 41.5500, longitude: 70.0100)

    private func record(_ from: CLLocationCoordinate2D, _ to: CLLocationCoordinate2D,
                        daysAgo: Int, start: (Int, Int), end: (Int, Int)) -> TripRecord {
        let departure = at(daysAgo: daysAgo, start.0, start.1)
        let arrival = at(daysAgo: daysAgo, end.0, end.1)
        return TripRecord(id: departure.timeIntervalSince1970, startedAt: departure, endedAt: arrival,
                          distanceMeters: 9000, maxSpeedKmh: 80, passed: [],
                          endLat: to.latitude, endLon: to.longitude,
                          track: [from.latitude, from.longitude, 40, to.latitude, to.longitude, 40],
                          score: 90)
    }

    private func workdays(_ place: CLLocationCoordinate2D, _ daysAgo: [Int]) -> [TripRecord] {
        daysAgo.flatMap {
            [record(home, place, daysAgo: $0, start: (8, 0), end: (9, 0)),
             record(place, home, daysAgo: $0, start: (18, 0), end: (19, 0))]
        }
    }

    private func distance(_ place: FrequentPlaces.Place?, _ point: CLLocationCoordinate2D) -> Double {
        guard let place else { return .infinity }
        return GeoMath.fastDistance(place.lat, place.lon, point.latitude, point.longitude)
    }

    /// Сменили работу: неделя на новом месте, на старом — две недели ни дня.
    /// Без правила старая (больше визитов в окне) держалась бы ещё неделю.
    func testNewJobReplacesTheOldOne() {
        let history = workdays(oldWork, days(15...29)) + workdays(newWork, days(1...12))
        let places = FrequentPlaces.learn(history: history, now: now, calendar: calendar)
        XCTAssertLessThan(distance(places.first { $0.kind == .work }, newWork), AppConfig.placeClusterMeters)
    }

    /// Две работы вперемешку: прежняя ещё жива — правило смены молчит.
    func testSecondJobDoesNotDisplaceALiveOne() {
        let history = workdays(oldWork, days(1...29, weekdays: [2, 3, 4])) + workdays(newWork, days(1...12, weekdays: [5, 6]))
        let places = FrequentPlaces.learn(history: history, now: now, calendar: calendar)
        XCTAssertLessThan(distance(places.first { $0.kind == .work }, oldWork), AppConfig.placeClusterMeters)
    }

    /// Отпуск, по утрам — лагерь с ребёнком: заезд на десять минут — не
    /// рабочий день, работа остаётся прежней.
    func testMorningDropOffDoesNotBecomeTheNewJob() {
        var history = workdays(oldWork, days(15...29))
        for ago in days(1...12) {
            history.append(record(home, camp, daysAgo: ago, start: (8, 40), end: (9, 0)))
            history.append(record(camp, home, daysAgo: ago, start: (9, 10), end: (9, 30)))
            history.append(record(home, home, daysAgo: ago, start: (19, 0), end: (19, 30)))
        }
        let places = FrequentPlaces.learn(history: history, now: now, calendar: calendar)
        XCTAssertLessThan(distance(places.first { $0.kind == .work }, oldWork), AppConfig.placeClusterMeters)
    }

    /// Дача: вечер пятницы — приезд, воскресенье — отъезд. Домом не стала, но
    /// от пробок закрыта, как дом.
    func testDachaIsProtectedButNotSuggested() {
        var history = workdays(oldWork, days(1...28))
        for ago in days(1...28, weekdays: [6]) { history.append(record(home, dacha, daysAgo: ago, start: (18, 30), end: (20, 0))) }
        for ago in days(1...28, weekdays: [1]) { history.append(record(dacha, home, daysAgo: ago, start: (17, 0), end: (18, 30))) }
        let places = FrequentPlaces.learn(history: history, now: now, calendar: calendar)
        XCTAssertFalse(places.contains { distance($0, dacha) < AppConfig.placeClusterMeters })
        let zones = FrequentPlaces.privateZones(history: history, now: now, calendar: calendar)
        XCTAssertTrue(zones.contains {
            GeoMath.fastDistance($0.latitude, $0.longitude, dacha.latitude, dacha.longitude) < AppConfig.placeClusterMeters
        })
        XCTAssertTrue(zones.contains {
            GeoMath.fastDistance($0.latitude, $0.longitude, home.latitude, home.longitude) < AppConfig.placeClusterMeters
        })
    }

    /// Дневной магазин защиты не получает: у него нет распорядка дома или работы.
    func testShopIsNotAPrivateZone() {
        let shop = CLLocationCoordinate2D(latitude: 41.3200, longitude: 69.2900)
        var history = workdays(oldWork, days(1...28))
        for ago in days(1...28) { history.append(record(home, shop, daysAgo: ago, start: (12, 40), end: (13, 0))) }
        let zones = FrequentPlaces.privateZones(history: history, now: now, calendar: calendar)
        XCTAssertFalse(zones.contains {
            GeoMath.fastDistance($0.latitude, $0.longitude, shop.latitude, shop.longitude) < AppConfig.placeClusterMeters
        })
    }

    // MARK: - Подсказка по распорядку

    private var learned: [FrequentPlaces.Place] {
        [FrequentPlaces.Place(kind: .home, lat: home.latitude, lon: home.longitude, days: 20),
         FrequentPlaces.Place(kind: .work, lat: oldWork.latitude, lon: oldWork.longitude, days: 15)]
    }

    private func suggest(_ when: Date, from: CLLocationCoordinate2D? = nil,
                         routine: FrequentPlaces.Routine? = nil) -> FrequentPlaces.Kind? {
        FrequentPlaces.suggestion(places: learned, from: from ?? home, now: when, routine: routine,
                                  calendar: calendar)?.kind
    }

    func testHolidayMorningIsNotAWorkday() {
        // 8 декабря 2026 — вторник, День Конституции.
        XCTAssertNil(suggest(date(2026, 12, 8, 8)))
        XCTAssertEqual(suggest(date(2026, 12, 9, 8)), .work)
        XCTAssertNil(suggest(date(2026, 12, 8, 8), routine: FrequentPlaces.Routine(workDays: [3])), "праздник сильнее распорядка")
    }

    func testSixDayWeekGetsSaturdayWork() {
        let saturday = date(2026, 11, 28, 8)
        XCTAssertNil(suggest(saturday), "без распорядка суббота — выходной")
        XCTAssertEqual(suggest(saturday, routine: FrequentPlaces.Routine(workDays: [2, 3, 4, 5, 6, 7])), .work)
    }

    func testRemoteFridayOffersNothingFromHome() {
        let friday = date(2026, 11, 27, 8)
        XCTAssertEqual(suggest(friday), .work)
        XCTAssertNil(suggest(friday, routine: FrequentPlaces.Routine(offDays: [6])))
    }

    func testSecondShiftDepartureOffersWork() {
        let afternoon = date(2026, 11, 30, 13)
        XCTAssertNil(suggest(afternoon), "без распорядка в 13:00 из дома — ничего")
        XCTAssertEqual(suggest(afternoon, routine: FrequentPlaces.Routine(workDeparture: 13 * 60 + 30)), .work)
        XCTAssertNil(suggest(date(2026, 11, 30, 16), routine: FrequentPlaces.Routine(workDeparture: 13 * 60 + 30)),
                     "через полтора часа после своего выезда — уже не «На работу»")
    }

    /// Вечер спорит с выездом на смену: вдали от мест молчим, с работы — домой.
    func testEveningShiftAwayFromPlacesStaysQuiet() {
        let shop = CLLocationCoordinate2D(latitude: 41.3200, longitude: 69.2900)
        let evening = date(2026, 11, 30, 17)
        let routine = FrequentPlaces.Routine(workDeparture: 17 * 60 + 30)
        XCTAssertEqual(suggest(evening, from: shop), .home)
        XCTAssertNil(suggest(evening, from: shop, routine: routine))
        XCTAssertEqual(suggest(evening, from: home, routine: routine), .work)
        XCTAssertEqual(suggest(evening, from: oldWork, routine: routine), .home)
    }

    func testRoutineComesFromTheCommute() throws {
        let s = summary(toWork(days(1...28, weekdays: [2, 3, 4, 5])))
        let routine = try XCTUnwrap(FrequentPlaces.Routine(commute: [s]))
        XCTAssertEqual(routine.workDays, [2, 3, 4, 5])
        XCTAssertTrue(routine.offDays.contains(6))
        XCTAssertEqual(routine.workDeparture, 8 * 60 + 20)
        XCTAssertNil(FrequentPlaces.Routine(commute: []))
    }

    func testGuessPassesTheRoutineThrough() {
        let guess = DestinationGuess.make(learned: learned, manual: { _ in nil }, usual: { _ in nil },
                                          routine: FrequentPlaces.Routine(workDays: [7]),
                                          from: home, now: date(2026, 11, 28, 8), calendar: calendar)
        XCTAssertEqual(guess?.kind, .work)
    }

    // MARK: - Что выучено

    func testOverviewManualOutranksLearned() throws {
        let manualWork = SavedPlace(title: "ул. Навои, 30", lat: 41.33, lon: 69.25)
        let overview = LearnedOverview.make(
            learned: [FrequentPlaces.Place(kind: .home, lat: home.latitude, lon: home.longitude, days: 4),
                      FrequentPlaces.Place(kind: .work, lat: oldWork.latitude, lon: oldWork.longitude, days: 15)],
            manual: { $0 == .work ? manualWork : nil }, commute: [], calendar: calendar)
        let homeItem = try XCTUnwrap(overview.places.first { $0.kind == .home })
        let workItem = try XCTUnwrap(overview.places.first { $0.kind == .work })
        XCTAssertEqual(homeItem.source, .learned)
        XCTAssertFalse(homeItem.isConfident, "четыре дня — пока догадка")
        XCTAssertEqual(workItem.source, .manual)
        XCTAssertEqual(workItem.lat, 41.33)
        XCTAssertEqual(workItem.title, "ул. Навои, 30")
        XCTAssertNotEqual(homeItem.status, workItem.status)
        XCTAssertTrue(overview.roads.isEmpty)
    }

    func testOverviewNamesTheScheduleAndTheSlowDay() throws {
        let s = summary(toWork(days(1...28)) { $0 == 6 ? 55 : 40 })
        let overview = LearnedOverview.make(
            learned: [FrequentPlaces.Place(kind: .work, lat: oldWork.latitude, lon: oldWork.longitude, days: 20)],
            manual: { _ in nil }, commute: [s], calendar: calendar)
        let work = try XCTUnwrap(overview.places.first)
        XCTAssertTrue(work.isConfident)
        let schedule = try XCTUnwrap(work.schedule)
        XCTAssertTrue(schedule.contains(Formatting.clock(minuteOfDay: 8 * 60 + 20, calendar: calendar)), schedule)
        let first = String(schedule.prefix(1))
        XCTAssertEqual(first, first.uppercased(), "с большой буквы")
        let road = try XCTUnwrap(overview.roads.first)
        XCTAssertEqual(road.weekday?.weekday, 6)
        XCTAssertEqual(road.lines.count, 2, "обычно + пятница; лучшего окна нет — все выезжают в 8:20")
        XCTAssertTrue(road.lines[1].contains(Formatting.unbreakable(Formatting.duration(15 * 60))), road.lines[1])
    }

    func testOverviewWithFewTripsSaysSoInOneLine() throws {
        let s = summary(toWork([1, 2]))
        let overview = LearnedOverview.make(learned: [], manual: { _ in nil }, commute: [s], calendar: calendar)
        let road = try XCTUnwrap(overview.roads.first)
        XCTAssertNil(road.usual)
        XCTAssertEqual(road.lines.count, 1)
        XCTAssertNil(LearnedOverview.workSchedule(s, calendar: calendar))
    }
}
