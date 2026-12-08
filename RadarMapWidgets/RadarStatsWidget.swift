//
//  RadarStatsWidget.swift
//  RadarMapWidgets
//
//  Домашний виджет: километры недели героем, столбики дней и сравнение со
//  СВОЕЙ обычной неделей, а не с чужой целью (каркас D1–D4b). Снимок пишет
//  приложение при уходе в фон и в конце каждой поездки; собственных
//  обновлений (и расхода батареи) у виджета нет.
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
/// графитовая ночью — как панели самого приложения. Кольца тоже: ночью цвета
/// Theme.Stats, днём те же оттенки потемнее (на белом ночные не читаются).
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

    enum Ring {
        static let calm = gradient(WidgetPalette.ringCalm)
        static let watch = gradient(WidgetPalette.ringWatch)
        static let risk = gradient(WidgetPalette.ringRisk)
        static let road = gradient(WidgetPalette.ringRoad)
        static let commute = color(WidgetPalette.statsCommute)
        static let other = color(WidgetPalette.statsOther)

        private static func gradient(_ value: WidgetPalette.Gradient) -> [Color] {
            zip(value.light, value.dark).map { color(WidgetPalette.Pair(light: $0, dark: $1)) }
        }

        /// Кольцо аккуратности по ступени балла; нет балла — спокойное.
        static func tier(_ score: Int?) -> [Color] {
            guard let score else { return calm }
            switch WidgetPalette.scoreTier(score) {
            case 2:  return calm
            case 1:  return watch
            default: return risk
            }
        }
    }

    /// Сумы без копеек и по-короткому: на виджете места нет.
    static func moneyText(_ amount: Double) -> String {
        if amount >= 1_000_000 {
            return "≈ " + String(format: String(localized: "%@ млн сум"),
                                 NumberFormat.decimal(amount / 1_000_000))
        }
        return String(format: String(localized: "≈ %lld тыс сум"), Int(amount / 1000))
    }

    /// Цвет балла — ступени DrivingScore.tier через WidgetPalette.scoreTier.
    static func score(_ rating: Int) -> Color {
        switch WidgetPalette.scoreTier(rating) {
        case 2:  return success
        case 1:  return warning
        default: return camera
        }
    }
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
              weekDistance: 128_400, weekTrips: 9, weekRating: 67, weekFineRisk: 2_200_000,
              dayDistances: [14_000, 22_000, 31_000, 9_000, 27_000, 0, 25_400],
              dayOverspeed: [false, false, true, false, true, false, false],
              dayScores: [84, 92, 48, 76, 66, -1, 71],
              dayRoad: [0.7, 1, 1, 0.45, 1, 0, 1],
              dayPerfect: [false, true, false, false, false, false, false],
              topRiskPlace: "Юнусабад, Амира Темура", topRiskPasses: 4,
              usualWeekDistance: 115_000, monthDistance: 486_000,
              lifetimeDistance: 12_400_000, weekMovingDuration: 4.5 * 3600,
              weekCommuteDistance: 82_000,
              updatedAt: .now, weekOverPasses: 3)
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
        .description("Неделя за рулём: километры, балл и дни. На экране блокировки — старт поездки")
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
    private var rating: Int? { snapshot.weekRating >= 0 ? snapshot.weekRating : nil }
    /// Явление погоды дня (3.7), пока оно не кончилось.
    private var weather: SharedDefaults.Snapshot.Weather? { WidgetWeek.weather(snapshot, now: entry.date) }
    private var today: Int? { WidgetWeek.todayIndex(snapshot.weekStart, now: entry.date) }
    /// Столбики — с двух ездовых дней: форма недели уже есть.
    private var showsBars: Bool { WidgetWeek.showsBars(snapshot.dayDistances) }

    /// Полоса к обычной неделе — только когда норма есть (`.full`).
    private var usualProgress: Double? {
        state == .full
            ? WidgetWeek.usualWeekProgress(distance: snapshot.weekDistance, usual: snapshot.usualWeekDistance)
            : nil
    }

    /// Даты недели снимка: «19–25 окт.», через месяц — «28 сент. – 4 окт.».
    private var weekDates: String? {
        guard let start = snapshot.weekStart else { return nil }
        let end = start.addingTimeInterval(6 * 86400)
        return (start..<end).formatted(.interval.day().month(.abbreviated)
                                        .locale(NumberFormat.locale))
    }

    /// Подпись под километрами. Снимок чужой недели называет свои даты, полная
    /// неделя говорит о норме (перевыполнение — словами), скудная — о
    /// последней поездке: сравнивать ей не с чем (каркас D4b).
    private func subtitle(compact: Bool) -> String? {
        if !isCurrentWeek { return weekDates }
        if state == .full { return usualText }
        return lastTripText(compact: compact)
    }

    private var usualText: String? {
        switch WidgetWeek.usualLine(distance: snapshot.weekDistance, usual: snapshot.usualWeekDistance) {
        case .none: return nil
        case .asUsual: return String(localized: "как обычно")
        case .ofUsual(let usual): return String(format: String(localized: "из обычных %@"), km(usual))
        case .above(let percent): return String(format: String(localized: "на %lld%% больше обычного"), percent)
        }
    }

    /// Абсолютный день, а не «2 часа назад»: виджет перерисовывается раз в
    /// сутки, и относительная подпись замирала между перезагрузками.
    private func lastTripText(compact: Bool) -> String? {
        guard snapshot.lastTripDistance > 0, let at = snapshot.lastTripAt else { return nil }
        let when: String
        switch WidgetWeek.daysAgo(at, now: entry.date) {
        case 0:  when = String(localized: "сегодня")
        case 1:  when = String(localized: "вчера")
        default: when = at.formatted(.dateTime.day().month(.abbreviated).locale(NumberFormat.locale))
        }
        return compact
            ? String(format: String(localized: "последняя — %@"), when)
            : String(format: String(localized: "последняя — %@, %@"), when, km(snapshot.lastTripDistance))
    }

    private var previousLine: String? {
        guard snapshot.previousWeekDistance >= 1000 else { return nil }
        if snapshot.previousWeekRating >= 0 {
            return String(format: String(localized: "Прошлая: %1$@ · балл %2$lld"),
                          km(snapshot.previousWeekDistance), snapshot.previousWeekRating)
        }
        return String(format: String(localized: "Прошлая: %@"), km(snapshot.previousWeekDistance))
    }

    /// «Неделя» или «Неделя · 19–25 окт.» — виджет называет, о чём он.
    private func header(dates: Bool) -> some View {
        HStack(spacing: 6) {
            Text(dates && weekDates != nil
                 ? String(format: String(localized: "Неделя · %@"), weekDates ?? "")
                 : String(localized: "Неделя"))
                .font(.widget(12, .semibold))
                .ink(SW.secondary, mono: 0.72)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
            Spacer(minLength: 4)
            if dates, let rating { scoreText(rating) }
        }
    }

    private func hero(size: CGFloat) -> some View {
        let parts = kmParts(snapshot.weekDistance)
        return HStack(alignment: .firstTextBaseline, spacing: 3) {
            Text(verbatim: parts.value)
                .font(.widgetNumeral(size))
            Text(verbatim: parts.unit)
                .font(.widgetNumeral(size * 0.5, .bold))
        }
        .ink(SW.primary)
        .lineLimit(1)
        .minimumScaleFactor(0.7)
    }

    private func caption(_ text: String?, lines: Int = 1) -> some View {
        Text(text ?? "")
            .font(.widget(12))
            .ink(SW.secondary, mono: 0.72)
            .lineLimit(lines)
            .minimumScaleFactor(0.8)
    }

    /// Значок явления тоном чипа приложения и строка «Гололёд до 10:00».
    private func weatherRow(_ weather: SharedDefaults.Snapshot.Weather) -> some View {
        HStack(spacing: 4) {
            Image(systemName: weather.symbol)
                .font(.widget(12, .bold))
                .ink(weather.cold ? SW.weatherCold : SW.warning, accent: true)
            Text(verbatim: weather.line)
                .font(.widget(12, .semibold))
                .ink(SW.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .accessibilityElement(children: .combine)
    }

    /// «балл 67» цветом ступени — второй после километров, без подложки.
    private func scoreText(_ rating: Int) -> some View {
        Text(String(format: String(localized: "балл %@"), "\(rating)"))
            .font(.widget(12, .heavy))
            .ink(SW.score(rating), accent: true)
            .lineLimit(1)
            .fixedSize()
    }

    /// Средний: возможные штрафы — оценка, а не факт, и говорится как оценка.
    @ViewBuilder
    private var moneyLine: some View {
        let risk = snapshot.weekFineRisk
        if risk > 0 {
            Text(String(format: String(localized: "могут прийти %@"), SW.moneyText(risk)))
                .font(.widget(12, .semibold))
                .ink(SW.camera, accent: true)
                .lineLimit(2)
                .minimumScaleFactor(0.8)
        }
    }

    /// Большой: вместо суммы штрафов — сколько раз превысили у камер
    /// (решение владельца 08.12: денег на домашнем экране большого нет).
    private var overLine: some View {
        let count = snapshot.weekOverPasses
        return Text(count > 0
                    ? String(format: String(localized: "превышений у камер: %lld"), count)
                    : String(localized: "без превышений у камер"))
            .font(.widget(12, .semibold))
            .ink(count > 0 ? SW.camera : SW.secondary, mono: count > 0 ? 1 : 0.72, accent: count > 0)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
    }

    private func bars(height: CGFloat) -> some View {
        WidgetDayBars(distances: snapshot.dayDistances, overspeed: snapshot.dayOverspeed,
                      today: today, height: height)
    }

    // MARK: - Состояния без данных

    /// Каждое состояние — что случилось и что делать (каркас D4).
    private func stateCard(symbol: String, tint: Color, title: LocalizedStringKey,
                           detail: String?) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Image(systemName: symbol)
                .font(.widget(19, .bold))
                .ink(tint, accent: true)
            Spacer(minLength: 0)
            Text(title)
                .font(.widget(19, .heavy))
                .ink(SW.primary)
                .lineLimit(2)
                .minimumScaleFactor(0.8)
            if let detail { caption(detail, lines: 3) }
            if let weather { weatherRow(weather) }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }

    /// Без App Group данных нет, и открытие RadarMap этого не чинит: честный
    /// совет — обновить приложение (сборка с правильной подписью).
    private var noAccess: some View {
        VStack(alignment: .leading, spacing: 6) {
            Image(systemName: "exclamationmark.lock.fill")
                .font(.widget(19, .bold))
                .ink(SW.warning, accent: true)
            Spacer(minLength: 0)
            Text("Нет данных для виджета")
                .font(.widget(19, .heavy))
                .ink(SW.primary)
                .lineLimit(2)
                .minimumScaleFactor(0.8)
            caption(String(localized: "Обновите приложение"), lines: 2)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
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

    /// Малый (D1): «Неделя» → километры героем → подпись → полоса к норме и балл.
    private var small: some View {
        VStack(alignment: .leading, spacing: 2) {
            header(dates: false)
            Spacer(minLength: 2)
            hero(size: 30)
            // Явление дня важнее подписи под километрами: на малом — вместо неё.
            if let weather {
                weatherRow(weather)
            } else {
                caption(subtitle(compact: true), lines: 2)
            }
            Spacer(minLength: 4)
            HStack(spacing: 8) {
                if let usualProgress {
                    WidgetUsualBar(progress: usualProgress)
                } else {
                    Spacer(minLength: 0)
                }
                if let rating { scoreText(rating) }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }

    /// Средний (D2): шапка с датами и баллом, километры, столбики дней.
    private var medium: some View {
        VStack(alignment: .leading, spacing: 6) {
            header(dates: true)
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                hero(size: 30)
                VStack(alignment: .leading, spacing: 1) {
                    caption(subtitle(compact: !showsBars), lines: 2)
                    if let weather { weatherRow(weather) } else { moneyLine }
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

    /// Большой (D3). Система даёт 322 pt на экранах 390 и 292 на SE, поэтому
    /// необязательное уходит первым: сначала плитки, потом «работа и дом».
    private var large: some View {
        ViewThatFits(in: .vertical) {
            largeBody(tiles: true, split: true)
            largeBody(tiles: false, split: true)
            largeBody(tiles: false, split: false)
            largeBody(tiles: false, split: false, risk: false)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    private func largeBody(tiles showsTiles: Bool, split showsSplit: Bool, risk showsRisk: Bool = true) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            header(dates: true)
            VStack(alignment: .leading, spacing: 2) {
                hero(size: 38)
                caption(subtitle(compact: false), lines: 2)
                if state == .full || snapshot.weekOverPasses > 0 { overLine }
                if let weather { weatherRow(weather).padding(.top, 2) }
            }
            if showsBars { bars(height: 40) }
            if showsSplit, let split = WidgetWeek.split(snapshot) { splitRow(split) }
            if showsTiles { tiles }
            if showsRisk, let place = snapshot.topRiskPlace, snapshot.topRiskPasses > 0 {
                riskRow(place: place, passes: snapshot.topRiskPasses)
            }
        }
    }

    /// Дорога дом–работа и всё остальное: цвета те же, что столбики «Итогов».
    private func splitRow(_ split: WidgetWeek.Split) -> some View {
        VStack(spacing: 5) {
            GeometryReader { geometry in
                HStack(spacing: 2) {
                    RoundedRectangle(cornerRadius: SW.cornerBar, style: .continuous)
                        .ink(SW.Ring.commute, accent: true)
                        .frame(width: max(4, (geometry.size.width - 2) * split.commuteShare))
                    RoundedRectangle(cornerRadius: SW.cornerBar, style: .continuous)
                        .ink(SW.Ring.other, mono: 0.5)
                }
            }
            .frame(height: 7)
            HStack {
                splitLabel(SW.Ring.commute, accent: true,
                           String(format: String(localized: "Работа и дом %@"), kmWhole(split.commute)))
                Spacer(minLength: 4)
                splitLabel(SW.Ring.other, accent: false,
                           String(format: String(localized: "Другое %@"), kmWhole(split.other)))
            }
        }
    }

    private func splitLabel(_ color: Color, accent: Bool, _ text: String) -> some View {
        HStack(spacing: 4) {
            Circle().ink(color, mono: accent ? 1 : 0.5, accent: accent).frame(width: 7, height: 7)
            Text(verbatim: text)
                .font(.widget(12))
                .ink(SW.secondary, mono: 0.72)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
    }

    /// Месяц · всего · за рулём. Разделитель — только МЕЖДУ плитками: до 08.12
    /// после «за месяц» он стоял безусловно, и без «за рулём» висела черта.
    private var tiles: some View {
        var items: [(String, String)] = [(km(snapshot.monthDistance), String(localized: "за месяц"))]
        // «Всего» — только когда это не тот же месяц другими словами.
        if WidgetWeek.showsLifetime(month: snapshot.monthDistance, lifetime: snapshot.lifetimeDistance) {
            items.append((km(snapshot.lifetimeDistance), String(localized: "всего")))
        }
        // Ноль минут — не факт, а его отсутствие.
        if snapshot.weekMovingDuration >= 60 {
            items.append((duration(snapshot.weekMovingDuration), String(localized: "за рулём")))
        }
        return HStack(spacing: 0) {
            ForEach(Array(items.enumerated()), id: \.offset) { index, item in
                if index > 0 { tileDivider }
                tile(item.0, item.1)
            }
        }
        .padding(.vertical, 8)
        .wash(SW.ink.opacity(0.05), in: RoundedRectangle(cornerRadius: SW.cornerTile, style: .continuous), mono: 0.1)
    }

    private func tile(_ value: String, _ label: String) -> some View {
        VStack(spacing: 1) {
            Text(value)
                .font(.widgetNumeral(15))
                .ink(SW.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
            Text(label)
                .font(.widget(12))
                .ink(SW.secondary, mono: 0.72)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .frame(maxWidth: .infinity)
    }

    private var tileDivider: some View {
        Rectangle().ink(SW.ink.opacity(0.10), mono: 0.2).frame(width: 1, height: 24)
    }

    /// Где теряете баллы — то же место, что в «Итогах», одной строкой.
    private func riskRow(place: String, passes: Int) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "mappin.and.ellipse")
                .font(.widget(15, .bold))
                .ink(SW.camera, accent: true)
            VStack(alignment: .leading, spacing: 0) {
                Text("Где теряете баллы")
                    .font(.widget(12))
                    .ink(SW.secondary, mono: 0.72)
                Text(verbatim: "\(place) · \(String(localized: "\(passes) проезд"))")
                    .font(.widget(12, .semibold))
                    .ink(SW.primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                    .privacySensitive()
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 10).padding(.vertical, 7)
        .wash(SW.camera.opacity(0.08), in: RoundedRectangle(cornerRadius: SW.cornerTile, style: .continuous), mono: 0.1)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text(String(format: String(localized: "Где теряете баллы: %@, проездов с превышением: %lld"),
                                        place, passes)))
    }

    // MARK: - Локскрин: старт поездки

    private var lockCircular: some View {
        ZStack {
            AccessoryWidgetBackground()
            VStack(spacing: 1) {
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
        HStack(spacing: 8) {
            Image(systemName: "car.fill")
                .font(.widget(15, .bold))
            VStack(alignment: .leading, spacing: 1) {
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

    private func kmWhole(_ meters: Double) -> String {
        String(format: String(localized: "%@ км"),
               (meters / 1000).formatted(.number.precision(.fractionLength(0)).locale(NumberFormat.locale)))
    }

    private func duration(_ seconds: TimeInterval) -> String {
        let hours = Int(seconds) / 3600
        let minutes = (Int(seconds) % 3600) / 60
        return hours > 0
            ? String(format: String(localized: "%lld ч %lld мин"), hours, minutes)
            : String(format: String(localized: "%lld мин"), minutes)
    }
}
