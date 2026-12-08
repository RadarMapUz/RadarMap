//
//  TripStatsSheet+Blocks.swift
//  RadarMap
//
//  Главный лист «Итогов» (каркас 08.12, окна 1, 5, 1в, 20):
//    1. герой — пробег, время за рулём, пробки, график и «Карта проездов»;
//    2. «Как ездили» — рейтинг словом по шкале, совет у камеры, цель недели;
//    3. «Деньги» — могут прийти, к оплате, вопрос о старых штрафах;
//    4. «Дорога» — на работу и домой, скорость вне камер, смены;
//    5. три поездки окна и «Все N поездок».
//  Выбран день — «Как ездили в этот день» (только деньги: у дня нет рейтинга)
//  и «Поездки дня». Одно число — одно место; пустое не показывается.
//

import SwiftUI
import CoreLocation

extension TripStatsSheet {

    // MARK: - 1. Герой

    func periodHero(_ itogi: ItogiScreen) -> some View {
        let summary = itogi.summary
        return ItogiPeriodHero(period: period,
                               distanceMeters: summary.distance,
                               movingDuration: summary.movingDuration,
                               trips: summary.trips,
                               comparison: comparisonText(summary),
                               jamSeconds: summary.jamSeconds,
                               onJams: { path.append(.road(.jams)) },
                               bars: itogi.bars,
                               unit: itogi.barUnit,
                               selectedDay: $selectedDay,
                               firstDay: lifetimeFacts?.firstDay,
                               dayFacts: { Self.dayFacts($0, days: env.trip.days) }) {
            mapRow(itogi)
        }
    }

    /// Неделя — против обычной недели водителя; месяц — против прошлого.
    func comparisonText(_ summary: PeriodSummary) -> String? {
        if period == .week {
            let strip = ItogiWeekStrip.build(days: env.trip.days, including: anchor)
            let start = period.interval(containing: anchor).start
            guard let week = strip.weeks.first(where: { $0.start == start }) else { return nil }
            return ItogiHeroWords.weekComparison(ItogiWeekStrip.comparison(week, usualMeters: strip.usualMeters))
        }
        return summary.distanceChange.map { ItogiHeroWords.distanceChange($0, period: period) }
    }

    /// Факты дня — по дневным итогам: они вечные, а записи старше месяца
    /// вычищены, и старый день из календаря показывал бы 0 км.
    static func dayFacts(_ day: Date, days: [TripDay]) -> (meters: Double, moving: TimeInterval, trips: Int) {
        let summary = daySummary(day, days: days)
        return (summary.distance, summary.movingDuration, summary.trips)
    }

    static func daySummary(_ day: Date, days: [TripDay]) -> PeriodSummary {
        TripDayBook.summary(days, in: StatsPeriod.day.interval(containing: day))
    }

    static func dayRecords(_ day: Date, trips: [TripRecord]) -> [TripRecord] {
        let calendar = Calendar.current
        return trips.filter { calendar.isDate($0.startedAt, inSameDayAs: day) }
    }

