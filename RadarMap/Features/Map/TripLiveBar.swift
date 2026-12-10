//
//  TripLiveBar.swift
//  RadarMap
//
//  Нижняя панель поездки — одна (docs/design_language.md, 4.2): слева
//  прибытие «11:46» (30) и «24 мин · 18 км» (15), без маршрута — текущая
//  улица (19) на месте прибытия; справа «Стоп» (тихая) и «Радар!» (жёлтая),
//  обе 52 pt и r12, «Радар!» у края. Скорость, лимит и камера — в верхней
//  карточке, «Куда едем?» — строкой очереди под ней. На вопрос на ходу
//  панель становится им (этап 45).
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

    var body: some View {
        let _ = Perf.event(Perf.Name.tripBar)
        let shape = RoundedRectangle(cornerRadius: Theme.cornerPanel, style: .continuous)
        Group {
            // Вопрос на ходу — вместо содержимого панели, а не новым слоем над
            // ней: «Стоп» на это время убран (промах по нему невозможен),
            // «Радар!» — на своём месте у края, прибытие — в углу.
            if let shown = map.roadPrompt, Self.morphs(shown.kind),
               let model = RoadPromptContent.model(for: shown, env: env, map: map, voiceOver: voiceOver,
                                                   onLateShare: onLateShare) {
                RoadPromptCard(model: model, eta: promptETA) { ReportButton() }
                    .id(shown.id)
                    .transition(.opacity)
            } else {
                tripRow
                    .padding(Theme.Space.inset)
                    .transition(.opacity)
            }
        }
        .motionAnimation(Motion.standard, value: map.roadPrompt)
        // Сплошная панель: под ней живая карта, и материал заставлял систему
        // заново размывать её на каждом кадре всю поездку (аудит 11.10).
        .mapSurface(shape)
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }

    /// Становится ли панель этим вопросом. «Карта по пути» — нет: срока у неё
    /// нет, и «Стоп» не должен прятаться, пока не ответят или не тронутся.
    static func morphs(_ kind: RoadPromptPolicy.Kind) -> Bool { kind != .corridor }

    /// Прибытие в углу вопроса: по маршруту или по своим прошлым поездкам.
    private var promptETA: String? {
        if env.route.isActive { return env.route.arrivalText }
        return env.commuteLive.display.map { Formatting.clock($0.arrival) }
    }

    private var tripRow: some View {
        HStack(spacing: Theme.Space.gap) {
            // Сведения слева занимают остаток: кнопки справа в торге за место
            // не участвуют — по ним бьют вслепую.
            Group {
                if env.route.isActive {
                    TripArrivalSummary()
                } else if let ghost = env.commuteLive.display {
                    TripGhostSummary(ghost: ghost)
                } else {
                    TripFreeSummary(map: map)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            // «Радар!» — у самого края, «Стоп» — перед ней: взведённый «Стоп»
            // («Точно?») растёт влево и не ложится на место «Радар!», по
            // которой бьют вслепую.
            StopTripButton(action: onStop)
            ReportButton()
        }
    }
}

/// С маршрутом: прибытие 30 и под ним «24 мин · 18 км» 15 (4.2, дубль 20 —
/// время первым, остаток вторым, как в машине). Остаток меняется на каждом
/// фиксе — свой лист и `liveNumber`.
private struct TripArrivalSummary: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let route = env.route
        VStack(alignment: .leading, spacing: 0) {
            // Прибытие меняется раз в минуту — numericText можно.
            Text(verbatim: route.arrivalText)
                .font(.denseNumeral(30, .bold).monospacedDigit())
                .foregroundStyle(Theme.textPrimary)
                .contentTransition(.numericText())
                .accessibilityLabel(Text(String(format: String(localized: "Прибытие %@"), route.arrivalText)))
            Text(verbatim: "\(Formatting.duration(route.remainingTime)) · \(Formatting.distance(route.remainingDistance))")
                .font(.dense(15, .regular).monospacedDigit())
                .foregroundStyle(Theme.textSecondary)
                // «1 soat 20 daqiqa · 128 km» рядом с узбекским «Toʻxtatish» на
                // SE: строка чуть сжимается, но километры не теряет.
                .minimumScaleFactor(0.85)
                .liveNumber()
        }
        .lineLimit(1)
        .fixedSize(horizontal: false, vertical: true)
    }
}

/// Дорога на работу без маршрута (этап 8): прибытие по своим прошлым
/// поездкам и подпись призрака — те же слова, что в машине (GhostText).
private struct TripGhostSummary: View {
    let ghost: CommuteLiveService.Display

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            // Меняется раз в минуту — numericText можно.
            Text(verbatim: Formatting.clock(ghost.arrival))
                .font(.denseNumeral(30, .bold).monospacedDigit())
                .foregroundStyle(Theme.textPrimary)
                .contentTransition(.numericText())
                .lineLimit(1)
            Text(verbatim: GhostText.caption(ghost))
                .font(.dense(15, .regular).monospacedDigit())
                .foregroundStyle(GhostText.tint(ghost))
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// Без маршрута — текущая улица строкой 19 на месте прибытия (4.2), под ней
/// пробег и время в пути 15. Улицы ещё нет — пробег на её месте. Имя из
/// MapState и пробег (каждый фикс) читаются только здесь.
private struct TripFreeSummary: View {
    @Environment(AppEnvironment.self) private var env
    let map: MapState

    var body: some View {
        let street = map.streetName
        let distance = TripProgressText.distance(env.trip.distanceMeters)
        VStack(alignment: .leading, spacing: 0) {
            if let street {
                Text(verbatim: street)
                    .font(.dense(19, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(2)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityLabel(Text("Улица: \(street)"))
            } else {
                Text(verbatim: distance)
                    .font(.dense(19, .semibold).monospacedDigit())
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(1)
                    .liveNumber()
            }
            // Время в пути — фактом раз в минуту, без тикающих секунд.
            if let started = env.trip.startedAt {
                TimelineView(.periodic(from: started, by: 60)) { context in
                    let elapsed = TripProgressText.elapsed(since: started, now: context.date)
                    Text(verbatim: street == nil ? elapsed : "\(distance) · \(elapsed)")
                        .font(.dense(15, .regular).monospacedDigit())
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(1)
                }
            }
        }
        .motionAnimation(Motion.standard, value: street)
    }
}
