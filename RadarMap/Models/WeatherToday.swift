//
//  WeatherToday.swift
//  RadarMap
//
//  Погода главного экрана (план 03.12, этап 3): файл weather/today.json
//  (server/build_weather_today.py) — по ~40 точкам «сейчас», мин/макс на сутки и
//  явления с часами начала и конца. Телефон качает весь файл и сам берёт
//  ближайшую точку: где он, сервер не узнаёт.
//
//  Это прогноз и данные для показа — на оповещения о камерах не влияет никак
//  (ARCHITECTURE.md, правило 20), поэтому файл не подписан. Чистая логика;
//  покрыто WeatherTodayTests.
//

import CoreLocation
import Foundation

nonisolated enum WeatherToday {

    /// Явление — в порядке важности для водителя (как HAZARDS на сервере).
    enum Hazard: String, CaseIterable, Sendable {
        case ice, snow, fog, storm, dust, wind
        case rainHeavy = "rain_heavy"
        case frost, heat

        var rank: Int { Self.allCases.firstIndex(of: self) ?? Self.allCases.count }
    }

    /// Цвет плашки: холод (гололёд, снег, мороз) — голубой, остальное —
    /// янтарный. Красного нет: красный на этой карте — камера.
    enum Tone: Sendable { case cold, warning }

    struct Window: Equatable, Sendable {
        let hazard: Hazard
        /// 1 — «внимание», 2 — «опасно».
        let level: Int
        let from: Date
        let to: Date
        /// Худшая видимость окна, м (туман, пыль).
        var visibility: Int?
        /// Сильнейший порыв, м/с.
        var gust: Int?
        /// Крайняя температура окна (жара, мороз), °C.
        var temperature: Int?
        /// Предупреждение Узгидромета, а не расчёт по прогнозу.
        var official = false
    }

    struct Point: Equatable, Sendable {
        let id: String
        let nameRu: String
        let nameUz: String
        let latitude: Double
        let longitude: Double
        let code: Int?
        let temperature: Double?
        let tmin: Double?
        let tmax: Double?
        let windows: [Window]
    }

    struct Snapshot: Equatable, Sendable {
        let generated: Date
        let points: [Point]
    }

    /// Что показать: температура и значок погоды ближайшей точки и главное явление.
    struct Reading: Equatable, Sendable {
        let pointID: String
        let temperature: Double?
        let code: Int?
        let main: Window?
    }

    // MARK: - Разбор

    /// today.json версии 1. Другая версия или не JSON — nil: догадка о чужом
    /// формате хуже молчания. Лишние поля пропускаются, незнакомое явление —
    /// тоже (новый вид на сервере старая сборка не назовёт).
    static func decode(_ data: Data) -> Snapshot? {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              object["v"] as? Int == 1,
              let generated = number(object["gen"]),
              let rows = object["points"] as? [[String: Any]] else { return nil }
        let points = rows.compactMap { row -> Point? in
            guard let id = row["id"] as? String, !id.isEmpty,
                  let lat = number(row["lat"]), let lon = number(row["lon"]),
                  (-90...90).contains(lat), (-180...180).contains(lon),
                  let ru = row["name_ru"] as? String, let uz = row["name_uz"] as? String else { return nil }
            let now = row["now"] as? [String: Any] ?? [:]
            let today = row["today"] as? [String: Any] ?? [:]
            let windows = (row["hazards"] as? [[String: Any]] ?? []).compactMap(window)
            return Point(id: id, nameRu: ru, nameUz: uz, latitude: lat, longitude: lon,
                         code: number(now["code"]).map { Int($0) }, temperature: number(now["t"]),
                         tmin: number(today["tmin"]), tmax: number(today["tmax"]), windows: windows)
        }
        return Snapshot(generated: Date(timeIntervalSince1970: generated), points: points)
    }

    private static func window(_ item: [String: Any]) -> Window? {
        guard let hazard = (item["k"] as? String).flatMap(Hazard.init(rawValue:)),
              let from = number(item["from"]), let to = number(item["to"]), to > from else { return nil }
        let level = number(item["lvl"]).map { Int($0) } ?? 1
        return Window(hazard: hazard, level: min(2, max(1, level)),
                      from: Date(timeIntervalSince1970: from), to: Date(timeIntervalSince1970: to),
                      visibility: number(item["vis"]).map { Int($0) },
                      gust: number(item["gust"]).map { Int($0) },
                      temperature: number(item["t"]).map { Int($0) },
                      official: item["src"] as? String == "uzhydromet")
    }

    private static func number(_ value: Any?) -> Double? {
        if let value = value as? Double, value.isFinite { return value }
        if let value = value as? Int { return Double(value) }
        return nil
    }

    // MARK: - Решение

    /// Ближайшая точка не дальше `weatherTodayMaxDistance`; дальше — данных нет:
    /// погода Карши в Нукусе хуже, чем никакая.
    static func nearest(_ points: [Point], to position: CLLocationCoordinate2D) -> Point? {
        var best: (point: Point, distance: Double)?
        for point in points {
            let distance = GeoMath.fastDistance(position.latitude, position.longitude, point.latitude, point.longitude)
            if distance <= AppConfig.weatherTodayMaxDistance, best.map({ distance < $0.distance }) ?? true {
                best = (point, distance)
            }
        }
        return best?.point
    }

    /// Главное явление: из идущих и начинающихся в ближайшие
    /// `weatherTodaySpeakLeadSeconds` (если таких нет — из всех) — худший уровень,
    /// затем то, что раньше (идущее — «сейчас»), затем важность вида.
    /// Будущий «опасный» туман не прячет идущий гололёд.
    static func main(of windows: [Window], now: Date) -> Window? {
        let live = windows.filter { $0.to > now }
        let soon = live.filter { $0.from.timeIntervalSince(now) <= AppConfig.weatherTodaySpeakLeadSeconds }
        return (soon.isEmpty ? live : soon).min { a, b in
            if a.level != b.level { return a.level > b.level }
            let startA = max(a.from, now), startB = max(b.from, now)
            if startA != startB { return startA < startB }
            if a.hazard.rank != b.hazard.rank { return a.hazard.rank < b.hazard.rank }
            return a.official && !b.official
        }
    }

    /// Файл старше `weatherTodayHazardMaxAge` — без явлений (вчерашний гололёд
    /// не сегодняшний), старше `weatherTodayTemperatureMaxAge` — ничего.
    static func reading(_ snapshot: Snapshot, at position: CLLocationCoordinate2D, now: Date) -> Reading? {
        let age = now.timeIntervalSince(snapshot.generated)
        guard age <= AppConfig.weatherTodayTemperatureMaxAge,
              age >= -AppConfig.weatherTodayHazardMaxAge,
              let point = nearest(snapshot.points, to: position) else { return nil }
        let main = age <= AppConfig.weatherTodayHazardMaxAge ? main(of: point.windows, now: now) : nil
        return Reading(pointID: point.id, temperature: point.temperature, code: point.code, main: main)
    }

    /// «Понятно» — до конца дня для этого вида явления: новое явление в тот же
    /// день карточку покажет снова.
    static func dismissKey(_ window: Window, now: Date, calendar: Calendar = .current) -> String {
        let day = calendar.dateComponents([.year, .month, .day], from: now)
        return "\(day.year ?? 0)-\(day.month ?? 0)-\(day.day ?? 0)|\(window.hazard.rawValue)"
    }

    /// Окно дошло до края прогноза: конец — это горизонт, а не погода.
    static func isOpenEnded(_ window: Window, generated: Date) -> Bool {
        window.to.timeIntervalSince(generated) >= AppConfig.weatherTodayOpenEndedSeconds
    }

    // MARK: - Утром до выезда (Р2)

    /// Утреннее уведомление: когда показать и о каком явлении.
    struct Morning: Equatable, Sendable {
        let fire: Date
        let departure: Date
        let window: Window
    }

    /// Явления файла ещё можно верить: не старше `weatherTodayHazardMaxAge`
    /// и не из будущего.
    static func hazardsFresh(_ snapshot: Snapshot, now: Date) -> Bool {
        abs(now.timeIntervalSince(snapshot.generated)) <= AppConfig.weatherTodayHazardMaxAge
    }

    /// Уведомление за `weatherMorningLeadMinutes` до обычного выезда на работу —
    /// если явление застанет в дороге: идёт в момент выезда или начнётся, пока
    /// едем (`drive` — обычное время в пути). Началось после приезда или
    /// кончилось до выезда — nil. Выезд — ближайший рабочий день, у которого
    /// время уведомления ещё впереди: сегодня, а если сегодняшнее прошло (или
    /// `skipToday` — сегодня уже едем или доехали) — завтра, и только по
    /// явлению на завтра. Обычного выезда нет — сюда не приходят: «в 7:00 по
    /// умолчанию» не бывает.
    static func morning(windows: [Window], departureMinute: Int, drive: TimeInterval, now: Date,
                        skipToday: Bool = false, calendar: Calendar = .current,
                        isWorkday: (Date) -> Bool = { UzHolidays.isWorkday($0) }) -> Morning? {
        guard (0..<24 * 60).contains(departureMinute) else { return nil }
        let lead = Double(AppConfig.weatherMorningLeadMinutes) * 60
        let today = calendar.startOfDay(for: now)
        for offset in 0...1 where !(offset == 0 && skipToday) {
            guard let day = calendar.date(byAdding: .day, value: offset, to: today),
                  let departure = calendar.date(bySettingHour: departureMinute / 60, minute: departureMinute % 60,
                                                second: 0, of: day),
                  departure.addingTimeInterval(-lead) > now, isWorkday(day) else { continue }
            let arrival = departure.addingTimeInterval(max(0, drive))
            let met = windows.filter { $0.level >= 1 && $0.from <= arrival && $0.to > departure }
            guard let window = main(of: met, now: departure) else { return nil }
            return Morning(fire: departure.addingTimeInterval(-lead), departure: departure, window: window)
        }
        return nil
    }

    // MARK: - Значки

    /// Имена значков погоды из набора (`WeatherIconArt`, мастер weather.json).
    static let glyphNames: Set<String> = ["cloud", "ice", "snow", "fog", "wind", "rain", "dust", "thunder", "heat",
                                          "frost", "sun", "moon", "partly", "partly_night", "thermo"]

    /// Значок явления — имя глифа набора. Одно место выбора.
    static func symbol(_ hazard: Hazard) -> String {
        switch hazard {
        case .ice:       return "ice"
        case .snow:      return "snow"
        case .fog:       return "fog"
        case .storm:     return "thunder"
        case .dust:      return "dust"
        case .wind:      return "wind"
        case .rainHeavy: return "rain"
        case .frost:     return "frost"
        case .heat:      return "heat"
        }
    }

    /// Значок явления для виджета: целевой объект виджета не видит набор, там системные символы.
    static func widgetSymbol(_ hazard: Hazard) -> String {
        switch hazard {
        case .ice:       return "thermometer.snowflake"
        case .snow:      return "cloud.snow.fill"
        case .fog:       return "cloud.fog.fill"
        case .storm:     return "cloud.bolt.rain.fill"
        case .dust:      return "aqi.medium"
        case .wind:      return "wind"
        case .rainHeavy: return "cloud.heavyrain.fill"
        case .frost:     return "snowflake"
        case .heat:      return "thermometer.sun.fill"
        }
    }

    /// Значок погоды по коду WMO для чипа без явления.
    static func symbol(code: Int?, daylight: Bool) -> String {
        switch code ?? -1 {
        case 0:            return daylight ? "sun" : "moon"
        case 1, 2:         return daylight ? "partly" : "partly_night"
        case 3:            return "cloud"
        case 45, 48:       return "fog"
        case 51...57, 61...67, 80...82: return "rain"
        case 71...77, 85, 86:  return "snow"
        case 95...99:      return "thunder"
        default:           return "thermo"
        }
    }

    static func tone(_ hazard: Hazard) -> Tone {
        switch hazard {
        case .ice, .snow, .frost: return .cold
        default:                  return .warning
        }
    }

    /// «−2°»: настоящий минус, без плюса у положительных (кроме жары).
    static func degrees(_ value: Double, signed: Bool = false) -> String {
        let rounded = Int(value.rounded())
        if rounded < 0 { return "\u{2212}\(-rounded)°" }
        return signed && rounded > 0 ? "+\(rounded)°" : "\(rounded)°"
    }
}

