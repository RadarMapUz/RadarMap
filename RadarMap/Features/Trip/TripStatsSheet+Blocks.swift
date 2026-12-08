//
//  TripStatsSheet+Blocks.swift
//  RadarMap
//
//  Главный лист «Итогов» — вариант А «Карта периода» (план 169, 08.12):
//    1. итог периода — пробег и время, снимок карты, столбики с выбором дня;
//    2. «Как ездили» — одна карточка: рейтинг с причиной и советом, штрафы,
//       к оплате, вопрос о старых штрафах;
//    3. три последние поездки окна;
//    4. «Ещё» — всё, что не итог периода (цель недели, пробки, дорога на
//       работу, машина, камеры, за всё время), отдельной страницей.
//  Одно число — одно место; пустое не показывается.
//

import SwiftUI
import CoreLocation

extension TripStatsSheet {

    // MARK: - 1. Итог периода

    func periodHero(_ itogi: ItogiScreen) -> some View {
        let summary = itogi.summary
        return ItogiPeriodHero(period: period,
                               distanceMeters: summary.distance,
                               movingDuration: summary.movingDuration,
                               trips: summary.trips,
                               comparison: comparisonText(summary),
                               bars: itogi.bars,
                               unit: itogi.barUnit,
                               selectedDay: $selectedDay,
                               dayFacts: { Self.dayFacts($0, trips: itogi.trips) },
                               onOpenDay: period == .day ? nil : { path.append(.day($0)) }) {
            heroMap(itogi)
        }
    }

    /// Неделя — против обычной недели водителя; день и месяц — против прошлого.
    func comparisonText(_ summary: PeriodSummary) -> String? {
        if period == .week {
            let strip = ItogiWeekStrip.build(days: env.trip.days, including: anchor)
            let start = period.interval(containing: anchor).start
            guard let week = strip.weeks.first(where: { $0.start == start }) else { return nil }
            return ItogiHeroWords.weekComparison(ItogiWeekStrip.comparison(week, usualMeters: strip.usualMeters))
        }
        return summary.distanceChange.map { ItogiHeroWords.distanceChange($0, period: period) }
    }

    static func dayFacts(_ day: Date, trips: [TripRecord]) -> (meters: Double, moving: TimeInterval, trips: Int) {
        let calendar = Calendar.current
        let records = trips.filter { calendar.isDate($0.startedAt, inSameDayAs: day) }
        return (records.reduce(0) { $0 + $1.distanceMeters },
                records.reduce(0) { $0 + $1.movingDuration },
                records.count)
    }

