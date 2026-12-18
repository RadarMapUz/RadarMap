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
//  3. Большой виджет действует: «Начать поездку» и дорога домой и на работу,
//     в поездке — «Радар!» и «Завершить». Средний и малый — взгляд, без кнопок.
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
    /// Главное действие — кобальт днём, светло-синий ночью, как в приложении.
    static let action = color(WidgetPalette.action)
    static let onAction = color(WidgetPalette.onAction)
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
    /// Идёт ли поездка — кнопки большого виджета: «Радар!» и «Завершить»
    /// вместо «Начать поездку». Зеркало пишет приложение (ControlBridge).
    var tripActive = false
    /// Заданы ли дом и работа — только флагами, без координат.
    var prefs = WidgetPrefs()
}

struct RadarStatsProvider: TimelineProvider {
    func placeholder(in context: Context) -> RadarStatsEntry {
        RadarStatsEntry(date: .now, snapshot: .demo, prefs: .demo)
    }

    func getSnapshot(in context: Context, completion: @escaping (RadarStatsEntry) -> Void) {
        // Витрина галереи — живая неделя, а не нули: там виджет выбирают.
        completion(context.isPreview
                   ? RadarStatsEntry(date: .now, snapshot: .demo, prefs: .demo)
                   : Self.entry())
    }

