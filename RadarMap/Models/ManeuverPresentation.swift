//
//  ManeuverPresentation.swift
//  RadarMap
//
//  Что показать в карточке манёвра сейчас (снимки владельца 11.12):
//  «держитесь правее на улицу Беруни» висело с 2 км, пока дорога шла прямо,
//  а голос о плавных манёврах издалека молчит — карточка просила действия,
//  которого ещё не нужно, и водитель искал поворот там, где его нет.
//
//  Плавный манёвр (развилка, съезд, «плавно правее») издалека — «Прямо»
//  с расстоянием и строкой «затем …»: сейчас делать нечего. Ближе — сам
//  манёвр. Резкий поворот и разворот показываются сразу: под них
//  перестраиваются заранее.
//

import CoreLocation

nonisolated enum ManeuverPresentation {

    enum Stage: Equatable, Sendable {
        /// «Прямо 2,0 км», ниже — «затем» и сам манёвр.
        case ahead
        /// Манёвр крупно.
        case maneuver
    }

    /// Плавный манёвр — тот, что решается на подходе. «Прямо» сюда не входит:
    /// «Прямо, затем прямо» ничего не сообщает.
    static func isGentle(kind: ManeuverKind?, isFork: Bool) -> Bool {
        if isFork { return true }
        switch kind {
        case .slightLeft?, .slightRight?: return true
        default:                          return false
        }
    }

    /// С какого расстояния плавный манёвр показывается сам: в городе — с
    /// `gentleManeuverShowMeters`, на скорости — за `gentleManeuverShowSeconds`.
    static func showDistance(speedKmh: Double) -> Double {
        max(AppConfig.gentleManeuverShowMeters, max(0, speedKmh) / 3.6 * AppConfig.gentleManeuverShowSeconds)
    }

    /// Стадия карточки. `shownBefore` — манёвр уже показывался крупно: назад к
    /// «Прямо» не возвращаемся, даже если скорость упала и порог сузился.
    static func stage(kind: ManeuverKind?, isFork: Bool, distance: CLLocationDistance,
                      speedKmh: Double, shownBefore: Bool = false) -> Stage {
        guard isGentle(kind: kind, isFork: isFork), !shownBefore, distance.isFinite else { return .maneuver }
        return distance > showDistance(speedKmh: speedKmh) ? .ahead : .maneuver
    }

    /// Фраза в карточке. На развилке без полос OSRM — только «На улицу
    /// Беруни»: «правее» уже сказано значком развилки и строкой ряда под
    /// фразой («Перестройтесь правее до развилки»), третий раз — шум. Голос
    /// говорит полную фразу (`text`): у него значка нет.
    static func cardText(_ step: RouteStep) -> String {
        guard step.isFork, step.lanes.isEmpty, step.kind?.side != nil, let short = step.shortText,
              step.text.hasPrefix(short) else { return step.text }
        // Узбекская связка « — %@ tomon» начинается с тире: его в начале строки не оставляем.
        let rest = step.text.dropFirst(short.count)
            .trimmingCharacters(in: .whitespaces.union(CharacterSet(charactersIn: "—–-:,")))
        guard let first = rest.first else { return step.text }
        return first.uppercased() + rest.dropFirst()
    }

    /// Подпись ряда на перекрёстке, который проезжаем прямо: «перекрёсток
    /// прямо: из любого ряда, кроме левого». Без «перекрёстка» фраза под
    /// разворотом читалась как совет к самому развороту — «кроме левого»
    /// там, где разворачиваться как раз из левого.
    static func noticePhrase(_ lanePhrase: String?) -> String {
        guard let lanePhrase, let first = lanePhrase.first else {
            return String(localized: "Ряд для проезда прямо")
        }
        let lowered = first.lowercased() + lanePhrase.dropFirst()
        return String(format: String(localized: "Перекрёсток прямо: %@"), lowered)
    }
}
