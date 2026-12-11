//
//  SpeedProfileChart.swift
//  RadarMap
//
//  Профиль скорости поездки: площадь + линия по километрам, проезды камер
//  на кривой, интерактивная линейка (тап/протяжка). Данные считаются из трека
//  (≤400 точек — доля миллисекунды), график статичный.
//

import SwiftUI
import Charts

struct SpeedProfileChart: View {
    let record: TripRecord
    /// Выбранная точка профиля (тап/протяжка по графику).
    @State private var selectedKm: Double?

    struct SpeedSample: Identifiable {
        let id: Int
        let km: Double
        let speedKmh: Double
    }

    struct PassMark: Identifiable {
        let id: UUID
        let km: Double
        let speedKmh: Double
        let color: Color
        /// Превышение. Второй носитель состояния: на точке 11 pt глиф не
        /// читается, поэтому различает ФОРМА — залитая точка против кольца.
        /// Цвет остаётся, но перестаёт быть единственным (см. Theme.symbol).
        let isOver: Bool
    }

    /// Профиль скорости: дистанция вдоль трека → скорость (точки трека уже прорежены,
    /// ≤400 штук — считается за долю миллисекунды, график статичный).
    private func speedSamples() -> [SpeedSample] {
        let points = record.trackPoints
        guard points.count >= 2 else { return [] }
        var samples: [SpeedSample] = [SpeedSample(id: 0, km: 0, speedKmh: points[0].speedKmh)]
        samples.reserveCapacity(points.count)
        var meters = 0.0
        for i in 1..<points.count {
            meters += GeoMath.fastDistance(points[i - 1].lat, points[i - 1].lon,
                                           points[i].lat, points[i].lon)
            samples.append(SpeedSample(id: i, km: meters / 1000, speedKmh: points[i].speedKmh))
        }
        return samples
    }

    /// Проезды камер на профиле: точка ставится у ближайшей точки трека
    /// и лежит на самой линии (высота — скорость трека в этом месте),
    /// а цвет — честный, по скорости в момент проезда относительно лимита.
    private func passMarks(on samples: [SpeedSample]) -> [PassMark] {
        let points = record.trackPoints
        guard points.count == samples.count, !points.isEmpty else { return [] }
        return record.passed.compactMap { pass in
            guard let lat = pass.lat, let lon = pass.lon else { return nil }
            var bestIndex = 0
            var bestDistance = Double.greatestFiniteMagnitude
            for (index, point) in points.enumerated() {
                let d = GeoMath.fastDistance(lat, lon, point.lat, point.lon)
                if d < bestDistance { bestDistance = d; bestIndex = index }
            }
            let level = PassStyle.level(speed: pass.speedKmh, limit: pass.limitKmh)
            return PassMark(id: pass.id,
                            km: samples[bestIndex].km,
                            speedKmh: samples[bestIndex].speedKmh,
                            color: level == .attention ? Theme.warningMark : Theme.role(level),
                            isOver: level == .alarm)
        }
    }

    /// Профиль считается один раз на поездку, а не в body: линейка под пальцем
    /// меняет @State и прогоняет body десятки раз в секунду, а трек при этом
    /// не меняется никогда — он у записи в истории уже закрыт.
    @State private var samples: [SpeedSample] = []
    /// Метки камер на графике — вместе с выборкой, а не в body: касание
    /// графика пересобирает body на каждом сдвиге пальца, а поиск ближайшей
    /// точки трека для каждой камеры — это проезды × точки (6.5).
    @State private var marks: [PassMark] = []

