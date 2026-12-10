//
//  CommuteChartCard.swift
//  RadarMap
//
//  «Когда выезжать» на экране дороги: точка — поездка (выезд × время в пути),
//  полоса — обычный разброс (половина поездок), пунктир — обычно, крупная
//  точка — последняя поездка, зелёная полоса — окно-совет. Подписи —
//  легендой под графиком: «обычно 52 мин» над линией лежало на вечерних
//  точках (разбор 10.11). На графике ровно та выборка, по которой считается
//  «обычно»; поездки в другое время — строкой под ним.
//

import Charts
import SwiftUI

struct CommuteChartCard: View {
    let summary: Commute.Summary

    var body: some View {
        let axis = Self.axis(summary)
        let start = Self.today(axis.domain.lowerBound), end = Self.today(axis.domain.upperBound)
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            CardHeader(symbol: "clock.fill", title: String(localized: "Когда выезжать"),
                       caption: String(localized: "Точка — поездка: во сколько выехали и сколько ехали"))
            Chart {
                if let range = summary.range {
                    RectangleMark(xStart: .value("Выезд", start), xEnd: .value("Выезд", end),
                                  yStart: .value("Минут", range.lowerBound / 60),
                                  yEnd: .value("Минут", range.upperBound / 60))
                        .foregroundStyle(ChartStyle.band)
                }
                if let best = summary.best {
                    RectangleMark(
                        xStart: .value("Окно", Self.today(best.startMinute)),
                        xEnd: .value("Окно", Self.today(best.startMinute + AppConfig.commuteBucketMinutes)))
                        .foregroundStyle(ChartStyle.goodBand)
                }
                if let usual = summary.usual {
                    RuleMark(y: .value("Обычно", usual / 60))
                        .foregroundStyle(ChartStyle.reference)
                        .lineStyle(StrokeStyle(lineWidth: ChartStyle.referenceStroke, dash: ChartStyle.referenceDash))
                }
                ForEach(summary.trips) { trip in
                    let isLast = trip.id == summary.last.id
                    let diameter = isLast ? ChartStyle.pointDiameter * 1.5 : ChartStyle.pointDiameter
                    PointMark(
                        x: .value("Выезд", Self.today(Commute.minuteOfDay(trip.departure))),
                        y: .value("Минут", trip.duration / 60))
                        .foregroundStyle(isLast ? ChartStyle.line : ChartStyle.line.opacity(ChartStyle.faded))
                        .symbolSize(diameter * diameter)
                }
            }
            // Ось — ровные часы по выборке и окну-совету; шаг подписей по
            // ширине (CommuteChartAxis): каждые полчаса через семь часов
            // подписи слипались в «11:3012:00…».
            .chartXScale(domain: start...end)
            .chartXAxis {
                AxisMarks(values: .stride(by: .minute, count: axis.stride)) { _ in
                    ChartStyle.gridLine()
                    ChartStyle.axisLabel(format: .dateTime.hour().minute())
                }
            }
            .chartYAxis {
                AxisMarks(position: .trailing) { value in
                    ChartStyle.gridLine()
                    if let minutes = value.as(Double.self) {
                        ChartStyle.axisLabel(String(format: String(localized: "%lld мин"), Int(minutes)))
                    }
                }
            }
            .chartHeight(.tall)
            .accessibilityLabel(Text("График: время выезда и время в пути"))
            legend
            if !summary.other.isEmpty {
                Text(Self.otherLine(summary.other))
                    .font(.ui(12))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .statCard()
    }

    private var legend: some View {
        ChartLegend(items: legendItems)
    }

    private var legendItems: [ChartLegendItem] {
        var items = [ChartLegendItem.dot(ChartStyle.line, CommuteCard.dayLine(summary.last.departure))]
        if let usual = summary.usual {
            items.append(.dash(String(format: String(localized: "обычно %@"),
                                      Formatting.unbreakable(Formatting.duration(usual)))))
        }
        if summary.range != nil { items.append(.band(String(localized: "половина поездок"))) }
        if summary.best != nil {
            items.append(.band(String(localized: "лучшее время"), color: ChartStyle.goodBand))
        }
        return items
    }

    /// «В другое время: 3 (11:44, 13:10, 13:13) — в «обычно» не входят»
    /// (до трёх времён).
    static func otherLine(_ trips: [Commute.Trip]) -> String {
        let times = trips.sorted { Commute.minuteOfDay($0.departure) < Commute.minuteOfDay($1.departure) }
            .prefix(3).map { Formatting.clock($0.departure) }
            .joined(separator: ", ") + (trips.count > 3 ? "…" : "")
        return String(format: String(localized: "В другое время: %1$lld (%2$@) — в «обычно» не входят"),
                      trips.count, times)
    }

    /// Ось — по всей выборке (она и так в своём окне времени) и окну-совету.
    static func axis(_ summary: Commute.Summary) -> CommuteChartAxis.Layout {
        let window = summary.best.map { $0.startMinute...($0.startMinute + AppConfig.commuteBucketMinutes) }
        return CommuteChartAxis.layout(departures: summary.trips.map { Commute.minuteOfDay($0.departure) },
                                       window: window, coreSpan: .max)
    }

    /// Минуты от полуночи — как сегодняшняя дата: ось графика — часы дня.
    static func today(_ minute: Int) -> Date {
        Calendar.current.startOfDay(for: Date()).addingTimeInterval(Double(minute) * 60)
    }
}