// MARK: - Слова

/// Тексты — на языке приложения через каталог (ru + uz).
extension WeatherToday.Window {

    /// «Сегодня гололёд», «Утром туман», «Жара +42°».
    func title(now: Date, calendar: Calendar = .current) -> String {
        switch hazard {
        case .ice:
            return calendar.isDate(max(from, now), inSameDayAs: now)
                ? String(localized: "Сегодня гололёд") : String(localized: "Завтра гололёд")
        case .snow:
            // Снег ещё впереди — со временем суток: «Снегопад · 9°» при снеге
            // ночью читался как снег прямо сейчас при плюсе.
            guard from > now else { return String(localized: "Снегопад") }
            switch calendar.component(.hour, from: from) {
            case 5..<12:  return String(localized: "Утром снегопад")
            case 12..<18: return String(localized: "Днём снегопад")
            case 18..<22: return String(localized: "Вечером снегопад")
            default:      return String(localized: "Ночью снегопад")
            }
        case .fog:
            switch calendar.component(.hour, from: max(from, now)) {
            case 5..<12:  return String(localized: "Утром туман")
            case 18..<22: return String(localized: "Вечером туман")
            case 22..<24, 0..<5: return String(localized: "Ночью туман")
            default:      return String(localized: "Туман")
            }
        case .storm:     return String(localized: "Гроза")
        case .dust:      return String(localized: "Пыльная буря")
        case .wind:      return String(localized: "Сильный ветер")
        case .rainHeavy: return String(localized: "Ливень")
        case .frost:
            return temperature.map { String(format: String(localized: "Мороз %@"),
                                            WeatherToday.degrees(Double($0))) } ?? String(localized: "Мороз")
        case .heat:
            return temperature.map { String(format: String(localized: "Жара %@"),
                                            WeatherToday.degrees(Double($0), signed: true)) } ?? String(localized: "Жара")
        }
    }

