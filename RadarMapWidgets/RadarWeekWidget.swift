//
//  RadarWeekWidget.swift
//  RadarMapWidgets
//
//  Неделя на локскрине — отдельный виджет, а не второе лицо у существующего.
//
//  Круглый и прямоугольный слоты у RadarStatsWidget заняты кнопкой «Старт
//  поездки». Между поездками полезно ровно обратное — балл недели, не открывая
//  приложение, — и это отдельный виджет, чтобы человек сам выбрал, что у него
//  на экране блокировки.
//
//  Локскрин рисуется одним цветом, поэтому здесь нет ни заливок, ни красного
//  «риска»: число, километры, слово. Нулей здесь тоже нет: ноль километров —
//  не факт, а его отсутствие.
//

import WidgetKit
import SwiftUI

struct RadarWeekEntry: TimelineEntry {
    let date: Date
    let snapshot: SharedDefaults.Snapshot
}

struct RadarWeekProvider: TimelineProvider {
    func placeholder(in context: Context) -> RadarWeekEntry {
        RadarWeekEntry(date: .now, snapshot: .demo)
    }

    func getSnapshot(in context: Context, completion: @escaping (RadarWeekEntry) -> Void) {
        completion(RadarWeekEntry(date: .now,
                                  snapshot: context.isPreview ? .demo : SharedDefaults.read()))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<RadarWeekEntry>) -> Void) {
        let snapshot = SharedDefaults.read()
        completion(Timeline(entries: [RadarWeekEntry(date: .now, snapshot: snapshot)],
                            policy: .after(WidgetWeek.nextRefresh(after: .now))))
    }
}

struct RadarWeekWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "RadarWeekWidget", provider: RadarWeekProvider()) { entry in
            RadarWeekView(entry: entry)
                .containerBackground(for: .widget) { Color.clear }
        }
        .configurationDisplayName("Неделя")
        .description("Балл и километры недели на экране блокировки")
        .supportedFamilies([.accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}

private struct RadarWeekView: View {
    @Environment(\.widgetFamily) private var family
    let entry: RadarWeekEntry

    private var snapshot: SharedDefaults.Snapshot { entry.snapshot }
    private var hasWeek: Bool {
        WidgetWeek.isCurrentWeek(snapshot.weekStart, now: entry.date) && snapshot.weekDistance > 0
    }
    private var state: WidgetState { WidgetWeek.state(snapshot) }
    private var progress: Double {
        WidgetWeek.usualWeekProgress(distance: snapshot.weekDistance, usual: snapshot.usualWeekDistance)
    }
    private var rating: Int? { snapshot.weekRating >= 0 ? snapshot.weekRating : nil }
    private var today: Int? { WidgetWeek.todayIndex(snapshot.weekStart, now: entry.date) }
    private var kmNumber: String {
        snapshot.weekDistance < 1000 ? "<1" : "\(Int(snapshot.weekDistance / 1000))"
    }

    var body: some View {
        switch family {
        case .accessoryInline: inline
        case .accessoryRectangular: rectangular
        default: circular
        }
    }

    private var circular: some View {
        ZStack {
            AccessoryWidgetBackground()
            // Шкала — только к известной обычной неделе: без нормы пустая
            // шкала читалась как «0 %» (каркас D6). Число — с единицей.
            if hasWeek, state == .full {
                Gauge(value: progress, in: 0...1) {
                    Image(systemName: "car.fill")
                } currentValueLabel: {
                    kmLabel
                }
                .gaugeStyle(.accessoryCircularCapacity)
            } else if hasWeek {
                kmLabel
            } else {
                VStack(spacing: 0) {
                    Image(systemName: "car.fill")
                        .font(.widget(15, .bold))
                    Text(verbatim: "—")
                        .font(.widgetNumeral(15))
                }
            }
        }
        .widgetURL(URL(string: "radarmap://stats"))
    }

    private var kmLabel: some View {
        VStack(spacing: -2) {
            Text(verbatim: kmNumber)
                .font(.widgetNumeral(15))
                .minimumScaleFactor(0.7)
            Text("км")
                .font(.widget(12, .semibold))
        }
    }

    private var rectangular: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text("Неделя")
                .font(.widget(12, .semibold))
            if hasWeek {
                Text(verbatim: valueLine)
                    .font(.widgetNumeral(19))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                dots
            } else {
                Text(emptyTitle)
                    .font(.widget(19, .heavy))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                if let emptyNote {
                    Text(verbatim: emptyNote)
                        .font(.widget(12))
                        .opacity(0.8)
                        .lineLimit(1)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .widgetURL(URL(string: "radarmap://stats"))
    }

    private var inline: some View {
        Group {
            if hasWeek {
                Text(verbatim: inlineLine)
            } else if state == .noAccess {
                Text("Нет данных для виджета")
            } else if state == .empty {
                Text("Первая поездка")
            } else {
                Text("На этой неделе поездок нет")
            }
        }
        .widgetURL(URL(string: "radarmap://stats"))
    }

    /// Прошедшие ездовые дни бледнее, сегодня полной точкой, остальное — кружок.
    private var dots: some View {
        let values = WidgetWeek.dayDots(snapshot.dayDistances, today: today)
        return HStack(spacing: 4) {
            ForEach(0..<7, id: \.self) { index in
                Group {
                    switch values[index] {
                    case .today: Circle().fill(SW.monoInk)
                    case .driven: Circle().fill(SW.monoInk.opacity(0.55))
                    case .none: Circle().stroke(SW.monoInk.opacity(0.4), lineWidth: 1)
                    }
                }
                .frame(width: 7, height: 7)
            }
        }
    }

    private var emptyTitle: LocalizedStringKey {
        switch state {
        case .noAccess: return "Нет данных для виджета"
        case .empty: return "Первая поездка"
        default: return "Поездок нет"
        }
    }

    private var emptyNote: String? {
        guard state != .noAccess, snapshot.usualWeekDistance > 1000 else { return nil }
        return String(format: String(localized: "обычно %@"), km(snapshot.usualWeekDistance))
    }

    private var valueLine: String {
        guard let rating else { return km(snapshot.weekDistance) }
        return String(format: String(localized: "%1$@ · балл %2$lld"), km(snapshot.weekDistance), rating)
    }

    private var inlineLine: String {
        // «128 из 115 км» при перепробеге — бессмыслица: сверх нормы — без «из».
        guard snapshot.usualWeekDistance > 1000, state == .full,
              snapshot.weekDistance <= snapshot.usualWeekDistance else { return valueLine }
        let usual = "\(Int(snapshot.usualWeekDistance / 1000))"
        if let rating {
            return String(format: String(localized: "%1$@ из %2$@ км · балл %3$lld"), kmNumber, usual, rating)
        }
        return String(format: String(localized: "%1$@ из %2$@ км"), kmNumber, usual)
    }

    private func km(_ meters: Double) -> String {
        meters < 1000 ? String(format: String(localized: "%lld м"), Int(meters))
                      : String(format: String(localized: "%@ км"),
                               (meters / 1000).formatted(.number.precision(.fractionLength(0))
                                                            .locale(NumberFormat.locale)))
    }
}
