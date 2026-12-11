//
//  LearnedSummaryRows.swift
//  RadarMap
//
//  «Приложение учится»: над каждым тумблером — что уже выучено, живыми
//  данными, или честное «пока учится». Каждая строка читает только своё:
//  страница не подписывается на всё сразу. «Забыть» — только там, где
//  забыть можно по-настоящему, и всегда с вопросом.
//

import SwiftUI
import CoreLocation

/// Строка «что выучено»: значок, факт, подпись и «Забыть» справа.
struct LearnedRow: View {
    let symbol: String
    var tone: IconTone? = nil
    let title: String
    var caption: String? = nil
    var value: String? = nil
    var onForget: (() -> Void)? = nil

    var body: some View {
        HStack(spacing: RowMetrics.gap) {
            RowContent(symbol: symbol, tone: tone, title: title, titleWeight: .regular,
                       caption: caption, value: value)
            if let onForget {
                Button(action: onForget) {
                    Text("Забыть")
                        .font(.ui(15))
                        .foregroundStyle(Theme.danger)
                }
                .buttonStyle(PressableStyle(.cancel))
                .tapTarget()
                .accessibilityLabel(Text(String(format: String(localized: "Забыть: %@"), title)))
            }
        }
    }
}

/// «Забыть?» для выученного без выключения тумблера: необратимо, и это сказано.
struct LearnedForget: Identifiable {
    let id = UUID()
    let message: String
    let confirm: () -> Void
}

extension View {
    func learnedForgetDialog(_ request: Binding<LearnedForget?>) -> some View {
        confirmationDialog("Забыть?",
                           isPresented: Binding(get: { request.wrappedValue != nil },
                                                set: { if !$0 { request.wrappedValue = nil } }),
                           titleVisibility: .visible, presenting: request.wrappedValue) { pending in
            Button("Забыть", role: .destructive) { pending.confirm() }
            Button("Отмена", role: .cancel) {}
        } message: { pending in
            Text(verbatim: pending.message + " " + String(localized: "Отменить нельзя."))
        }
    }
}

// MARK: - Камеры и треноги

/// Знакомые камеры: у них умная тишина. Под ними — что ещё учится и почему
/// голос вернулся (CameraFamiliarity.Summary, считается в `.task`, не в body).
struct FamiliarCamerasLearned: View {
    @Environment(AppEnvironment.self) private var env
    @Binding var forget: LearnedForget?
    @State private var summary: CameraFamiliarity.Summary?

    var body: some View {
        let count = env.location.familiarCameraIDs.count
        Group {
            if count > 0 {
                LearnedRow(symbol: "checkmark.seal.fill", tone: .green,
                           title: String(format: String(localized: "Знакомых камер: %lld"), count),
                           caption: String(localized: "у них без голоса"),
                           onForget: {
                               forget = LearnedForget(
                                   message: String(format: String(localized: "Забудем знакомые камеры: %lld. Голос у них вернётся."), count),
                                   confirm: { env.location.forgetFamiliarCameras() })
                           })
            } else {
                LearnedRow(symbol: "checkmark.seal.fill",
                           title: String(localized: "Пока учится"),
                           caption: String(localized: "ни одна камера ещё не стала знакомой"))
            }
            if let summary {
                if summary.learning > 0 {
                    LearnedRow(symbol: "hourglass", title: String(format: String(localized: "Скоро станут знакомыми: %lld"), summary.learning))
                }
                if summary.speeding > 0 {
                    LearnedRow(symbol: "speaker.wave.2.fill", tone: .red,
                               title: String(format: String(localized: "Голос вернулся из-за превышения: %lld"), summary.speeding))
                }
                if summary.tight > 0 {
                    LearnedRow(symbol: "gauge.with.dots.needle.67percent", tone: .amber,
                               title: String(format: String(localized: "Часто впритык к лимиту: %lld"), summary.tight))
                }
            }
        }
        .task(id: count) { summary = env.location.familiaritySummary() }
    }
}

/// Места треног: отметки водителей и свои поездки. Забыть можно свои —
/// отметки водителей приходят с сервера и не наши.
struct TripodPlacesLearned: View {
    @Environment(AppEnvironment.self) private var env
    @Binding var forget: LearnedForget?

