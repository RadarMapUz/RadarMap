//
//  TripDetailSheet.swift
//  RadarMap
//
//  Деталь поездки (каркас 08.12, окна 6, 6б): сколько, карта трека с
//  проездами камер, балл с арифметикой, камеры одним списком, скорость по
//  маршруту, остановки и шеринг-карточка для мессенджеров.
//

import SwiftUI
import MapKit
import CoreLocation
import Charts

// MARK: - Общие помощники стиля проездов

enum PassStyle {
    /// Состояние проезда. Лимит известен — считает Theme.speedLevel (одно
    /// правило на HUD телефона, панель CarPlay, Итоги и эти строки); лимита
    /// нет — падаем на универсальные пороги города/трассы.
    ///
    /// Цвет и глиф берутся ОТСЮДА оба, а не считаются каждый по-своему:
    /// второй носитель состояния имеет смысл, только пока он говорит то же
    /// самое, что первый.
    static func level(speed: Double, limit: Int?) -> Theme.Level {
        // Лимит известен — три состояния проезда (PassVerdict): границы у
        // штрафной ступени и лестницы баллов, как в итогах и календаре.
        if limit != nil {
            return PassVerdict.of(speedKmh: speed, limitKmh: limit).level
        }
        switch speed {
        case ..<90:    return .normal
        case 90..<110: return .attention
        default:       return .alarm
        }
    }

    static func color(speed: Double, limit: Int?) -> Color {
        Theme.role(level(speed: speed, limit: limit))
    }

    /// Глиф состояния; nil — норма, значок не нужен (см. Theme.symbol).
    static func symbol(speed: Double, limit: Int?) -> String? {
        Theme.symbol(level(speed: speed, limit: limit))
    }
}

/// Строка «пройденная камера» — используется в Итогах и в деталке поездки.
struct PassRow: View {
    let pass: PassedCamera
    /// Стрелка-подсказка: тап по строке открывает карту проезда.
    var showsChevron = false
    /// «риск ≈ …» у строки. Камера со штрафом в поездке одна — сумма уже
    /// стоит отдельной строкой над списком (34: та же цифра второй раз).
    var showsRisk = true
    /// Сколько этот проезд снял с балла поездки; nil — ничего.
    var points: Int? = nil

    var body: some View {
        HStack(spacing: RowMetrics.gap) {
            CameraIcon(kind: pass.kind, side: 30)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(pass.location.isEmpty ? pass.kind.displayName : pass.location)
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(2)
                Text(points.map { Formatting.clock(pass.date) + " · "
                        + String(format: String(localized: "%@ к баллу"), "−\($0)") }
                     ?? Formatting.clock(pass.date))
                    .font(.ui(15))
                    .foregroundStyle(Theme.textSecondary)
            }
            Spacer(minLength: Theme.Space.gap)
            // Мини-знак лимита — сразу видно, честно проехал или нет.
            if let limit = pass.limitKmh {
                SpeedLimitSign(limit: limit, diameter: 26)
            }
            VStack(alignment: .trailing, spacing: Theme.Space.tight) {
                // Округление, а не усечение: тот же проезд открывается на
                // экране «Проезд камеры», и две разные цифры об одной скорости
                // выглядят как ошибка приложения.
                HStack(spacing: Theme.Space.tight) {
                    // Глиф состояния — второй носитель рядом с цветом: красный
                    // и зелёный при дейтеранопии сливаются (см. Theme.symbol).
                    if let symbol = PassStyle.symbol(speed: pass.speedKmh, limit: pass.limitKmh) {
                        Image(systemName: symbol).font(.ui(12, .bold))
                    }
                    // Десятые у границы (PassVerdict.speedText): «65» бывало и
                    // жёлтым, и красным.
                    Text(String(format: String(localized: "%@ км/ч"),
                                PassVerdict.speedText(speedKmh: pass.speedKmh, limitKmh: pass.limitKmh)))
                        .font(.ui(15, .bold))
                }
                .foregroundStyle(PassStyle.color(speed: pass.speedKmh, limit: pass.limitKmh))
                // Превышение попало в штрафную ступень — показываем цену
                // вопроса; судьбу штрафа (пришёл / не пришёл) — как отметили
                // на экране возможных штрафов.
                if let limit = pass.limitKmh {
                    let fine = FineSchedule.fine(overKmh: pass.speedKmh - Double(limit))
                    if fine > 0, showsRisk || pass.fineOutcome != .pending {
                        switch pass.fineOutcome {
                        case .pending:
                            // У одного проезда — «штраф ≈» (аудит 05.11, п. 3).
                            Text(String(format: String(localized: "штраф ≈ %@"),
                                        Formatting.money(fine)))
                                .font(.ui(12, .semibold))
                                .foregroundStyle(Theme.danger)
                        case .paid:
                            Text(String(localized: "штраф пришёл"))
                                .font(.ui(12, .semibold))
                                .foregroundStyle(Theme.warning)
                        case .dismissed:
                            Text(String(localized: "штраф не пришёл"))
                                .font(.ui(12, .regular))
                                .foregroundStyle(Theme.textTertiary)
                        }
                    }
                }
            }
            if showsChevron {
                Image(systemName: "chevron.right")
                    .font(.ui(12, .semibold))
                    .foregroundStyle(Theme.textTertiary)
            }
        }
        // Без своей карточки: строки лежат в общей (passCard) — тень на
        // каждой строке пересчитывалась при прокрутке (6.5).
        .padding(.horizontal, RowMetrics.horizontal).padding(.vertical, RowMetrics.vertical)
    }
}

