//
//  RadarWeekWidget.swift
//  RadarMapWidgets
//
//  Неделя на локскрине — отдельный виджет, а не второе лицо у существующего.
//
//  Круглый и прямоугольный слоты у RadarStatsWidget заняты кнопкой «Старт
//  поездки». Между поездками полезно ровно обратное — итог недели, не открывая
//  приложение, — и это отдельный виджет, чтобы человек сам выбрал, что у него
//  на экране блокировки.
//
//  Локскрин рисуется одним цветом: километры и вердикт у камер тем же словом,
//  что в «Итогах». Ни кольца к норме, ни балла, ни денег. Нулей здесь тоже
//  нет: ноль километров — не факт, а его отсутствие.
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
        .description("Километры недели и превышения у камер на экране блокировки")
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
    private var verdict: CameraVerdict? {
        CameraVerdict.of(judged: snapshot.weekCameraPasses, over: snapshot.weekOverPasses)
    }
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
            // Число с единицей, без шкалы: кольцо — только в разборе рейтинга
            // и на картинке для шеринга (docs/design_language.md, 4.9).
            if hasWeek {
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
        VStack(spacing: 0) {
            Text(verbatim: kmNumber)
                .font(.widgetNumeral(15))
                .minimumScaleFactor(0.7)
            Text("км")
                .font(.widget(12, .semibold))
        }
    }

    /// Неделя словами слева и её форма справа: семь столбиков без подписей,
    /// сегодня ярче — на экране блокировки иерархию несёт только альфа.
    private var rectangular: some View {
        HStack(alignment: .center, spacing: Theme.Space.gap) {
            VStack(alignment: .leading, spacing: 0) {
                Text("Неделя")
                    .font(.widget(12, .semibold))
                    .opacity(0.8)
                if hasWeek {
                    Text(verbatim: km(snapshot.weekDistance))
                        .font(.widgetNumeral(19, .bold))
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .contentTransition(.numericText(value: snapshot.weekDistance))
                    if let verdict {
                        Label {
                            Text(verbatim: verdict.shortTitle)
                        } icon: {
                            Image(systemName: verdict.symbol)
                        }
                        .font(.widget(12, .semibold))
                        .labelStyle(WeekLockLabel())
                        .lineLimit(1)
                        .minimumScaleFactor(0.7)
                    }
                } else {
                    Text(emptyTitle)
                        .font(.widget(15, .bold))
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
            if hasWeek, WidgetWeek.showsBars(snapshot.dayDistances) {
                WidgetDayBars(distances: snapshot.dayDistances, overspeed: snapshot.dayOverspeed,
                              today: WidgetWeek.todayIndex(snapshot.weekStart, now: entry.date),
                              labels: false, barWidth: 4)
                    .frame(width: 50)
                    .padding(.vertical, Theme.Space.tight)
            }
        }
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

    /// «128 км · Без превышений у камер» — одна строка локскрина.
    private var inlineLine: String {
        guard let verdict else { return km(snapshot.weekDistance) }
        return km(snapshot.weekDistance) + " · " + verdict.title
    }

    private func km(_ meters: Double) -> String {
        meters < 1000 ? String(format: String(localized: "%lld м"), Int(meters))
                      : String(format: String(localized: "%@ км"),
                               (meters / 1000).formatted(.number.precision(.fractionLength(0))
                                                            .locale(NumberFormat.locale)))
    }
}

/// Значок вплотную к слову: системный Label на локскрине ставит широкий зазор.
private struct WeekLockLabel: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: Theme.Space.tight) {
            configuration.icon
            configuration.title
        }
    }
}
