//
//  RadarStatsWidget.swift
//  RadarMapWidgets
//
//  Домашний виджет — «Итоги» в миниатюре (docs/design_language.md, 4.10):
//  тот же герой (километры недели, «за рулём · поездки»), тот же вердикт у
//  камер словом и те же столбики дней в той же кодировке. Денег здесь нет —
//  сумма штрафов только в «Итогах». Снимок пишет приложение при уходе в фон
//  и в конце каждой поездки; собственных обновлений (и расхода батареи) у
//  виджета нет.
//
//  Два правила:
//  1. Неделя важнее последней поездки. Виджет смотрят МЕЖДУ поездками, а
//     сразу после неё итог показывает сама карточка «Поездка сохранена».
//  2. Виджет не имеет права выдавать прошлую неделю за текущую. Если снимок
//     не про эту неделю, он называет свои даты (см. WidgetWeek).
//

import WidgetKit
import SwiftUI
import UIKit

/// Палитра виджета — палитра А приложения (WidgetPalette, числа сверяет
/// тест с Theme). Виджет живёт на ЧУЖОМ экране, рядом с «Погодой» и
/// «Календарём», поэтому следует теме системы: белая карточка днём,
/// графитовая ночью — как панели самого приложения.
enum SW {
    /// Один цвет без темы — для всегда тёмных Live Activity и Dynamic Island.
    static func fixed(_ hex: UInt32) -> Color { WidgetPalette.color(hex) }

    private static func color(_ pair: WidgetPalette.Pair) -> Color {
        Color(uiColor: UIColor { traits in
            rgb(traits.userInterfaceStyle == .dark ? pair.dark : pair.light)
        })
    }

    private static func rgb(_ hex: UInt32) -> UIColor { UIColor(WidgetPalette.color(hex)) }

    static let accent = color(WidgetPalette.accent)
    /// Заливки под белым значком: текстовые accent/danger ночью светлые.
    static let accentFill = color(WidgetPalette.accentFill)
    static let cameraFill = color(WidgetPalette.dangerFill)
    static let camera = color(WidgetPalette.danger)
    static let success = color(WidgetPalette.success)
    static let warning = color(WidgetPalette.warning)
    /// Погода-холод (гололёд, снег, мороз) — как чип погоды в приложении.
    static let weatherCold = color(WidgetPalette.weatherCold)

    static let background = color(WidgetPalette.surface)
    static let signRed = fixed(WidgetPalette.signRed)
    /// Поле и цифра знака лимита — как на дороге, в любой теме.
    static let signFill = fixed(0xFFFFFF)
    static let signInk = fixed(0x1C1C1E)
    /// Жёлтый один на виджет: главное действие.
    static let action = fixed(WidgetPalette.action)
    static let onAction = fixed(WidgetPalette.onAction)
    /// Спокойная зона «Дороги».
    static let quiet = color(WidgetPalette.quiet)

    static let primary = color(WidgetPalette.primary)
    static let secondary = color(WidgetPalette.secondary)
    static let tertiary = color(WidgetPalette.tertiary)
    /// Подложки плиток и пустых столбиков — «чернила» темы, а не белый.
    static let ink = primary
}

struct RadarStatsEntry: TimelineEntry {
    let date: Date
    let snapshot: SharedDefaults.Snapshot
}

struct RadarStatsProvider: TimelineProvider {
    func placeholder(in context: Context) -> RadarStatsEntry {
        RadarStatsEntry(date: .now, snapshot: .demo)
    }

    func getSnapshot(in context: Context, completion: @escaping (RadarStatsEntry) -> Void) {
        // Витрина галереи — живая неделя, а не нули: там виджет выбирают.
        completion(RadarStatsEntry(date: .now,
                                   snapshot: context.isPreview ? .demo : SharedDefaults.read()))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<RadarStatsEntry>) -> Void) {
        let entry = RadarStatsEntry(date: .now, snapshot: SharedDefaults.read())
        // Не ради новых цифр (их приносит приложение), а чтобы виджет сам
        // заметил смену дня и недели — раз в сутки, не раз в час.
        // И к концу явления погоды: «Гололёд до 10:00» после десяти не висит.
        completion(Timeline(entries: [entry],
                            policy: .after(WidgetWeek.nextRefresh(after: .now, weather: entry.snapshot.weather))))
    }
}