/// Кнопка-строка проезда: если координата камеры сохранена — тап открывает
/// карту проезда; у старых записей без координат остаётся простая строка.
struct PassRowButton: View {
    let pass: PassedCamera
    var onTap: ((PassedCamera) -> Void)?
    var showsRisk = true
    var points: Int? = nil

    var body: some View {
        if pass.coordinate != nil, let onTap {
            Button { onTap(pass) } label: {
                PassRow(pass: pass, showsChevron: true, showsRisk: showsRisk, points: points)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle(.row))
        } else {
            PassRow(pass: pass, showsRisk: showsRisk, points: points)
        }
    }
}

// MARK: - Силуэт трека (Canvas): деталка-плейсхолдер, спарклайны, шеринг-карточка

struct TrackCanvas: View {
    let points: [TrackPoint]
    var passes: [PassedCamera] = []
    var lineWidth: CGFloat = 3
    var endpointSize: CGFloat = 9

    /// Каждая N-я точка, первая и последняя — всегда. Для силуэта в 44 pt
    /// четыреста точек трека неотличимы от восьмидесяти.
    static func thinned(_ points: [TrackPoint], to limit: Int) -> [TrackPoint] {
        guard points.count > limit, limit >= 2 else { return points }
        let step = Double(points.count - 1) / Double(limit - 1)
        return (0..<limit).map { points[Int((Double($0) * step).rounded())] }
    }

    var body: some View {
        Canvas { context, size in
            guard points.count >= 2 else { return }
            let lats = points.map(\.lat), lons = points.map(\.lon)
            guard let minLat = lats.min(), let maxLat = lats.max(),
                  let minLon = lons.min(), let maxLon = lons.max() else { return }
            // Общий масштаб по обеим осям — трек не искажается.
            let midLat = (minLat + maxLat) / 2
            let lonScale = cos(midLat * .pi / 180)
            let spanLat = max(maxLat - minLat, 1e-5)
            let spanLon = max((maxLon - minLon) * lonScale, 1e-5)
            let pad = 0.12 * min(size.width, size.height)
            let scale = min((size.width - 2 * pad) / spanLon, (size.height - 2 * pad) / spanLat)

            func project(_ lat: Double, _ lon: Double) -> CGPoint {
                CGPoint(
                    x: size.width / 2 + ((lon - (minLon + maxLon) / 2) * lonScale) * scale,
                    y: size.height / 2 - (lat - midLat) * scale
                )
            }

            var path = Path()
            path.move(to: project(points[0].lat, points[0].lon))
            for p in points.dropFirst() { path.addLine(to: project(p.lat, p.lon)) }
            // Один цвет маршрута, как на всех картах приложения. Градиент
            // синий→индиго остался от старой карты Apple и спорил с маршрутом.
            context.stroke(path, with: .color(Theme.route),
                           style: StrokeStyle(lineWidth: lineWidth, lineCap: .round, lineJoin: .round))

            // Старт и финиш — как на картах (TripEndpoints): старт белый с
            // кольцом маршрута, финиш — точка маршрута с белым кольцом.
            let d = endpointSize, r = d / 2
            let start = project(points[0].lat, points[0].lon)
            let startDot = Path(ellipseIn: CGRect(x: start.x - r, y: start.y - r, width: d, height: d))
            context.fill(startDot, with: .color(Theme.onAccentFill))
            context.stroke(startDot, with: .color(Theme.route), lineWidth: max(1.5, d * 0.2))
            let end = project(points[points.count - 1].lat, points[points.count - 1].lon)
            let endDot = Path(ellipseIn: CGRect(x: end.x - r, y: end.y - r, width: d, height: d))
            context.fill(endDot, with: .color(Theme.route))
            context.stroke(endDot, with: .color(Theme.onAccentFill), lineWidth: max(1.5, d * 0.18))

            // Проезды камер — цвет по честности проезда.
            for pass in passes {
                guard let lat = pass.lat, let lon = pass.lon else { continue }
                let pt = project(lat, lon)
                let color = PassStyle.color(speed: pass.speedKmh, limit: pass.limitKmh)
                context.fill(Path(ellipseIn: CGRect(x: pt.x - 5, y: pt.y - 5, width: 10, height: 10)),
                             with: .color(color))
                context.stroke(Path(ellipseIn: CGRect(x: pt.x - 5, y: pt.y - 5, width: 10, height: 10)),
                               with: .color(Theme.onAccentFill.opacity(0.85)), lineWidth: 1.5)
            }
        }
    }
}

