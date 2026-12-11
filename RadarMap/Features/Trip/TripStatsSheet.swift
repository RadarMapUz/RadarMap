//
//  TripStatsSheet.swift
//  RadarMap
//
//  «Итоги» — главный лист по каркасу 08.12 (доска «Итоги, поездки и штрафы»):
//    · сегмент «Неделя · Месяц · Всё время» и синяя дата окна — вход в календарь;
//    · герой — пробег и время за рулём, под ним пробки, график по дням и
//      строка «Карта проездов»; день выбирается касанием столбика, снимается
//      чипом «Чт, 3 дек ×»;
//    · группы по одной оси: «Как ездили», «Деньги», «Дорога», три поездки.
//  Страницы «Ещё» и дня нет: каждое их содержимое переехало туда, где его
//  ищут (цель — в «Как ездили», дорога и скорость вне камер — в «Дорогу»,
//  пробки — подписью героя, за всё время и архив — сегментом).
//
//  Все цифры приходят готовыми из ItogiScreen (вне main) и моделей — вьюха
//  не считает (ARCHITECTURE.md: данные в модели).
//

import SwiftUI
import Charts
import MapKit
import CoreLocation

/// Снимок дороги на работу/домой для перехода по стеку «Итогов».
struct CommuteRoute: Hashable {
    let summary: Commute.Summary

    static func == (lhs: CommuteRoute, rhs: CommuteRoute) -> Bool { lhs.summary == rhs.summary }
    func hash(into hasher: inout Hasher) { hasher.combine(summary.id) }
}

/// Куда проваливаться из «Итогов». Путь — идентификаторы: записи достаются
/// из истории в момент показа.
enum ItogiRoute: Hashable {
    /// Поездки окна; в сегменте «Всё время» — по месяцам (это и есть архив).
    case trips
    case archive
    case calendar
    case rating
    case commute(CommuteRoute)
    case road(RoadHabitPayload.Kind)
    case shifts, expenses, expensesJournal, expensesSettings
    /// «Все разделы»: смены и свои отметки радаров — то, что открывают редко.
    case sections
    /// «Как считаем» — одна страница раздела (снимки `-itogiPage method`).
    case method
    case trip(Double)
    case pass(trip: Double, pass: UUID)
    /// DEBUG: сетка значков раздела (`-itogiIcons`); в релизе пусто.
    case iconGallery
}

/// Сегмент шапки: два календарных окна и «всё время».
enum ItogiSegment: Hashable, CaseIterable, Identifiable {
    case week, month, lifetime

    var id: Self { self }

    var title: String {
        switch self {
        case .week:     return String(localized: "Неделя")
        case .month:    return String(localized: "Месяц")
        case .lifetime: return String(localized: "Всё время")
        }
    }
}

struct TripStatsSheet: View {
    @Environment(AppEnvironment.self) var env
    @Environment(\.dismiss) var dismiss
    /// Повторить поездку: маршрут к точке финиша записи из истории.
    var onRoute: ((CLLocationCoordinate2D, String) -> Void)? = nil

