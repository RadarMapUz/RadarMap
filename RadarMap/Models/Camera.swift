//
//  Camera.swift
//  RadarMap
//
//  Модель камеры видеофиксации (шаг 2).
//

import Foundation
import CoreLocation

/// Тип устройства фиксации. Строковое значение из PDF маппится в понятные категории,
/// неизвестные типы попадают в `.other`, чтобы приложение не падало на новых данных.
nonisolated enum CameraType: Hashable {
    case stationaryCamera   // «Стационар камера» — фиксирует все нарушения
    case stationaryRadar    // «Стационар радар» — только превышение скорости
    case intelligentRadar   // «Интеллектуал + радар» — новое поколение, фиксирует всё + скорость
    case mobileRadar        // «Передвижной радар» — краудсорсинг, живёт несколько часов
    case tripod             // «Тренога» — переносная камера на обочине (краудсорсинг)
    case dpsPost            // «Пост ДПС» (краудсорсинг)
    case accident           // «ДТП» (краудсорсинг, живёт ~час)
    case other(String)

    init(raw: String) {
        switch raw {
        case "Стационар камера", "Statsionar kamera":   self = .stationaryCamera
        case "Стационар радар", "Statsionar radar":     self = .stationaryRadar
        case "Интеллектуал + радар", "Intellektual + radar": self = .intelligentRadar
        case "Передвижной радар":                        self = .mobileRadar
        case "Тренога":                                  self = .tripod
        case "Пост ДПС":                                 self = .dpsPost
        case "ДТП":                                      self = .accident
        default:                                         self = .other(raw)
        }
    }

    /// Человекочитаемое название для UI.
    var displayName: String {
        switch self {
        case .stationaryCamera: return String(localized: "Стационарная камера")
        case .stationaryRadar:  return String(localized: "Стационарный радар")
        case .intelligentRadar: return String(localized: "Интеллектуальная камера + радар")
        case .mobileRadar:      return String(localized: "Передвижной радар")
        case .tripod:           return String(localized: "Тренога")
        case .dpsPost:          return String(localized: "Пост ДПС")
        case .accident:         return String(localized: "ДТП")
        case .other(let raw):   return raw
        }
    }

    /// Одно слово для короткого городского анонса: в городе камеры идут одна за
    /// другой, и «Стационарная камера впереди, 300 метров» на каждую — это уже
    /// не помощь, а болтовня. Тип в городе почти не меняет решение водителя.
    var shortName: String {
        switch self {
        case .stationaryCamera, .intelligentRadar: return String(localized: "Камера")
        case .stationaryRadar:                     return String(localized: "Радар")
        default:                                   return displayName
        }
    }

    /// Как тип называет ГОЛОС в полной фразе («… впереди справа, 500 метров»,
    /// «По маршруту … через»). По-русски — как на экране. По-узбекски
    /// стационарные типы — одним словом (решение владельца 23.10, 28.M):
    /// «Statsionar» звучит плохо и не меняет решение водителя, а
    /// «Intellektual kamera va radar» — четыре слова там, где водителю нужно
    /// одно: меряет скорость — значит «Radar». Экран (`displayName`) не
    /// меняется. Свои ключи каталога — чтобы русский текст остался прежним.
    var spokenName: String {
        switch self {
        case .stationaryCamera:
            return String(localized: "voice.kind.stationary_camera", defaultValue: "Стационарная камера",
                          comment: "Голос: тип камеры в полной фразе. uz — одним словом.")
        case .stationaryRadar:
            return String(localized: "voice.kind.stationary_radar", defaultValue: "Стационарный радар",
                          comment: "Голос: тип камеры в полной фразе. uz — одним словом.")
        case .intelligentRadar:
            return String(localized: "voice.kind.intelligent_radar", defaultValue: "Интеллектуальная камера + радар",
                          comment: "Голос: тип камеры в полной фразе. uz — одним словом.")
        default:
            return displayName
        }
    }

    /// Как тип называет голос в короткой городской фразе («Камера, 300 метров»).
    /// Отличается от `shortName` (он же на экране CarPlay) только узбекским
    /// интеллектуальным радаром: «Radar», как и в полной фразе.
    var spokenShortName: String {
        switch self {
        case .intelligentRadar:
            return String(localized: "voice.short.intelligent_radar", defaultValue: "Камера",
                          comment: "Голос: интеллектуальный радар в короткой фразе. uz — «Radar».")
        default:
            return shortName
        }
    }

    /// Короткая фраза в родительном падеже для HUD («до камеры»).
    var genitivePhrase: String {
        switch self {
        case .stationaryCamera: return String(localized: "до камеры")
        case .stationaryRadar:  return String(localized: "до радара")
        case .intelligentRadar: return String(localized: "до камеры")
        case .mobileRadar:      return String(localized: "до передв. радара")
        case .tripod:           return String(localized: "до треноги")
        case .dpsPost:          return String(localized: "до поста ДПС")
        case .accident:         return String(localized: "до ДТП")
        case .other:            return String(localized: "до точки")
        }
    }

    /// Исходная строка типа (для записи в JSON своих камер).
    var sourceString: String {
        switch self {
        case .stationaryCamera: return "Стационар камера"
        case .stationaryRadar:  return "Стационар радар"
        case .intelligentRadar: return "Интеллектуал + радар"
        case .mobileRadar:      return "Передвижной радар"
        case .tripod:           return "Тренога"
        case .dpsPost:          return "Пост ДПС"
        case .accident:         return "ДТП"
        case .other(let raw):   return raw
        }
    }

    /// Камера МЕРЯЕТ скорость — её проезд пишется в историю, рейтинг и
    /// «возможные штрафы». Отметки «Пост ДПС» и «ДТП» скорость не меряют:
    /// проезд мимо них с превышением стоил баллов и «штрафа» (сценарий S6, 20.10).
    var recordsPasses: Bool {
        switch self {
        case .dpsPost, .accident: return false
        default: return true
        }
    }

    /// Внезапная точка: возникла только что, и знать о ней надо всегда —
    /// стационарную камеру на своей дороге водитель помнит, передвижной радар,
    /// треногу или ДТП — нет. Такие никогда не глушим и даём им более широкий
    /// коридор: координата пришла из краудсорса и точна хуже реестровой.
    var isSudden: Bool {
        switch self {
        case .mobileRadar, .tripod, .accident: return true
        default:                               return false
        }
    }

    /// Ключ типа строкой. С 29.C сам значок рисуется не этим SF Symbol, а
    /// глифом камеры (Shared/CameraGlyph, стиль «Монета»): строка осталась
    /// именем картинки в стиле движка, полем Live Activity и сообщения часам
    /// (`CameraGlyph(symbol:)` переводит её обратно) и символом для системных
    /// мест, где картинку не передать (CPRouteDetail).
    var symbolName: String {
        switch self {
        case .stationaryCamera: return "camera.fill"
        case .stationaryRadar:  return "speedometer"
        case .intelligentRadar: return "sensor.tag.radiowaves.forward.fill"
        case .mobileRadar:      return "dot.radiowaves.left.and.right"
        case .tripod:           return "light.beacon.max.fill"
        case .dpsPost:          return "shield.lefthalf.filled"
        case .accident:         return "exclamationmark.triangle.fill"
        case .other:            return "mappin"
        }
    }
}

