//
//  ItogiWeekStrip.swift
//  RadarMap
//
//  Лента «Ваши недели» в «Итогах» (вариант Е, выбор владельца 07.12): столбик
//  на каждую календарную неделю, пунктир — обычная неделя водителя, тап
//  выбирает неделю. Неделю раньше листали только стрелками, и свайпа по ней
//  ждали напрасно.
//
//  Считается из суточных итогов (`TripDay`), а не из записей поездок: записи
//  чистятся через неделю, а лента смотрит на три месяца назад.
//

import Foundation

nonisolated enum ItogiWeekStrip {
    struct Week: Identifiable, Equatable {
        /// Начало календарной недели.
        let start: Date
        let distanceMeters: Double
        /// В неделе есть проезд с превышением.
        let hasFine: Bool
        /// Идущая неделя: её пробег ещё растёт, с обычной её не сравнивают.
        let isCurrent: Bool
        var id: Date { start }
    }

    struct Strip: Equatable {
        /// Старые → новые; последняя — идущая.
        let weeks: [Week]
        /// Обычная неделя — медиана прошедших недель с поездками; nil, пока их
        /// меньше `minWeeksForUsual`: из двух недель «обычной» не бывает.
        let usualMeters: Double?
    }

    enum Comparison: Equatable {
        case ongoing
        case usual
        case more(Double)
        case less(Double)
        case unknown
    }

    static let minWeeksForUsual = 3
    /// Сколько прошедших недель дают обычную — как у виджета.
    static let usualWindow = 8

    /// `count` недель, заканчивая идущей. Пустые недели в начале ленты
    /// отрезаются: у нового водителя не должно быть одиннадцати пустых столбиков
    /// перед его первой поездкой. Пустые недели в середине остаются — пропуск
    /// тоже факт.
    ///
    /// `including` — выбранная неделя: лента тянется до неё, даже если она
    /// старше `count` недель или пустая. Иначе неделю, открытую через «Месяц»
    /// или автосдвигом, нечем было бы ни показать, ни покинуть — стрелок у
    /// недели больше нет.
    static func build(days: [TripDay], count: Int = 12, including selected: Date? = nil,
                      calendar: Calendar = .current, now: Date = Date()) -> Strip {
        guard count > 0, var interval = calendar.dateInterval(of: .weekOfYear, for: now) else {
            return Strip(weeks: [], usualMeters: nil)
        }
        let selectedStart = selected.flatMap { calendar.dateInterval(of: .weekOfYear, for: $0)?.start }
        var length = count
        if let selectedStart, selectedStart < interval.start,
           let back = calendar.dateComponents([.weekOfYear], from: selectedStart, to: interval.start).weekOfYear {
            length = max(count, back + 1)
        }
        var weeks: [Week] = []
        for index in 0..<length {
            let window = TripDayBook.days(days, in: interval)
            weeks.append(Week(start: interval.start,
                              distanceMeters: window.reduce(0) { $0 + $1.distanceMeters },
                              hasFine: window.contains { $0.overPasses > 0 },
                              isCurrent: index == 0))
            guard let previous = calendar.date(byAdding: .weekOfYear, value: -1, to: interval.start),
                  let previousInterval = calendar.dateInterval(of: .weekOfYear, for: previous)
            else { break }
            interval = previousInterval
        }
        weeks.reverse()
        if let first = weeks.firstIndex(where: { $0.distanceMeters > 0 || $0.isCurrent || $0.start == selectedStart }) {
            weeks.removeFirst(first)
        }
        let past = weeks.filter { !$0.isCurrent }.suffix(usualWindow).map(\.distanceMeters)
        let driven = past.filter { $0 > 0 }
        let usual = driven.count >= minWeeksForUsual ? WidgetWeek.median(driven) : nil
        return Strip(weeks: weeks, usualMeters: usual)
    }

    /// «Как обычно» — в пределах max(2 км, 5 % обычной): разница в квартал не
    /// повод говорить «больше» или «меньше».
    static func comparison(_ week: Week, usualMeters: Double?) -> Comparison {
        if week.isCurrent { return .ongoing }
        guard let usualMeters, usualMeters > 0 else { return .unknown }
        let delta = week.distanceMeters - usualMeters
        if abs(delta) <= max(2000, usualMeters * 0.05) { return .usual }
        return delta > 0 ? .more(delta) : .less(-delta)
    }
}
