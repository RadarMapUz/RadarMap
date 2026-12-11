//
//  CarPlayCameraCue.swift
//  RadarMap
//
//  Как машина говорит о камере впереди (25.F, решение 21.10 «как у Яндекса,
//  но грамотно»).
//
//  Руководство CarPlay (стр. 7, 36) не разрешает своих панелей поверх карты
//  в базовом виде; Waze и Google Maps держат в углу только скорость с
//  лимитом и проходят ревью, а о событии на дороге говорят системным
//  баннером и значком на самой карте. У нас так же:
//    • док — только скорость и знак ограничения (камеры в нём больше нет);
//    • камера впереди — системный баннер (CarPlayCameraBanner) на всё
//      приближение, подпись с расстоянием у её значка на карте и, на iOS 27,
//      строка «📷 400 м» в оценках поездки (CPRouteDetail);
//    • своя камера (голос о ней молчит, CameraFamiliarity) — ни баннера, ни
//      подписи, но значок тревоги, как у всех, с галочкой рядом и зона камеры
//      на линии, как на телефоне (09.12): до этого в 19 м она была
//      графитовой точкой, а в доке — красной.
//  Решение «есть ли тревога» по-прежнему принимают гейты оповещений
//  (LocationService.isApproachingCamera: в радиусе, т. е. уровень ≥ 1, на
//  скорости от directionalMinSpeedKmh и с живым сигналом); здесь — только
//  как её показать. Голос и звук это не трогает.
//
//  Чистая логика; CarPlayCameraCueTests.
//

import CoreLocation