// MARK: - Деталка поездки

/// Связь поездки с рейтингом периода — показывается, когда деталка открыта из
/// разбора рейтинга. Без неё «−12,6» в списке вкладов и «балл 55» на этом
/// экране остаются двумя не связанными числами.
struct TripRatingContext {
    let contribution: RatingContribution
    /// «за неделю» — окно, у которого поездка отняла баллы.
    let periodCaption: String
    /// Километры всего окна: доля веса становится проверяемой.
    let periodDistance: Double
    /// Окно — для «сняла с рейтинга недели / месяца».
    var period: StatsPeriod = .week
}

/// Шит-обёртка: из истории деталка открывается ровно как раньше.
struct TripDetailSheet: View {
    @Environment(\.dismiss) private var dismiss
    let record: TripRecord
    var onRoute: ((CLLocationCoordinate2D, String) -> Void)? = nil

    @State private var selectedPass: PassedCamera?

    var body: some View {
        NavigationStack {
            TripDetailContent(record: record, onRoute: onRoute, onClose: { dismiss() }) { selectedPass = $0 }
                // Проезд — уровнем стека, а не листом поверх листа: из него
                // «Пришёл» открывает форму штрафа, и та была бы третьим листом.
                .navigationDestination(item: Binding(
                    get: { selectedPass?.id },
                    set: { if $0 == nil { selectedPass = nil } })) { id in
                    if let pass = record.passed.first(where: { $0.id == id }) {
                        PassDetailView(pass: pass, track: record.trackPoints, record: record)
                    }
                }
        }
        .presentationDetents([.large])
        .sheetChrome()
        #if DEBUG
        // Скриншот-хук: `-openFirstPass` открывает первый проезд поездки.
        .onAppear {
            guard ProcessInfo.processInfo.arguments.contains("-openFirstPass") else { return }
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) { selectedPass = record.passed.first }
        }
        #endif
    }
}