    @State var period: StatsPeriod = .week
    /// Третий сегмент: пожизненные цифры вместо окна.
    @State var lifetime = false
    /// Окно открылось не идущим, потому что в идущем пусто (понедельник утром) —
    /// над датой об этом строка (ItogiWindow.notice). Сбрасывает любое
    /// листание и смена периода.
    @State var autoShifted = false
    /// Какое именно окно показываем: любая дата внутри него. Стрелки листают
    /// якорь, а не «сдвигают окно на N дней» — периоды календарные.
    @State var anchor = Date()
    /// Выбранный в итоге день (столбик): число и группы — про него.
    @State var selectedDay: Date?
    /// День из календаря: ставится после смены окна (смена окна снимает выбор).
    @State var pendingDay: Date?
    /// Сводка выбранного дня — деньги дня, вне main.
    @State var dayScreen: ItogiScreen?
    @State var path = NavigationPath()
    @State var shareSubject: ShareSubjectBox?
    /// Один экран «Штрафы» (Ш-A) — окно и вкладка задаются входом.
    @State var finesRequest: FinesRequest?
    @State var selectedBadge: Achievement?
    /// «Это разные» по карточке склейки — прячем её сразу (Storage не observable).
    @State var mergeSuggestionHidden = false
    /// Удалённые свайпом — прячем сразу: строки берутся из пересчитываемого
    /// вне main `current`, и до его возврата удалённая строка мигала обратно.
    @State var deletedTripIDs: Set<Double> = []
    /// Поездка, которую просят удалить: удаление необратимо (запись, трек,
    /// дневные итоги), поэтому — только после «Удалить поездку» в вопросе.
    @State var pendingDeleteID: Double?
    /// Полноэкранная карта проездов (item — чтобы передать фокус камеры).
    @State var mapPayload: PeriodMapPayload?
    /// Треки, маркеры и слой частоты — считаются на смену периода, а не в body.
    @State var mapData = PeriodMapData()
    /// Чьи это данные карты: ключ кэша картинки (ставится вместе с mapData).
    @State var mapStamp = ""
    /// «Заправился» / «Зарядился» со страницы расходов (21.6).
    @State var journalRequest: JournalEntryRequest?
    /// Выгрузка периода (31E): готовые файлы для «Поделиться» и признак работы.
    @State var exportShare: ShareFilesPayload?
    @State var exporting = false
    @State var exportFailed = false
    /// Пожизненный пробег за рулём и первый день — по дневным итогам, вне body.
    @State var lifetimeFacts: ItogiLifetimeFacts?

    /// Сводка, выводы, напоминание о штрафах и поездки периода — посчитанные
    /// вне main на смену периода или данных (ItogiScreen, 6.4).
    @State var screen: ItogiScreen?
    @State var screenKey: ScreenKey?

    struct ScreenKey: Equatable {
        let period: StatsPeriod
        let anchor: Date
        let revision: Int
    }

    struct DayKey: Equatable {
        let day: Date?
        let revision: Int
    }

    var currentKey: ScreenKey {
        ScreenKey(period: period, anchor: anchor, revision: env.trip.dataRevision)
    }

    private var commuteEnds: ItogiScreen.CommuteEnds? {
        env.commuteEnds.map { ItogiScreen.CommuteEnds(home: $0.home, work: $0.work) }
    }

    /// Готовый экран; синхронно — только в кадр, когда ключ уже сменился, а
    /// фоновый пересчёт ещё не вернулся: иначе шапка показала бы новый период
    /// над цифрами старого.
    var current: ItogiScreen {
        if let screen, screenKey == currentKey { return screen }
        return ItogiScreen.build(days: env.trip.days, history: env.trip.history,
                                 period: period, anchor: anchor, now: Date(), commute: commuteEnds)
    }

    /// Ключ пересчёта данных карты: период и состав истории.
    struct MapDataKey: Equatable {
        let period: StatsPeriod
        let anchor: Date
        let count: Int
        let latest: Double?
    }

    /// Поездок ещё не было ни одной: экран-приглашение без даты и стрелок.
    var isFirstRun: Bool {
        env.trip.history.isEmpty && env.trip.lifetime.isEmpty
    }

    var segment: Binding<ItogiSegment> {
        Binding {
            lifetime ? .lifetime : (period == .month ? .month : .week)
        } set: { value in
            withMotion(Motion.standard) {
                // «Всё время» и обратно — то же окно: подпись «показана
                // прошлая» остаётся, пока окно подменено. Смена недели на
                // месяц — новое окно, подпись уходит.
                switch value {
                case .week:
                    if period != .week { autoShifted = false }
                    lifetime = false; period = .week
                case .month:
                    if period != .month { autoShifted = false }
                    lifetime = false; period = .month
                case .lifetime:
                    lifetime = true
                    selectedDay = nil
                }
            }
        }
    }