extension SharedDefaults.Snapshot {
    /// Красивая неделя для галереи и превью.
    static var demo: Self {
        .init(weekStart: Calendar.current.dateInterval(of: .weekOfYear, for: .now)?.start,
              weekDistance: 128_400, weekTrips: 9, weekRating: 67,
              dayDistances: [14_000, 22_000, 31_000, 9_000, 27_000, 0, 25_400],
              dayOverspeed: [false, false, true, false, true, false, false],
              dayScores: [84, 92, 48, 76, 66, -1, 71],
              dayRoad: [0.7, 1, 1, 0.45, 1, 0, 1],
              dayPerfect: [false, true, false, false, false, false, false],
              topRiskPlace: "Юнусабад, Амира Темура", topRiskPasses: 4,
              usualWeekDistance: 115_000, monthDistance: 486_000,
              lifetimeDistance: 12_400_000, weekMovingDuration: 4.5 * 3600,
              weekCommuteDistance: 82_000,
              updatedAt: .now, weekOverPasses: 3, weekCameraPasses: 38)
    }
}

struct RadarStatsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "RadarStatsWidget", provider: RadarStatsProvider()) { entry in
            RadarStatsView(entry: entry)
                .containerBackground(for: .widget) {
                    SW.background
                }
        }
        .configurationDisplayName("RadarMap")
        .description("Неделя за рулём: километры, превышения у камер и дни. На экране блокировки — старт поездки")
        // accessory* остаются здесь ради тех, у кого виджет уже стоит на
        // локскрине: смена набора семейств у существующего kind сносит его с
        // экрана. Неделя на локскрине живёт отдельным виджетом (RadarWeekWidget).
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge,
                            .accessoryCircular, .accessoryRectangular])
        .notInCarPlay()
    }
}

private extension WidgetConfiguration {
    /// «Итоги» не для машины (25.H3). С iOS 26 малые виджеты (`systemSmall`)
    /// идут и на главный экран CarPlay, а километры и норма недели за рулём —
    /// разглядывание, а не дело. В машине остаётся «Дорога на работу»: «На
    /// работу ~44 мин» отвечает на вопрос, который там и задают.
    /// Запретить место WidgetKit не даёт (в SDK iOS 27 это единственный API
    /// мест): `disfavored` уносит виджет в раздел «Другие» галереи машины,
    /// с глаз долой из предложенных. Что с уже поставленным — документация
    /// молчит; проверка в машине (🚗).
    func notInCarPlay() -> some WidgetConfiguration {
        if #available(iOSApplicationExtension 26.0, *) {
            return disfavoredLocations([.carPlay], for: [.systemSmall])
        } else {
            return self
        }
    }
}

private struct RadarStatsView: View {
    @Environment(\.widgetFamily) private var family
    let entry: RadarStatsEntry

    var body: some View {
        switch family {
        // Локскрин: старт поездки одним тапом (диплинк), не доставая телефон из держателя.
        case .accessoryCircular: lockCircular
        case .accessoryRectangular: lockRectangular
        default:
            switch state {
            case .noAccess: noAccess
            case .empty:    firstTrip
            case .newWeek:  newWeek.widgetURL(URL(string: "radarmap://stats"))
            case .few, .full:
                Group {
                    switch family {
                    case .systemMedium: medium
                    case .systemLarge: large
                    default: small
                    }
                }
                .widgetURL(URL(string: "radarmap://stats"))
            }
        }
    }

    // MARK: - Общее

    private var snapshot: SharedDefaults.Snapshot { entry.snapshot }
    private var isCurrentWeek: Bool {
        WidgetWeek.isCurrentWeek(snapshot.weekStart, now: entry.date)
    }
    private var state: WidgetState { WidgetWeek.state(snapshot) }
    /// Явление погоды дня (3.7), пока оно не кончилось.
    private var weather: SharedDefaults.Snapshot.Weather? { WidgetWeek.weather(snapshot, now: entry.date) }
    private var today: Int? { WidgetWeek.todayIndex(snapshot.weekStart, now: entry.date) }
    /// Столбики — с двух ездовых дней: форма недели уже есть.
    private var showsBars: Bool { WidgetWeek.showsBars(snapshot.dayDistances) }
    /// Тот же вердикт, что в «Итогах»; камер не было — строки нет.
    private var verdict: CameraVerdict? {
        CameraVerdict.of(judged: snapshot.weekCameraPasses, over: snapshot.weekOverPasses)
    }