    /// «Карта проездов · 38 проездов камер ›» с миниатюрой: снимок, не живая
    /// карта (правило: нет живой карты в прокрутке).
    @ViewBuilder
    func mapRow(_ itogi: ItogiScreen) -> some View {
        if !mapData.isEmpty {
            let dayKey = selectedDay.map { Int($0.timeIntervalSince1970) } ?? 0
            let passes = selectedDay.map { Self.daySummary($0, days: env.trip.days).cameras }
                ?? itogi.summary.cameras
            let shape = RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous)
            Divider().overlay(Theme.stroke).padding(.top, 14)
            Button {
                openMap(focus: nil)
            } label: {
                HStack(spacing: RowMetrics.gap) {
                    MapPictureView(key: "hero|\(mapStamp)|\(dayKey)",
                                   picture: heroMapPicture(itogi), height: 56)
                        .frame(width: 56)
                        .clipShape(shape)
                        .overlay(shape.strokeBorder(Theme.stroke, lineWidth: 1))
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Карта проездов")
                            .font(.rounded(15, .semibold))
                            .foregroundStyle(Theme.textPrimary)
                        Text(passes > 0
                             ? "\(passes)\u{00A0}" + Formatting.passesLabel(passes)
                             : String(localized: "Камер по пути не было"))
                            .font(.rounded(12))
                            .foregroundStyle(Theme.textTertiary)
                    }
                    Spacer(minLength: 8)
                    Image(systemName: "chevron.right")
                        .font(.rounded(12, .semibold))
                        .foregroundStyle(Theme.textTertiary)
                        .accessibilityHidden(true)
                }
                .padding(.top, 12)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle(.row))
            .accessibilityElement(children: .combine)
            .accessibilityHint(Text("Открыть карту на весь экран"))
        }
    }

    /// Без выбора — слой частоты всего периода; выбран день — его маршруты
    /// ярко, остальные призраками, камеры — только этого дня.
    func heroMapPicture(_ itogi: ItogiScreen) -> MapPicture {
        guard let day = selectedDay else { return mapPicture }
        let records = Self.dayRecords(day, trips: itogi.trips).filter { !$0.trackPoints.isEmpty }
        guard !records.isEmpty else { return mapPicture }
        var picture = MapPicture()
        for track in mapData.tracks {
            picture.lines.append(.init(coordinates: track.map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) },
                                       color: Theme.route.opacity(0.18), width: 2))
        }
        for record in records {
            picture.lines.append(.init(coordinates: record.trackPoints.map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) },
                                       color: Theme.route, width: 4, casing: Theme.routeCasing, casingWidth: 7))
            picture.dots += markerDots(TripHistory.passMarkers(of: record))
        }
        return picture
    }

    // MARK: - Группы окна

    @ViewBuilder
    func periodGroups(_ itogi: ItogiScreen) -> some View {
        let how = howItems(itogi)
        if !how.isEmpty {
            group(String(localized: "Как ездили"), how).id("how")
        }
        let money = moneyItems(summary: itogi.summary, window: .period(period, anchor), itogi: itogi)
        if !money.isEmpty {
            group(String(localized: "Деньги"), money)
        }
        let road = roadItems(itogi)
        if !road.isEmpty {
            group(String(localized: "Дорога"), road)
        }
        tripsGroup(Array(itogi.trips.filter { !deletedTripIDs.contains($0.id) }),
                   title: Self.tripsTitle(period), showsAll: true)
            .id("trips")
    }

    /// Выбранный день: у дня нет рейтинга (ItogiRating) — только деньги и поездки.
    @ViewBuilder
    func dayGroups(_ itogi: ItogiScreen, day: Date) -> some View {
        if let dayScreen, !dayScreen.summary.isEmpty {
            let money = moneyItems(summary: dayScreen.summary, window: .period(.day, day), itogi: nil)
            if !money.isEmpty {
                group(String(localized: "Как ездили в этот день"), money)
            }
        }
        let records = Self.dayRecords(day, trips: itogi.trips).filter { !deletedTripIDs.contains($0.id) }
        if records.isEmpty {
            // Записи дня вычищены (хранятся месяц), дневные итоги остались.
            Text("Полные записи за этот день уже удалены — остались дневные итоги.")
                .font(.rounded(12))
                .foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 4)
        } else {
            tripsGroup(records, title: String(localized: "Поездки дня"), showsAll: false)
        }
    }

    func group(_ title: String, _ items: [ItogiRowItem]) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            ItogiGroupTitle(title: title)
            ItogiRowGroup(items: items)
        }
    }

    // MARK: - 2. Как ездили

    func howItems(_ itogi: ItogiScreen) -> [ItogiRowItem] {
        var items: [ItogiRowItem] = []
        if let rating = ratingItem(itogi) { items.append(rating) }
        if let warnings = itogi.warnings { items.append(warningsItem(warnings)) }
        if let action = itogi.action {
            // Совет у камеры: тап ставит камеру на карту.
            items.append(ItogiRowItem(
                id: "action", symbol: Icon.tip,
                title: actionTitle(action),
                caption: String(format: String(localized: "%1$lld из %2$lld %3$@ выше лимита"),
                                action.over, action.passes, ItogiWords.passesGenitive(action.passes)),
                action: { openMap(focus: mapData.markers.first { $0.location == action.location }) },
                accessibilityHint: String(localized: "Показать камеру на карте")))
        }
        if showsGoal, let goal = itogi.goal {
            items.append(goalItem(goal))
        }
        return items
    }

    /// Рейтинг строкой: слово по шкале ItogiRating, за что сняли, число справа.
    func ratingItem(_ itogi: ItogiScreen) -> ItogiRowItem? {
        let title = ItogiHeroWords.ratingTitle(period)
        switch itogi.availability {
        case .shown(let rating):
            return ItogiRowItem(
                id: "rating", symbol: Icon.contribution, tint: Theme.score(rating),
                title: title + " · " + ItogiRating.Level(rating: rating).title,
                caption: ratingLines(itogi, rating: rating).joined(separator: "\n"),
                value: "\(rating)", valueTint: Theme.score(rating),
                action: { showRatingInfo = true },
                accessibilityHint: String(localized: "За что сняли баллы"))
        case .tooFew:
            return ItogiRowItem(
                id: "rating", symbol: Icon.ratingPending, title: title,
                caption: String(format: String(localized: "появится после %1$lld поездок и %2$@"),
                                AppConfig.itogiRatingMinTrips,
                                Formatting.distance(AppConfig.itogiRatingMinMeters)),
                value: "—", valueTint: Theme.textTertiary)
        case .notForPeriod, .none:
            return nil
        }
    }

    /// «Сняли 15: камеры −6,9, резкая езда −8,1», «пока по 8 поездкам» у
    /// идущего окна и сдвиг к прошлому.
    func ratingLines(_ itogi: ItogiScreen, rating: Int) -> [String] {
        var lines: [String] = []
        let total = 100 - rating
        if total <= 0 {
            lines.append(String(localized: "Ничего не сняли — так держать"))
        } else if let taken = itogi.taken {
            var parts: [String] = []
            if taken.cameras > 0 {
                parts.append(String(format: String(localized: "камеры %@"), Formatting.points(taken.cameras)))
            }
            if taken.smoothness > 0 {
                parts.append(String(format: String(localized: "резкая езда %@"), Formatting.points(taken.smoothness)))
            }
            lines.append(String(format: String(localized: "Сняли %1$@: %2$@"),
                                "\(total)", parts.joined(separator: ", ")))
        } else {
            lines.append(String(localized: "Сняли \(total) баллов — подробнее в разборе"))
        }
        if period.interval(containing: anchor).contains(Date()) {
            lines.append(String(format: String(localized: "пока по %@"),
                                "\(itogi.summary.trips)\u{00A0}" + ItogiWords.tripsDative(itogi.summary.trips)))
        } else if let words = ItogiRating.deltaWords(itogi.summary.ratingDelta, period: period) {
            lines.append(words)
        }
        return lines
    }

    /// «Предупреждения · 37 из 38» — главный факт продукта: назвало ли
    /// приложение камеры. Считаются только поездки с флагом тишины (с 19.10);
    /// окно, где есть более старые, подписано.
    func warningsItem(_ tally: ItogiWarnings.Tally) -> ItogiRowItem {
        var lines: [String] = []
        if tally.silent > 0 {
            var line = String(format: String(localized: "без предупреждения: %lld"), tally.silent)
            if let place = tally.lastSilentPlace, let date = tally.lastSilentDate {
                line += " — " + date.formatted(.dateTime.weekday(.abbreviated).locale(Formatting.numberLocale))
                    + ", " + ItogiCalendar.shortPlace(place)
            }
            lines.append(line)
        } else {
            lines.append(String(localized: "о каждой камере сказали заранее"))
        }
        if tally.partial {
            lines.append(String(localized: "по поездкам с 19 октября"))
        }
        return ItogiRowItem(id: "warnings", symbol: Icon.alertSignal,
                            title: String(localized: "Предупреждения"),
                            caption: lines.joined(separator: "\n"),
                            value: String(format: String(localized: "%1$lld из %2$lld"), tally.warned, tally.passes))
    }

    /// «Цель: неделя без превышений» — строка, статус серым словом справа.
    func goalItem(_ goal: WeeklyGoal) -> ItogiRowItem {
        let caption: String
        var value: String?
        switch goal.state {
        case .waiting:
            caption = String(localized: "На этой неделе у камер ещё не проезжали")
        case .onTrack(let passes):
            caption = goal.marks.contains(.edge)
                ? String(localized: "Пока без штрафуемых превышений: \(passes) проездов, есть на грани")
                : String(localized: "Пока без превышений: \(passes) проездов")
            if goal.streak > 0 { value = ItogiWords.streakWeeks(goal.streak) }
        case .missed(let over):
            caption = String(format: String(localized: "Сорвана: %@. Новая попытка со следующей недели"),
                             "\(over)\u{00A0}" + ItogiWords.overLabel(over))
            value = String(localized: "сорвана")
        }
        return ItogiRowItem(id: "goal", symbol: Icon.goal,
                            title: String(localized: "Цель: неделя без превышений"),
                            caption: caption, value: value, valueTint: Theme.textSecondary)
    }

    /// «Держите 60 у «Юнусабад»».
    func actionTitle(_ hint: ActionHint) -> String {
        hint.limitKmh.map {
            String(format: String(localized: "Держите %1$lld у «%2$@»"), $0, ItogiCalendar.shortPlace(hint.location))
        } ?? String(format: String(localized: "Сбавьте у «%@»"), ItogiCalendar.shortPlace(hint.location))
    }

    // MARK: - 3. Деньги

    /// Могут прийти, к оплате и вопрос о старых проездах. `itogi` — только у
    /// окна: «к оплате» и «пришёл ли старый» — не про выбранный день.
    func moneyItems(summary: PeriodSummary, window: FinesWindow, itogi: ItogiScreen?) -> [ItogiRowItem] {
        var items: [ItogiRowItem] = []
        if let money = moneyItem(summary, window: window) { items.append(money) }
        guard let itogi else { return items }
        let dues = FineLedger.dues(env.fines.fines, now: Date())
        if dues.toPay > 0 || dues.overdue > 0 {
            items.append(ItogiRowItem(
                id: "toPay", symbol: Icon.fines, tint: Theme.danger,
                title: dues.toPay > 0
                    ? String(format: String(localized: "К оплате %@"), FineFormat.money(dues.toPay))
                    : String(localized: "Штраф к оплате"),
                caption: duesCaption(dues),
                action: { finesRequest = FinesRequest(tab: .received) },
                accessibilityHint: String(localized: "Открыть штрафы")))
        }
        if itogi.pendingCount > 0, let oldest = itogi.pendingOldest {
            items.append(ItogiRowItem(
                id: "pending", symbol: Icon.fines,
                title: Self.pendingQuestion(itogi.pendingCount),
                caption: String(localized: "Отметьте — сумма «могут прийти» станет точной"),
                action: {
                    finesRequest = FinesRequest(window: .period(.month, oldest), tab: .possible,
                                                source: .oldestPending)
                },
                accessibilityHint: String(localized: "Открыть штрафы")))
        }
        return items
    }

    /// «Могут прийти 2 штрафа» — оценка, а не счёт: сумма и «по чему» строкой
    /// ниже (длинная сумма справа от заголовка не влезала на узбекском).
    func moneyItem(_ summary: PeriodSummary, window: FinesWindow) -> ItogiRowItem? {
        let judged = summary.cleanPasses + summary.overPasses
        guard judged > 0 else { return nil }
        let over = summary.overPasses
        let passes = ItogiWords.overOfPasses(over: over, passes: judged)
        let open = {
            finesRequest = FinesRequest(window: window, tab: .possible, periodRisk: summary.fineRisk)
        }
        if over > 0, summary.fineRisk > 0 {
            return ItogiRowItem(
                id: "money", symbol: Icon.fines, tint: Theme.danger,
                title: String(format: String(localized: "Могут прийти %@"), ItogiWords.fines(over)),
                caption: "≈\u{00A0}" + Formatting.unbreakable(Formatting.money(summary.fineRisk)) + " · "
                    + String(format: String(localized: "оценка: %@ · не постановления"), passes),
                action: open,
                accessibilityHint: String(localized: "Открыть штрафы"))
        }
        if over > 0 {
            return ItogiRowItem(id: "money", symbol: Icon.fines,
                                title: String(localized: "Штрафы периода отмечены"),
                                caption: passes, action: open,
                                accessibilityHint: String(localized: "Открыть штрафы"))
        }
        if summary.edgePasses > 0 {
            return ItogiRowItem(
                id: "money", symbol: PassVerdict.edge.symbol, tint: PassVerdict.edge.tint,
                title: String(localized: "Штрафуемых превышений нет"),
                caption: String(format: String(localized: "на грани: %1$lld из %2$lld проездов — штрафа обычно нет, балл снят"),
                                summary.edgePasses, judged),
                action: open, accessibilityHint: String(localized: "Открыть штрафы"))
        }
        return ItogiRowItem(
            id: "money", symbol: PassVerdict.clean.symbol, tint: PassVerdict.clean.tint,
            title: String(localized: "Штрафуемых превышений нет"),
            caption: String(localized: "Пока без превышений: \(judged) проездов"),
            action: open, accessibilityHint: String(localized: "Открыть штрафы"))
    }

    /// «Пришёл ли старый штраф?» / «Пришли ли 3 старых штрафа?».
    static func pendingQuestion(_ count: Int) -> String {
        switch PluralRu.form(count) {
        case .one where count == 1: return String(localized: "Пришёл ли старый штраф?")
        case .one:  return String(format: String(localized: "Пришёл ли %lld старый штраф?"), count)
        case .few:  return String(format: String(localized: "Пришли ли %lld старых штрафа?"), count)
        case .many: return String(format: String(localized: "Пришли ли %lld старых штрафов?"), count)
        }
    }

    private func duesCaption(_ dues: FineLedger.Dues) -> String {
        if dues.overdue > 0 {
            return String(format: String(localized: "Срок оплаты прошёл: %lld"), dues.overdue)
        }
        if let next = dues.nextDeadline {
            return String(format: String(localized: "Ближайший срок — %@"), FineFormat.day(next))
        }
        return String(format: String(localized: "Не оплачено: %lld"), dues.unpaid)
    }

    // MARK: - 4. Дорога

    /// На работу и домой, скорость вне камер, смены (CarLog) и расходы
    /// (скрыты флагом tripExpensesShown).
    func roadItems(_ itogi: ItogiScreen) -> [ItogiRowItem] {
        var items = commuteItems()
        let summary = itogi.summary
        if let share = summary.overLimitShare, env.settings.speedLimitsEnabled {
            items.append(ItogiRowItem(
                id: "overLimit", symbol: Icon.overLimit,
                title: String(localized: "Скорость вне камер"),
                caption: summary.overLimitMeters < 1
                    ? String(localized: "весь путь с известным лимитом — не выше")
                    : String(localized: "выше лимита на 10+ км/ч"),
                value: Self.percentText(share) + " " + String(localized: "пути"),
                action: { path.append(.road(.overLimit)) }))
        }
        let shifts = env.showsCarLog(.shifts) ? WorkShiftsCard.shown(env.workShifts) : []
        if !shifts.isEmpty {
            items.append(ItogiRowItem(
                id: "shifts", symbol: Icon.shifts,
                title: String(localized: "Смены"),
                caption: String(localized: "поездки и превышения по сменам"),
                value: "\(shifts.count)",
                action: { path.append(.shifts) }))
        }
        // Свои отметки радаров — сообщество на ваших дорогах; подтверждения
        // подтягивает refreshImpactIfDue при открытии «Итогов».
        let _ = env.mobile.impactRevision
        let impact = env.mobile.impactSummary()
        if impact.reports > 0 {
            items.append(ItogiRowItem(
                id: "community", symbol: Icon.community,
                title: String(localized: "Ваши отметки радаров"),
                caption: impact.confirmations > 0
                    ? String(format: String(localized: "за 30 дней · подтвердили %@"),
                             ItogiWords.times(impact.confirmations))
                    : String(localized: "за 30 дней · пока без подтверждений"),
                value: "\(impact.reports)"))
        }
        if env.showsCarLog(.expenses), let expenses = expensesRow(summary) {
            items.append(expenses)
        }
        return items
    }

    /// «На работу · обычно 31 мин ›»; пока нормы нет — последняя поездка и
    /// сколько до «обычно» (строка не притворяется нормой).
    func commuteItems() -> [ItogiRowItem] {
        guard env.settings.commuteLearning else { return [] }
        return env.commute.map { commute in
            let usual = commute.usual
            return ItogiRowItem(
                id: "commute-\(commute.direction.rawValue)", symbol: commute.direction.symbol,
                title: commute.direction.title,
                caption: usual != nil
                    ? String(localized: "обычно")
                    : String(format: String(localized: "последняя · «обычно» — после %lld поездок"),
                             AppConfig.commuteMinTrips),
                value: Formatting.duration(usual ?? commute.last.duration),
                action: { commuteDetail = commute })
        }
    }

    // MARK: - 5. Поездки

    @ViewBuilder
    func tripsGroup(_ all: [TripRecord], title: String, showsAll: Bool) -> some View {
        if !all.isEmpty {
            VStack(alignment: .leading, spacing: 14) {
                ItogiGroupTitle(title: title)
                VStack(spacing: 0) {
                    let shown = showsAll ? Array(all.prefix(AppConfig.itogiRecentTrips)) : all
                    ForEach(Array(shown.enumerated()), id: \.element.id) { index, record in
                        if index > 0 {
                            Divider().overlay(Theme.stroke).padding(.leading, 70)
                        }
                        Button {
                            path.append(.trip(record.id))
                        } label: {
                            TripListRow(record: record,
                                        title: showsAll ? Formatting.tripTitle(record.startedAt)
                                                        : Formatting.clock(record.startedAt))
                        }
                        .buttonStyle(PressableStyle(.row))
                        .accessibilityElement(children: .combine)
                        .accessibilityHint(Text("Открыть подробности"))
                    }
                    if showsAll {
                        Divider().overlay(Theme.stroke)
                        Button {
                            path.append(.trips)
                        } label: {
                            HStack(spacing: 6) {
                                Text(String(format: String(localized: "Все %1$lld %2$@"),
                                            all.count, Formatting.tripsLabel(all.count)))
                                    .font(.rounded(15, .semibold))
                                    .foregroundStyle(Theme.accent)
                                Spacer(minLength: 0)
                                Image(systemName: "chevron.right")
                                    .font(.rounded(12, .semibold))
                                    .foregroundStyle(Theme.textTertiary)
                            }
                            .padding(.horizontal, 16)
                            .frame(minHeight: Theme.controlSize)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(PressableStyle(.row))
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
                .statCard(padding: 0, radius: Theme.cornerMedium)
            }
        }
    }

    static func tripsTitle(_ period: StatsPeriod) -> String {
        switch period {
        case .day:   return String(localized: "Поездки дня")
        case .week:  return String(localized: "Поездки недели")
        case .month: return String(localized: "Поездки месяца")
        }
    }
}

/// Слова итога периода — общие для главного листа и превью.
enum ItogiHeroWords {
    static func ratingTitle(_ period: StatsPeriod) -> String {
        switch period {
        case .month: return String(localized: "Рейтинг месяца")
        case .week, .day: return String(localized: "Рейтинг недели")
        }
    }

    static func weekComparison(_ comparison: ItogiWeekStrip.Comparison) -> String? {
        switch comparison {
        case .ongoing: return String(localized: "неделя идёт")
        case .usual:   return String(localized: "как обычно")
        case .more(let meters):
            return String(format: String(localized: "на %@ больше обычной недели"), Formatting.distance(meters))
        case .less(let meters):
            return String(format: String(localized: "на %@ меньше обычной недели"), Formatting.distance(meters))
        case .unknown: return nil
        }
    }

    /// «+18 км к тем же дням прошлой недели» — процент только у сопоставимых
    /// периодов (PeriodSummary.distanceChange).
    static func distanceChange(_ change: DistanceChange, period: StatsPeriod) -> String {
        let versus = change.soFar ? period.versusPreviousSoFar : period.versusPrevious
        if let percent = change.percent {
            return String(format: String(localized: "%1$@ %% %2$@"), Formatting.signed(percent), versus)
        }
        let sign = change.meters >= 0 ? "+" : "−"
        return String(format: String(localized: "%1$@ %2$@"),
                      sign + Formatting.distance(abs(change.meters)), versus)
    }
}
