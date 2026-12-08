//
//  PassMapSheet.swift
//  RadarMap
//
//  Проезд камеры — нижний уровень разбора рейтинга и конец цепочки
//  «рейтинг → поездка → камера». Экран отвечает на три вопроса, которые
//  водитель задаёт именно здесь: с какой скоростью я её прошёл, во сколько
//  это обошлось (баллы и штраф) и что было бы, проедь я в лимите.
//
//  Каркас 7/7б: карточка-ответ без вложенной цветной панели — скорость
//  цветом вердикта, тег «+28 км/ч», знак лимита; «Чего стоило» — строки
//  одной группы, «Пришёл / Не пришёл» — две равные тихие капсулы
//  (`PillButton`), ни одна не выглядит выбранной. Если приложение
//  промолчало (`silent == true`, факт из поездки) — это первая строка экрана
//  с жалобой; nil — неизвестно (запись старше поля или оповещение было), и
//  тогда жалоба — тихой кнопкой внизу, без утверждения «промолчало».
//

import SwiftUI
import MapKit

/// Содержимое без своей навигации: уровнем стека из «Итогов», разбора
/// рейтинга, детали поездки и «Штрафов» — один и тот же экран.
struct PassDetailView: View {
    let pass: PassedCamera
    /// Трек поездки вокруг камеры — виден контекст: откуда ехал и куда.
    var track: [TrackPoint] = []
    /// Поездка, в которой был проезд: из неё считаются снятые баллы.
    var record: TripRecord? = nil
    /// Контекст периода. Без него «а если бы» отвечает только про поездку.
    var days: [TripDay] = []
    var interval: DateInterval? = nil
    var period: StatsPeriod? = nil

    @Environment(AppEnvironment.self) private var env
    /// Уже второй лист подряд (разбор рейтинга): форма — уровнем стека.
    @Environment(\.fineEntryInStack) private var formInStack
    @State private var appeared = false
    /// Просмотр экрана считается один раз, не на каждый возврат из «Как считаем».
    @State private var noted = false
    @State private var isSendingMissed = false
    @State private var missedSent = false
    /// «А если бы» — из .task, не из body: пересчёт рейтинга периода не должен
    /// попадать в кадры анимации появления.
    @State private var whatIf: (tripScore: Int, periodRating: Int?, currentRating: Int?)?
    /// Развёрнутая карта проезда.
    @State private var showsFullMap = false
    @State private var showsMethod = false
    /// «Пришёл» — форма постановления, сверенная с этим проездом: листом или,
    /// во втором листе подряд, уровнем стека (`pushedEntry`).
    @State private var entry: FineEntryRequest?
    @State private var pushedEntry: FineEntryRequest?

    init(pass: PassedCamera, track: [TrackPoint] = [], record: TripRecord? = nil,
         days: [TripDay] = [], interval: DateInterval? = nil, period: StatsPeriod? = nil) {
        self.pass = pass
        self.track = track
        self.record = record
        self.days = days
        self.interval = interval
        self.period = period
    }

    /// Проезд как он сейчас в истории: `pass` — слепок, а отметки штрафа
    /// («Не пришёл», внесённое постановление) экран обязан показать сразу.
    private var live: PassedCamera {
        guard let tripID = record?.id,
              let stored = env.trip.history.first(where: { $0.id == tripID }),
              let found = stored.passed.first(where: { $0.id == pass.id })
        else { return pass }
        return found
    }

    private var honestyColor: Color {
        PassStyle.color(speed: pass.speedKmh, limit: pass.limitKmh)
    }

    /// Превышение относительно лимита дороги; nil — лимит неизвестен и судить
    /// о нарушении мы не вправе.
    private var overKmh: Double? { pass.overLimitKmh }

    private var penalty: Double { overKmh.map { DrivingScore.penaltyPoints(overKmh: $0) } ?? 0 }
    private var fine: Double { overKmh.map { FineSchedule.fine(overKmh: $0) } ?? 0 }