    /// Даты недели снимка: «19–25 окт.», через месяц — «28 сент. – 4 окт.».
    private var weekDates: String? {
        guard let start = snapshot.weekStart else { return nil }
        let end = start.addingTimeInterval(6 * 86400)
        return (start..<end).formatted(.interval.day().month(.abbreviated)
                                        .locale(NumberFormat.locale))
    }

    /// «3 ч 10 мин за рулём · 9 поездок» — строка героя «Итогов». Снимок
    /// чужой недели вместо неё называет свои даты.
    private var facts: String? {
        if !isCurrentWeek { return weekDates }
        var parts: [String] = []
        if snapshot.weekMovingDuration >= 60 {
            parts.append(duration(snapshot.weekMovingDuration) + " " + String(localized: "за рулём"))
        }
        if snapshot.weekTrips > 0 { parts.append(String(localized: "\(snapshot.weekTrips) поездок")) }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private var previousLine: String? {
        guard snapshot.previousWeekDistance >= 1000 else { return nil }
        return String(format: String(localized: "Прошлая: %@"), km(snapshot.previousWeekDistance))
    }

    /// «Неделя» или «Неделя · 19–25 окт.» — виджет называет, о чём он.
    private func header(dates: Bool) -> some View {
        Text(dates && weekDates != nil
             ? String(format: String(localized: "Неделя · %@"), weekDates ?? "")
             : String(localized: "Неделя"))
            .font(.widget(12, .semibold))
            .ink(SW.secondary, mono: 0.72)
            .lineLimit(1)
    }

    /// Километры героем, единица — 15 semibold тише (как в «Итогах»).
    private func hero(size: CGFloat) -> some View {
        let parts = kmParts(snapshot.weekDistance)
        return HStack(alignment: .firstTextBaseline, spacing: Theme.Space.tight) {
            Text(verbatim: parts.value)
                .font(.widgetNumeral(size, .bold))
                .ink(SW.primary)
            Text(verbatim: parts.unit)
                .font(.widget(15, .semibold))
                .ink(SW.secondary, mono: 0.72)
        }
        .lineLimit(1)
    }

    private func caption(_ text: String?, lines: Int = 1) -> some View {
        Text(text ?? "")
            .font(.widget(12))
            .ink(SW.secondary, mono: 0.72)
            .lineLimit(lines)
    }

    /// «✓ Без превышений у камер» / «▲ Штрафуемых превышений: 2» — слово
    /// первое, цвет и глиф — второй носитель.
    @ViewBuilder private var verdictRow: some View {
        if let verdict {
            HStack(spacing: Theme.Space.tight) {
                Image(systemName: verdict.symbol)
                    .font(.widget(12, .bold))
                    .ink(verdict.isClean ? SW.success : SW.camera, accent: !verdict.isClean)
                Text(verbatim: verdict.title)
                    .font(.widget(12, .semibold))
                    .ink(SW.primary)
                    .lineLimit(2)
            }
            .accessibilityElement(children: .combine)
        }
    }

    /// Значок явления тоном чипа приложения и строка «Гололёд до 10:00».
    private func weatherRow(_ weather: SharedDefaults.Snapshot.Weather) -> some View {
        HStack(spacing: Theme.Space.tight) {
            Image(systemName: weather.symbol)
                .font(.widget(12, .bold))
                .ink(weather.cold ? SW.weatherCold : SW.warning, accent: true)
            Text(verbatim: weather.line)
                .font(.widget(12, .semibold))
                .ink(SW.primary)
                .lineLimit(1)
        }
        .accessibilityElement(children: .combine)
    }

    private func bars(height: CGFloat) -> some View {
        WidgetDayBars(distances: snapshot.dayDistances, overspeed: snapshot.dayOverspeed,
                      today: today, height: height)
    }

    // MARK: - Состояния без данных

    /// Каждое состояние — что случилось и что делать (каркас D4), одной фразой.
    private func stateCard(symbol: String, tint: Color, title: LocalizedStringKey,
                           detail: String?) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            Image(systemName: symbol)
                .font(.widget(19, .bold))
                .ink(tint, accent: true)
            Spacer(minLength: 0)
            Text(title)
                .font(.widget(19, .bold))
                .ink(SW.primary)
                .lineLimit(2)
            if let detail { caption(detail, lines: 3) }
            if let weather { weatherRow(weather) }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }

    /// Без App Group данных нет, и открытие RadarMap этого не чинит: честный
    /// совет — обновить приложение (сборка с правильной подписью).
    private var noAccess: some View {
        stateCard(symbol: "exclamationmark.lock.fill", tint: SW.warning, title: "Нет данных для виджета",
                  detail: String(localized: "Обновите приложение"))
    }

    private var firstTrip: some View {
        stateCard(symbol: "car.fill", tint: SW.secondary, title: "Первая поездка",
                  detail: String(localized: "Начните поездку — здесь появятся километры недели"))
    }

    /// Понедельник у водителя с историей: прошлая неделя вместо нулей.
    private var newWeek: some View {
        stateCard(symbol: "calendar", tint: SW.secondary, title: "Новая неделя", detail: previousLine)
    }

    // MARK: - Размеры

    /// Малый: «Неделя» → километры → строка героя → вердикт (или погода).
    private var small: some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            header(dates: false)
            Spacer(minLength: 0)
            hero(size: 30)
            caption(facts, lines: 2)
            // Явление дня важнее вердикта недели: на малом — вместо него.
            if let weather { weatherRow(weather) } else { verdictRow }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }

    /// Средний: шапка с датами, герой с вердиктом, столбики дней.
    private var medium: some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            header(dates: true)
            HStack(alignment: .firstTextBaseline, spacing: Theme.Space.inset) {
                hero(size: 38)
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    caption(facts, lines: 2)
                    if let weather { weatherRow(weather) } else { verdictRow }
                }
                Spacer(minLength: 0)
            }
            if showsBars {
                Spacer(minLength: 0)
                bars(height: 26)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    /// Большой — четыре блока, не больше: шапка, герой, вердикт и погода,
    /// столбики. Месяц, «всего», «работа и дом» и место риска — в «Итогах».
    private var large: some View {
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            header(dates: true)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                hero(size: 38)
                caption(facts, lines: 2)
            }
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                verdictRow
                if let weather { weatherRow(weather) }
            }
            if showsBars {
                Spacer(minLength: 0)
                bars(height: 56)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    // MARK: - Локскрин: старт поездки

    private var lockCircular: some View {
        ZStack {
            AccessoryWidgetBackground()
            VStack(spacing: Theme.Space.tight) {
                Image(systemName: "car.fill")
                    .font(.widget(19, .bold))
                Text("Старт")
                    .font(.widget(12, .semibold))
                    .minimumScaleFactor(0.8)
            }
        }
        .widgetURL(TripLink.ownStartURL)
    }

    private var lockRectangular: some View {
        HStack(spacing: Theme.Space.gap) {
            Image(systemName: "car.fill")
                .font(.widget(15, .bold))
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text("RadarMap")
                    .font(.widget(15, .bold))
                Text("Начать поездку")
                    .font(.widget(12))
                    .opacity(0.75)
            }
            Spacer(minLength: 0)
        }
        .widgetURL(TripLink.ownStartURL)
    }

    // MARK: - Форматирование

    private func kmParts(_ meters: Double) -> (value: String, unit: String) {
        if meters < 1000 { return ("\(Int(meters))", String(localized: "м")) }
        let value = meters / 1000
        let text = value < 100 ? NumberFormat.decimal(value)
            : value.formatted(.number.precision(.fractionLength(0)).locale(NumberFormat.locale))
        return (text, String(localized: "км"))
    }

    /// Километры. До сотни — с десятой, дальше без неё и с разделителем разрядов.
    private func km(_ meters: Double) -> String {
        let parts = kmParts(meters)
        return meters < 1000 ? String(format: String(localized: "%lld м"), Int(meters))
                             : String(format: String(localized: "%@ км"), parts.value)
    }

    private func duration(_ seconds: TimeInterval) -> String {
        let hours = Int(seconds) / 3600
        let minutes = (Int(seconds) % 3600) / 60
        return hours > 0
            ? String(format: String(localized: "%lld ч %lld мин"), hours, minutes)
            : String(format: String(localized: "%lld мин"), minutes)
    }
}