    private static func entry() -> RadarStatsEntry {
        RadarStatsEntry(date: .now, snapshot: SharedDefaults.read(),
                        tripActive: ControlBridge.tripActive, prefs: WidgetPrefs.read() ?? WidgetPrefs())
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<RadarStatsEntry>) -> Void) {
        let entry = Self.entry()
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
              weekDistance: 128_400, weekTrips: 9,
              dayDistances: [14_000, 22_000, 31_000, 9_000, 27_000, 0, 25_400],
              dayOverspeed: [false, false, true, false, true, false, false],
              usualWeekDistance: 115_000, weekMovingDuration: 4.5 * 3600,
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
        .description("Неделя за рулём: километры, превышения у камер и дни. В большом — старт поездки и дорога домой")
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
            Group {
                switch state {
                case .noAccess: noAccess
                case .empty:    firstTrip
                case .newWeek:  newWeek
                case .few, .full:
                    switch family {
                    case .systemMedium: medium
                    case .systemLarge: large
                    default: small
                    }
                }
            }
            .widgetURL(state == .noAccess ? nil : URL(string: "radarmap://stats"))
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

    /// Километры героем, единица — 15 semibold тише (как в «Итогах»). Число
    /// перетекает цифрами при смене записи таймлайна.
    private func hero(size: CGFloat) -> some View {
        let parts = kmParts(snapshot.weekDistance)
        return HStack(alignment: .firstTextBaseline, spacing: Theme.Space.tight) {
            Text(verbatim: parts.value)
                .font(.widgetNumeral(size, .bold))
                .ink(SW.primary, accent: true)
                .contentTransition(.numericText(value: snapshot.weekDistance))
            Text(verbatim: parts.unit)
                .font(.widget(15, .semibold))
                .ink(SW.secondary, mono: 0.72)
        }
        .lineLimit(1)
        .minimumScaleFactor(0.7)
    }

    private func caption(_ text: String?, lines: Int = 1) -> some View {
        Text(text ?? "")
            .font(.widget(12))
            .ink(SW.secondary, mono: 0.72)
            .lineLimit(lines)
            .minimumScaleFactor(0.85)
    }

    /// «8 ч 30 мин · 12 поездок» — строка героя без «за рулём», для узкой колонки.
    private var shortFacts: String? {
        if !isCurrentWeek { return weekDates }
        var parts: [String] = []
        if snapshot.weekMovingDuration >= 60 { parts.append(duration(snapshot.weekMovingDuration)) }
        if snapshot.weekTrips > 0 { parts.append(String(localized: "\(snapshot.weekTrips) поездок")) }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private func verdictTint(_ verdict: CameraVerdict) -> Color { verdict.isClean ? SW.success : SW.camera }

    /// «✓ Без превышений у камер» / «▲ Штрафуемых превышений: 2» — слово
    /// первое, цвет и глиф — второй носитель. `short` — для узкой колонки.
    @ViewBuilder private func verdictRow(short: Bool = false) -> some View {
        if let verdict {
            WidgetStatus(symbol: verdict.symbol, tint: verdictTint(verdict),
                         text: short ? verdict.shortTitle : verdict.title)
        }
    }

    /// Значок явления тоном чипа приложения и строка «Гололёд до 10:00».
    /// Строку пишет приложение; переносится, а не режется: «Снегопад с 2:00
    /// до 6:…» прятала ровно то, ради чего строка есть, — время.
    private func weatherRow(_ weather: SharedDefaults.Snapshot.Weather, lines: Int = 2) -> some View {
        WidgetStatus(symbol: weather.symbol, tint: weather.cold ? SW.weatherCold : SW.warning,
                     text: weather.line, lines: lines)
    }

    private func bars(labels: Bool = true, values: Bool = false, width: CGFloat = 16) -> some View {
        WidgetDayBars(distances: snapshot.dayDistances, overspeed: snapshot.dayOverspeed,
                      today: today, labels: labels, values: values, barWidth: width)
    }

    // MARK: - Действия

    /// Ряд кнопок большого виджета. Старт — ссылкой с ключом: GPS поездки
    /// запускается только в приложении. «Радар!» — намерением прямо с экрана
    /// (выполняет приложение, вне поездки отвечает отказом голосом).
    @ViewBuilder private var actions: some View {
        HStack(spacing: Theme.Space.gap) {
            if entry.tripActive {
                Button(intent: ControlRadarIntent()) {
                    WidgetAction(title: String(localized: "Радар!"), symbol: "exclamationmark.triangle.fill",
                                 primary: true)
                }
                .buttonStyle(.plain)
                .invalidatableContent()
                Link(destination: TripLink.ownEndURL) {
                    WidgetAction(title: String(localized: "Завершить"), symbol: "stop.fill")
                }
            } else {
                Link(destination: TripLink.ownStartURL) {
                    WidgetAction(title: String(localized: "Начать поездку"), symbol: "car.fill", primary: true)
                }
                if entry.prefs.hasHome {
                    Link(destination: TripLink.ownGoURL(.home)) {
                        WidgetAction(title: nil, symbol: "house.fill", label: String(localized: "Домой"))
                    }
                }
                if entry.prefs.hasWork {
                    Link(destination: TripLink.ownGoURL(.work)) {
                        WidgetAction(title: nil, symbol: "briefcase.fill", label: String(localized: "На работу"))
                    }
                }
            }
        }
    }

    // MARK: - Состояния без данных

    /// Каждое состояние — что случилось и что делать (каркас D4), одной фразой.
    /// Средний и большой не растягивают малую карточку: справа или снизу —
    /// дело, которое можно сделать прямо отсюда.
    private func stateCard(symbol: String, tint: Color, title: LocalizedStringKey,
                           detail: String?, actionable: Bool = true) -> some View {
        let small = family == .systemSmall
        let words = VStack(alignment: .leading, spacing: Theme.Space.tight) {
            Text(title)
                .font(.widget(small ? 19 : 24, .bold))
                .ink(SW.primary)
                .lineLimit(2)
                .minimumScaleFactor(0.8)
                .fixedSize(horizontal: false, vertical: true)
            if let detail { caption(detail, lines: 3) }
            if let weather { weatherRow(weather) }
        }
        let badge = Image(systemName: symbol)
            .font(.widget(19, .bold))
            .ink(tint, accent: true)
            .frame(width: 44, height: 44)
            .wash(SW.quiet, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        return Group {
            switch family {
            case .systemLarge:
                // Большой: знак и слова вместе посередине, а не по углам.
                VStack(alignment: .leading, spacing: Theme.Space.edge) {
                    Spacer(minLength: 0)
                    badge
                    words
                    Spacer(minLength: 0)
                    if actionable { actions }
                }
            case .systemMedium:
                VStack(alignment: .leading, spacing: Theme.Space.gap) {
                    HStack(alignment: .top, spacing: Theme.Space.inset) {
                        badge
                        words
                    }
                    Spacer(minLength: 0)
                    if actionable { actions }
                }
            default:
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    badge
                    Spacer(minLength: 0)
                    words
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }

    /// Без App Group данных нет, и открытие RadarMap этого не чинит: честный
    /// совет — обновить приложение (сборка с правильной подписью).
    private var noAccess: some View {
        stateCard(symbol: "exclamationmark.lock.fill", tint: SW.warning, title: "Нет данных для виджета",
                  detail: String(localized: "Обновите приложение"), actionable: false)
    }

    private var firstTrip: some View {
        stateCard(symbol: "car.fill", tint: SW.accent, title: "Первая поездка",
                  detail: String(localized: "Начните поездку — здесь появятся километры недели"))
    }

    /// Понедельник у водителя с историей: прошлая неделя вместо нулей.
    private var newWeek: some View {
        stateCard(symbol: "calendar", tint: SW.accent, title: "Новая неделя", detail: previousLine)
    }

    // MARK: - Размеры

    /// Малый: «Неделя» → километры → форма недели → строка героя → вердикт.
    /// Явление погоды в малом вместо формы недели: оно про сегодня.
    private var small: some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            header(dates: false)
            Spacer(minLength: 0)
            hero(size: 38)
            if let weather {
                weatherRow(weather)
            } else {
                if showsBars {
                    bars(labels: false, width: 10)
                        .frame(height: 22)
                        .padding(.bottom, Theme.Space.tight)
                }
                caption(shortFacts)
            }
            verdictRow(short: true)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }

    /// Средний: слева неделя (даты, километры, факты, вердикт), справа её
    /// форма по дням; погода — строкой во всю ширину снизу, целиком.
    private var medium: some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            HStack(alignment: .top, spacing: Theme.Space.edge) {
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    header(dates: true)
                    Spacer(minLength: 0)
                    hero(size: 38)
                    caption(shortFacts)
                    verdictRow(short: true)
                }
                .frame(maxWidth: showsBars ? 150 : .infinity, maxHeight: .infinity, alignment: .leading)
                if showsBars {
                    bars(width: 14)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            if let weather { weatherRow(weather, lines: 1) }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    /// Большой — четыре блока: герой, итог у камер и погода, неделя по дням
    /// с километрами, кнопки. Месяц, «всего» и место риска — в «Итогах».
    private var large: some View {
        VStack(alignment: .leading, spacing: Theme.Space.edge) {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                header(dates: true)
                hero(size: 38)
                caption(facts)
            }
            if verdict != nil || weather != nil {
                VStack(alignment: .leading, spacing: Theme.Space.gap) {
                    verdictRow()
                    if let weather { weatherRow(weather) }
                }
                .padding(Theme.Space.inset)
                .frame(maxWidth: .infinity, alignment: .leading)
                .wash(SW.quiet, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous), mono: 0.1)
            }
            bars(values: true, width: 22)
                .frame(maxHeight: .infinity)
            actions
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