    /// Заголовок карточки главного экрана: «Ливень · 6°» — градусы в самой
    /// карточке, второго чипа погоды рядом нет (docs/design_language.md, 4.1).
    /// У мороза и жары градусы уже в заголовке.
    func cardTitle(now: Date, current: Double?, calendar: Calendar = .current) -> String {
        let head = title(now: now, calendar: calendar)
        guard let current, hazard != .frost, hazard != .heat else { return head }
        return head + " · " + WeatherToday.degrees(current)
    }

    /// Части второй строки: «до 10:00», «тормозной путь длиннее».
    func details(now: Date, generated: Date) -> [String] {
        let time = timePhrase(now: now, generated: generated)
        let vis = visibility.map { String(format: String(localized: "видимость %@"),
                                          Formatting.unbreakable(String(format: String(localized: "%@ м"), String($0)))) }
        var parts: [String?]
        switch hazard {
        case .ice:       parts = [time, String(localized: "тормозной путь длиннее")]
        case .snow:      parts = [time ?? String(localized: "держите дистанцию")]
        case .fog:       parts = [vis, time]
        case .storm:     parts = [time, String(localized: "держите дистанцию")]
        case .dust:      parts = [vis ?? time]
        case .wind:      parts = [gustPhrase, time]
        case .rainHeavy: parts = [time, String(localized: "на дорогах вода")]
        case .frost:     parts = [time, String(localized: "прогрейте машину")]
        case .heat:      parts = [String(localized: "проверьте давление в шинах")]
        }
        if official { parts.insert(String(localized: "Узгидромет"), at: 0) }
        return parts.compactMap { $0 }
    }

