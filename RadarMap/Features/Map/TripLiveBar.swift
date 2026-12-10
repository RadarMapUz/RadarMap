//
//  TripLiveBar.swift
//  RadarMap
//
//  Нижняя панель поездки (каркасы 2, 3, 3б): сверху тонкой строкой улица
//  (10.12), слева сведения о пути двумя строками — прибытие и «24 мин ·
//  12,4 км» с маршрутом, «4,2 км» и «в пути 12 мин» без него, — справа «Стоп»
//  и «Радар!»; глаз у прибытия — его видят близкие. На вопрос на ходу панель
//  становится им (этап 45).
//
import SwiftUI

struct TripLiveBar: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    /// Вопрос на ходу (этап 45, вариант B) — панель на его время становится им.
    let map: MapState
    let onStop: () -> Void
    /// «Опаздываю — предупредить?» → лист «Поделиться» у экрана карты.
    let onLateShare: (String) -> Void
    /// Режим экрана: строка «Куда едем?» — только в поездке без маршрута.
    var mode: MapMode = .driving
    /// Поиск, догадка, «Мои места»; nil — строки нет.
    var destinations: TripDestinationRow.Actions? = nil

    var body: some View {
        let _ = Perf.event(Perf.Name.tripBar)
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        Group {
            // Вопрос на ходу — вместо содержимого панели, а не новым слоем над
            // ней: «Стоп» на это время убран (промах по нему невозможен),
            // «Отметить» — на своём месте у края, прибытие — в углу.
            if let shown = map.roadPrompt, Self.morphs(shown.kind),
               let model = RoadPromptContent.model(for: shown, env: env, map: map, voiceOver: voiceOver,
                                                   onLateShare: onLateShare) {
                RoadPromptCard(model: model, eta: promptETA) { ReportButton() }
                    .id(shown.id)
                    .transition(.opacity)
            } else {
                VStack(spacing: 8) {
                    // Над строкой поездки: «Радар!» и «Стоп» не сдвигаются —
                    // по ним бьют вслепую, панель растёт вверх.
                    if let destinations, showsDestinations {
                        TripDestinationRow(actions: destinations)
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height in
                                let extra = height + 8
                                if abs(map.tripRowExtra - extra) > 0.5 { map.tripRowExtra = extra }
                                if abs(map.tripRowHeight - extra) > 0.5 { map.tripRowHeight = extra }
                            }
                            .onDisappear { map.tripRowExtra = 0 }
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                    // Улица — тонкой строкой над сведениями (10.12): плашка
                    // над панелью стояла бы на машине.
                    VStack(alignment: .leading, spacing: 2) {
                        TripStreetLine(map: map)
                            .padding(.leading, 2)
                        tripRow
                    }
                }
                .padding(.horizontal, 12).padding(.vertical, 8)
                .transition(.opacity)
            }
        }
        .motionAnimation(Motion.standard, value: map.roadPrompt)
        // Строка входит после короткой паузы: машина над панелью успевает
        // подняться над её местом (rowLift) — строка не ложится на значок.
        // Уходит сразу, машина опускается следом.
        .motionAnimation(showsDestinations
                            ? Animation.snappy(duration: AppConfig.whereToRowAppearSeconds)
                                .delay(AppConfig.whereToRowLiftLeadSeconds)
                            : Motion.standard,
                         value: showsDestinations)
        // Сплошная панель, как у кластера скорости и чипа камеры: под ней
        // живая карта, и материал заставлял систему заново размывать её на
        // каждом кадре всю поездку (аудит 11.10).
        .mapSurface(shape)
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }

    /// Становится ли панель этим вопросом. «Карта по пути» — нет: срока у неё
    /// нет, и «Стоп» не должен прятаться, пока не ответят или не тронутся.
    static func morphs(_ kind: RoadPromptPolicy.Kind) -> Bool { kind != .corridor }

    /// Вопрос на ходу на месте строки поездки — строки «Куда едем?» нет.
    private var showsDestinations: Bool {
        TripScreenLayout.showsTripDestinations(mode: mode, standing: map.whereToShown ?? false,
                                               promptShown: map.roadPrompt.map { Self.morphs($0.kind) } ?? false)
    }

    /// Прибытие в углу вопроса: по маршруту или по своим прошлым поездкам.
    private var promptETA: String? {
        if env.route.isActive { return env.route.arrivalText }
        return env.commuteLive.display.map { Formatting.clock($0.arrival) }
    }

    private var tripRow: some View {
        HStack(spacing: 10) {
            // Сведения о пути — две строки, не три числа в одну (каркас 3):
            // на SE три числа сжимались до 12 pt без подписей. Цифры не
            // сжимаются: их размер свой, кнопки справа в торге не участвуют —
            // по ним бьют вслепую.
            summary
                .frame(maxWidth: .infinity, alignment: .leading)
            // «Радар!» — у самого края, «Стоп» — перед ней. Было наоборот, и
            // взведённый «Стоп» («Точно?», 44 → ~104 pt) толкал «Радар!» на
            // 60 pt влево и сам ложился на её прежнее место: три секунды
            // слепой тап по «Радар!» подтверждал конец поездки. Теперь
            // «Радар!» не двигается никогда: «Стоп» растёт влево.
            StopTripButton(action: onStop)
                .padding(.trailing, 4)
            ReportButton()
        }
    }

    // MARK: - Сведения о пути

    /// С маршрутом — прибытие 24 и под ним «24 мин · 12,4 км» 15; без
    /// маршрута — «4,2 км» и «в пути 12 мин»: секундомер тише скорости
    /// (главное число на ходу — прибор, 46). Полосы хода больше нет: камеры —
    /// в чипе под манёвром, их список — в «…».
    ///
    /// Цвет цифр — `textPrimary`, не `success`: зелёный в приложении значит
    /// «в лимите, чисто», а время — нейтральный факт.
    @ViewBuilder
    private var summary: some View {
        let route = env.route
        VStack(alignment: .leading, spacing: 0) {
            if route.isActive {
                // Прибытие меняется раз в минуту — numericText можно. Глаз
                // рядом — близкие видят это время (пауза — в «…»).
                HStack(spacing: 6) {
                    Text(verbatim: route.arrivalText)
                        .font(.denseNumeral(24, .bold).monospacedDigit())
                        .foregroundStyle(Theme.textPrimary)
                        .contentTransition(.numericText())
                        .accessibilityLabel(Text(String(format: String(localized: "Прибытие %@"), route.arrivalText)))
                    FamilyWatchMark()
                }
                // «Едем вашей дорогой» (3.6) — на секунды после тихого перехода
                // вместо остатка. Гаснет по сроку сам: расписание из одной
                // даты — одна перерисовка в момент `until`.
                if let calm = route.calmNote, calm.until > Date() {
                    TimelineView(.explicit([calm.until])) { context in
                        if context.date < calm.until {
                            Text(verbatim: calm.text)
                                .font(.dense(15, .regular))
                                .foregroundStyle(Theme.textSecondary)
                        } else {
                            remainingLine
                        }
                    }
                } else {
                    remainingLine
                }
            } else if let ghost = env.commuteLive.display {
                // Дорога на работу без маршрута (этап 8): прибытие по своим
                // прошлым поездкам. Меняется раз в минуту — numericText можно.
                HStack(spacing: 6) {
                    Text(verbatim: Formatting.clock(ghost.arrival))
                        .font(.denseNumeral(24, .bold).monospacedDigit())
                        .foregroundStyle(Theme.textPrimary)
                        .contentTransition(.numericText())
                    FamilyWatchMark()
                }
                Text(verbatim: GhostText.caption(ghost))
                    .font(.dense(15, .semibold).monospacedDigit())
                    .foregroundStyle(GhostText.tint(ghost))
                    .minimumScaleFactor(0.85)
            } else {
                // Свободная поездка: путь и время в пути — фактами, без
                // тикающих секунд (Text(timerInterval:) пересчитывался каждую
                // секунду всю поездку ради цифры, на которую не смотрят).
                // Слова — TripProgressText, те же в доке и на плитке машины.
                HStack(spacing: 6) {
                    Text(verbatim: TripProgressText.distance(env.trip.distanceMeters))
                        .font(.denseNumeral(19, .bold).monospacedDigit())
                        .foregroundStyle(Theme.textPrimary)
                        .liveNumber()
                    FamilyWatchMark()
                }
                if let started = env.trip.startedAt {
                    TimelineView(.periodic(from: started, by: 60)) { context in
                        Text(verbatim: TripProgressText.elapsed(since: started, now: context.date))
                            .font(.dense(15, .regular).monospacedDigit())
                            .foregroundStyle(Theme.textSecondary)
                    }
                }
            }
        }
        .lineLimit(1)
        .fixedSize(horizontal: false, vertical: true)
    }

    /// «24 мин · 12,4 км» под временем прибытия.
    private var remainingLine: some View {
        Text(verbatim: "\(Formatting.duration(env.route.remainingTime)) · \(Formatting.distance(env.route.remainingDistance))")
            .font(.dense(15, .regular).monospacedDigit())
            .foregroundStyle(Theme.textSecondary)
            .minimumScaleFactor(0.85)
            .liveNumber()
    }

    // Слова призрака — GhostText (одни на панели, в CarPlay и на плашке).
}
