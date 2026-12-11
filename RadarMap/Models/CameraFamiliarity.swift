//
//  CameraFamiliarity.swift
//  RadarMap
//
//  «Свои» камеры: те, что вы проезжаете регулярно и спокойно.
//
//  Дорога дом→работа проходит одни и те же восемь камер дважды в день. Через
//  две недели голос на них перестаёт быть помощью и становится шумом, и
//  дальше сценарий известен: человек выключает звук, приложение теряет весь
//  смысл, приложение удаляют. Это главный риск удержания у любого антирадара,
//  и лечится он не «сделать голос тише», а «замолчать там, где сказать нечего».
//
//  Условие намеренно строгое в одну сторону: камера становится своей, только
//  если её проезжали много раз в разные дни, с запасом до лимита И НИ РАЗУ с
//  превышением за окно наблюдения. Одно нарушение — и она снова говорит.
//  Тишина здесь покупается доказанной привычкой ездить у неё спокойно, а не
//  просто частотой.
//
//  Привычка доказана для ТОЙ камеры и ТОГО лимита: проезды у точки, откуда
//  камеру с тех пор перенесли, не в счёт, а прежние проезды судятся и по
//  последнему известному лимиту — сменили знак 60 на 40, и 55 «по привычке»
//  уже штраф.
//

import CoreLocation
import Foundation