    /// «порывы до 20 м/с».
    private var gustPhrase: String? {
        gust.map { String(format: String(localized: "порывы до %@"),
                          Formatting.unbreakable(String(format: String(localized: "%@ м/с"), String($0)))) }
    }

    /// Текст утреннего уведомления (Р2): «до 10:00 · выезжайте чуть раньше».
    /// Время — на момент показа; заголовок — `title(now: fire)`, как у карточки.
    func morningBody(at fire: Date, generated: Date) -> String {
        var parts: [String?] = [timePhrase(now: fire, generated: generated)]
        switch hazard {
        case .ice, .snow, .fog, .storm, .rainHeavy:
            parts.append(String(localized: "выезжайте чуть раньше"))
        case .dust:  parts.append(String(localized: "включите ближний свет"))
        case .wind:  parts.append(gustPhrase ?? String(localized: "держите дистанцию"))
        case .frost: parts.append(String(localized: "прогрейте машину"))
        case .heat:  parts = [String(localized: "проверьте давление в шинах")]
        }
        if official { parts.insert(String(localized: "Узгидромет"), at: 0) }
        return parts.compactMap { $0 }.joined(separator: " · ")
    }

    /// «до 10:00» для идущего, «с 14:00 до 18:00» для будущего; край прогноза — без «до».
    private func timePhrase(now: Date, generated: Date) -> String? {
        let open = WeatherToday.isOpenEnded(self, generated: generated)
        if from <= now {
            return open ? nil : String(format: String(localized: "до %@"), Formatting.clock(to))
        }
        if open { return String(format: String(localized: "с %@"), Formatting.clock(from)) }
        return String(format: String(localized: "с %1$@ до %2$@"), Formatting.clock(from), Formatting.clock(to))
    }