    var body: some View {
        let current = live
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                // Промолчали — главный факт экрана (7б): первой строкой.
                if pass.silent == true { silentCard }
                map
                answerCard
                costSection(current)
                // «А если бы в лимите» — когда проезд снял баллы: это и есть
                // ответ на «за что −8», а не справка.
                if penalty > 0 { whatIfCard }
                RowGroup(items: [ListRowItem(
                    id: "method", symbol: "info.circle.fill",
                    title: String(localized: "Как мы считаем скорость"),
                    action: { showsMethod = true })])
                if pass.silent != true { complaint }
            }
            .padding(16)
        }
        .backport.scrollEdgeEffectStyle(.hard, for: .top)
        .background(Theme.background)
        .navigationTitle("Проезд камеры")
        .navigationBarTitleDisplayMode(.inline)
        .navigationDestination(isPresented: $showsMethod) { methodPage }
        .navigationDestination(item: $pushedEntry) { FineEntrySheet(request: $0, pushed: true) }
        .onAppear {
            guard !noted else { return }
            noted = true
            env.usage.noteScreen("pass")
        }
        .sheet(isPresented: $showsFullMap) {
            // Своего экрана карты не заводим: PeriodMapSheet уже интерактивен,
            // умеет фокус на камере и карточку места. Здесь он получает ровно
            // один трек и один маркер — этого проезда.
            PeriodMapSheet(data: fullMapData, focus: fullMapMarker)
        }
        .sheet(item: $entry) { FineEntrySheet(request: $0) }
        .task {
            guard let record, pass.limitKmh != nil,
                  let tripScore = RatingBreakdown.tripScoreIfClean(pass: pass, record: record)
            else { return }
            let periodRating = interval.flatMap { window in
                RatingBreakdown.ratingIfClean(pass: pass, record: record,
                                              days: days, in: window)
            }
            let current = interval.map { TripDayBook.summary(days, in: $0).rating } ?? nil
            whatIf = (tripScore, periodRating, current)
        }
        .onAppear {
            withMotion(.spring(duration: 0.6, bounce: 0.2).delay(0.5)) {
                appeared = true
            }
        }
    }

    // MARK: Карта

    /// Мини-карта — витрина, но не тупик: тап разворачивает её в настоящую
    /// карту проездов. Тап ловит кнопка ОТДЕЛЬНЫМ слоем поверх снимка.
    private var map: some View {
        mapCanvas
            .overlay {
                Button { showsFullMap = true } label: {
                    Color.clear.contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle(.card))
                .accessibilityLabel(String(localized: "Открыть карту проезда"))
                .accessibilityAddTraits(.isButton)
            }
            // Значок «развернуть» — сплошной круг, как все круги над картой;
            // нажатий не перехватывает: работает вся площадь снимка.
            .overlay(alignment: .topTrailing) {
                Image(systemName: "arrow.up.left.and.arrow.down.right")
                    .font(.rounded(15, .bold))
                    .foregroundStyle(Theme.textPrimary)
                    .controlCircle(size: 36)
                    .padding(12)
                    .allowsHitTesting(false)
            }
    }

    /// Снимок, а не живая карта (6.7). Кадр — участок трека у камеры, а не
    /// вся поездка: на 20 км камера была бы точкой.
    private var mapCanvas: some View {
        MapPictureView(key: "pass:\(pass.id.uuidString)", picture: passPicture, height: 200)
            .clipShape(RoundedRectangle(cornerRadius: Theme.cornerLarge, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: Theme.cornerLarge, style: .continuous)
                .stroke(Theme.stroke, lineWidth: 1))
            .allowsHitTesting(false)
    }

    private var passPicture: MapPicture {
        var picture = MapPicture()
        let near: [TrackPoint]
        if let camera = pass.coordinate {
            near = track.filter {
                GeoMath.fastDistance($0.lat, $0.lon, camera.latitude, camera.longitude)
                    <= AppConfig.passPictureTrackMeters
            }
        } else {
            near = track
        }
        let line = near.count >= 2 ? near : track
        if line.count >= 2 {
            picture.lines = [.init(coordinates: line.map {
                CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon)
            }, color: Theme.route, width: 4.5, casing: Theme.routeCasing, casingWidth: 8)]
        }
        if let camera = pass.coordinate {
            // Цифра — цветом фона: ночью заливки состояний светлые, белая
            // цифра на «на грани» не читалась (как в детали поездки).
            picture.dots.append(.init(coordinate: camera, diameter: 30, fill: honestyColor,
                                      ringWidth: 2.5, label: "\(Int(pass.speedKmh.rounded()))",
                                      labelColor: Theme.background))
        }
        return picture
    }

    /// Маркер этого проезда для развёрнутой карты: тот же вердикт, что у тега.
    private var fullMapMarker: PassMarker? {
        guard let coordinate = pass.coordinate else { return nil }
        let verdict = pass.verdict
        return PassMarker(cameraID: pass.cameraID, lat: coordinate.latitude,
                          lon: coordinate.longitude,
                          location: pass.location.isEmpty ? pass.kind.displayName : pass.location,
                          times: 1, overTimes: verdict == .over ? 1 : 0,
                          maxSpeedKmh: pass.speedKmh, limitKmh: pass.limitKmh,
                          edgeTimes: verdict == .edge ? 1 : 0)
    }

    private var fullMapData: PeriodMapData {
        PeriodMapData(tracks: track.count >= 2 ? [track] : [],
                      markers: fullMapMarker.map { [$0] } ?? [])
    }

    // MARK: Приложение промолчало (7б)

    /// Молчание о настоящей камере — худшая из наших ошибок. Здесь весь
    /// контекст уже известен — остаётся одно касание.
    private var silentCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            CardHeader(symbol: "speaker.slash.fill",
                       title: String(localized: "Приложение промолчало об этой камере"),
                       caption: missedSent ? nil
                           : String(localized: "Скажите — приложим место, скорость и лимит"))
            missedAction(style: .accent)
        }
        .statCard()
    }

    /// Жалоба для проезда без пометки «промолчало»: тихо, внизу — знать
    /// наверняка, что промолчали, мы не можем.
    private var complaint: some View {
        VStack(alignment: .leading, spacing: 8) {
            if !missedSent {
                Text("Что-то не так с этим проездом?")
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textSecondary)
                    .padding(.horizontal, 4)
            }
            missedAction(style: .quiet)
        }
    }

    @ViewBuilder private func missedAction(style: PillButton.Style) -> some View {
        if missedSent {
            Label(String(localized: "Спасибо — разберёмся"), systemImage: "checkmark.circle.fill")
                .font(.rounded(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
                .padding(.horizontal, 4)
        } else {
            PillButton(title: isSendingMissed ? String(localized: "Отправляем…")
                                              : String(localized: "Не предупредила о камере"),
                       systemImage: isSendingMissed ? nil : "speaker.slash", style: style, fill: true,
                       isBusy: isSendingMissed) {
                sendMissedAlert()
            }
            .overlay(alignment: .leading) {
                if isSendingMissed {
                    ProgressView().controlSize(.small).padding(.leading, 16)
                }
            }
        }
    }

    private func sendMissedAlert() {
        guard !isSendingMissed else { return }
        isSendingMissed = true
        Task {
            _ = await env.feedback.reportMissedAlert(
                pass: pass,
                dbVersion: env.cameras.dbVersion)
            isSendingMissed = false
            // Очередь оффлайна — тоже успех: жалоба уйдёт, когда появится сеть.
            withMotion(Motion.standard) { missedSent = true }
        }
    }

    // MARK: Ответ экрана — одна карточка

    /// Место, когда, и ряд «знак · скорость · тег». Цвет вердикта — у самой
    /// цифры, без покрашенной панели внутри карточки (аудит, окно 7).
    private var answerCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(pass.location.isEmpty ? pass.kind.displayName : pass.location)
                    .font(.rounded(19, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                Text("\(pass.kind.displayName) · \(Formatting.dateAndClock(pass.date, .dateTime.weekday(.abbreviated).day().month(.abbreviated)))")
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textTertiary)
            }
            HStack(spacing: 12) {
                if let limit = pass.limitKmh {
                    SpeedLimitSign(limit: limit, diameter: 36)
                }
                // Десятые у границы вердикта (PassVerdict.speedText).
                Text(String(format: String(localized: "%@ км/ч"),
                            PassVerdict.speedText(speedKmh: pass.speedKmh, limitKmh: pass.limitKmh)))
                    .font(.numeral(30, .heavy).monospacedDigit())
                    .foregroundStyle(honestyColor)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                StatusTag(title: verdictTag, level: pass.verdict.level)
                    .fixedSize()
                Spacer(minLength: 0)
            }

            // «На грани» словами: штрафа нет, а балл снят — и сколько до штрафа.
            if pass.verdict == .edge, let over = overKmh,
               let shown = PassVerdict.excessText(speedKmh: pass.speedKmh, limitKmh: pass.limitKmh) {
                note(edgeExplanation(over: over, shown: shown))
            }

            // Пол фиксации сработал — говорим об этом вслух. Молча поднятый
            // лимит выглядит как «приложение перепутало знак».
            if pass.limitWasFloored, let road = pass.roadLimitKmh, let limit = pass.limitKmh {
                note(String(format: String(localized:
                    "На дороге знак %lld, но камеры в городе фиксируют от %lld — считаем по %lld."),
                    road, limit, limit))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statCard()
        .opacity(appeared ? 1 : 0)
        .offset(y: appeared ? 0 : 18)
    }

    private func note(_ text: String) -> some View {
        Text(text)
            .font(.rounded(12))
            .foregroundStyle(Theme.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }

    /// Тег вердикта: «+28 км/ч» у штрафа, слово — у остальных состояний.
    private var verdictTag: String {
        if pass.verdict == .over,
           let shown = PassVerdict.excessText(speedKmh: pass.speedKmh, limitKmh: pass.limitKmh) {
            return String(format: String(localized: "+%@ км/ч"), shown)
        }
        return pass.verdict.word
    }

    /// «+5 км/ч: штрафа обычно нет, но балл снят — ещё +1 км/ч, и это штраф.»
    /// `over` — точное превышение (по нему судят), `shown` — оно же на экране.
    private func edgeExplanation(over: Double, shown: String) -> String {
        let toFine = max(1, Int(FineSchedule.toleranceKmh - over) + 1)
        return String(format: String(localized: "+%1$@ км/ч: штрафа обычно нет, но балл снят — ещё +%2$lld км/ч, и это штраф."),
                      shown, toFine)
    }

    // MARK: Чего стоило

    /// Две цены одного проезда — баллы и деньги — строками одной группы.
    @ViewBuilder private func costSection(_ current: PassedCamera) -> some View {
        if pass.verdict != .unknown {
            VStack(alignment: .leading, spacing: 14) {
                GroupTitle(title: String(localized: "Чего стоило"))
                VStack(spacing: 0) {
                    if penalty > 0 {
                        RowContent(symbol: Icon.ratingPending,
                                   title: String(localized: "Снято с балла поездки"),
                                   value: "−\(Int(penalty))")
                            .rowPadding()
                    }
                    if fine > 0 {
                        if penalty > 0 { RowDivider() }
                        if pass.limitIsCertain {
                            fineRow(current)
                        } else {
                            // Сумма в сумах по догадке о классе дороги была бы
                            // ложью про деньги (TripRecord.limitIsCertain).
                            RowContent(symbol: Icon.fines, title: String(localized: "Штраф"),
                                       caption: String(localized: "лимит предположен — сумму не называем"))
                                .rowPadding()
                        }
                    }
                    if penalty == 0 && fine == 0 {
                        RowContent(symbol: "checkmark.circle",
                                   title: String(localized: "Ничего: проезд в лимите"),
                                   titleWeight: .regular)
                            .rowPadding()
                    }
                }
                .statCard(padding: 0, radius: Theme.cornerMedium)
            }
        }
    }

    /// Штраф: оценка первой фиксации со ступенью, потом судьба — тем же
    /// путём, что на экране «Штрафы»: «Пришёл» открывает форму, сверенную с
    /// этим проездом; «Не пришёл» убирает сумму из всех сводок.
    private func fineRow(_ current: PassedCamera) -> some View {
        let outcome = current.fineOutcome
        let brv = Int((fine / FineSchedule.brv).rounded())
        let shown = PassVerdict.excessText(speedKmh: pass.speedKmh, limitKmh: pass.limitKmh) ?? ""
        let estimate = String(format: String(localized: "оценка первой фиксации: +%1$@ км/ч — %2$lld БРВ"),
                              shown, brv)
        let title: String
        let caption: String
        let value: String
        let tint: Color
        switch outcome {
        case .pending:
            title = String(localized: "Штраф")
            caption = estimate
            value = "≈\u{00A0}" + Formatting.money(fine)
            tint = Theme.danger
        case .paid:
            title = String(localized: "Штраф пришёл")
            caption = current.fineAmount != nil ? String(localized: "сумма из постановления") : estimate
            value = current.fineAmount.map { FineFormat.money($0) } ?? "≈\u{00A0}" + Formatting.money(fine)
            tint = Theme.textPrimary
        case .dismissed:
            title = String(localized: "Штраф не пришёл")
            caption = String(localized: "в суммы не входит")
            value = "≈\u{00A0}" + Formatting.money(fine)
            tint = Theme.textTertiary
        }
        let hasFooter = current.fineReceiptID != nil || record != nil
        return VStack(alignment: .leading, spacing: 0) {
            if hasFooter {
                RowContent(symbol: Icon.fines, title: title, caption: caption,
                           value: value, valueTint: tint)
                    .rowHead()
            } else {
                RowContent(symbol: Icon.fines, title: title, caption: caption,
                           value: value, valueTint: tint)
                    .rowPadding()
            }
            if current.fineReceiptID != nil {
                // Сверен с постановлением: судьбу правит экран «Штрафы» —
                // там же сумма, срок и оплата.
                RowFooter {
                    Text("Постановление внесено — в «Штрафах»")
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textSecondary)
                }
            } else if let record {
                RowFooter { fineActions(outcome, tripID: record.id) }
            }
        }
    }

    @ViewBuilder
    private func fineActions(_ outcome: PassedCamera.FineOutcome, tripID: Double) -> some View {
        switch outcome {
        case .pending:
            // Две равные кнопки: ни одна не выглядит уже выбранной.
            HStack(spacing: 8) {
                PillButton(title: String(localized: "Пришёл"), fill: true) {
                    openEntry(tripID: tripID)
                }
                .accessibilityLabel(Text("Штраф пришёл: внести постановление"))
                PillButton(title: String(localized: "Не пришёл"), style: .quiet, fill: true) {
                    setOutcome(.dismissed, tripID: tripID)
                }
                .accessibilityLabel(Text("Отметить: штраф не пришёл"))
            }
        case .paid:
            // «Пришёл» кнопкой без постановления (старые отметки) — внести.
            HStack(spacing: 8) {
                PillButton(title: String(localized: "Внести постановление"), fill: true) {
                    openEntry(tripID: tripID)
                }
                PillButton(title: String(localized: "Вернуть"), style: .quiet) {
                    setOutcome(.pending, tripID: tripID)
                }
                .accessibilityLabel(Text("Вернуть штраф в сумму"))
            }
        case .dismissed:
            PillButton(title: String(localized: "Вернуть"), style: .quiet) {
                setOutcome(.pending, tripID: tripID)
            }
            .accessibilityLabel(Text("Вернуть штраф в сумму"))
        }
    }

    /// Форма листом; во втором листе подряд — уровнем стека, третьим листом
    /// форма не бывает.
    private func openEntry(tripID: Double) {
        let request = FineEntryRequest(pass: pass, tripID: tripID)
        if formInStack { pushedEntry = request } else { entry = request }
    }

    private func setOutcome(_ outcome: PassedCamera.FineOutcome, tripID: Double) {
        withMotion(Motion.standard) {
            env.trip.setFineOutcome(outcome, passID: pass.id, tripID: tripID)
        }
    }

    // MARK: А если бы в лимите

    /// Цена вопроса в тех же единицах, что и весь разбор. Считается по той же
    /// лестнице баллов, что и сам рейтинг, — это не «прогноз», а проверяемая
    /// арифметика на уже случившихся данных. Числа готовит .task.
    @ViewBuilder private var whatIfCard: some View {
        if let record, let limit = pass.limitKmh, let whatIf {
            VStack(alignment: .leading, spacing: 12) {
                CardHeader(title: String(localized: "А если бы в лимите"),
                           caption: String(format: String(localized: "Пройди вы эту камеру на %lld км/ч:"), limit))
                if let score = record.score {
                    whatIfRow(title: String(localized: "балл поездки"),
                              from: Int(score.rounded()), to: whatIf.tripScore)
                }
                if let periodRating = whatIf.periodRating, let period {
                    whatIfRow(title: String(format: String(localized: "рейтинг %@"),
                                            period.caption),
                              from: whatIf.currentRating ?? periodRating, to: periodRating)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .statCard()
        }
    }

    private func whatIfRow(title: String, from: Int, to: Int) -> some View {
        HStack(spacing: 12) {
            Text(title)
                .font(.rounded(15))
                .foregroundStyle(Theme.textSecondary)
            Spacer(minLength: 8)
            Text("\(from)")
                .font(.rounded(15, .bold).monospacedDigit())
                .foregroundStyle(Theme.textTertiary)
            Image(systemName: "arrow.right")
                .font(.rounded(12, .bold))
                .foregroundStyle(Theme.textTertiary)
            Text("\(to)")
                .font(.numeral(19, .heavy).monospacedDigit())
                .foregroundStyle(Theme.textPrimary)
        }
        .accessibilityElement(children: .combine)
    }

    // MARK: Как считаем

    private var methodPage: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text("Берём минимальную скорость в зоне 80 м перед камерой — так же, как измеряет она сама. Разгон сразу после проезда в расчёт не идёт.")
                    .font(.rounded(15))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                Text("Лимит дороги — из OpenStreetMap, но ниже 60 км/ч мы по нему не судим: камеры в городе с меньшей скорости не фиксируют. Штраф — оценка первой фиксации: повторность нарушений и допуски конкретной камеры нам неизвестны.")
                    .font(.rounded(15))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .statCard()
            .padding(16)
        }
        .background(Theme.background)
        .navigationTitle("Как мы считаем скорость")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Шит-обёртка

/// Проезд отдельным листом — для входов без своего стека (превью).
struct PassMapSheet: View {
    let pass: PassedCamera
    var track: [TrackPoint] = []
    var record: TripRecord? = nil

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            PassDetailView(pass: pass, track: track, record: record)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Готово") { dismiss() }
                    }
                }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }
}