    var body: some View {
        Group {
        if samples.count >= 8 {
            let topSpeed = samples.map(\.speedKmh).max() ?? 60
            VStack(alignment: .leading, spacing: Theme.Space.inset) {
                CardHeader(title: String(localized: "Скорость по маршруту"),
                           caption: String(format: String(localized: "средняя %1$lld км/ч · максимум %2$lld км/ч"),
                                           Int(record.averageSpeedKmh.rounded()),
                                           Int(record.maxSpeedKmh.rounded()))) { ChartHint() }

                Chart {
                    ForEach(samples) { sample in
                        AreaMark(x: .value("км", sample.km), y: .value("км/ч", sample.speedKmh))
                            .interpolationMethod(.monotone)
                            .foregroundStyle(ChartStyle.area)
                        LineMark(x: .value("км", sample.km), y: .value("км/ч", sample.speedKmh))
                            .interpolationMethod(.monotone)
                            .lineStyle(StrokeStyle(lineWidth: ChartStyle.lineWidth, lineCap: .round))
                            .foregroundStyle(ChartStyle.line)
                    }
                    ForEach(marks) { mark in
                        PointMark(x: .value("км", mark.km), y: .value("км/ч", mark.speedKmh))
                            .symbol {
                                ZStack {
                                    if mark.isOver {
                                        Circle().fill(mark.color)
                                    } else {
                                        Circle().fill(Theme.surface)
                                        Circle().strokeBorder(mark.color, lineWidth: 3)
                                    }
                                    Circle().strokeBorder(Theme.surface, lineWidth: 1.5)
                                }
                                .frame(width: ChartStyle.eventDiameter, height: ChartStyle.eventDiameter)
                            }
                    }
                    // Линейка: тап или протяжка — скорость в этой точке маршрута.
                    if let selectedKm, let sample = nearestSample(to: selectedKm, in: samples) {
                        RuleMark(x: .value("км", sample.km))
                            .foregroundStyle(ChartStyle.reference)
                            .lineStyle(StrokeStyle(lineWidth: ChartStyle.referenceStroke,
                                                   dash: ChartStyle.referenceDash))
                            .annotation(position: .top,
                                        overflowResolution: .init(x: .fit(to: .chart), y: .disabled)) {
                                ChartCallout(value: String(localized: "\(Int(sample.speedKmh)) км/ч"),
                                             caption: String(format: String(localized: "%@ км"),
                                                             Formatting.decimal(sample.km)))
                            }
                        PointMark(x: .value("км", sample.km), y: .value("км/ч", sample.speedKmh))
                            .symbol {
                                Circle().fill(ChartStyle.line)
                                    .overlay(Circle().strokeBorder(Theme.surface, lineWidth: 2))
                                    .frame(width: ChartStyle.pointDiameter, height: ChartStyle.pointDiameter)
                            }
                    }
                }
                .chartXSelection(value: $selectedKm)
                .sensoryFeedback(.selection, trigger: selectedKm.map { Int($0 * 10) })
                // Запас сверху — выноска не упирается в край графика.
                .chartYScale(domain: 0...max(topSpeed * 1.25, 20))
                .chartXAxis {
                    AxisMarks(values: .automatic(desiredCount: 5)) { value in
                        if let km = value.as(Double.self) {
                            ChartStyle.axisLabel(String(format: String(localized: "%.0f км"), km))
                        }
                    }
                }
                .chartYAxis {
                    AxisMarks(position: .trailing, values: .automatic(desiredCount: 3)) { value in
                        ChartStyle.gridLine()
                        if let speed = value.as(Double.self) {
                            ChartStyle.axisLabel(String(localized: "\(Int(speed)) км/ч"))
                        }
                    }
                }
                .chartHeight(.regular)
                .accessibilityLabel(String(format: String(localized: "Скорость до %.0f км/ч, камер: %lld"),
                                           topSpeed, marks.count))

                // Точки — проезды камер, слова и цвета те же, что в «Итогах».
                ChartLegend(items: [
                    .ring(PassVerdict.clean.mark, PassVerdict.clean.word),
                    .ring(PassVerdict.edge.mark, PassVerdict.edge.word),
                    .dot(PassVerdict.over.mark, PassVerdict.over.word)
                ])
            }
            .statCard()
        }
        }
        .task(id: record.id) {
            let built = speedSamples()
            samples = built
            marks = passMarks(on: built)
        }
    }

    private func nearestSample(to km: Double, in samples: [SpeedSample]) -> SpeedSample? {
        samples.min { abs($0.km - km) < abs($1.km - km) }
    }
}
