//
//  TripStatsSheet+Blocks.swift
//  RadarMap
//
//  Главный лист «Итогов» (docs/design_language.md, 4.9):
//    1. герой — пробег, время за рулём, вердикт у камер, график и «Карта проездов»;
//    2. «Как ездили» — у камер в лимите, рейтинг числом и словом, предупреждения,
//       совет у камеры, цель недели;
//    3. «Деньги» — могут прийти, к оплате, вопрос о старых штрафах;
//    4. «Дорога» — на работу и домой, пробки, скорость вне камер;
//    5. три поездки окна и «Все N поездок»; внизу «Все разделы» (смены, отметки).
//  Выбран день — «Деньги в этот день» и «Поездки дня». Число проездов
//  называется один раз; строки без подписей в три строки; пустое не показывается.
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
                               verdict: Self.verdict(summary),
                               bars: itogi.bars,
                               unit: itogi.barUnit,
                               selectedDay: $selectedDay,
                               firstDay: lifetimeFacts?.firstDay,
                               dayFacts: { Self.dayFacts($0, days: env.trip.days) }) {
            mapRow(itogi)
        }
    }

    /// Вердикт у камер: штрафуемые из проездов с известным исходом.
    static func verdict(_ summary: PeriodSummary) -> CameraVerdict? {
        CameraVerdict.of(judged: summary.cleanPasses + summary.overPasses, over: summary.overPasses)
    }

    /// Факты дня — по дневным итогам: они вечные, а записи старше месяца
    /// вычищены, и старый день из календаря показывал бы 0 км.
    static func dayFacts(_ day: Date, days: [TripDay])
        -> (meters: Double, moving: TimeInterval, trips: Int, verdict: CameraVerdict?) {
        let summary = daySummary(day, days: days)
        return (summary.distance, summary.movingDuration, summary.trips, verdict(summary))
    }

    static func daySummary(_ day: Date, days: [TripDay]) -> PeriodSummary {
        TripDayBook.summary(days, in: StatsPeriod.day.interval(containing: day))
    }

    static func dayRecords(_ day: Date, trips: [TripRecord]) -> [TripRecord] {
        let calendar = Calendar.current
        return trips.filter { calendar.isDate($0.startedAt, inSameDayAs: day) }
    }

    /// «Карта проездов ›» с миниатюрой: снимок, не живая карта (правило: нет
    /// живой карты в прокрутке). Стоит в цветной шапке — подписи белые.
    @ViewBuilder
    func mapRow(_ itogi: ItogiScreen) -> some View {
        if !mapData.isEmpty {
            let dayKey = selectedDay.map { Int($0.timeIntervalSince1970) } ?? 0
            let passes = selectedDay.map { Self.daySummary($0, days: env.trip.days).cameras }
                ?? itogi.summary.cameras
            let shape = RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
            Rectangle().fill(Theme.Band.barMuted).frame(height: 1).padding(.top, Theme.Space.inset)
            Button {
                openMap(focus: nil)
            } label: {
                HStack(spacing: RowMetrics.gap) {
                    MapPictureView(key: "hero|\(mapStamp)|\(dayKey)",
                                   picture: heroMapPicture(itogi), height: 56)
                        .frame(width: 56)
                        .clipShape(shape)
                        .overlay(shape.strokeBorder(Theme.Band.bar, lineWidth: 1))
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: Theme.Space.tight) {
                        Text("Карта проездов")
                            .font(.ui(15, .semibold))
                            .foregroundStyle(Theme.onAccentFill)
                        // Число проездов уже сказано в «Как ездили» — здесь
                        // только «камер не было», если не было.
                        if passes == 0 {
                            Text("Камер по пути не было")
                                .font(.ui(15))
                                .foregroundStyle(Theme.Band.ink)
                        }
                    }
                    Spacer(minLength: Theme.Space.gap)
                    Image(systemName: "chevron.right")
                        .font(.ui(12, .semibold))
                        .foregroundStyle(Theme.Band.ink)
                        .accessibilityHidden(true)
                }
                .padding(.top, Theme.Space.inset)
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
        if !sectionItems().isEmpty {
            ItogiRowGroup(items: [ItogiRowItem(id: "sections", symbol: Icon.more,
                                               title: String(localized: "Все разделы"),
                                               action: { push(.sections) })])
        }
    }

    /// Выбранный день: у дня нет рейтинга (ItogiRating) — только деньги и поездки.
    @ViewBuilder
    func dayGroups(_ itogi: ItogiScreen, day: Date) -> some View {
        if let dayScreen, !dayScreen.summary.isEmpty {
            let money = moneyItems(summary: dayScreen.summary, window: .period(.day, day), itogi: nil)
            if !money.isEmpty {
                group(String(localized: "Деньги в этот день"), money)
            }
        }
        let records = Self.dayRecords(day, trips: itogi.trips).filter { !deletedTripIDs.contains($0.id) }
        if records.isEmpty {
            // Записи дня вычищены (хранятся месяц), дневные итоги остались.
            Text("Полные записи за этот день уже удалены — остались дневные итоги.")
                .font(.ui(15))
                .foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, Theme.Space.tight)
        } else {
            tripsGroup(records, title: String(localized: "Поездки дня"), showsAll: false)
        }
    }

    func group(_ title: String, _ items: [ItogiRowItem]) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            ItogiGroupTitle(title: title)
            ItogiRowGroup(items: items)
        }
    }

    // MARK: - 2. Как ездили

    func howItems(_ itogi: ItogiScreen) -> [ItogiRowItem] {
        var items: [ItogiRowItem] = []
        let summary = itogi.summary
        let judged = summary.cleanPasses + summary.overPasses
        if judged > 0 {
            // Число проездов — здесь и только здесь; дальше на листе — доли.
            items.append(ItogiRowItem(
                id: "inLimit", symbol: Icon.cameras, tone: .red,
                title: String(localized: "У камер в лимите"),
                value: String(format: String(localized: "%1$lld из %2$lld"), judged - summary.overPasses, judged)))
        }
        if let rating = ratingItem(itogi) { items.append(rating) }
        if let warnings = itogi.warnings { items.append(warningsItem(warnings)) }
        if let action = itogi.action {
            // Совет у камеры: тап ставит камеру на карту.
            items.append(ItogiRowItem(
                id: "action", symbol: Icon.tip,
                title: actionTitle(action),
                action: { openMap(focus: mapData.markers.first { $0.location == action.location }) },
                accessibilityHint: String(localized: "Показать камеру на карте")))
        }
        if showsGoal, let goal = itogi.goal {
            items.append(goalItem(goal))
        }
        return items
    }

    /// «Рейтинг недели · хорошо» и число цветом ступени — без дробных
    /// «сняли −6,9»: за что сняли, говорит разбор.
    func ratingItem(_ itogi: ItogiScreen) -> ItogiRowItem? {
        let title = ItogiHeroWords.ratingTitle(period)
        switch itogi.availability {
        case .shown(let rating):
            return ItogiRowItem(
                id: "rating", symbol: Icon.contribution, title: title + " · " + ItogiRating.Level(rating: rating).title,
                value: "\(rating)", valueTint: Theme.score(rating),
                action: { push(.rating) },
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

    /// «Предупреждения · обо всех заранее» — главный факт продукта: назвало
    /// ли приложение камеры. Число проездов уже сказано строкой выше.
    func warningsItem(_ tally: ItogiWarnings.Tally) -> ItogiRowItem {
        ItogiRowItem(id: "warnings", symbol: Icon.alertSignal,
                     title: String(localized: "Предупреждения"),
                     caption: tally.partial ? String(localized: "по поездкам с 19 октября") : nil,
                     value: tally.silent > 0
                        ? String(format: String(localized: "без предупреждения: %lld"), tally.silent)
                        : String(localized: "обо всех заранее"),
                     valueTint: tally.silent > 0 ? Theme.textPrimary : Theme.textSecondary)
    }

    /// «Цель: неделя без превышений» — статус словом справа.
    func goalItem(_ goal: WeeklyGoal) -> ItogiRowItem {
        var caption: String?
        let value: String?
        switch goal.state {
        case .waiting:
            caption = String(localized: "На этой неделе у камер ещё не проезжали")
            value = nil
        case .onTrack:
            value = goal.streak > 0 ? ItogiWords.streakWeeks(goal.streak) : String(localized: "пока держится")
        case .missed:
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
                id: "toPay", symbol: Icon.fines, tone: dues.overdue > 0 ? .red : Theme.attentionTone,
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

    /// «Могут прийти 2 штрафа · ≈ 340 000 сум» — оценка; что это не
    /// постановления, говорит одна сноска на экране «Штрафы».
    func moneyItem(_ summary: PeriodSummary, window: FinesWindow) -> ItogiRowItem? {
        let judged = summary.cleanPasses + summary.overPasses
        guard judged > 0 else { return nil }
        let over = summary.overPasses
        let open = {
            finesRequest = FinesRequest(window: window, tab: .possible, periodRisk: summary.fineRisk)
        }
        if over > 0, summary.fineRisk > 0 {
            return ItogiRowItem(
                id: "money", symbol: Icon.fines, tone: Theme.attentionTone,
                title: String(format: String(localized: "Могут прийти %@"), ItogiWords.fines(over)),
                caption: "≈\u{00A0}" + Formatting.unbreakable(Formatting.money(summary.fineRisk)),
                action: open,
                accessibilityHint: String(localized: "Открыть штрафы"))
        }
        return ItogiRowItem(id: "money", symbol: Icon.fines,
                            title: over > 0 ? String(localized: "Штрафы периода отмечены")
                                            : String(localized: "Штрафуемых превышений нет"),
                            action: open,
                            accessibilityHint: String(localized: "Открыть штрафы"))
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
        if let jams = summary.jamSeconds, jams >= AppConfig.jamMinPeriodSeconds {
            items.append(ItogiRowItem(
                id: "jams", symbol: Icon.trafficLayer,
                title: String(localized: "В пробках"),
                value: Formatting.duration(jams),
                action: { push(.road(.jams)) }))
        }
        if let share = summary.overLimitShare, env.settings.speedLimitsEnabled {
            items.append(ItogiRowItem(
                id: "overLimit", symbol: Icon.overLimit,
                title: String(localized: "Скорость вне камер"),
                caption: summary.overLimitMeters < 1 ? nil : String(localized: "выше лимита на 10+ км/ч"),
                value: Self.percentText(share) + " " + String(localized: "пути"),
                action: { push(.road(.overLimit)) }))
        }
        if env.showsCarLog(.expenses), let expenses = expensesRow(summary) {
            items.append(expenses)
        }
        return items
    }

    /// «Все разделы» — то, что открывают редко: смены и свои отметки радаров.
    /// На главном листе их нет (docs/design_language.md, 4.9).
    func sectionItems() -> [ItogiRowItem] {
        var items: [ItogiRowItem] = []
        let shifts = env.showsCarLog(.shifts) ? WorkShiftsCard.shown(env.workShifts) : []
        if !shifts.isEmpty {
            items.append(ItogiRowItem(
                id: "shifts", symbol: Icon.shifts,
                title: String(localized: "Смены"),
                value: "\(shifts.count)",
                action: { push(.shifts) }))
        }
        // Подтверждения подтягивает refreshImpactIfDue при открытии «Итогов».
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
                action: { push(.commute(CommuteRoute(summary: commute))) })
        }
    }

    // MARK: - 5. Поездки

    @ViewBuilder
    func tripsGroup(_ all: [TripRecord], title: String, showsAll: Bool) -> some View {
        if !all.isEmpty {
            VStack(alignment: .leading, spacing: Theme.Space.gap) {
                ItogiGroupTitle(title: title)
                VStack(spacing: 0) {
                    let shown = showsAll ? Array(all.prefix(AppConfig.itogiRecentTrips)) : all
                    ForEach(Array(shown.enumerated()), id: \.element.id) { index, record in
                        if index > 0 {
                            Divider().overlay(Theme.stroke).padding(.leading, RowMetrics.horizontal)
                        }
                        Button {
                            push(.trip(record.id))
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
                            push(.trips)
                        } label: {
                            HStack(spacing: Theme.Space.gap) {
                                Text(String(format: String(localized: "Все поездки · %@"),
                                            Formatting.decimal(Double(all.count), digits: 0)))
                                    .font(.ui(15, .semibold))
                                    .foregroundStyle(Theme.accent)
                                Spacer(minLength: 0)
                                Image(systemName: "chevron.right")
                                    .font(.ui(12, .semibold))
                                    .foregroundStyle(Theme.textTertiary)
                            }
                            .padding(.horizontal, RowMetrics.horizontal)
                            .frame(minHeight: Theme.controlSize)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(PressableStyle(.row))
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
                .statCard(padding: 0)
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
}