/// `nonisolated` — камеры перебирает геометрия маршрута и грид-индекс вне main.
nonisolated struct Camera: Identifiable, Codable, Hashable {
    let id: Int
    let region: String
    let city: String
    let location: String
    let lat: Double
    let lon: Double
    let type: String
    let violations: [String]
    /// `true`, если координаты восстановлены приблизительно (битые данные в исходном PDF).
    let needsReview: Bool?
    /// Ось дороги камеры (0–179°, недирекционная), проставляется снапом.
    /// Курс поперёк оси = едем НАД камерой (мост) или по перпендикулярной
    /// улице развязки — такую камеру не алертим и проезд не считаем.
    let axis: Int?
    /// Направление проезжей части (0–359°) — ТОЛЬКО у односторонних дорог, где
    /// OSM знает его однозначно (у разделённой дороги каждая сторона — своя
    /// линия). Есть направление — камера обратной стороны перестаёт быть нашей.
    /// У двусторонней улицы его нет: куда смотрит камера, не знает никто.
    let dir: Int?
    /// Полос на дороге по тегу OSM — из них считается ширина коридора вместо
    /// одной константы на весь город.
    let lanes: Int?
    /// Класс дороги OSM («primary», «residential», …): мгновенный контекст
    /// «город или трасса», не дожидаясь трёх минут детектора.
    let cls: String?
    /// Кусок проезжей части вокруг камеры: пары дельт (lat, lon) в 1e-6°
    /// от координаты камеры. По нему считается настоящее «я на этой дороге».
    let road: [Int]?
    /// Дорога разделённая: рядом идёт параллельная проезжая часть обратного
    /// направления. Значит по обратной стороне реально едут — и одиночная
    /// камера может снимать её тоже.
    let split: Bool?
    /// Рядом стоит камера обратного направления: стороны дороги поделены между
    /// двумя камерами, каждая смотрит свою.
    let twin: Bool?
    /// Лимит скорости в точке камеры из базы (`cameras.json`), км/ч; nil — не задан.
    let speedLimit: Int?
    /// Краудсорсинговая точка: подтвердил ли её независимый водитель (сервер,
    /// /api/mobile). nil — не краудсорс (базовая или своя камера). false —
    /// точка на испытательном сроке: рисуется призраком, голос говорит
    /// «возможно». Предупреждаем в любом случае — тишина хуже.
    let mobileConfirmed: Bool?
    /// Срок отметки водителей (с сервера); nil — не краудсорс. По нему
    /// истёкшая отметка гаснет и без связи — и в тихом фоне, где опроса нет
    /// (геозоны, уведомление о приближении; сценарий S5, 20.10).
    let mobileExpires: Date?
    /// Свежесть отметки водителей (пункт 82); nil — не краудсорс.
    let mobileFresh: TripodFreshness.Info?
    /// Кого снимает камера (этап 3 плана панели): `own` — встречных объективу,
    /// `both` — обе стороны. nil — как было: по `twin`/`split`.
    let covers: CameraCovers?
    /// Что камера фиксирует. nil — по типу, как раньше (скорость).
    let checks: [CameraCheck]?
    /// Зона вдоль бордюра для «остановка запрещена» и автобусной полосы:
    /// 2…20 пар `[lat, lon]`.
    let zone: [[Double]]?
    /// Часы действия зоны; nil — всегда.
    let hours: CameraHours?

    /// Отметка водителей, чей срок вышел.
    func isExpiredMobile(at now: Date) -> Bool {
        mobileExpires.map { $0 <= now } ?? false
    }

    /// Стороны дороги ДОКАЗАННО поделены — только тогда геометрии можно глушить
    /// камеру за то, что мы едем по обратной проезжей части.
    ///
    /// Доказательство одно из двух: рядом стоит парная камера обратного
    /// направления (каждая смотрит свою сторону) либо дорога заведомо не
    /// разделена — тогда обратной проезжей части просто не существует.
    ///
    /// Без доказательства камера вполне может снимать И обратную сторону, и
    /// молчание про неё хуже лишнего предупреждения. Отсутствие признаков
    /// (старая база) — это тоже «не доказано»: неизвестность трактуем в пользу
    /// предупреждения. Таких камер половина базы, поэтому это главный
    /// предохранитель против пропусков.
    var sidesAreProven: Bool {
        guard profileMayMute else { return false }
        // Панель сказала прямо: `both` — снимает обе стороны, глушить нельзя
        // даже при паре рядом; `own` — только встречных объективу.
        switch covers {
        case .both?: return false
        case .own?:  return true
        case nil:    break
        }
        if twin == true { return true }
        return split == false
    }

    /// Профилю дороги можно верить: снап нашёл именно проезжую часть. У части
    /// камер он сел на тротуар, переход или платформу (в базе v10 таких 39) —
    /// это ошибка сопоставления, и ни направление такой «дороги», ни её
    /// геометрия к движению машин отношения не имеют. Глушить по ним нельзя:
    /// пешеходный переход идёт ПОПЕРЁК проезжей части, и камера над дорогой
    /// выглядела бы для гейта оси как камера на перпендикулярной улице.
    var hasTrustedRoadProfile: Bool { roadClass.isVehicleRoad }

    /// Профилю можно доверить ТИШИНУ: глушить камеру по оси её дороги, по
    /// направлению и по разделённым сторонам. Снап на второстепенную дорогу
    /// (проезд, жилая зона — `AppConfig.minorSnapRoadClasses`) — чаще всего
    /// промах сопоставления: в базе таких 126, и у 61 в адресе стоит трасса
    /// или проспект. Ось такого проезда к трассе отношения не имеет, а радар
    /// на трассе по ней молчал (прогон 13.3, камеры 3135 и 3136 на D006).
    ///
    /// Камера с непроверенной позицией (`needsReview`: координата
    /// восстановлена приблизительно, снап не нашёл её дорогу по имени) —
    /// тоже нет (14.13): профиль снят у ближайшей к неточной точке дороги, и
    /// это бывает поперечная улица — тогда «поперёк оси» значит «по нашей
    /// дороге». В базе v12 таких камер с профилем, которому раньше верили, 49.
    ///
    /// Подтвердить «камера наша» такой профиль по-прежнему может, а проезды
    /// судятся как раньше (PassGeometry смотрит на hasTrustedRoadProfile).
    var profileMayMute: Bool {
        hasTrustedRoadProfile && !AppConfig.minorSnapRoadClasses.contains(cls ?? "")
            && needsReview != true
    }

    /// Можно ли отбрасывать камеру по НАПРАВЛЕНИЮ движения: нужно и само
    /// направление проезжей части, и доказательство, что стороны поделены.
    var allowsDirectionGate: Bool { dir != nil && sidesAreProven }

    /// Направление для клина на маркере карты; nil — рисуем круг.
    /// Условие то же, что у гейта: нарисовать стрелку камере, чьё направление
    /// база доказать не может, значило бы соврать — она вполне снимает обе
    /// стороны. Одно правило на карту телефона и на карту машины.
    var markerDirection: Int? { allowsDirectionGate ? dir : nil }

    /// Отметка водителей, которую ещё никто независимый не подтвердил:
    /// маркер-призрак и «возможно» в голосе. Для некраудсорса всегда false.
    var isUnconfirmedMobile: Bool { mobileConfirmed == false }

    /// Та же камера с другим id (свои камеры при слиянии после нечитаемого старта).
    func withID(_ id: Int) -> Camera {
        Camera(id: id, region: region, city: city, location: location, lat: lat, lon: lon, type: type,
               violations: violations, needsReview: needsReview, axis: axis, dir: dir, lanes: lanes,
               cls: cls, road: road, split: split, twin: twin, mobileConfirmed: mobileConfirmed,
               speedLimit: speedLimit, covers: covers, checks: checks, zone: zone, hours: hours)
    }

    /// Та же камера с другими подписями (своя камера на языке интерфейса, S16).
    func withLabels(region: String, location: String) -> Camera {
        Camera(id: id, region: region, city: city, location: location, lat: lat, lon: lon, type: type,
               violations: violations, needsReview: needsReview, axis: axis, dir: dir, lanes: lanes,
               cls: cls, road: road, split: split, twin: twin, mobileConfirmed: mobileConfirmed,
               mobileExpires: mobileExpires, mobileFresh: mobileFresh, speedLimit: speedLimit,
               covers: covers, checks: checks, zone: zone, hours: hours)
    }

    /// Класс дороги в разобранном виде.
    var roadClass: RoadClass { RoadClass(raw: cls) }

    init(id: Int, region: String, city: String, location: String,
         lat: Double, lon: Double, type: String, violations: [String],
         needsReview: Bool?, axis: Int? = nil, dir: Int? = nil,
         lanes: Int? = nil, cls: String? = nil,
         road: [Int]? = nil, split: Bool? = nil, twin: Bool? = nil,
         mobileConfirmed: Bool? = nil, mobileExpires: Date? = nil,
         mobileFresh: TripodFreshness.Info? = nil,
         speedLimit: Int? = nil,
         covers: CameraCovers? = nil, checks: [CameraCheck]? = nil,
         zone: [[Double]]? = nil, hours: CameraHours? = nil) {
        self.covers = covers
        self.checks = checks
        self.zone = zone
        self.hours = hours
        self.mobileExpires = mobileExpires
        self.mobileFresh = mobileFresh
        self.dir = dir
        self.lanes = lanes
        self.cls = cls
        self.road = road
        self.split = split
        self.twin = twin
        self.speedLimit = speedLimit
        self.mobileConfirmed = mobileConfirmed
        self.id = id
        self.region = region
        self.city = city
        self.location = location
        self.lat = lat
        self.lon = lon
        self.type = type
        self.violations = violations
        self.needsReview = needsReview
        self.axis = axis
    }

    /// В bundled-JSON поле `violations` опущено (на 100% определяется типом) —
    /// восстанавливаем из типа. Общие статические массивы = одна копия в памяти на все камеры.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(Int.self, forKey: .id)
        region = try c.decode(String.self, forKey: .region)
        city = try c.decode(String.self, forKey: .city)
        location = try c.decode(String.self, forKey: .location)
        lat = try c.decode(Double.self, forKey: .lat)
        lon = try c.decode(Double.self, forKey: .lon)
        type = try c.decode(String.self, forKey: .type)
        needsReview = try c.decodeIfPresent(Bool.self, forKey: .needsReview)
        axis = try c.decodeIfPresent(Int.self, forKey: .axis)
        dir = try c.decodeIfPresent(Int.self, forKey: .dir)
        lanes = try c.decodeIfPresent(Int.self, forKey: .lanes)
        cls = try c.decodeIfPresent(String.self, forKey: .cls)
        road = try c.decodeIfPresent([Int].self, forKey: .road)
        split = try c.decodeIfPresent(Bool.self, forKey: .split)
        twin = try c.decodeIfPresent(Bool.self, forKey: .twin)
        let rawSpeedLimit = try c.decodeIfPresent(Int.self, forKey: .speedLimit)
        speedLimit = rawSpeedLimit.flatMap { AppConfig.plausibleSpeedLimits.contains($0) ? $0 : nil }
        // В bundled/OTA-базе поля нет (не краудсорс) — nil; живые отметки
        // строит MobileCameraService из /api/mobile, не через Codable.
        mobileConfirmed = try c.decodeIfPresent(Bool.self, forKey: .mobileConfirmed)
        mobileExpires = nil   // срок есть только у живых отметок
        mobileFresh = nil
        // Новые поля вида камеры (этап 3): неверный тип или незнакомое значение
        // не роняют запись — а с нею и весь массив базы, — поле просто пустое.
        covers = (try? c.decodeIfPresent(String.self, forKey: .covers))
            .flatMap(CameraCovers.init(rawValue:))
        let rawChecks = (try? c.decodeIfPresent([String].self, forKey: .checks))
        let known = rawChecks?.compactMap(CameraCheck.init(rawValue:)) ?? []
        checks = known.isEmpty ? nil : CameraCheck.allCases.filter { known.contains($0) }
        zone = Self.sanitizedZone((try? c.decodeIfPresent([[Double]].self, forKey: .zone)))
        hours = (try? c.decodeIfPresent(CameraHours.self, forKey: .hours))
            .flatMap { $0.isValid ? $0 : nil }
        violations = try c.decodeIfPresent([String].self, forKey: .violations)
            ?? Self.defaultViolations(forType: type)
    }

    static let standardViolations = [
        "йўл белгилари", "хавфсизлик камаридан фойдаланиш", "тезликни ошириш",
        "қизил чироқда бўйсунмасдан ўтиш", "қарама қарши йўналишда ҳаракатланиш",
        "тўхташ қоидаларини бузиш", "тўхтаб туриш қоидаларини бузиш",
        "қизил чироқда тўхташ чизиғини босиб кириш",
    ]
    static let radarViolations = ["тезликни ошириш"]

    /// Сырые строки нарушений в базе — узбекская кириллица из egov; в UI показываем
    /// на языке интерфейса. Неизвестные строки оставляем как есть (лучше сырое, чем ничего).
    nonisolated static func localizedViolation(_ raw: String) -> String {
        switch raw.lowercased() {
        case "тезликни ошириш":
            return String(localized: "Превышение скорости")
        case "йўл белгилари":
            return String(localized: "Дорожные знаки и разметка")
        case "хавфсизлик камаридан фойдаланиш":
            return String(localized: "Ремень безопасности")
        case "қизил чироқда бўйсунмасдан ўтиш":
            return String(localized: "Проезд на красный")
        case "қарама қарши йўналишда ҳаракатланиш":
            return String(localized: "Выезд на встречную полосу")
        case "тўхташ қоидаларини бузиш":
            return String(localized: "Нарушение правил остановки")
        case "тўхтаб туриш қоидаларини бузиш":
            return String(localized: "Нарушение правил стоянки")
        case "қизил чироқда тўхташ чизиғини босиб кириш":
            return String(localized: "Заезд за стоп-линию")
        default:
            return raw
        }
    }

    /// Нарушения на языке интерфейса — для карточки камеры и уведомлений.
    /// Если панель задала `checks` — нарушения по ним, иначе по типу.
    var localizedViolations: [String] {
        if let checks { return checks.map(\.violationTitle) }
        return violations.map(Self.localizedViolation)
    }

    static func defaultViolations(forType type: String) -> [String] {
        switch CameraType(raw: type) {
        case .stationaryCamera, .intelligentRadar: return standardViolations
        case .stationaryRadar, .mobileRadar, .tripod: return radarViolations
        case .dpsPost, .accident, .other:          return []
        }
    }

    // MARK: - Вычисляемые свойства

    var coordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: lat, longitude: lon)
    }

    var kind: CameraType { CameraType(raw: type) }

    /// Заголовок для маркера/попапа: адрес, иначе город, иначе регион.
    var displayTitle: String {
        if !location.isEmpty { return location }
        if !city.isEmpty { return city }
        return region
    }

    /// Подзаголовок «Город, Регион».
    var subtitle: String {
        [city, region].filter { !$0.isEmpty }.joined(separator: ", ")
    }

    var isApproximate: Bool { needsReview == true }

    /// Расстояние в метрах от заданной координаты до камеры.
    func distance(from coordinate: CLLocationCoordinate2D) -> CLLocationDistance {
        CLLocation(latitude: coordinate.latitude, longitude: coordinate.longitude)
            .distance(from: CLLocation(latitude: lat, longitude: lon))
    }

    // MARK: - Правки модератора (CameraOverride)

    /// Камера с исправленной координатой.
    ///
    /// Весь профиль дороги при этом сбрасывается: `axis`, `dir`, `road`,
    /// `split`, `twin`, `cls`, `lanes` снап измерил В ДРУГОЙ ТОЧКЕ, и
    /// после переноса они описывают чужую дорогу. Особенно `road` — это дельты
    /// ОТ координаты камеры, так что вместе с ней уехала бы и «проезжая часть».
    ///
    /// Цена сброса — камера перестаёт глушиться по направлению и оси, то есть
    /// предупреждает чаще. Это ровно та сторона, в которую здесь ошибаться
    /// можно: лишнее предупреждение дешевле молчания.
    func moved(lat: Double, lon: Double) -> Camera {
        Camera(id: id, region: region, city: city, location: location,
               lat: lat, lon: lon, type: type, violations: violations,
               needsReview: needsReview, checks: checks, hours: hours)
    }

    /// Та же камера без признака «парная» — пары рядом нет (TwinCheck).
    func withoutTwin() -> Camera {
        Camera(id: id, region: region, city: city, location: location,
               lat: lat, lon: lon, type: type, violations: violations,
               needsReview: needsReview, axis: axis, dir: dir, lanes: lanes,
               cls: cls, road: road, split: split, twin: nil,
               mobileConfirmed: mobileConfirmed, mobileExpires: mobileExpires,
               mobileFresh: mobileFresh, speedLimit: speedLimit,
               covers: covers, checks: checks, zone: zone, hours: hours)
    }

    /// Камера с исправленным типом. Нарушения выводятся из типа, поэтому
    /// пересобираются: иначе «радар» остался бы со списком нарушений камеры.
    ///
    /// Проверки, зона и часы работы описывают стационарное устройство: при смене
    /// на другой стационарный тип они остаются (камера с «красный» не вернёт
    /// себе «скорость»), при смене на треногу, передвижной радар или пост — сбрасываются.
    func retyped(to newType: String) -> Camera {
        let keepsDevice: Bool
        switch CameraType(raw: newType) {
        case .stationaryCamera, .stationaryRadar, .intelligentRadar: keepsDevice = true
        default: keepsDevice = false
        }
        return Camera(id: id, region: region, city: city, location: location,
               lat: lat, lon: lon, type: newType,
               violations: Self.defaultViolations(forType: newType),
               needsReview: needsReview, axis: axis, dir: dir, lanes: lanes,
               cls: cls, road: road, split: split, twin: twin,
               speedLimit: speedLimit, covers: covers,
               checks: keepsDevice ? checks : nil,
               zone: keepsDevice ? zone : nil,
               hours: keepsDevice ? hours : nil)
    }

    // Равенство/хеш по id — координаты вычисляемые и в синтез не должны попадать.
    static func == (lhs: Camera, rhs: Camera) -> Bool { lhs.id == rhs.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}