    var body: some View {
        let trip = env.trip
        let active = env.location.isTripActive
        let itogi = current
        let summary = itogi.summary

        NavigationStack(path: $path) {
            VStack(alignment: .leading, spacing: 0) {
                SheetHeader(title: Text("Итоги"), onClose: { dismiss() }) {
                    headerActions(summary: summary)
                }
                .sheetHeaderPadding()
                ScrollView {
                    ScrollViewReader { proxy in
                        LazyVStack(spacing: Theme.Space.edge) {
                            // Живая поездка — вне периодов. Отдельная вью: она читает
                            // метрики поездки, а в body листа это пересчитывало бы
                            // сводку периода на каждый тик.
                            if active {
                                LiveTripRow()
                            }
                            periodControls
                            if isFirstRun {
                                if !active { firstRunState }
                            } else if lifetime {
                                lifetimeBody(trip: trip)
                            } else {
                                periodBody(itogi)
                            }
                            // «Сохранять поездки в iCloud?» — вопрос, а не итог: внизу.
                            if !active, env.cloud.shouldOffer(storedTrips: trip.storedTripCount) {
                                CloudOfferCard()
                            }
                        }
                        .padding(.horizontal, Theme.Space.edge)
                        .padding(.top, Theme.Space.tight)
                        .padding(.bottom, Theme.Space.section)
                        #if DEBUG
                        .onAppear {
                            // `-scrollTo how|trips` — снимки «сверху донизу».
                            let args = ProcessInfo.processInfo.arguments
                            if let index = args.firstIndex(of: "-scrollTo"), index + 1 < args.count {
                                let target = args[index + 1]
                                DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
                                    proxy.scrollTo(target, anchor: UnitPoint(x: 0.5, y: -0.2))
                                }
                            }
                        }
                        #endif
                    }
                }
            }
            .background(Theme.background)
            // Шапка — SheetHeader сверху; заголовок стека остаётся подписью
            // «назад» у вложенных страниц.
            .navigationTitle("Итоги")
            .toolbar(.hidden, for: .navigationBar)
            .navigationDestination(for: ItogiRoute.self) { destination($0) }
            // «Штрафы» — уровнем стека (каркас 28): листом поверх «Итогов»
            // бывает только форма штрафа.
            .navigationDestination(item: $finesRequest) { FinesScreen(request: $0, pushed: true) }
        }
        // Цифры экрана — один пересчёт вне main на смену периода/данных.
        .task(id: currentKey) {
            let key = currentKey
            let built = await ItogiScreen.screen(days: env.trip.days, history: env.trip.history,
                                                 period: key.period, anchor: key.anchor, now: Date(),
                                                 commute: commuteEnds)
            guard key == currentKey else { return }
            screen = built
            screenKey = key
        }
        // Деньги выбранного дня — тем же расчётом, что у периода.
        .task(id: DayKey(day: selectedDay, revision: env.trip.dataRevision)) {
            // Сводка прошлого дня не должна стоять под новым столбиком.
            dayScreen = nil
            guard let day = selectedDay else { return }
            let built = await ItogiScreen.screen(days: env.trip.days, history: env.trip.history,
                                                 period: .day, anchor: day, now: Date())
            guard selectedDay == day else { return }
            dayScreen = built
        }
        // Треки и слой частоты — один пересчёт на смену периода/истории.
        .task(id: MapDataKey(period: period, anchor: anchor, count: trip.history.count,
                             latest: trip.history.first?.id)) {
            let window = period.interval(containing: anchor).start.timeIntervalSince1970
            let stamp = "\(period)|\(Int(window))|\(trip.history.count)|\(trip.history.first?.id ?? 0)"
            let data = await TripHistory.mapData(trip.history, period: period, anchor: anchor)
            mapData = data
            mapStamp = stamp
        }
        .task(id: trip.dataRevision) {
            lifetimeFacts = await ItogiLifetimeFacts.build(days: env.trip.days)
        }
        .onChange(of: period) {
            withMotion(Motion.standard) { selectedDay = nil }
        }
        .onChange(of: anchor) {
            withMotion(Motion.standard) {
                selectedDay = pendingDay
                pendingDay = nil
            }
        }
        .onAppear {
            // Дневная воронка: какие экраны вообще открывают. Только имя.
            env.usage.noteScreen("stats")
            // Понедельник утром текущая неделя пуста — открываем там, где
            // поездки есть; к пустой текущей неделе вернуться можно стрелкой.
            if let opening = ItogiWindow.openingAnchor(days: env.trip.days, period: period, now: Date()) {
                anchor = opening
                autoShifted = true
            }
            #if DEBUG
            debugOpen()
            #endif
        }
        .presentationDetents([.large])
        .sheetChrome()
        .sheet(item: $mapPayload) { payload in
            PeriodMapSheet(data: payload.data, focus: payload.focus,
                           periodTitle: period.rangeTitle(containing: anchor))
        }
        .sheet(item: $journalRequest) { request in
            JournalEntrySheet(request: request,
                              kinds: request.mode == .charge ? env.journalChargeKinds : env.journalFillKinds)
        }
        .sheet(item: $selectedBadge) { badge in AchievementInfoSheet(badge: badge) }
        .sheet(item: $shareSubject) { box in
            SharePreviewSheet(subject: box.subject)
        }
        .sheet(item: $exportShare) { payload in
            ActivityFilesSheet(payload: payload)
                .presentationDetents([.medium, .large])
        }
        .alert("Не удалось выгрузить период", isPresented: $exportFailed) {
            Button("Понятно", role: .cancel) {}
        } message: {
            Text("В этом периоде нет сохранённых поездок или не хватило места. Попробуйте ещё раз.")
        }
        // Подтверждения своих отметок (31E) — с открытием «Итогов», не чаще
        // раза в полчаса (ReportImpact.isDue).
        .task { await env.mobile.refreshImpactIfDue() }
    }

    /// Цель недели — про ТЕКУЩУЮ неделю: на «Месяце» и на прошлых неделях она
    /// висела под чужим окном (П3 плана 34).
    var showsGoal: Bool {
        period == .week && period.interval(containing: anchor).contains(Date())
    }

    // MARK: - Шапка и период

    /// Сегмент и дата окна в начале прокрутки: уходят вверх вместе со сводкой,
    /// не режут карточки пополам и оставляют шапку листа единой высоты.
    var periodControls: some View {
        VStack(spacing: Theme.Space.gap) {
            Picker("", selection: segment) {
                ForEach(ItogiSegment.allCases) { item in
                    Text(item.title).tag(item)
                }
            }
            .pickerStyle(.segmented)
            .accessibilityLabel(Text("Период"))
            if !isFirstRun {
                if lifetime {
                    lifetimeSince
                } else {
                    windowNotice
                    periodNavigator
                }
            }
        }
    }

    func push(_ route: ItogiRoute) { path.append(route) }

    /// «Поделиться» и выгрузка — слева от «Готово».
    @ViewBuilder
    func headerActions(summary: PeriodSummary) -> some View {
        if !isFirstRun, lifetime, env.trip.isLifetimeTrusted {
            headerIcon(Icon.export, label: String(localized: "Поделиться итогами")) { shareLifetime() }
        }
        if !isFirstRun, !lifetime, !summary.isEmpty {
            // Выгрузка — часть автодневника и закрыта тем же флагом, что
            // расходы (tripExpensesShown).
            if AppConfig.tripExpensesShown, env.showsCarLog(.export) {
                Menu {
                    Button("Выгрузить период — CSV", systemImage: "tablecells") {
                        export(.csv, summary: summary)
                    }
                    Button("Выгрузить период — PDF", systemImage: "doc.richtext") {
                        export(.pdf, summary: summary)
                    }
                } label: {
                    Group {
                        if exporting { ProgressView() } else { Image(systemName: "ellipsis.circle") }
                    }
                    .font(.ui(19, .semibold))
                    .foregroundStyle(Theme.accent)
                    .tapTarget()
                }
                .accessibilityLabel(Text("Выгрузить период"))
            }
            headerIcon(Icon.export, label: String(localized: "Поделиться итогами")) { share(summary: summary) }
        }
    }

    private func headerIcon(_ symbol: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.ui(19, .semibold))
                .foregroundStyle(Theme.accent)
                .tapTarget()
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(Text(label))
    }

    // MARK: - Окно периода

    @ViewBuilder
    func periodBody(_ itogi: ItogiScreen) -> some View {
        if itogi.summary.isEmpty {
            emptyPeriodState
        } else {
            periodHero(itogi)
            if let day = selectedDay {
                dayGroups(itogi, day: day)
            } else {
                periodGroups(itogi)
            }
        }
    }

    // MARK: - Страницы

    @ViewBuilder func destination(_ route: ItogiRoute) -> some View {
        switch route {
        case .trips: tripsPage
        case .archive: archivePage
        case .calendar:
            ItogiCalendarPage(days: env.trip.days) { day in pick(day: day) }
        case .rating:
            RatingDetailSheet(summary: current.summary,
                              period: period,
                              interval: period.interval(containing: anchor),
                              anchor: anchor,
                              pushed: true,
                              externalPath: $path)
        case .commute(let route):
            CommuteDetailSheet(summary: route.summary, pushed: true)
        case .road(let kind):
            RoadHabitPage(payload: payload(kind, current))
        case .shifts: shiftsPage
        case .method: ItogiMethodPage()
        case .sections:
            ScrollView {
                ItogiRowGroup(items: sectionItems())
                    .padding(Theme.Space.edge)
            }
            .navigationPageChrome()
            .navigationTitle("Все разделы")
            .navigationBarTitleDisplayMode(.inline)
        case .expenses: expensesPage
        case .expensesJournal: EnergyJournalPage()
        case .expensesSettings: EnergySettingsPage()
        case .trip(let id):
            if let record = env.trip.history.first(where: { $0.id == id }) {
                TripDetailContent(record: record,
                                  onRoute: onRoute.map { route in
                                      { coord, name in dismiss(); route(coord, name) }
                                  },
                                  onOpenPass: { push(.pass(trip: id, pass: $0.id)) })
                    .navigationTitle(Formatting.tripTitle(record.startedAt))
                    .navigationBarTitleDisplayMode(.inline)
            }
        case .iconGallery:
            #if DEBUG
            ItogiIconGallery()
                .navigationTitle(Text(verbatim: "Значки «Итогов»"))
                .navigationBarTitleDisplayMode(.inline)
            #else
            EmptyView()
            #endif
        case .pass(let tripID, let passID):
            if let record = env.trip.history.first(where: { $0.id == tripID }),
               let pass = record.passed.first(where: { $0.id == passID }) {
                PassDetailView(pass: pass, track: record.trackPoints, record: record)
            }
        }
    }

    /// День из календаря выбирается на главном листе: окно — то, где он лежит.
    func pick(day: Date) {
        let start = Calendar.current.startOfDay(for: day)
        path = NavigationPath()
        withMotion(Motion.standard) {
            autoShifted = false
            lifetime = false
            if period.interval(containing: anchor).contains(start) {
                selectedDay = start
            } else {
                pendingDay = start
                anchor = start
            }
        }
    }

    #if DEBUG
    /// Скриншот-автоматизация: открыть вложенные экраны и страницы (с паузой —
    /// sheet поверх ещё анимирующегося sheet молча не показывается).
    /// `-itogiPage trips|lifetime|shifts|archive|calendar|jams|overLimit|icons|sections|method`.
    func debugOpen() {
        let args = ProcessInfo.processInfo.arguments
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.9) {
            if args.contains("-showMonth") { period = .month }
            if args.contains("-showLifetime") { lifetime = true }
            if args.contains("-showDay"), let first = current.trips.first {
                selectedDay = Calendar.current.startOfDay(for: first.startedAt)
            }
            if args.contains("-openFirstTrip"), let first = env.trip.history.first {
                path = NavigationPath([ItogiRoute.trips, .trip(first.id)])
            }
            if args.contains("-openLongestTrip"),
               let longest = env.trip.history.max(by: { $0.distanceMeters < $1.distanceMeters }) {
                path = NavigationPath([ItogiRoute.trips, .trip(longest.id)])
            }
            if args.contains("-scrollHistory") { path = NavigationPath([ItogiRoute.trips]) }
            if let index = args.firstIndex(of: "-itogiPage"), index + 1 < args.count {
                switch args[index + 1] {
                case "trips": path = NavigationPath([ItogiRoute.trips])
                case "lifetime": lifetime = true
                case "archive": path = NavigationPath([ItogiRoute.archive])
                case "calendar": path = NavigationPath([ItogiRoute.calendar])
                case "jams": path = NavigationPath([ItogiRoute.road(.jams)])
                case "overLimit": path = NavigationPath([ItogiRoute.road(.overLimit)])
                case "shifts": path = NavigationPath([ItogiRoute.shifts])
                case "expenses": path = NavigationPath([ItogiRoute.expenses])
                case "icons": path = NavigationPath([ItogiRoute.iconGallery])
                case "sections": path = NavigationPath([ItogiRoute.sections])
                case "method": path = NavigationPath([ItogiRoute.method])
                default: break
                }
            }
            if args.contains("-showRatingInfo") { path = NavigationPath([ItogiRoute.rating]) }
            if args.contains("-showRingsCalendar") || args.contains("-scrollCalendar") {
                path = NavigationPath([ItogiRoute.calendar])
            }
            if args.contains("-showSavingsInfo") || args.contains("-showFines") {
                finesRequest = FinesRequest(window: .period(period, anchor), tab: .possible,
                                            periodRisk: current.summary.fineRisk)
            }
            if args.contains("-showReceivedFines") { finesRequest = FinesRequest(tab: .received) }
            if args.contains("-showPeriodMap") { openMap(focus: nil) }
            if args.contains("-showAllTrips") { path = NavigationPath([ItogiRoute.archive]) }
            if args.contains("-showCommute"), let first = env.commute.first {
                path = NavigationPath([ItogiRoute.commute(CommuteRoute(summary: first))])
            }
            if args.contains("-showRoads") { path = NavigationPath([ItogiRoute.road(.jams)]) }
            if args.contains("-shareStats") {
                share(summary: TripHistory.summary(days: env.trip.days, history: env.trip.history,
                                                  period: period, anchor: anchor))
            }
        }
    }
    #endif
}