    var body: some View {
        let own = env.tripodMemory.ownPlaces.count
        // Тем же слиянием, что на карте: своё рядом с серверным — одно место.
        let total = TripodMemory.merged(server: env.hotspots.spots, own: env.tripodMemory.ownPlaces).count
        let quiet = env.hotspots.habitQuiet.count
        if quiet > 0 {
            LearnedRow(symbol: "speaker.slash.fill", tone: .amber,
                       title: String(format: String(localized: "Знакомых мест треног: %lld"), quiet),
                       caption: String(localized: "о них — только при превышении"))
        }
        if total > 0 {
            LearnedRow(symbol: "exclamationmark.triangle.fill", tone: .amber,
                       title: String(format: String(localized: "Мест треног: %lld"), total),
                       caption: own > 0
                           ? String(format: String(localized: "с ваших поездок: %lld"), own)
                           : String(localized: "по отметкам водителей"),
                       onForget: own > 0 ? {
                           forget = LearnedForget(
                               message: String(format: String(localized: "Забудем места треног с ваших поездок: %lld. Отметки водителей останутся."), own),
                               confirm: { env.tripodMemory.clear() })
                       } : nil)
        } else {
            LearnedRow(symbol: "exclamationmark.triangle.fill",
                       title: String(localized: "Пока учится"),
                       caption: String(localized: "места появятся по отметкам водителей"))
        }
    }
}

// MARK: - Места и дорога

/// Дом и Работа: заданные вами — как есть (правятся в «Моих местах»),
/// выученные — с адресом и «Забыть».
struct LearnedPlacesRows: View {
    @Environment(AppEnvironment.self) private var env
    @Binding var forget: LearnedForget?

    var body: some View {
        let suggestions = env.settings.destinationSuggestions
        let learned = suggestions ? env.learnedPlaces : []
        ForEach(PlaceSlot.allCases) { slot in
            LearnedPlaceRow(slot: slot, learned: learned.first { $0.kind.rawValue == slot.rawValue },
                            forget: $forget)
        }
        if suggestions, learned.isEmpty, !PlaceSlot.allCases.contains(where: { env.settings.place(for: $0) != nil }) {
            LearnedRow(symbol: "house.fill",
                       title: String(localized: "Пока учится"),
                       caption: String(format: String(localized: "узнаем по распорядку — нужно дней с поездками: %lld"),
                                       AppConfig.placeMinDistinctDays))
        }
    }
}

/// Одно место. Адрес выученной точки — из своего адресника, без сети.
private struct LearnedPlaceRow: View {
    @Environment(AppEnvironment.self) private var env
    let slot: PlaceSlot
    let learned: FrequentPlaces.Place?
    @Binding var forget: LearnedForget?
    @State private var address: String?

    /// У работы — когда ездите: «По будням, выезд около 8:40».
    private var schedule: String? {
        guard slot == .work, let summary = env.commute.first(where: { $0.direction == .toWork }) else { return nil }
        return LearnedOverview.workSchedule(summary)
    }

    var body: some View {
        if let place = env.settings.place(for: slot) {
            LearnedRow(symbol: slot.symbol, tone: slot.tone, title: slot.name,
                       caption: [PlaceName.shown(place.title) + " · " + String(localized: "задано вами"), schedule]
                           .compactMap { $0 }.joined(separator: "\n"))
        } else if let learned {
            let sureness = learned.days >= AppConfig.placeConfidentDays
                ? String(localized: "Выучено уверенно") : String(localized: "Пока догадка")
            LearnedRow(symbol: slot.symbol, tone: slot.tone, title: slot.name,
                       caption: [(address ?? PlaceName.placeholder) + " · " + sureness, schedule]
                           .compactMap { $0 }.joined(separator: "\n"),
                       onForget: {
                           forget = LearnedForget(
                               message: slot == .home
                                   ? String(localized: "Больше не предложим это место как дом.")
                                   : String(localized: "Больше не предложим это место как работу."),
                               confirm: { env.rejectLearnedPlace(learned) })
                       })
                .task(id: "\(learned.lat),\(learned.lon)") {
                    address = await PlaceTitle.ownAddress(learned.coordinate, env: env)
                }
        }
    }
}

/// Дорога дом — работа: «обычно», медленные дни недели, лучший выезд — или
/// сколько поездок ещё нужно (LearnedOverview.roadLines).
struct CommuteLearned: View {
    @Environment(AppEnvironment.self) private var env
    @Binding var forget: LearnedForget?