/// Содержимое детали без собственной навигации — чтобы её можно было и
/// показать листом, и втолкнуть в стек «Итогов» или разбора рейтинга.
///
/// Порядок по каркасу 08.12 (окна 6, 6б): сверху «сколько» — км, время за
/// рулём (одна длительность — movingDuration), стоянка; карта (или «Трек
/// хранится неделю»); балл с арифметикой «100 − 25 − 6 = 69» и вкладом в
/// рейтинг окна; деньги отдельной строкой; «Повторить маршрут»; камеры одним
/// списком; скорость по маршруту; остановки.
struct TripDetailContent: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(AppEnvironment.self) private var env
    let record: TripRecord
    /// Открыто из разбора рейтинга — показываем, что поездка отняла у периода.
    var rating: TripRatingContext? = nil
    var onRoute: ((CLLocationCoordinate2D, String) -> Void)? = nil
    /// Закрытие модального листа: задано — рисуем общую шапку `SheetHeader`.
    var onClose: (() -> Void)? = nil
    /// Тап по камере: лист показывает карту проезда, стек — толкает её
    /// следующим уровнем.
    var onOpenPass: ((PassedCamera) -> Void)? = nil

    @State private var shareSubject: ShareSubjectBox?
    @State private var gpxFile: ShareFilePayload?

    /// Строки снятых баллов — один разбор на экран, не на каждую строку.
    private var penalties: [DrivingScore.Penalty] {
        record.score == nil ? [] : DrivingScore.breakdown(
            passed: record.passed, trackSpeeds: record.trackPoints.map(\.speedKmh),
            score: record.score)
    }

    var body: some View {
        let items = penalties
        let scroll = ScrollView {
            ScrollViewReader { proxy in
            VStack(spacing: Theme.Space.edge) {
                factsHeader
                mapSection
                scoreCard(items)
                moneyRow
                repeatButton
                if !record.passed.isEmpty {
                    passesSection(items)
                }
                SpeedProfileChart(record: record)
                    .id("chart")
                // Во что обошлась дорога (21.4) — скрыто флагом tripExpensesShown.
                if env.showsCarLog(.expenses) {
                    TripEnergyCard(record: record)
                        .id("energy")
                }
                TripStopsSection(record: record) { dismiss() }
            }
            .padding(Theme.Space.edge)
            #if DEBUG
            .onAppear {
                // Скриншот-автоматизация: прокрутить к графику скорости.
                let args = ProcessInfo.processInfo.arguments
                let target = args.contains("-scrollEnergy") ? "energy" : "chart"
                guard args.contains("-scrollChart") || args.contains("-scrollEnergy") else { return }
                DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
                    withMotion { proxy.scrollTo(target, anchor: .top) }
                }
            }
            #endif
            }
        }
        Group {
            if let onClose {
                VStack(alignment: .leading, spacing: 0) {
                    SheetHeader(title: Text(Formatting.tripTitle(record.startedAt)), onClose: onClose) {
                        headerShareControl
                    }
                    .sheetHeaderPadding()
                    scroll
                }
                .background(Theme.background)
                .navigationTitle(Formatting.tripTitle(record.startedAt))
                .toolbar(.hidden, for: .navigationBar)
            } else {
                scroll
                    .navigationPageChrome()
                    .toolbar {
                        ToolbarItem(placement: .primaryAction) {
                            toolbarShareControl
                        }
                    }
            }
        }
        #if DEBUG
        .onAppear {
            // Скриншот-автоматизация: сразу открыть системный шэр.
            if ProcessInfo.processInfo.arguments.contains("-shareTrip") { share() }
        }
        #endif
        .sheet(item: $shareSubject) { box in
            SharePreviewSheet(subject: box.subject)
        }
        .sheet(item: $gpxFile) { payload in
            ActivityFileSheet(url: payload.url)
                .presentationDetents([.medium, .large])
        }
    }

    @ViewBuilder private var toolbarShareControl: some View {
        // Карточка — для людей, GPX — для разбора видео регистратора
        // и редакторов OSM. Трек уходит с телефона только так, руками.
        if record.hasTrack, env.showsCarLog(.export) {
            Menu {
                shareMenuItems
            } label: {
                Image(systemName: Icon.export)
            }
            .accessibilityLabel(Text("Поделиться поездкой"))
        } else {
            Button { share() } label: {
                Image(systemName: Icon.export)
            }
            .accessibilityLabel(Text("Поделиться поездкой"))
        }
    }

    @ViewBuilder private var headerShareControl: some View {
        if record.hasTrack, env.showsCarLog(.export) {
            Menu {
                shareMenuItems
            } label: {
                Image(systemName: Icon.export)
                    .font(.ui(19, .semibold))
                    .foregroundStyle(Theme.accent)
                    .tapTarget()
            }
            .accessibilityLabel(Text("Поделиться поездкой"))
        } else {
            Button { share() } label: {
                Image(systemName: Icon.export)
                    .font(.ui(19, .semibold))
                    .foregroundStyle(Theme.accent)
                    .tapTarget()
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel(Text("Поделиться поездкой"))
        }
    }

    @ViewBuilder private var shareMenuItems: some View {
        Button { share() } label: {
            Label("Поделиться поездкой", systemImage: "photo")
        }
        Button {
            if let url = TimedTrackStore.gpxFile(for: record) {
                gpxFile = ShareFilePayload(url: url)
            }
        } label: {
            Label("Трек GPX", systemImage: "point.topleft.down.to.point.bottomright.curvepath")
        }
    }

    // MARK: Сколько

    /// «12,4 км» крупно, «29 мин за рулём · стоянка 12 мин», «08:42 → 09:23».
    private var factsHeader: some View {
        let parts = ItogiPeriodHero<EmptyView>.split(Formatting.distance(record.distanceMeters))
        var rest: [String] = []
        if record.stoppedDuration >= 60 {
            rest.append(String(format: String(localized: "стоянка %@"),
                               Formatting.unbreakable(Formatting.duration(record.stoppedDuration))))
        }
        if let drop = record.batteryDropPercent {
            rest.append(String(format: String(localized: "заряда −%lld %%"), drop))
        }
        let tail = rest.isEmpty ? "" : " · " + rest.joined(separator: " · ")
        return VStack(alignment: .leading, spacing: Theme.Space.tight) {
            Text(Formatting.clock(record.startedAt) + " → " + Formatting.clock(record.endedAt))
                .font(.ui(15))
                .foregroundStyle(Theme.textSecondary)
            HStack(alignment: .firstTextBaseline, spacing: Theme.Space.tight) {
                Text(parts.number)
                    .font(.numeral(38, .bold))
                    .foregroundStyle(Theme.textPrimary)
                Text(parts.unit)
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.textSecondary)
            }
            (Text(Formatting.unbreakable(Formatting.duration(record.movingDuration)))
                .font(.ui(15, .semibold)).foregroundStyle(Theme.textPrimary)
             + Text(" " + String(localized: "за рулём") + tail).foregroundStyle(Theme.textSecondary))
                .font(.ui(15))
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, Theme.Space.tight)
        .accessibilityElement(children: .combine)
    }

    // MARK: Карта трека

    @ViewBuilder private var mapSection: some View {
        let points = record.trackPoints
        if points.count >= 2 {
            // Картинка, а не живая карта: жестов здесь нет, а полсотни
            // SwiftUI-кружков с цифрами стоили прокрутке как карта. Легенда —
            // под картинкой: подписи снимка рисует MapKit, сдвинуть их нельзя.
            VStack(alignment: .leading, spacing: Theme.Space.gap) {
                MapPictureView(key: "trip|\(record.id)|\(record.passed.count)",
                               picture: tripPicture(points), height: 220)
                    .clipShape(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
                        .strokeBorder(Theme.stroke, lineWidth: 1))
                mapLegend
                    .padding(.horizontal, Theme.Space.tight)
            }
        } else {
            // Трек старой поездки удалён — балл и проезды остаются (окно 6б).
            RowGroup(items: [ListRowItem(
                id: "noTrack", symbol: "point.bottomleft.forward.to.point.topright.scurvepath",
                title: String(localized: "Трек хранится неделю"),
                caption: String(localized: "карта и скорость по маршруту удалены, балл и проезды остаются"))])
        }
    }

    /// Трек одним цветом маршрута; чистые проезды — маленькие зелёные точки,
    /// превышения — крупные, со скоростью внутри и поверх всего.
    private func tripPicture(_ points: [TrackPoint]) -> MapPicture {
        var picture = MapPicture()
        picture.lines = [.init(coordinates: points.map {
            CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon)
        }, color: Theme.route, width: 4.5, casing: Theme.routeCasing, casingWidth: 8)]
        var over: [MapPicture.Dot] = []
        for pass in record.passed {
            guard let coordinate = pass.coordinate else { continue }
            // Лимит неизвестен — серая точка, как на карте периода и в Итогах.
            if pass.limitKmh == nil {
                picture.dots.append(.init(coordinate: coordinate, diameter: 9,
                                          fill: Theme.textTertiary, ringWidth: 1.5))
            } else if pass.verdict != .clean {
                over.append(.init(coordinate: coordinate, diameter: pass.verdict == .over ? 24 : 21,
                                  fill: PassStyle.color(speed: pass.speedKmh, limit: pass.limitKmh),
                                  ringWidth: 2, label: "\(Int(pass.speedKmh.rounded()))",
                                  labelColor: Theme.background))
            } else {
                picture.dots.append(.init(coordinate: coordinate, diameter: 9,
                                          fill: Theme.success, ringWidth: 1.5))
            }
        }
        if let start = points.first, let finish = points.last {
            picture.dots += TripEndpoints.dots(
                start: CLLocationCoordinate2D(latitude: start.lat, longitude: start.lon),
                finish: CLLocationCoordinate2D(latitude: finish.lat, longitude: finish.lon))
        }
        picture.dots += over
        return picture
    }

    /// «превышение 1 · в лимите 2» — те же слова, что в списке камер ниже;
    /// нулей в легенде нет.
    @ViewBuilder private var mapLegend: some View {
        let tally = record.cameraTally
        if !record.passed.isEmpty {
            ChartLegend(items: [
                tally.over > 0 ? ChartLegendItem.dot(PassVerdict.over.mark,
                                                     "\(PassVerdict.over.word) \(tally.over)") : nil,
                tally.edge > 0 ? ChartLegendItem.dot(PassVerdict.edge.mark,
                                                     "\(PassVerdict.edge.word) \(tally.edge)") : nil,
                tally.clean > 0 ? ChartLegendItem.dot(PassVerdict.clean.mark,
                                                      "\(PassVerdict.clean.word) \(tally.clean)") : nil,
                tally.unknown > 0 ? ChartLegendItem.dot(Theme.textTertiary,
                                                        "\(PassVerdict.unknown.word) \(tally.unknown)") : nil,
            ].compactMap { $0 })
        }
    }

    // MARK: Балл поездки

    /// Свой балл одной записью «69 · хорошо», вычеты, вклад в рейтинг окна и
    /// арифметика «100 − 25 − 6 = 69» последней строкой. Камеры, снявшие баллы, — в списке камер (там же их
    /// «−25 к баллу»), здесь — только то, что не про камеру.
    @ViewBuilder private func scoreCard(_ items: [DrivingScore.Penalty]) -> some View {
        if let score = record.score.map({ Int($0) }) {
            let other = items.filter { $0.passID == nil }
            let formula = Self.formula(items, score: score)
            VStack(alignment: .leading, spacing: Theme.Space.inset) {
                // Балл — одной записью; кольцо — только в разборе рейтинга и на
                // картинке для шеринга, арифметика — строкой под вычетами.
                HStack(alignment: .firstTextBaseline, spacing: Theme.Space.gap) {
                    Text("Балл поездки")
                        .font(.ui(TypeRole.heading, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                    Spacer(minLength: Theme.Space.gap)
                    ScoreWord(score: score, size: TypeRole.heading)
                }
                if !other.isEmpty || rating != nil || formula != nil {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(other) { item in
                            Divider().overlay(Theme.stroke)
                            penaltyContent(item)
                                .padding(.vertical, Theme.Space.inset)
                        }
                        if let rating {
                            Divider().overlay(Theme.stroke)
                            ratingLine(rating)
                                .padding(.vertical, Theme.Space.inset)
                        }
                        if let formula {
                            Divider().overlay(Theme.stroke)
                            Text(verbatim: formula)
                                .font(.ui(15).monospacedDigit())
                                .foregroundStyle(Theme.textSecondary)
                                .padding(.top, Theme.Space.inset)
                        }
                    }
                }
            }
            .statCard()
            .accessibilityElement(children: .contain)
        }
    }

    /// «100 − 25 − 6 = 69» — только когда сходится; «вернули» — плюсом.
    nonisolated static func formula(_ items: [DrivingScore.Penalty], score: Int) -> String? {
        guard !items.isEmpty else { return nil }
        let total = items.reduce(0) { $0 + $1.points }
        guard 100 - total == score else { return nil }
        let parts = items.map { $0.points >= 0 ? " − \($0.points)" : " + \(-$0.points)" }
        return "100" + parts.joined() + " = \(score)"
    }

    private func penaltyContent(_ item: DrivingScore.Penalty) -> some View {
        // Отрицательные баллы = «вернули» (потолок штрафа) — плюсом.
        let returned = item.points < 0
        return HStack(alignment: .top, spacing: RowMetrics.gap) {
            IconBadge(symbol: item.icon, tint: Theme.textSecondary, size: 30)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(item.title)
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(2)
                if let detail = item.detail {
                    Text(detail)
                        .font(.ui(15))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: Theme.Space.gap)
            Text(returned ? "+\(-item.points)" : "−\(item.points)")
                .font(.ui(15, .bold).monospacedDigit())
                .foregroundStyle(returned ? Theme.success : Theme.textPrimary)
        }
        .accessibilityElement(children: .combine)
    }

    /// «В рейтинге недели −1,6» — что поездка сняла с окна; длинные весят больше.
    private func ratingLine(_ rating: TripRatingContext) -> some View {
        let item = rating.contribution
        return HStack(spacing: RowMetrics.gap) {
            IconBadge(symbol: Icon.contribution, tint: Theme.textSecondary, size: 30)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                Text(Self.contributionTitle(rating.period))
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Text(String(format: String(localized: "длинные поездки весят больше: %1$@ из %2$@ %3$@"),
                            Formatting.distance(item.distanceMeters),
                            Formatting.distance(rating.periodDistance),
                            rating.periodCaption))
                    .font(.ui(15))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: Theme.Space.gap)
            Text(Formatting.points(item.points))
                .font(.ui(15, .bold).monospacedDigit())
                .foregroundStyle(Theme.textPrimary)
        }
        .accessibilityElement(children: .combine)
    }

    static func contributionTitle(_ period: StatsPeriod) -> String {
        switch period {
        case .day:   return String(localized: "В рейтинге дня")
        case .week:  return String(localized: "В рейтинге недели")
        case .month: return String(localized: "В рейтинге месяца")
        }
    }

    // MARK: Деньги

    /// «Штраф может прийти ≈ 2 200 000» — отдельной строкой: оценка по
    /// ступеням FineSchedule (сноска о постановлениях — одна, на «Штрафах»).
    /// Пришедший — «Штраф пришёл».
    @ViewBuilder private var moneyRow: some View {
        let risk = TripHistory.fineRisk(of: record.passed)
        let paid = record.passed.compactMap { $0.fineOutcome == .paid ? $0.paidAmount : nil }.reduce(0, +)
        if risk > 0 {
            RowGroup(items: [ListRowItem(
                id: "risk", symbol: Icon.fines, tone: Theme.attentionTone,
                title: String(format: String(localized: "Штраф может прийти ≈ %@"), Formatting.money(risk)))])
        } else if paid > 0 {
            RowGroup(items: [ListRowItem(
                id: "paid", symbol: Icon.fines,
                title: String(format: String(localized: "Штраф пришёл · %@"), Formatting.money(paid)),
                caption: String(localized: "постановление — в «Штрафах»"))])
        }
    }

    // MARK: Повторить

    /// «Повторить маршрут» — сразу после балла; у поездки без трека не показываем.
    @ViewBuilder private var repeatButton: some View {
        if let onRoute, let end = record.endCoordinate, record.hasTrack {
            PillButton(title: String(localized: "Повторить маршрут"),
                       systemImage: "arrow.triangle.turn.up.right.circle", fill: true) {
                dismiss()
                onRoute(end, String(localized: "Как в прошлый раз"))
            }
        }
    }

    // MARK: Камеры

    /// Все проезды одним списком, по порядку поездки; у снявших баллы — «−25
    /// к баллу», тап — проезд.
    private func passesSection(_ items: [DrivingScore.Penalty]) -> some View {
        let passes = Array(record.passed.reversed())
        var points: [UUID: Int] = [:]
        for item in items { if let id = item.passID { points[id, default: 0] += item.points } }
        let showsRisk = record.passed.filter(Self.isFined).count > 1
        return VStack(alignment: .leading, spacing: Theme.Space.gap) {
            GroupTitle(title: String(format: String(localized: "Камеры · %lld"), passes.count))
            LazyVStack(spacing: 0) {
                ForEach(Array(passes.enumerated()), id: \.element.id) { index, pass in
                    if index > 0 { Divider().overlay(Theme.stroke).padding(.leading, RowMetrics.dividerLeading) }
                    PassRowButton(pass: pass, onTap: onOpenPass, showsRisk: showsRisk,
                                  points: points[pass.id].flatMap { $0 > 0 ? $0 : nil })
                }
            }
            .statCard(padding: 0)
        }
    }

    /// Штрафуемый проезд: лимит известен и превышение дошло до ступени штрафа.
    nonisolated static func isFined(_ pass: PassedCamera) -> Bool {
        guard pass.limitIsCertain, let limit = pass.limitKmh else { return false }
        return FineSchedule.fine(overKmh: pass.speedKmh - Double(limit)) > 0
    }

    // MARK: Шеринг-карточка

    /// Готовим тему для превью: снимаем карту с треком, а саму карточку
    /// рисует SharePreviewSheet — там же выбирается формат.
    private func share() {
        Task {
            let map = await TripMapSnapshot.render(track: record.trackPoints,
                                                   passes: record.passed,
                                                   size: CGSize(width: 1032, height: 840))
            shareSubject = ShareSubjectBox(subject: .trip(record, map: map))
        }
    }
}
