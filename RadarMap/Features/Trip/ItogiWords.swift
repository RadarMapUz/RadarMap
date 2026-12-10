//
//  ItogiWords.swift
//  RadarMap
//
//  Фразы «Итогов» с числами и демо-неделя для превью.
//

import SwiftUI

// MARK: - Слова с числом

/// Фразы с двумя числами — формы слов по `PluralRu`, как у
/// `Formatting.camerasLabel`: plural-вариация каталога обязана печатать
/// число, а здесь их два в одной фразе.
enum ItogiWords {
    /// «2 превышения из 14 проездов».
    static func overOfPasses(over: Int, passes: Int) -> String {
        String(format: String(localized: "%1$lld %2$@ из %3$lld %4$@"),
               over, overLabel(over), passes, passesGenitive(passes))
    }

    /// «2 штрафа».
    static func fines(_ count: Int) -> String {
        let word: String
        switch PluralRu.form(count) {
        case .one:  word = String(localized: "штраф")
        case .few:  word = String(localized: "штрафа")
        case .many: word = String(localized: "штрафов")
        }
        return "\(count)\u{00A0}" + word
    }

    static func overLabel(_ count: Int) -> String {
        switch PluralRu.form(count) {
        case .one:  return String(localized: "превышение")
        case .few:  return String(localized: "превышения")
        case .many: return String(localized: "превышений")
        }
    }

    /// «по 1 проезду», «по 14 проездам».
    static func passesDative(_ count: Int) -> String {
        "\(count)\u{00A0}" + (PluralRu.form(count) == .one ? String(localized: "проезду")
                                                          : String(localized: "проездам"))
    }

    /// После «из»: «из 1 проезда», «из 14 проездов».
    static func passesGenitive(_ count: Int) -> String {
        PluralRu.form(count) == .one ? String(localized: "проезда") : String(localized: "проездов")
    }

    /// После «по»: «по 1 поездке», «по 8 поездкам».
    static func tripsDative(_ count: Int) -> String {
        PluralRu.form(count) == .one ? String(localized: "поездке") : String(localized: "поездкам")
    }

    /// «серия 1 неделя», «серия 3 недели», «серия 5 недель».
    static func streakWeeks(_ count: Int) -> String {
        let word: String
        switch PluralRu.form(count) {
        case .one:  word = String(localized: "неделя")
        case .few:  word = String(localized: "недели")
        case .many: word = String(localized: "недель")
        }
        return String(format: String(localized: "серия %@"), "\(count)\u{00A0}" + word)
    }

    /// «3 раза» — плюрализация «раз» (аудит: «4 раз» в отметках).
    static func times(_ count: Int) -> String {
        let word: String
        switch PluralRu.form(count) {
        case .one, .many: word = String(localized: "раз")
        case .few:        word = String(localized: "раза")
        }
        return "\(count)\u{00A0}" + word
    }
}

#if DEBUG
// MARK: - Превью

/// Демо-неделя для превью «Итогов»: девять поездок, два штрафуемых проезда у
/// «Юнусабада», один «на грани», резкая езда в пятницу — те же числа, что в
/// листе аудита (65 из 100, −35).
enum ItogiPreviewData {
    static let now = Date()

    static func pass(_ camera: Int, _ place: String, _ speed: Double, limit: Int = 60,
                     at date: Date) -> PassedCamera {
        PassedCamera(id: UUID(), cameraID: camera, typeRaw: "Стационар радар", location: place,
                     speedKmh: speed, date: date, lat: 41.31, lon: 69.28, limitKmh: limit)
    }

    static var records: [TripRecord] {
        let calendar = Calendar.current
        let week = StatsPeriod.week.interval(containing: now)
        var result: [TripRecord] = []
        let plan: [(day: Int, hour: Int, km: Double, score: Double, passes: [(Int, String, Double)])] = [
            (0, 8, 13.8, 96, [(1, "Амира Темура", 58)]),
            (0, 18, 14.2, 55, [(2, "Юнусабад", 88), (3, "Ниёзбек йули", 64)]),
            (1, 9, 21.0, 70, [(2, "Юнусабад", 78)]),
            (2, 8, 12.4, 90, [(1, "Амира Темура", 61)]),
            (3, 19, 30.1, 62, [(4, "Малая кольцевая", 66)]),
            (4, 8, 13.8, 98, []),
            (4, 18, 14.6, 80, [(1, "Амира Темура", 57)]),
            (5, 11, 9.2, 100, []),
            (6, 13, 12.9, 84, [(3, "Ниёзбек йули", 59)]),
        ]
        for item in plan {
            guard let day = calendar.date(byAdding: .day, value: item.day, to: week.start),
                  let start = calendar.date(byAdding: .hour, value: item.hour, to: day),
                  start < now else { continue }
            let passes = item.passes.map { pass($0.0, $0.1, $0.2, at: start.addingTimeInterval(600)) }
            result.append(TripRecord(id: start.timeIntervalSince1970, startedAt: start,
                                     endedAt: start.addingTimeInterval(item.km * 170),
                                     distanceMeters: item.km * 1000, maxSpeedKmh: 92,
                                     passed: passes, score: item.score))
        }
        return result.sorted { $0.startedAt > $1.startedAt }
    }

    static var screen: ItogiScreen {
        let history = records
        return ItogiScreen.build(days: TripDayBook.rebuilt(from: history), history: history,
                                 period: .week, anchor: now, now: now)
    }
}

/// Превью-обёртка: SE (375), язык и тема — как у остальных превью проекта.
struct ItogiPreviewFrame<Content: View>: View {
    let locale: String
    let scheme: ColorScheme
    @ViewBuilder var content: Content

    var body: some View {
        ScrollView {
            VStack(spacing: Theme.Space.edge) { content }
                .padding(Theme.Space.edge)
        }
        .frame(width: 375, height: 812)
        .background(Theme.background)
        .environment(\.locale, Locale(identifier: locale))
        .environment(\.colorScheme, scheme)
    }
}

#Preview("Итог периода · SE · ru · ночь") {
    @Previewable @State var day: Date? = nil
    let screen = ItogiPreviewData.screen
    ItogiPreviewFrame(locale: "ru", scheme: .dark) {
        ItogiPeriodHero(period: .week, distanceMeters: screen.summary.distance,
                        movingDuration: screen.summary.movingDuration, trips: screen.summary.trips,
                        verdict: TripStatsSheet.verdict(screen.summary),
                        bars: screen.bars, unit: screen.barUnit,
                        selectedDay: $day,
                        dayFacts: { TripStatsSheet.dayFacts($0, days: TripDayBook.rebuilt(from: ItogiPreviewData.records)) }) {
            EmptyView()
        }
    }
}
#endif
