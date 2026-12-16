//
//  LawPoints.swift
//  RadarMap
//
//  Оценка штрафных баллов закона (ст. 34-1 КоАО, ПКМ № 296 в редакции № 676).
//  С баллами рейтинга приложения это не связано никак: те снимает наша
//  лестница (DrivingScore.penaltyPoints), эти начисляет ГАИ в E-jarimaball.
//  Настоящий счёт видит только водитель там; мы считаем только то, что видели
//  сами, — проезды камер и внесённые постановления.
//
//  Правила положения:
//    * счёт идёт год с первого нарушения и в следующий период не переносится;
//    * полгода без нарушений снимают 2 балла, а если меньше двух — обнуляют,
//      и период начинается заново с первого следующего нарушения.
//  Льгота за 12 чистых месяцев («первый балл не считается») не применяется:
//  записи не могут доказать чистый год до установки приложения, а оценка,
//  занижающая счёт, опаснее завышающей.
//
//  Чистая логика — LawPointsTests.
//

import Foundation

nonisolated enum LawPoints {
    /// Баллы одного дня.
    struct Event: Equatable, Sendable {
        let day: Date
        let points: Double
    }

    struct Estimate: Equatable, Sendable {
        var points = 0.0
        /// Начало и конец текущего годового периода; nil — счёта нет.
        var periodStart: Date?
        var periodEnd: Date?
        /// Снято за полгода без нарушений.
        var relief = 0.0
        /// Нарушения без скорости: дни, чьи поездки не сохранились, и
        /// постановления без скорости. В счёт не входят.
        var unknown = 0

        var nearLimit: Bool { points >= FineSchedule.lawPointsWarning }
        var overLimit: Bool { points > FineSchedule.lawPointsLimit }
        /// Показывать нечего — на экране ни строки.
        var isEmpty: Bool { points == 0 && unknown == 0 }
    }

    /// Счёт на `now` по событиям любой давности.
    static func estimate(events: [Event], unknown: Int = 0, now: Date,
                         calendar: Calendar = .current) -> Estimate {
        var result = Estimate(unknown: unknown)
        var last: Date?

        /// К `moment` период истёк или прошли полгода без нарушений.
        func settle(at moment: Date) {
            guard let lastDay = last else { return }
            if let end = result.periodEnd, moment >= end {
                reset()
                return
            }
            guard let clean = calendar.date(byAdding: .month, value: FineSchedule.lawPointsCleanMonths, to: lastDay),
                  moment >= clean else { return }
            if result.points < FineSchedule.lawPointsCleanRelief {
                reset()
            } else {
                result.points -= FineSchedule.lawPointsCleanRelief
                result.relief += FineSchedule.lawPointsCleanRelief
            }
        }
        func reset() {
            result.points = 0
            result.relief = 0
            result.periodStart = nil
            result.periodEnd = nil
            last = nil
        }

        for event in events.filter({ $0.points > 0 }).sorted(by: { $0.day < $1.day }) {
            guard event.day <= now else { continue }
            settle(at: event.day)
            if result.periodStart == nil {
                result.periodStart = event.day
                result.periodEnd = calendar.date(byAdding: .year, value: 1, to: event.day)
            }
            result.points += event.points
            last = event.day
        }
        settle(at: now)
        return result
    }

    /// Счёт по дневным сводкам и постановлениям, не сверенным с проездом
    /// (сверенное уже в баллах проезда). Строка без баллов — нарушения есть,
    /// скоростей нет: в счёт не идут, но число названо, а не спрятано.
    ///
    /// Постановление, сверенное с днём, — нарушение того же дня, баллы которого
    /// строка уже может нести (проезд вычищенной записи). Сумма считала бы его
    /// дважды, пропуск занизил бы счёт, если камера мерила больше нас или лимит
    /// был предположен, — поэтому у строки с баллами день весит большее из
    /// двух: баллы строки или сверенные с ней постановления.
    static func estimate(days: [TripDay], fines: [ReceivedFine], now: Date,
                         calendar: Calendar = .current) -> Estimate {
        let since = max(FineSchedule.lawPointsFromCamerasSince,
                        calendar.date(byAdding: .year, value: -1, to: now) ?? now)
        let scored = Set(days.filter { $0.lawPoints != nil }.map(\.day))
        var events: [Event] = []
        var unknown = 0
        var linkedToDay: [Date: Double] = [:]
        for fine in fines {
            guard let at = fine.violationAt, at >= FineSchedule.lawPointsFromCamerasSince else { continue }
            var linkedDay: Date?
            switch fine.link?.kind {
            case .pass?:
                continue
            case .day(let day)?:
                linkedDay = day
            case .unknown?, nil:
                break
            }
            guard let speed = fine.speedKmh, let limit = fine.limitKmh else {
                if at >= since { unknown += 1 }
                continue
            }
            let points = max(FineSchedule.lawPoints(overKmh: Double(speed - limit)), FineSchedule.steps[0].lawPoints)
            if let linkedDay, scored.contains(linkedDay) {
                linkedToDay[linkedDay, default: 0] += points
            } else {
                events.append(Event(day: calendar.startOfDay(for: at), points: points))
            }
        }
        for day in days {
            if let points = day.lawPoints {
                events.append(Event(day: day.day, points: max(points, linkedToDay[day.day] ?? 0)))
            } else if day.day >= since {
                unknown += day.overPasses
            }
        }
        return estimate(events: events, unknown: unknown, now: now, calendar: calendar)
    }
}