    var body: some View {
        if env.commute.isEmpty {
            LearnedRow(symbol: "clock.fill",
                       title: String(localized: "Пока учится"),
                       caption: env.commuteEnds == nil
                           ? String(localized: "нужны дом и работа — заданные или выученные")
                           : String(localized: "ещё не было поездок между домом и работой"))
        } else {
            ForEach(Array(env.commute.enumerated()), id: \.element.id) { index, summary in
                row(summary, forgettable: index == 0)
            }
        }
    }

    private func row(_ summary: Commute.Summary, forgettable: Bool) -> some View {
        let tone: IconTone = summary.direction == .toWork ? PlaceSlot.work.tone : PlaceSlot.home.tone
        guard let usual = summary.usual else {
            let left = max(1, AppConfig.commuteMinTrips - summary.trips.count)
            return LearnedRow(symbol: summary.direction.symbol, tone: tone, title: summary.direction.title,
                              caption: String(format: String(localized: "пока учится: нужно ещё %lld %@"),
                                              left, Formatting.tripsLabel(left)))
        }
        return LearnedRow(symbol: summary.direction.symbol, tone: tone, title: summary.direction.title,
                          caption: LearnedOverview.roadLines(summary).joined(separator: "\n"),
                          value: Formatting.unbreakable(Formatting.duration(usual)),
                          onForget: forgettable ? {
                              forget = LearnedForget(
                                  message: String(localized: "Забудем время дороги дом — работа. Начнём с нуля."),
                                  confirm: { env.forgetCommute() })
                          } : nil)
    }
}

/// Где обычно встаёте у целей маршрута (ArrivalMemory): последние метры ведут туда.
struct ArrivalSpotsLearned: View {
    @Binding var forget: LearnedForget?
    @State private var count = Self.stored()

    var body: some View {
        if count > 0 {
            LearnedRow(symbol: "parkingsign.circle.fill", tone: .blue,
                       title: String(format: String(localized: "Привычных мест стоянки у целей: %lld"), count),
                       caption: String(localized: "последние метры ведут туда"),
                       onForget: {
                           forget = LearnedForget(
                               message: String(localized: "Забудем, где вы обычно встаёте у целей."),
                               confirm: {
                                   Storage.remove(.arrivalMemory)
                                   count = 0
                               })
                       })
        }
    }

    /// Целей, у которых место уже выучено.
    static func stored(now: Date = Date()) -> Int {
        let memory = Storage.decoded(ArrivalMemory.self, for: .arrivalMemory) ?? ArrivalMemory()
        return memory.targets.filter { memory.usualSpot(for: $0.point, now: now) != nil }.count
    }
}

/// Где стоит машина. Точку LocationService не публикует (она меняется
/// молча), поэтому строка читает её при показе и прячет после «Забыть».
struct ParkedCarLearned: View {
    @Environment(AppEnvironment.self) private var env
    @Binding var forget: LearnedForget?
    @State private var forgotten = false
    @State private var address: String?

    var body: some View {
        let now = Date()
        if !forgotten, let spot = env.location.parkedCar,
           now.timeIntervalSince(spot.parkedAt) < AppConfig.parkedCarMaxAgeSeconds {
            let ago = Self.ago(spot.parkedAt, now: now)
            LearnedRow(symbol: "car.fill", tone: .blue,
                       title: String(localized: "Машина стоит"),
                       caption: address.map { $0 + " · " + ago } ?? ago,
                       onForget: {
                           forget = LearnedForget(
                               message: String(localized: "Метка машины пропадёт с карты."),
                               confirm: {
                                   env.location.forgetParkedCar()
                                   forgotten = true
                               })
                       })
                .task(id: spot.parkedAt) {
                    address = await PlaceTitle.ownAddress(spot.coordinate, env: env)
                }
        } else {
            LearnedRow(symbol: "car.fill",
                       title: String(localized: "Метки нет"),
                       caption: String(localized: "поставим после поездки за рулём, кроме дома и работы"))
        }
    }

    /// «25 мин назад», «3 ч назад»; старше суток — «вчера, 16:23».
    private static func ago(_ date: Date, now: Date) -> String {
        let minutes = max(1, Int(now.timeIntervalSince(date) / 60))
        if minutes < 60 { return String(format: String(localized: "%lld мин назад"), minutes) }
        if minutes < 24 * 60 { return String(format: String(localized: "%lld ч назад"), minutes / 60) }
        return Formatting.tripTitleInSentence(date, now: now)
    }
}