nonisolated enum CarPlayCameraCue {

    struct Cue: Equatable, Sendable {
        /// Системный баннер камеры.
        let banner: Bool
        /// Камера в тревожном облике на карте (крупная, с ореолом); nil — нет.
        let mapAlertID: Int?
        /// Подпись «400 м» у значка на карте и строка в оценках поездки.
        let distanceLabel: Bool

        static let none = Cue(banner: false, mapAlertID: nil, distanceLabel: false)
    }

    /// `approaching` — решение гейтов (LocationService.isApproachingCamera).
    static func decide(cameraID: Int?, approaching: Bool, familiar: Bool) -> Cue {
        guard approaching, let cameraID else { return .none }
        return Cue(banner: !familiar, mapAlertID: cameraID, distanceLabel: !familiar)
    }

    /// Что стоит в доке справа внизу. Камеры среди этого нет никогда.
    enum DockItem: Equatable, Sendable {
        /// Прибытие — только пока карточку манёвра и оценки не рисует сама
        /// машина (без навигационной сессии).
        case arrival
        /// Дорога на работу без маршрута (призрак).
        case ghost
        /// Поездка без маршрута: «12,4 км», «в пути 24 мин» (TripProgressText).
        /// Системной плашки без пункта назначения не бывает (`CPTrip` требует
        /// цель), и до 09.12 в машине о свободной поездке не было ничего.
        case trip
        /// Скорость со знаком ограничения — всегда.
        case speed
    }

    /// Порядок второй капсулы: прибытие → догадка «на работу» (она отвечает на
    /// «когда буду») → поездка. При маршруте ни догадки, ни поездки: остаток
    /// рисует системная плашка или своя капсула прибытия.
    static func dock(ownArrival: Bool, hasRoute: Bool, hasGhost: Bool, tripActive: Bool = false,
                     fitsSecond: Bool) -> [DockItem] {
        var items: [DockItem] = []
        if fitsSecond {
            if ownArrival { items.append(.arrival) }
            else if !hasRoute, hasGhost { items.append(.ghost) }
            else if !hasRoute, tripActive { items.append(.trip) }
        }
        items.append(.speed)
        return items
    }

    /// Своя капсула прибытия: при любом маршруте (ведение или выбор), пока
    /// прибытие не рисует сама машина — навигационная сессия или карточки
    /// выбора `CPTripPreview` (`systemDraws`). Выбор на ходу машина не
    /// показывает (NavigationFlow.carChoice), и до 09.12 у маршрута без
    /// поездки на экране машины не было времени прибытия вовсе. Свой баннер
    /// манёвра — по-прежнему только в ведении (сценарий D1).
    static func ownsArrival(phase: NavigationFlow.Phase, systemDraws: Bool) -> Bool {
        phase != .free && !systemDraws
    }

    /// Пора ли переписать подпись на карте: камера сменилась — сразу; та же
    /// камера — только новая цифра и не чаще `interval` (каждая запись —
    /// расстановка символов движком).
    static func shouldRefreshLabel(shown: Label?, new: Label?, sinceLast: TimeInterval,
                                   interval: TimeInterval = AppConfig.carPlayCameraLabelUpdateSeconds) -> Bool {
        guard shown != new else { return false }
        guard let shown, let new, shown.id == new.id else { return true }
        return sinceLast >= interval
    }

    /// Показать ли «до камеры N м» в приборе плитки. Нет — когда маршрут дал
    /// камере ноль, а по прямой до неё далеко. Гейт кандидатов держит камеру
    /// маршрута «0 м» до `routePassedToleranceMeters` за ней: светофор в 40–60 м
    /// за камерой — и весь красный на плитке «0 м» про камеру за спиной (жалоба
    /// владельца 05.11). То же у камеры за стартом маршрута, которой координата
    /// не даёт выйти из маршрута (RouteLineEnds.coordinateProves), и у камеры
    /// между стартом и машиной после перестроения. Ноль рядом с камерой по
    /// прямой — настоящий траверз, он показывается. Только показ: оповещения,
    /// гейты и голос это не читают.
    static func gaugeShows(distance: Double, straight: Double) -> Bool {
        distance >= AppConfig.carPlayGaugeZeroMeters || straight <= AppConfig.carPlayGaugeZeroStraightMeters
    }

    /// «0 м» в баннере и подписи экрана машины — о камере, которую уже
    /// проехали. Маршрут держит проеханную камеру нулём до
    /// `routePassedToleranceMeters` за ней; показывать ноль нельзя, только когда
    /// это доказано: расстояние — ноль, камера явно позади по достоверному
    /// курсу (`LocationGates.isClearlyBehind`, та же проверка снимает
    /// уведомление о проехавшей камере) и позиция годная. Нет курса, грубая
    /// или неизвестная точность, камера рядом или сбоку — показываем как
    /// раньше: лишняя подпись лучше тишины. Только показ: гейты, тревога, голос
    /// и `PassTracking` это не читают.
    static func isProvenPassedZero(distance: Double, camera: Camera, in situation: LocationGates.Situation,
                                   positionCoarse: Bool) -> Bool {
        distance < AppConfig.carPlayGaugeZeroMeters
            && !positionCoarse
            && LocationGates.fixAccuracy(situation) <= AppConfig.courseProofMaxAccuracyMeters
            && LocationGates.isClearlyBehind(camera, in: situation)
    }

    /// Доказанный проезд держится, пока та же камера стоит нулём: иначе миг
    /// без курса заново поднимал бы системный баннер «0 м». Отпускает смена
    /// камеры, ненулевое расстояние и возврат к самой камере.
    struct PassedZeroHold: Equatable, Sendable {
        private var cameraID: Int?

        /// `clearlyAhead` — водитель развернулся: камера снова впереди, скрывать её нельзя.
        mutating func update(cameraID id: Int, distance: Double, straight: Double, proven: Bool,
                             clearlyAhead: Bool = false) -> Bool {
            if id != cameraID || distance >= AppConfig.carPlayGaugeZeroMeters
                || straight <= AppConfig.alertPassedBehindMeters || clearlyAhead {
                cameraID = nil
            }
            if proven { cameraID = id }
            return cameraID == id
        }
    }

    /// Что в приборе плитки на месте камеры.
    enum GaugeCamera: Equatable, Sendable {
        case hidden
        /// Фиксов нет: прежнее расстояние показывать нельзя, оно стоит.
        case noSignal
        case distance
    }

    /// `distance` — до ближайшей камеры для показа, nil — её нет. Как и на
    /// телефоне (NearestCameraReadout): на экране машины о потере сигнала
    /// говорит чип, у плитки чипов нет. Только показ.
    static func gaugeCamera(signalStale: Bool, distance: Double?, straight: Double) -> GaugeCamera {
        if signalStale { return .noSignal }
        guard let distance, distance <= AppConfig.carPlayNearestCameraMeters,
              gaugeShows(distance: distance, straight: straight) else { return .hidden }
        return .distance
    }

    /// Подпись с расстоянием у значка алерт-камеры.
    struct Label: Equatable, Sendable {
        let id: Int
        let latitude: Double
        let longitude: Double
        let text: String

        var coordinate: CLLocationCoordinate2D {
            CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
        }
    }
}