nonisolated enum CameraFamiliarity {
    /// Сколько спокойных проездов делают камеру своей.
    static var minPasses: Int { AppConfig.familiarMinPasses }
    /// За какое окно смотрим историю.
    static var windowDays: Int { AppConfig.familiarWindowDays }

    /// Что история говорит об одной камере.
    enum Status: Equatable, Sendable {
        /// Своя: голос о ней молчит.
        case familiar
        /// Копим: спокойных проездов или разных дней пока мало.
        case learning(calmPasses: Int, calmDays: Int)
        /// В окне было превышение — камера говорит.
        case speeding
        /// Слишком часто впритык к лимиту — спокойная езда не доказана.
        case tight
    }

    /// Один проезд по мерке тишины.
    enum Verdict: Equatable {
        case calm, tight, speeding
    }

    /// Сводка для страницы «Приложение учится».
    struct Summary: Equatable, Sendable {
        /// Молчим у стольких камер.
        var familiar = 0
        /// Скоро станут своими: спокойные проезды есть, но пока мало.
        var learning = 0
        /// Голос вернулся: в окне было превышение.
        var speeding = 0
        /// Голос не уходит: часто проезжаем впритык к лимиту.
        var tight = 0
    }

    /// Идентификаторы «своих» камер по истории поездок.
    ///
    /// `now` параметром, а не `Date()` внутри: расчёт обязан быть
    /// воспроизводимым в тестах (то же правило, что у PeriodSummary).
    /// `cameraCoordinate` — нынешняя точка камеры (nil — неизвестна, перенос
    /// не проверяем).
    static func familiarIDs(history: [TripRecord], now: Date,
                            cameraCoordinate: (Int) -> CLLocationCoordinate2D? = { _ in nil },
                            calendar: Calendar = .current,
                            minPasses: Int = minPasses,
                            windowDays: Int = windowDays) -> Set<Int> {
        Set(statuses(history: history, now: now, cameraCoordinate: cameraCoordinate,
                     calendar: calendar, minPasses: minPasses, windowDays: windowDays)
            .compactMap { $0.value == .familiar ? $0.key : nil })
    }

    /// Состояние каждой камеры, проезды которой есть в окне.
    static func statuses(history: [TripRecord], now: Date,
                         cameraCoordinate: (Int) -> CLLocationCoordinate2D? = { _ in nil },
                         calendar: Calendar = .current,
                         minPasses: Int = minPasses,
                         windowDays: Int = windowDays) -> [Int: Status] {
        let since = now.addingTimeInterval(-Double(windowDays) * 86400)
        var byCamera: [Int: [PassedCamera]] = [:]
        for record in history where record.endedAt >= since {
            for pass in record.passed where pass.date >= since {
                byCamera[pass.cameraID, default: []].append(pass)
            }
        }

        var result: [Int: Status] = [:]
        for (id, all) in byCamera {
            let here = cameraCoordinate(id)
            let passes = all.filter { !wasElsewhere($0, camera: here) }
            // Перенос забывает спокойные проезды, но не превышение: оно — доказательство
            // против тишины, где бы ни стояла камера.
            let speedingElsewhere = all.contains {
                wasElsewhere($0, camera: here)
                    && verdict(speedKmh: $0.speedKmh, limitKmh: $0.limitKmh, latestLimitKmh: nil) == .speeding
            }
            guard !passes.isEmpty else {
                if speedingElsewhere { result[id] = .speeding }
                continue
            }
            let latestLimit = passes.filter { $0.limitKmh != nil }.max { $0.date < $1.date }?.limitKmh
            var calm = 0
            var tight = 0
            var speeding = speedingElsewhere
            var calmDays: Set<Date> = []
            for pass in passes {
                switch verdict(speedKmh: pass.speedKmh, limitKmh: pass.limitKmh, latestLimitKmh: latestLimit) {
                case .speeding: speeding = true
                case .tight: tight += 1
                case .calm:
                    calm += 1
                    calmDays.insert(calendar.startOfDay(for: pass.date))
                }
            }
            let tooTight = Double(tight) > AppConfig.familiarMaxTightShare * Double(calm + tight)
            let status: Status = if speeding {
                .speeding
            } else if tooTight, calm + tight >= minPasses {
                .tight
            } else if !tooTight, calm >= minPasses, calmDays.count >= AppConfig.familiarMinDays {
                .familiar
            } else {
                .learning(calmPasses: calm, calmDays: calmDays.count)
            }
            result[id] = status
        }
        return result
    }

    /// Проезд по мерке тишины.
    ///
    /// Превышение считаем по ЛЮБОМУ лимиту, включая предположенный: здесь
    /// речь не о деньгах, а о том, можно ли молчать. Камера в зоне 60
    /// фиксирует уже на 66, и цена ошибки тут не «лишний совет», а штраф, о
    /// котором мы промолчали.
    ///
    /// Лимит здесь — уже поднятый до пола фиксации (EnforcedLimit), и это та
    /// же логика, а не её послабление: вопрос «возможен ли тут штраф». Из
    /// лимита проезда и последнего известного у камеры берём меньший —
    /// снижение знака делает прежнюю привычку превышением, повышение ничего
    /// не прощает. Без лимита нарушения не выдумываем.
    static func verdict(speedKmh: Double, limitKmh: Int?, latestLimitKmh: Int?) -> Verdict {
        guard let limit = [limitKmh, latestLimitKmh].compactMap({ $0 }).min() else { return .calm }
        let over = speedKmh - Double(limit)
        if over > FineSchedule.toleranceKmh { return .speeding }
        if over > AppConfig.familiarHeadroomKmh { return .tight }
        return .calm
    }

    /// Проезд был у другой точки: камеру с тех пор перенесли (правка
    /// модератора). Старая запись без координат — переноса не доказать.
    static func wasElsewhere(_ pass: PassedCamera, camera: CLLocationCoordinate2D?) -> Bool {
        guard let camera, let lat = pass.lat, let lon = pass.lon else { return false }
        return GeoMath.fastDistance(lat, lon, camera.latitude, camera.longitude) > AppConfig.familiarMovedMeters
    }

    /// Держится ли тишина у своей камеры сейчас. `overKmh` — устойчивое
    /// превышение (nil — не превышаем). Своя она потому, что у неё едут
    /// спокойно; сегодня едем иначе — говорим.
    static func holdsSilence(overKmh: Double?) -> Bool {
        guard let overKmh else { return true }
        return overKmh <= AppConfig.familiarHeadroomKmh
    }

    static func summary(_ statuses: [Int: Status]) -> Summary {
        var out = Summary()
        for status in statuses.values {
            switch status {
            case .familiar: out.familiar += 1
            case .learning(let calm, _): if calm > 0 { out.learning += 1 }
            case .speeding: out.speeding += 1
            case .tight: out.tight += 1
            }
        }
        return out
    }
}