/// Слепок данных для полноэкранной карты: собирается в момент тапа, чтобы sheet
/// не пересобирался за спиной при изменении периода.
struct PeriodMapPayload: Identifiable {
    let id = UUID()
    let data: PeriodMapData
    let focus: PassMarker?
}

// MARK: - Живая поездка

/// Одна строка над сегментом: «Поездка идёт · 19 мин за рулём · 8,6 км ·
/// 2 камеры». Не нажимается — действия у неё нет. Отдельная вью: метрики
/// поездки меняются каждый тик, а в body листа это пересчитывало бы сводку.
private struct LiveTripRow: View {
    @Environment(AppEnvironment.self) var env

    var body: some View {
        // Минуты за рулём — раз в 30 секунд; километры и камеры приходят сами.
        TimelineView(.periodic(from: .now, by: 30)) { _ in
            let trip = env.trip
            ListRow(item: ListRowItem(
                id: "live", symbol: "record.circle", title: String(localized: "Поездка идёт"),
                caption: caption(trip)))
                .statCard(padding: 0)
        }
    }

    private func caption(_ trip: TripStats) -> String {
        var parts = [Formatting.unbreakable(Formatting.duration(trip.movingSeconds)) + " "
                     + String(localized: "за рулём"),
                     Formatting.distance(trip.distanceMeters)]
        if trip.camerasPassed > 0 {
            parts.append("\(trip.camerasPassed)\u{00A0}" + Formatting.camerasLabel(trip.camerasPassed))
        }
        return parts.joined(separator: " · ")
    }
}

// MARK: - За всё время: факты по дневным итогам

/// Пробег, время за рулём, поездки и первый день — из одного источника,
/// дневных итогов: записи чистятся, дни нет, и числа героя сходятся друг с
/// другом и с календарём.
nonisolated struct ItogiLifetimeFacts: Equatable, Sendable {
    let distanceMeters: Double
    let movingDuration: TimeInterval
    let trips: Int
    let firstDay: Date?

    static func make(days: [TripDay]) -> ItogiLifetimeFacts {
        let driven = days.filter { $0.trips > 0 }
        return ItogiLifetimeFacts(distanceMeters: driven.reduce(0) { $0 + $1.distanceMeters },
                                  movingDuration: driven.reduce(0) { $0 + $1.movingDuration },
                                  trips: driven.reduce(0) { $0 + $1.trips },
                                  firstDay: driven.map(\.day).min())
    }

    @concurrent
    static func build(days: [TripDay]) async -> ItogiLifetimeFacts {
        make(days: days)
    }
}