    /// Строка виджета (3.7): «Гололёд до 10:00», «Гроза с 14:00 до 18:00»;
    /// у края прогноза — одно имя явления.
    func widgetLine(now: Date, generated: Date) -> String {
        [name, timePhrase(now: now, generated: generated)].compactMap { $0 }.joined(separator: " ")
    }

    /// Имя явления без «сегодня» и «утром»: время скажет строка за ним.
    var name: String {
        switch hazard {
        case .ice:       return String(localized: "Гололёд")
        case .snow:      return String(localized: "Снегопад")
        case .fog:       return String(localized: "Туман")
        case .storm:     return String(localized: "Гроза")
        case .dust:      return String(localized: "Пыльная буря")
        case .wind:      return String(localized: "Сильный ветер")
        case .rainHeavy: return String(localized: "Ливень")
        case .frost:     return String(localized: "Мороз")
        case .heat:      return String(localized: "Жара")
        }
    }

    /// Вторая строка карточки: «до 10:00 · тормозной путь длиннее».
    func detail(now: Date, generated: Date) -> String {
        details(now: now, generated: generated).joined(separator: " · ")
    }

    /// Подпись карточки в одну строку — от полной к короткой: сначала без
    /// источника (Узгидромет), затем одна главная часть. Карточка берёт первую,
    /// что помещается целиком (MapInfoText), — без переноса «на / дорогах».
    func detailVariants(now: Date, generated: Date) -> [String] {
        var parts = details(now: now, generated: generated)
        guard !parts.isEmpty else { return [] }
        var variants = [parts.joined(separator: " · ")]
        if official, parts.count > 1 {
            parts.removeFirst()
            variants.append(parts.joined(separator: " · "))
        }
        if parts.count > 1 { variants.append(parts[0]) }
        return variants
    }

    /// Фраза голосом при старте поездки: «Сегодня гололёд, до 10:00, тормозной путь длиннее».
    func spoken(now: Date, generated: Date) -> String {
        ([title(now: now)] + details(now: now, generated: generated)).joined(separator: ", ")
    }
}