    /// Снимок карты периода: тап — полноэкранная карта проездов.
    @ViewBuilder
    func heroMap(_ itogi: ItogiScreen) -> some View {
        if !mapData.isEmpty {
            let dayKey = selectedDay.map { Int($0.timeIntervalSince1970) } ?? 0
            Button {
                openMap(focus: nil)
            } label: {
                MapPictureView(key: "hero|\(mapStamp)|\(dayKey)",
                               picture: heroMapPicture(itogi), height: 168)
                    .clipShape(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous)
                        .strokeBorder(Theme.stroke, lineWidth: 1))
                    .overlay(alignment: .topTrailing) {
                        Image(systemName: "arrow.up.left.and.arrow.down.right")
                            .font(.rounded(12, .bold))
                            .foregroundStyle(Theme.textPrimary)
                            .frame(width: 30, height: 30)
                            .background(Theme.surface.opacity(0.92), in: Circle())
                            .padding(8)
                            .accessibilityHidden(true)
                    }
                    .contentShape(RoundedRectangle(cornerRadius: Theme.cornerMedium, style: .continuous))
            }
            .buttonStyle(PressableStyle(.card))
            .accessibilityLabel(Text("Карта поездок за период. Открыть на весь экран"))
        }
    }

    /// Без выбора — слой частоты всего периода; выбран день — его маршруты
    /// ярко, остальные призраками, камеры — только этого дня.
    func heroMapPicture(_ itogi: ItogiScreen) -> MapPicture {
        guard let day = selectedDay else { return mapPicture }
        let calendar = Calendar.current
        let records = itogi.trips.filter {
            calendar.isDate($0.startedAt, inSameDayAs: day) && !$0.trackPoints.isEmpty
        }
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

    // MARK: - 2. Как ездили

    @ViewBuilder
    func howCard(_ itogi: ItogiScreen) -> some View {
        let items = howItems(itogi)
        let rating = ratingRow(itogi)
        if rating != nil || !items.isEmpty {
            VStack(spacing: 0) {
                if let rating { rating }
                ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                    if index > 0 || rating != nil {
                        Divider().overlay(Theme.stroke).padding(.leading, 58)
                    }
                    ItogiRow(item: item)
                }
            }
            .statCard(padding: 0, radius: Theme.cornerMedium)
        }
    }

    /// Рейтинг одной строкой: кольцо, уровень, за что сняли и что сделать.
    func ratingRow(_ itogi: ItogiScreen) -> AnyView? {
        switch itogi.availability {
        case .shown(let rating):
            let lines = ratingLines(itogi, rating: rating)
            return AnyView(
                Button { showRatingInfo = true } label: {
                    HStack(spacing: 12) {
                        RatingRing(rating: rating, compact: true)
                            .frame(width: 44, height: 44)
                        VStack(alignment: .leading, spacing: 2) {
                            (Text(ItogiHeroWords.ratingTitle(period)).foregroundStyle(Theme.textPrimary)
                             + Text(verbatim: " · ").foregroundStyle(Theme.textTertiary)
                             + Text(ItogiRating.Level(rating: rating).title).foregroundStyle(Theme.score(rating)))
                                .font(.rounded(15, .semibold))
                                .fixedSize(horizontal: false, vertical: true)
                            ForEach(lines, id: \.self) { line in
                                Text(line)
                                    .font(.rounded(12))
                                    .foregroundStyle(Theme.textTertiary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        Image(systemName: "chevron.right")
                            .font(.rounded(12, .semibold))
                            .foregroundStyle(Theme.textTertiary)
                            .accessibilityHidden(true)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle(.row))
                .accessibilityElement(children: .combine)
                .accessibilityHint(Text("За что сняли баллы"))
            )
        case .tooFew:
            return AnyView(ItogiRow(item: ItogiRowItem(
                id: "rating", symbol: Icon.ratingPending,
                title: ItogiHeroWords.tooFewTitle(period),
                caption: String(format: String(localized: "Рейтинг появится после %1$lld поездок и %2$@"),
                                AppConfig.itogiRatingMinTrips,
                                Formatting.distance(AppConfig.itogiRatingMinMeters)))))
        case .notForPeriod, .none:
            return nil
        }
    }

    /// «Сняли 6: камеры −5, резкая езда −1», совет у камеры и сдвиг к прошлому.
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
                                String(localized: "\(total) баллов"), parts.joined(separator: ", ")))
        } else {
            lines.append(String(localized: "Сняли \(total) баллов — подробнее в разборе"))
        }
        if let words = ItogiRating.deltaWords(itogi.summary.ratingDelta, period: period) {
            lines.append(words)
        }
        return lines
    }

    /// Совет у камеры, штрафы периода, пришедшие к оплате и вопрос о старых проездах.
    func howItems(_ itogi: ItogiScreen) -> [ItogiRowItem] {
        var items: [ItogiRowItem] = []
        if let action = itogi.action {
            // Совет — отдельной строкой во всех периодах: тап ставит камеру на карту.
            items.append(ItogiRowItem(
                id: "action", symbol: Icon.cameras, tint: Theme.Icon.camera,
                title: actionTitle(action),
                caption: String(format: String(localized: "%1$lld из %2$lld %3$@ выше лимита"),
                                action.over, action.passes, ItogiWords.passesGenitive(action.passes)),
                action: { openMap(focus: mapData.markers.first { $0.location == action.location }) },
                accessibilityHint: String(localized: "Показать камеру на карте")))
        }
        if let money = moneyItem(itogi) { items.append(money) }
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
                    finesRequest = FinesRequest(window: .period(.month, oldest), tab: .possible)
                },
                accessibilityHint: String(localized: "Открыть штрафы")))
        }
        return items
    }

    /// «Могут прийти 2 штрафа» — оценка, а не счёт: подпись говорит, по чему.
    func moneyItem(_ itogi: ItogiScreen) -> ItogiRowItem? {
        let summary = itogi.summary
        let judged = summary.cleanPasses + summary.overPasses
        guard judged > 0 else { return nil }
        let over = summary.overPasses
        let passes = ItogiWords.overOfPasses(over: over, passes: judged)
        let open = {
            finesRequest = FinesRequest(window: .period(period, anchor), tab: .possible,
                                        periodRisk: summary.fineRisk)
        }
        if over > 0, summary.fineRisk > 0 {
            return ItogiRowItem(
                id: "money", symbol: Icon.fines, tint: Theme.danger,
                title: String(format: String(localized: "Могут прийти %@"), ItogiWords.fines(over)),
                caption: String(format: String(localized: "оценка: %@ · не постановления"), passes),
                value: "≈\u{00A0}" + Formatting.unbreakable(Formatting.money(summary.fineRisk)),
                valueTint: Theme.danger, action: open,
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

    /// «Держите 60 у «Юнусабад»».
    func actionTitle(_ hint: ActionHint) -> String {
        hint.limitKmh.map {
            String(format: String(localized: "Держите %1$lld у «%2$@»"), $0, ItogiCalendar.shortPlace(hint.location))
        } ?? String(format: String(localized: "Сбавьте у «%@»"), ItogiCalendar.shortPlace(hint.location))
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

    // MARK: - 3. Поездки окна

    @ViewBuilder
    func recentTrips(_ itogi: ItogiScreen) -> some View {
        let all = itogi.trips
        if !all.isEmpty {
            VStack(alignment: .leading, spacing: 14) {
                ItogiGroupTitle(title: Self.tripsTitle(period))
                VStack(spacing: 0) {
                    ForEach(Array(all.prefix(AppConfig.itogiRecentTrips).enumerated()), id: \.element.id) { index, record in
                        if index > 0 {
                            Divider().overlay(Theme.stroke).padding(.leading, 70)
                        }
                        Button {
                            path.append(.trip(record.id))
                        } label: {
                            TripListRow(record: record, title: Formatting.tripTitle(record.startedAt))
                        }
                        .buttonStyle(PressableStyle(.row))
                        .accessibilityElement(children: .combine)
                        .accessibilityHint(Text("Открыть подробности"))
                    }
                    Divider().overlay(Theme.stroke)
                    Button {
                        path.append(.trips)
                    } label: {
                        HStack(spacing: 6) {
                            Text(String(format: String(localized: "Все %1$lld %2$@, карта и календарь"),
                                        all.count, Formatting.tripsLabel(all.count)))
                                .font(.rounded(15, .semibold))
                                .foregroundStyle(Theme.accent)
                            Spacer(minLength: 0)
                            Image(systemName: "chevron.right")
                                .font(.rounded(12, .semibold))
                                .foregroundStyle(Theme.accent)
                        }
                        .padding(.horizontal, 16)
                        .frame(minHeight: Theme.controlSize)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressableStyle(.row))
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

    // MARK: - 4. Ещё

    /// Одна строка-вход: в подписи — что там есть сейчас, новое первым.
    @ViewBuilder
    func moreRow(_ itogi: ItogiScreen, trip: TripStats) -> some View {
        let names = moreNames(itogi, trip: trip)
        if !names.isEmpty {
            ItogiRowGroup(items: [ItogiRowItem(
                id: "more", symbol: Icon.more,
                title: String(localized: "Ещё"),
                caption: names.joined(separator: ", "),
                action: { path.append(.more) })])
        }
    }

    func moreNames(_ itogi: ItogiScreen, trip: TripStats) -> [String] {
        var names: [String] = []
        let news = env.roadMemory.news
        if !news.isEmpty {
            names.append(String(format: String(localized: "новые камеры: %lld"), news.count))
        }
        if itogi.goal != nil, showsGoal { names.append(String(localized: "цель недели")) }
        names += windowItems(itogi).map { $0.title.lowercased(with: Formatting.numberLocale) }
        if !commuteItems().isEmpty { names.append(String(localized: "дорога на работу")) }
        if !carItems().isEmpty { names.append(String(localized: "машина")) }
        if env.mobile.impactSummary().reports > 0 { names.append(String(localized: "отметки радаров")) }
        if !trip.lifetime.isEmpty, trip.isLifetimeTrusted { names.append(String(localized: "за всё время")) }
        // Календарь на «Ещё» есть всегда — строка не пропадает.
        names.append(String(localized: "календарь"))
        return names
    }

    /// Страница «Ещё»: группы по смыслу, у каждой своё окно в заголовке.
    var morePage: some View {
        let itogi = current
        let trip = env.trip
        let window = windowItems(itogi)
        let commute = commuteItems()
        let car = carItems()
        let cameras = cameraItems()
        let lifetime = lifetimeItems(trip: trip)
        return ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                // Цель — про текущую неделю, у неё своё окно и свой заголовок.
                if let goal = itogi.goal, showsGoal {
                    ItogiGroupTitle(title: String(localized: "Цель недели"))
                    WeeklyGoalCard(goal: goal)
                }
                if !window.isEmpty {
                    ItogiGroupTitle(title: Self.windowTitle(period, anchor: anchor))
                    ItogiRowGroup(items: window)
                }
                if !commute.isEmpty {
                    ItogiGroupTitle(title: String(localized: "Дорога · последняя поездка"))
                    ItogiRowGroup(items: commute)
                }
                if !car.isEmpty {
                    ItogiGroupTitle(title: String(localized: "Машина"))
                    ItogiRowGroup(items: car)
                }
                if !cameras.isEmpty {
                    ItogiGroupTitle(title: String(localized: "Камеры"))
                    ItogiRowGroup(items: cameras)
                }
                ItogiGroupTitle(title: String(localized: "История"))
                ItogiRowGroup(items: lifetime + [ItogiRowItem(
                    id: "calendar", symbol: Icon.byDays,
                    title: String(localized: "Календарь поездок"),
                    caption: String(localized: "каждый день — кольцо аккуратности и пробега"),
                    action: { showRingsCalendar = true })])
            }
            .padding(16)
        }
        .background(Theme.background)
        .navigationTitle(Text("Ещё"))
        .navigationBarTitleDisplayMode(.inline)
    }

    static func windowTitle(_ period: StatsPeriod, anchor: Date) -> String {
        String(format: String(localized: "За %@"), period.rangeTitle(containing: anchor))
    }

    func windowItems(_ itogi: ItogiScreen) -> [ItogiRowItem] {
        let summary = itogi.summary
        guard !summary.isEmpty else { return [] }
        var items: [ItogiRowItem] = []
        if let jam = summary.jamSeconds, jam >= AppConfig.jamMinPeriodSeconds {
            items.append(ItogiRowItem(
                id: "jams", symbol: Icon.trafficLayer,
                title: String(localized: "Пробки"),
                caption: String(localized: "где и когда стояли"),
                value: Formatting.duration(jam),
                action: { roadHabit = payload(.jams, itogi) }))
        }
        if let share = summary.overLimitShare, env.settings.speedLimitsEnabled {
            items.append(ItogiRowItem(
                id: "overLimit", symbol: Icon.overLimit,
                title: String(localized: "Скорость вне камер"),
                caption: summary.overLimitMeters < 1
                    ? String(localized: "весь путь с известным лимитом — не выше")
                    : String(localized: "доля пути выше лимита"),
                value: Self.percentText(share),
                action: { roadHabit = payload(.overLimit, itogi) }))
        }
        if env.showsCarLog(.expenses), let expenses = expensesRow(summary) {
            items.append(expenses)
        }
        return items
    }

    /// Дорога на работу и домой — окно «последняя поездка». Опоздание — не
    /// красным: красный здесь — штраф и камера.
    func commuteItems() -> [ItogiRowItem] {
        guard env.settings.commuteLearning else { return [] }
        return env.commute.map { commute in
            let delay = commute.usual != nil ? CommuteCard.verdictPhrase(commute) : nil
            return ItogiRowItem(
                id: "commute-\(commute.direction.rawValue)", symbol: commute.direction.symbol,
                title: commute.direction.title,
                caption: delay ?? CommuteCard.dayLine(commute.last.departure),
                value: Formatting.duration(commute.last.duration),
                action: { commuteDetail = commute })
        }
    }

    func carItems() -> [ItogiRowItem] {
        var items: [ItogiRowItem] = []
        let maintenance = env.showsCarLog(.maintenance) ? env.maintenance.attention() : []
        if !maintenance.isEmpty {
            items.append(ItogiRowItem(
                id: "car", symbol: Icon.maintenance,
                title: String(localized: "Обслуживание"),
                caption: maintenance.first.map { $0.kind.title },
                value: String(format: String(localized: "пора: %lld"), maintenance.count),
                valueTint: Theme.danger,
                action: { path.append(.maintenance) }))
        }
        let shifts = env.showsCarLog(.shifts) ? WorkShiftsCard.shown(env.workShifts) : []
        if !shifts.isEmpty {
            items.append(ItogiRowItem(
                id: "shifts", symbol: Icon.shifts,
                title: String(localized: "Смены"),
                caption: env.showsCarLog(.expenses)
                    ? String(localized: "рейсы, превышения и расходы по сменам")
                    : String(localized: "рейсы и превышения по сменам"),
                value: "\(shifts.count)",
                action: { path.append(.shifts) }))
        }
        return items
    }

    func cameraItems() -> [ItogiRowItem] {
        var items: [ItogiRowItem] = []
        let news = env.roadMemory.news
        if !news.isEmpty {
            items.append(ItogiRowItem(
                id: "news", symbol: Icon.cameras, tint: Theme.Icon.camera,
                title: String(localized: "Новые камеры на ваших дорогах"),
                caption: String(localized: "с последним обновлением базы"),
                value: "+\(news.count)",
                action: { path.append(.cameraNews) }))
        }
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

    func lifetimeItems(trip: TripStats) -> [ItogiRowItem] {
        guard !trip.lifetime.isEmpty, trip.isLifetimeTrusted else { return [] }
        return [ItogiRowItem(
            id: "lifetime", symbol: Icon.lifetime,
            title: String(localized: "За всё время"),
            caption: String(localized: "километры, достижения, архив"),
            value: Formatting.distance(trip.lifetime.distanceMeters),
            action: { path.append(.lifetime) })]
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

    static func tooFewTitle(_ period: StatsPeriod) -> String {
        period == .month ? String(localized: "Пока мало поездок для рейтинга месяца")
                         : String(localized: "Пока мало поездок для рейтинга недели")
    }

    static func weekComparison(_ comparison: ItogiWeekStrip.Comparison) -> String? {
        switch comparison {
        case .ongoing: return String(localized: "неделя идёт")
        case .usual:   return String(localized: "как обычно")
        case .more(let meters):
            return String(format: String(localized: "на %@ больше обычного"), Formatting.distance(meters))
        case .less(let meters):
            return String(format: String(localized: "на %@ меньше обычного"), Formatting.distance(meters))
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
