//
//  RouteService.swift
//  RadarMap
//
//  Автомобильный маршрут: варианты, камеры вдоль линии, голосовые манёвры, прогресс.
//
//  Apple Maps не строит автомобильные маршруты в Узбекистане, поэтому движков два:
//  сначала пробуем MKDirections (работает за границей и на случай, если Apple включит
//  регион), при отказе — свой OSRM-сервер на графе OpenStreetMap.
//

import Foundation
import MapKit
import Observation
import os

@MainActor
@Observable
final class RouteService {

    /// Снос — БЕЗ прыжка на актор, и это не стиль, а обход живого бага рантайма.
    ///
    /// SWIFT_DEFAULT_ACTOR_ISOLATION = MainActor синтезирует isolated deinit
    /// каждому @MainActor-классу, даже когда своего deinit нет. Такой deinit
    /// уходит в swift_task_deinitOnExecutor, тот в синхронном кадре главного
    /// потока (текущей Task нет) заводит TaskLocal::StopLookupScope, а
    /// MarkerItem::create в рантайме iOS 26 берёт память у task-аллокатора
    /// БЕЗУСЛОВНО — при task == nullptr это статический слэб внутри
    /// libswift_Concurrency. Item::destroy потом зовёт free() по этому
    /// указателю: «pointer being freed was not allocated» → SIGABRT.
    ///
    /// Условия сходятся ровно там, где SwiftUI сносит вью с @State-моделью
    /// внутри GraphHost.runTransaction: там жива task-local привязка. В ветке
    /// main рантайма баг уже исправлен; до выхода такой iOS помогает одно —
    /// не синтезировать isolated deinit вовсе.
    nonisolated deinit {}
    struct RouteCamera: Identifiable {
        let camera: Camera
        let distanceAlong: CLLocationDistance   // от старта по маршруту
        /// Доказанно встречная для линии маршрута (RouteCameraDirection, 27.J):
        /// в коридоре, но не наша — её судят обычные гейты по живому фиксу.
        var provenOncoming = false
        /// Доказанно поперечная (RouteCameraDirection.isProvenCrossing).
        var provenCrossing = false
        var id: Int { camera.id }
        /// Маршрут вправе назвать её нашей (шаг 1 гейтов).
        nonisolated var countsAsOurs: Bool { !provenOncoming && !provenCrossing }
    }

    /// Один вариант маршрута — в виде, не зависящем от движка.
    struct Variant: Identifiable {
        let id: Int
        let points: [MKMapPoint]
        let polyline: MKPolyline
        let distance: CLLocationDistance
        let travelTime: TimeInterval
        let cameras: [RouteCamera]
        /// `var`: слой полос (20.8), приехавший после построения, прикладывается
        /// к уже построенному варианту (`laneOverlayChanged`).
        var steps: [RouteStep]
        /// Чем вариант хорош на фоне остальных (RouteChoice). У единственного
        /// варианта и после перестроения — пусто: сравнивать не с чем.
        var assessment: RouteChoice.Assessment = .none
        /// Ограничения полос на проездах прямо (OSRM и слой полос).
        var laneNotices: [LaneNotice] = []
        /// Где спросить слой полос: манёвры и проезды без полос OSRM (только OSRM).
        var laneProbes: [LaneProbe] = []
        /// Где по линии остановка по пути (конец первого плеча). nil — без заезда.
        var stopAlong: CLLocationDistance?
        /// Построен на телефоне по своему графу трасс без сети (12б.10):
        /// без запретов поворотов и без манёвров — «приблизительно».
        var isOffline = false
        /// Сколько добавляют пробки (TrafficForecast: живые и обычные для
        /// часа); nil — данных о пробках нет (не «ноль»: ноль значит «пробок
        /// нет», а это мы знаем только при свежем наборе).
        var trafficDelay: TimeInterval?
        /// Откуда `trafficDelay`: живые пробки, обычные для часа или обе.
        var trafficSource: TrafficForecast.Source?
        /// Часть `trafficDelay` от живых пробок (now.json); остальное — профиль
        /// «обычно». По ней подпись решает, «из-за пробок» это или «обычно в
        /// это время» (решение 28.10).
        var trafficLiveDelay: TimeInterval?
        /// Доля пути под измеренными рёбрами свежего now.json
        /// (TrafficForecast.Delay.liveMeasuredShare); nil — пробки не считались.
        var trafficLiveCoverage: Double? = nil
        /// Личный темп (33E) для класса дороги варианта: показанное время —
        /// время графа × темп + пробки (решение 28.10: одно время везде —
        /// крупная цифра, флажок, остаток, машина, «Поделиться прибытием»).
        /// 1 — без поправки. Выбор и ярлыки по нему не считаются.
        var paceFactor: Double = 1
        /// Где рисовать камеры маршрута — на его линии (CameraOnLine, 27.B).
        /// ТОЛЬКО для карты: оповещения и проезды читают `cameras` с
        /// настоящими координатами.
        var cameraSpots: [Int: CameraOnLine.Spot] = [:]
        /// Время графа вдоль линии по шагам OSRM; nil — движок длительностей
        /// не дал, остаток — долей расстояния.
        var timeline: RouteTimeline? = nil
        /// Рёбра из аннотаций OSRM (М1, EdgeSpeedModel); nil — время графовое.
        var edges: EdgeSpeedModel.Route? = nil
        /// Доля времени графа, к которой прикладывается темп: по модели рёбер
        /// темп умножает опорную часть и узлы, а не время под живыми рёбрами.
        var paceShare: Double = 1

        /// Время в пути с пробками — его и показываем, и сравниваем. У своей
        /// дороги (24.4) — по своим поездкам в этот час, если их хватает.
        var expectedTime: TimeInterval { assessment.myRoad?.seconds ?? travelTime + (trafficDelay ?? 0) }
        /// Время, которое видит водитель: `expectedTime` с личным темпом.
        /// Сравнения вариантов (выбор, «Быстрый», объезд) — по `expectedTime`;
        /// своя дорога уже по своим поездкам — темп к ней не прикладывается.
        var shownTime: TimeInterval {
            assessment.myRoad?.seconds ?? expectedTime + travelTime * paceShare * (paceFactor - 1)
        }
        /// Камеры, которые этот путь вправе назвать своими (29.E): доказанно
        /// встречные (27.J) на проспекте с разделительной лежат в коридоре,
        /// но снимают другую сторону — в плашке «📷 5» и в «Меньше камер»
        /// они раздували счёт пути по проспекту против пути переулками.
        var ourCameraCount: Int { cameras.reduce(0) { $0 + ($1.countsAsOurs ? 1 : 0) } }
        var etaText: String { Formatting.duration(shownTime) }
        var distanceText: String { Formatting.distance(distance) }
        /// Задержка пробками, которую показываем: у своей дороги со своим
        /// временем — только пробки сверх своего обычного (обычная пробка
        /// этого часа уже в нём), иначе — по пробкам на линии.
        var shownTrafficDelay: TimeInterval? {
            guard let mine = assessment.myRoad, mine.seconds != nil else {
                // «Обычно в этот час» без задержки — не утверждение «пробок
                // нет»: файл часа покрывает не каждую улицу (ни «без пробок»,
                // ни зелёного в машине).
                if trafficSource == .typical, (trafficDelay ?? 0) < 60 { return nil }
                return trafficDelay
            }
            return mine.jamSeconds
        }
        /// Задержка для ЦВЕТА времени (6.3, Е.4): при покрытии пути живыми
        /// данными ниже порога цвета нет — «обычно» там по догадке модели.
        var trafficTintDelay: TimeInterval? {
            RouteTraffic.tintsTime(liveCoverage: trafficLiveCoverage) ? shownTrafficDelay : nil
        }
        /// «+12 мин из-за пробок» / «без пробок»; nil — данных нет. У своей
        /// дороги «без пробок» не говорим: в её «обычно» пробки этого часа есть.
        var trafficNote: String? {
            guard let delay = shownTrafficDelay else { return nil }
            if delay < 60 {
                return assessment.myRoad?.seconds != nil ? nil : String(localized: "без пробок")
            }
            let text = Formatting.unbreakable(Formatting.duration(delay))
            // У своей дороги показана только пробка сверх своего обычного —
            // она живая по определению.
            guard assessment.myRoad?.seconds == nil else {
                return String(format: String(localized: "+%@ из-за пробок"), text)
            }
            switch TrafficForecast.cause(total: trafficDelay ?? delay, live: liveShare) {
            case .jams:
                return String(format: String(localized: "+%@ из-за пробок"), text)
            case .usual:
                return String(format: String(localized: "обычно +%@ в это время"), text)
            }
        }
        /// Живая часть задержки: у старых записей без разбивки — по источнику.
        private var liveShare: TimeInterval {
            if let trafficLiveDelay { return trafficLiveDelay }
            return trafficSource == .live ? (trafficDelay ?? 0) : 0
        }
    }

    nonisolated enum RouteError: Error {
        case noRoute          // оба движка не нашли путь между точками
        case serverUnreachable
        /// Запрос к OSRM не дошёл (таймаут, нет связи) — наружу уходит как
        /// `serverUnreachable`; отдельно — чтобы не повторять его без курса
        /// (`retriesWithoutHeading`).
        case noConnection
        /// Сервер маршрутов ответил сбоем (5xx, не JSON, чужой отказ) — не
        /// «нет связи» и не «пути нет».
        case serverFailed
    }

    /// Кумулятивная длина считается по ВЫБРАННОЙ линии: смена набора или
    /// выбора её сбрасывает (до 19.10 сверялось только число точек, и вариант
    /// с тем же числом точек брал чужие длины — ревью энергии).
    private(set) var variants: [Variant] = [] { didSet { selectedCumulative = [] } }
    private(set) var selectedID = 0 { didSet { selectedCumulative = [] } }
    private(set) var destinationName: String = ""
    /// «Выехать позже» (М5): выбранный выезд и время вариантов к нему.
    private(set) var departurePlan: DeparturePlan?
    /// Поздний расчёт не возвращает справку, которую уже сменили или убрали.
    @ObservationIgnored private var departureGeneration = 0
    private(set) var destinationCoordinate: CLLocationCoordinate2D?

    /// Остановка по пути — АЗС, кафе — между машиной и целью.
    ///
    /// Раньше «АЗС по пути» из поиска строила НОВЫЙ маршрут до заправки, и
    /// цель поездки терялась: после заправки водитель вводил её заново. Теперь
    /// цель остаётся, маршрут идёт через остановку (OSRM принимает
    /// промежуточные точки), перестроение до остановки помнит о ней, после —
    /// ведёт прямо к цели.
    struct Stop {
        let coordinate: CLLocationCoordinate2D
        let name: String
    }
    private(set) var stop: Stop?
    /// Ход построения — одно состояние на телефон и машину (RouteBuildFlow).
    private(set) var buildFlow = RouteBuildFlow()
    /// Идёт расчёт. Ожидание GPS сюда не входит: прежний маршрут это время живёт.
    var isBuilding: Bool { buildFlow.isCalculating }
    @ObservationIgnored private var cancelBuildWork: (() -> Void)?
    private(set) var errorMessage: String?

    // Живой прогресс (обновляется на каждой GPS-точке при активном маршруте).
    private(set) var progressAlong: CLLocationDistance = 0
    /// Где рисовать стрелку: точка и направление НА линии маршрута, если
    /// машина от неё ближе routeSnapMeters, иначе nil. Только картинка —
    /// алерты и проезды живут на сыром фиксе. Не наблюдается: читает
    /// LocationService сразу после updateProgress.
    @ObservationIgnored private(set) var displaySnap: (coordinate: CLLocationCoordinate2D,
                                                       course: CLLocationDirection)?
    private(set) var nextCamera: RouteCamera?
    private(set) var nextCameraDistance: CLLocationDistance = 0
    private(set) var nextStep: RouteStep?
    private(set) var nextStepDistance: CLLocationDistance = 0
    /// Ближайшее ограничение полос на проезде прямо — до следующего манёвра и
    /// не дальше laneNoticeMeters.
    private(set) var laneNotice: LaneNotice?
    private(set) var laneNoticeDistance: CLLocationDistance = 0

    /// Прибытие к цели — данные для карточки «Вы на месте».
    struct ArrivalSummary: Equatable {
        let name: String
        let at: Date
        /// Точка цели: маршрут к этому моменту уже снят, а поездке надо
        /// знать, стоим ли мы у цели (ArrivalFinish).
        var destination: ArrivalFinish.Point? = nil
        /// Сторона цели, когда линия кончилась далеко от неё (ArrivalDoor).
        var doorSide: ArrivalDoor.Side? = nil
        /// Чем доказано прибытие — закрытие поездки и журнал.
        var reason: ArrivalPhase.Reason = .near
    }
    private(set) var lastArrival: ArrivalSummary?
    func dismissArrival() {
        lastArrival = nil
        arrivalUndo = nil
    }
    /// Флаг и пунктир до цели после прибытия, если линия до неё не довела.
    private(set) var arrivalDoor: ArrivalDoor?
    /// Фаза прибытия (ArrivalPhase): в последних метрах маршрут не снимается.
    private(set) var arrivalPhase: ArrivalPhase = .approaching
    /// С какого момента идут последние метры — отсчёт стоянки (LocationService).
    @ObservationIgnored private(set) var lastMetersSince: Date?
    /// До цели по прямой на последнем фиксе последних метров.
    @ObservationIgnored private var lastMetersDistance: CLLocationDistance?
    /// Сторона цели в последних метрах — держится, пока стоим без курса.
    @ObservationIgnored private var lastMetersSide: ArrivalDoor.Side?
    @ObservationIgnored private var phaseTracker = ArrivalPhase.Tracker()
    /// Цель трекера фаз: перестроение к ней фазу не сбрасывает.
    @ObservationIgnored private var phaseDestination: CLLocationCoordinate2D?
    /// Впереди остался только шаг «прибытие»: поворотов до цели больше нет.
    @ObservationIgnored private var onlyArrivalLeft = false
    /// «Цель справа, N метров» уже сказано в этих последних метрах.
    @ObservationIgnored private var lastMetersSpoken = false
    /// Привычное место стоянки у текущей цели — читается раз на цель, не на каждом фиксе.
    @ObservationIgnored private var usualSpotCache: (destination: CLLocationCoordinate2D, spot: CLLocationCoordinate2D?)?
    /// Маршрут в момент прибытия — для «Ещё не приехал».
    private struct ArrivalUndo {
        let variants: [Variant]
        let selectedID: Int
        let name: String
        let destination: CLLocationCoordinate2D
        let stop: Stop?
        let reason: ArrivalPhase.Reason
        let at: Date
    }
    private var arrivalUndo: ArrivalUndo?
    /// Карточка «Вы на месте» может вернуть маршрут.
    var canResumeArrival: Bool { arrivalUndo != nil }
    /// Последний фикс глазами прибытия — для строки журнала о снятии маршрута.
    @ObservationIgnored private var lastArrivalFix: (fix: ArrivalReached.Fix, accuracy: CLLocationAccuracy?,
                                                     coordinate: CLLocationCoordinate2D)?
    @ObservationIgnored private var arriving = false

    /// Голосовые события — подключаются в AppEnvironment.
    /// Пульт: маршруты строит наш OSRM, и его падение — единственная беда,
    /// которую иначе никак не сообщить пользователю до следующего релиза.
    @ObservationIgnored weak var config: RemoteConfigService?
    var isRoutingEnabled: Bool { config?.isRoutingEnabled ?? true }

    /// Свежие пробки для времени в пути; nil — нет данных или выключено.
    /// Ставит AppEnvironment (TrafficService). Снимок Sendable: задержка по
    /// вариантам считается вне главного потока вместе с камерами коридора.
    @ObservationIgnored var trafficSnapshot: (() -> TrafficSnapshot?)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: trafficSnapshot,
                                               "RouteService.trafficSnapshot") }
    }
    /// Файл «обычно» часа ИЗ ПАМЯТИ (TypicalTrafficService), без сети; nil —
    /// нет файла или пробки выключены. Ставит AppEnvironment. Прогноз
    /// (TrafficForecast) берёт его там, где живых пробок нет или они далеко.
    @ObservationIgnored var typicalTraffic: ((TypicalTraffic.Bucket) -> TrafficSnapshot?)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: typicalTraffic,
                                               "RouteService.typicalTraffic") }
    }
    /// Попросить файлы часов, которых нет в памяти; пришли — AppEnvironment
    /// зовёт `typicalTrafficArrived`. Маршрут их не ждёт: OSRM быстрее сети.
    @ObservationIgnored var prefetchTypical: ((Set<TypicalTraffic.Bucket>) -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: prefetchTypical,
                                               "RouteService.prefetchTypical") }
    }
    /// Типичные пробки по часу недели (33C, profile.json) из памяти; nil — нет
    /// файла, он старше 36 ч или пробки выключены. Есть — время вариантов и
    /// остатка считается во времени (TrafficTimeAhead), нет — прежний прогноз.
    @ObservationIgnored var trafficProfile: (() -> TrafficProfile?)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: trafficProfile,
                                               "RouteService.trafficProfile") }
    }
    /// Попросить profile.json, если пора; пришёл — AppEnvironment зовёт
    /// `typicalTrafficArrived`. Маршрут его не ждёт.
    @ObservationIgnored var prefetchProfile: (() -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: prefetchProfile,
                                               "RouteService.prefetchProfile") }
    }
    /// Личный темп (33E): во сколько раз своё время больше времени потока для
    /// класса дороги варианта; nil или 1 — без поправки. Ко всем показанным
    /// временам варианта (`Variant.paceFactor`, решение 28.10), не к выбору
    /// пути. Ставит AppEnvironment (PersonalPaceStore).
    @ObservationIgnored var paceFactor: ((PersonalPace.RoadClass) -> Double)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: paceFactor,
                                               "RouteService.paceFactor") }
    }
    /// Закрытый проезд по варианту — наблюдение личного темпа (на телефоне).
    @ObservationIgnored var onPaceSample: ((PersonalPace.Sample) -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onPaceSample,
                                               "RouteService.onPaceSample") }
    }
    @ObservationIgnored private var paceTracker = PersonalPace.Tracker()
    /// Живые перекрытия и ремонт (12б.5) — для ярлыка «на пути перекрытие».
    /// Ставит AppEnvironment (MobileCameraService.roadEvents).
    @ObservationIgnored var roadEvents: (() -> [RoadEvent])? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: roadEvents,
                                               "RouteService.roadEvents") }
    }
    /// Задержка пробками на ОСТАВШЕЙСЯ части маршрута — пересчитывается не на
    /// каждом фиксе, а каждые `routeTrafficRecomputeMeters` и на новом наборе.
    private(set) var remainingTrafficDelay: TimeInterval = 0
    /// Обычная пробка часа на остатке пути (27.E) — только пока живых нет:
    /// идёт в прибытие (`remainingTime`), но НЕ в `engineRemaining` — объезд
    /// меряется живыми пробками, прогноз выдумывал бы выигрыш.
    private(set) var remainingTypicalDelay: TimeInterval = 0
    /// Доля темпа на остатке по модели рёбер; nil — как у варианта.
    @ObservationIgnored private var remainingPaceShare: Double?
    @ObservationIgnored private var trafficAlong: CLLocationDistance = -.infinity
    @ObservationIgnored private var trafficRevisionSeen = -1
    /// Пришли новые файлы «обычно» — остаток пересчитать на ближайшем фиксе.
    @ObservationIgnored private var typicalRevision = 0
    @ObservationIgnored private var typicalRevisionSeen = -1
    /// Профиль часа недели или файлы «обычно», пришедшие, пока маршрут
    /// собирался, — пересчитать время вариантов в конце сборки
    /// (TrafficArrivalGate, симуляция пробок 27.10).
    @ObservationIgnored private var trafficArrival = TrafficArrivalGate()
    /// Из чего выбирались ярлыки показанного набора (без пробок — они
    /// подставляются заново) — чтобы пересчитать их на поздних данных.
    @ObservationIgnored private var choiceBasis: (inputs: [RouteChoice.Input], history: RouteChoice.History?)?
    /// Касался ли водитель панели выбора с показа набора (решение 28.10).
    @ObservationIgnored private var choiceGate = ChoiceRelabelGate()
    /// Выбор открыт на экране машины (ставит CarPlay, 40I): новый набор,
    /// построенный в это время (на телефоне, к той же цели), замерзает сразу
    /// в `apply` — поздние пробки не должны успеть подвинуть его метки и
    /// выбор раньше, чем машина покажет карточку.
    @ObservationIgnored var choiceShownInCar = false
    /// Идёт ли поездка (LocationService) — ставит AppEnvironment. Набор,
    /// построенный в пути (новая цель из поиска), выбран сразу: поздние
    /// пробки не уводят машину на другой вариант.
    @ObservationIgnored var isTripActive: (() -> Bool)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: isTripActive,
                                               "RouteService.isTripActive") }
    }
    /// `apply` идёт: варианты ещё старые (или их нет), новые запишутся в конце.
    @ObservationIgnored private var isApplying = false

    /// Линию заменили мы сами, без действия водителя (перестроение, тихий
    /// переход на его дорогу): уступка ведения другому навигатору (Р8)
    /// переезжает на новую линию, а не снимается.
    /// Прежняя линия на время тихой замены (перестроение, переход) — до записи
    /// новой в `apply`.
    @ObservationIgnored private var quietPrevious: AnyObject?
    @ObservationIgnored var onQuietReplace: ((AnyObject?) -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onQuietReplace,
                                               "RouteService.onQuietReplace") }
    }
    @ObservationIgnored var onRerouted: (() -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onRerouted,
                                               "RouteService.onRerouted") }
    }
    /// Найден объезд пробки — сказать водителю (голос). Решение принимает он.
    @ObservationIgnored var onDetourOffer: ((DetourOffer) -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onDetourOffer,
                                               "RouteService.onDetourOffer") }
    }
    @ObservationIgnored var onArrived: (() -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onArrived,
                                               "RouteService.onArrived") }
    }
    /// Начались последние метры — голос «Цель справа, 120 метров» (AppEnvironment).
    @ObservationIgnored var onLastMeters: ((_ side: ArrivalDoor.Side?, _ meters: CLLocationDistance) -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onLastMeters,
                                               "RouteService.onLastMeters") }
    }
    /// Цель — Дом или Работа (ставит AppEnvironment): там прибытие по стоянке короче.
    /// Где обычно встают у этой цели (ArrivalMemory): последние метры ведут
    /// туда, а не к точке адреса внутри квартала. nil — места ещё нет.
    @ObservationIgnored var usualParkingSpot: ((CLLocationCoordinate2D) -> CLLocationCoordinate2D?)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: usualParkingSpot,
                                               "RouteService.usualParkingSpot") }
    }
    @ObservationIgnored var isKnownPlace: ((CLLocationCoordinate2D) -> Bool)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: isKnownPlace,
                                               "RouteService.isKnownPlace") }
    }
    /// Маршрут снят (`clear`): уступка ведения другому навигатору кончилась.
    @ObservationIgnored var onCleared: (() -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onCleared,
                                               "RouteService.onCleared") }
    }
    /// Что выбор варианта знает о водителе (треки, камеры с превышением).
    /// nil — выбор по своим поездкам выключен в настройках.
    @ObservationIgnored var personalHistory: (() -> RouteChoice.History?)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: personalHistory,
                                               "RouteService.personalHistory") }
    }
    /// Своя дорога к цели (24.4, MyRoad): план из профиля дороги дом↔работа,
    /// если цель — дом или работа и путь туда наезжен. nil — выключено
    /// («Учитывать мои поездки», «Время дороги на работу») или своей дороги нет.
    @ObservationIgnored var myRoadPlan: ((_ source: CLLocationCoordinate2D,
                                          _ destination: CLLocationCoordinate2D) -> MyRoad.Plan?)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: myRoadPlan,
                                               "RouteService.myRoadPlan") }
    }
    /// План своей дороги, по которому построен её вариант (24.4): по нему
    /// перестроение ведёт через оставшиеся опорные точки. Действует, пока
    /// выбран вариант с ярлыком «Моя дорога».
    @ObservationIgnored private var myRoadInUse: MyRoad.Plan?
    /// План своей дороги этого маршрута (3.6, 3.7): пути направления для
    /// перехода на дорогу водителя и для перестроения ею. Живёт до прибытия
    /// или нового маршрута — отказ перестроения его не стирает.
    @ObservationIgnored private var myRoadIntent: MyRoad.Plan?
    /// Ведём своей дорогой (выбрана, принята или перестроена ею) — перестроение
    /// сначала пробует её (3.7).
    @ObservationIgnored private var myRoadSticky = false
    /// Неудачных перестроений своей дорогой за маршрут (`myRoadRerouteMaxFailures`).
    @ObservationIgnored private var myRoadRerouteFailures = 0
    /// Все варианты построения (3.6): не выбрасываются первым перестроением —
    /// машина, поехавшая другим посчитанным путём, переходит на него молча.
    @ObservationIgnored private var adoptionPool: [PoolEntry] = []
    /// `variants` — ещё те, что в пуле (id варианта = индекс пула), а не
    /// линия перестроения.
    @ObservationIgnored private var poolIsShown = false
    @ObservationIgnored private var adoptionFrame: CommuteProfile.Frame?
    @ObservationIgnored private var adoptionCandidates: [RouteAdoption.Candidate] = []
    @ObservationIgnored private var adoptionTracker = RouteAdoption.Tracker()
    /// Пауза перестроений против цикла (3.8).
    @ObservationIgnored private var rerouteLoop = RouteAdoption.LoopGuard()
    /// Когда последний раз просили новую линию на ходу (перестроение или свой
    /// путь профиля) — второй такой запрос не раньше паузы `rerouteLoop`.
    @ObservationIgnored private var lineRequestAt: Date = .distantPast
    /// «Едем вашей дорогой» — одна спокойная строка после тихого перехода
    /// (3.6), вместо голоса «маршрут перестроен».
    struct CalmNote: Equatable {
        let id: Int
        let text: String
        let until: Date
    }
    private(set) var calmNote: CalmNote?
    @ObservationIgnored private var calmCounter = 0

    private struct PoolEntry {
        let built: BuiltVariant
        /// Вариант — своя дорога (через опорные точки или движка по ней).
        let mine: Bool
    }
    /// Язык названий улиц в манёврах (`AppLanguage.mapCode`). Спрашиваем в
    /// момент построения: OSRM отдаёт имя узбекской латиницей, и в русской
    /// версии его надо переписать (см. StreetName). nil — как в русской.
    @ObservationIgnored var streetNameLanguage: (() -> String)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: streetNameLanguage,
                                               "RouteService.streetNameLanguage") }
    }
    /// Словарь имён улиц у точек маршрута (StreetNameBook) — из файлов поиска,
    /// уже лежащих на телефоне. nil — файлов нет: имя переписывает StreetName.
    @ObservationIgnored var streetNameBook: (([CLLocationCoordinate2D]) async -> StreetNameBook?)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: streetNameBook,
                                               "RouteService.streetNameBook") }
    }
    /// Словарь последнего построения — подписи развилки и врезки узла берут
    /// имя оттуда же, откуда фраза манёвра.
    @ObservationIgnored private var streetNames: StreetNameBook?
    /// Фраза манёвра и она же событием для записанного голоса (этап 16);
    /// событие nil — фраза с улицей, её говорит только синтезатор.
    @ObservationIgnored var onManeuver: ((String, VoiceEvent?) -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onManeuver,
                                               "RouteService.onManeuver") }
    }
    /// Дороги своей сети вокруг точки — сколько полос на подъезде к манёвру
    /// (совет о ряде без полос OSRM, 20.2). nil — сети нет, края не будет.
    @ObservationIgnored var approachRoads: ((CLLocationCoordinate2D, CLLocationDistance) -> [RoadLine])? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: approachRoads,
                                               "RouteService.approachRoads") }
    }
    /// Слой полос (20.8) — ряды там, где OSRM молчит. nil — слоя нет: не
    /// скачан, не прошёл проверку, выключен пультом. Ставит AppEnvironment
    /// (LaneOverlayService); первый вызов поднимает слой с диска, и он
    /// приезжает позже — через `laneOverlayChanged`.
    @ObservationIgnored var laneOverlay: (() -> LaneOverlay?)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: laneOverlay,
                                               "RouteService.laneOverlay") }
    }

    /// Тип впервые произнесённого манёвра — для суточного счётчика. Отдельно
    /// от `onManeuver`: тот несёт фразу и срабатывает до трёх раз на манёвр, а
    /// считать надо манёвры, а не повторы. Этот счётчик поймал бы «поверните
    /// направо» на прямой дороге за один день (plan_algorithms.md, А3).
    @ObservationIgnored var onManeuverSpoken: ((String) -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onManeuverSpoken,
                                               "RouteService.onManeuverSpoken") }
    }

    /// Когда перестраивать после съезда (RerouteGate, чистый).
    @ObservationIgnored private var rerouteGate = RerouteGate()
    /// Свой сервер маршрутов (OSRM) — через общий APIClient, как вся сеть.
    @ObservationIgnored private let osrm = APIClient(timeout: AppConfig.osrmTimeoutSeconds,
                                                     base: AppConfig.osrmBaseURL)
    /// Последний фикс — дальше `rerouteDeviationMeters` от линии: мы не на
    /// маршруте (съехали, перестроиться нельзя — нет сети). Остаток «по
    /// маршруту» до его камер тогда ничего не значит (сценарий S7).
    @ObservationIgnored private(set) var isOffRoute = false
    @ObservationIgnored private var isRebuilding = false
    /// Прогрессу по маршруту сейчас не верить: при построении `updateProgress`
    /// ждёт его конца, при перестроении ведёт по старой линии, с которой
    /// съехали. Остатку «по маршруту» до камер тогда верить нельзя
    /// (LocationGates.routeRemaining).
    var isProgressFrozen: Bool { isBuilding || isRebuilding }
    /// Идёт перестроение после съезда — наблюдаемо: машина на это время
    /// показывает «Перестраиваю маршрут» вместо уже неверного поворота.
    private(set) var isRerouting = false
    /// Поколение маршрута: растёт при build/clear. Фоновое перестроение (OSRM, до 12 с)
    /// сверяется с ним — иначе доехавший rebuild «воскрешал» бы сброшенный маршрут
    /// или перетирал свежепостроенный к новой цели.
    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var announcedStage: [Int: Int] = [:]   // индекс шага → стадия (2 далеко, 1 близко, 0 сейчас)
    /// Шаги, ряд которых уже назван: совет звучит один раз на манёвр.
    @ObservationIgnored private var laneAdviceSaid: Set<Int> = []
    /// Манёвры, к которым «затем» уже сказано (ManeuverThen).
    @ObservationIgnored private var thenSaid: Set<Int> = []
    /// Полос на подъезде по индексу шага (LaneAdvice.approachLanes) и когда
    /// спрашивали сеть, не найдя дороги: тайлы могли ещё не приехать.
    @ObservationIgnored private var approachLanesByStep: [Int: Int] = [:]
    @ObservationIgnored private var approachMissedAt: [Int: Date] = [:]
    /// Уровни дорог у узла шага (JunctionInset.multiLevel): ответ своей сети
    /// и когда сеть не знала — спросим снова, как с полосами.
    @ObservationIgnored private var junctionLevelsByStep: [Int: Bool] = [:]
    @ObservationIgnored private var junctionLevelsMissedAt: [Int: Date] = [:]
    /// Соседняя ветка развилки по шагу: `.some(nil)` — сеть есть, не доказали.
    @ObservationIgnored private var forkOtherByStep: [Int: ForkBranch.Other?] = [:]
    @ObservationIgnored private var forkOtherMissedAt: [Int: Date] = [:]
    @ObservationIgnored private var segmentHint = 0                    // ускоряет проекцию точки на маршрут
    /// Кумулятивная длина выбранного варианта (см. Self.cumulative).
    @ObservationIgnored private var selectedCumulative: [CLLocationDistance] = []

    var isActive: Bool { !variants.isEmpty }
    var selected: Variant? { variants.first { $0.id == selectedID } }
    var polyline: MKPolyline? { selected?.polyline }

    /// Координаты выбранного маршрута — для схемы на приборке, которая чертит
    /// линию сама, без карты.
    ///
    /// С кэшем: геттер дёргается на каждом GPS-тике открытой приборки, а
    /// `getCoordinates` копирует ВЕСЬ маршрут — для Ташкент—Бухара это тысячи
    /// точек каждую секунду впустую. Ключ — сам объект полилайна, а не
    /// поколение: перестроение при уходе с маршрута заменяет варианты, НЕ
    /// трогая поколение, и кэш по поколению отдавал бы старую линию.
    var routeCoordinates: [CLLocationCoordinate2D] {
        guard let polyline else { return [] }
        if let cache = coordinatesCache, cache.polyline === polyline {
            return cache.points
        }
        var points = [CLLocationCoordinate2D](repeating: .init(),
                                              count: polyline.pointCount)
        polyline.getCoordinates(&points, range: NSRange(location: 0, length: polyline.pointCount))
        coordinatesCache = (polyline, points)
        return points
    }
    /// Держит полилайн сильной ссылкой: пока ключ жив, его адрес не достанется
    /// новому объекту и кэш не совпадёт с чужим маршрутом по случайности.
    @ObservationIgnored private var coordinatesCache:
        (polyline: MKPolyline, points: [CLLocationCoordinate2D])?
    var camerasOnRoute: [RouteCamera] { selected?.cameras ?? [] }
    /// Сколько камер маршрута — его (29.E): доказанно встречные лежат в
    /// коридоре, но число «камер на маршруте» обязано совпадать с плашкой.
    var ourCameraCount: Int { selected?.ourCameraCount ?? 0 }
    /// Точки камер маршрута на его линии — только для карты (27.B).
    var cameraSpotsOnRoute: [Int: CameraOnLine.Spot] { selected?.cameraSpots ?? [:] }
    var distanceText: String { selected?.distanceText ?? "" }
    var etaText: String { selected?.etaText ?? "" }
    var trafficNote: String? { selected?.trafficNote }
    var trafficDelay: TimeInterval? { selected?.shownTrafficDelay }
    /// Задержка для цвета времени выбранного варианта (Variant.trafficTintDelay).
    var trafficTintDelay: TimeInterval? { selected?.trafficTintDelay }

    // MARK: - Индекс камер маршрута

    /// Камеры выбранного маршрута по идентификатору — и их набор для карты.
    ///
    /// Кэш, а не перебор, потому что вопрос «эта камера на маршруте?» задают не
    /// раз в секунду, а полтораста раз в секунду: `recomputeNearest` спрашивает
    /// его про каждую камеру окна на каждом GPS-тике. На междугородном маршруте
    /// камер под две сотни — перебором это десятки тысяч сравнений на тик, и
    /// растёт оно ровно там, где дорога длиннее и телефон греется дольше.
    ///
    /// Ключ — объект полилайна выбранного варианта, как у `routeCoordinates`:
    /// перестроение при уходе с маршрута заменяет варианты, НЕ трогая поколение,
    /// и кэш по поколению отдавал бы камеры старой линии.
    @ObservationIgnored private var routeIndexCache:
        (polyline: MKPolyline, byID: [Int: RouteCamera], ids: Set<Int>)?

    /// Сам индекс — чистая функция, чтобы его можно было проверить тестом без
    /// живого маршрута (собрать `Variant` извне нельзя, он строится сетью).
    ///
    /// Камера может встретиться на маршруте дважды — петля развязки, круговое
    /// движение, разворот. Оставляем ПЕРВУЮ, как делал прежний `first(where:)`:
    /// она ближайшая по ходу, и остаток пути считается именно до неё. Со второй
    /// приложение молчало бы о камере, пока не проедет её в первый раз.
    nonisolated static func index(of cameras: [RouteCamera])
        -> (byID: [Int: RouteCamera], ids: Set<Int>) {
        let byID = Dictionary(cameras.map { ($0.camera.id, $0) },
                              uniquingKeysWith: { first, _ in first })
        return (byID, Set(byID.keys))
    }

    private func routeIndex() -> (byID: [Int: RouteCamera], ids: Set<Int>) {
        guard let variant = selected else { return ([:], []) }
        if let cache = routeIndexCache, cache.polyline === variant.polyline {
            return (cache.byID, cache.ids)
        }
        let built = Self.index(of: variant.cameras)
        routeIndexCache = (variant.polyline, built.byID, built.ids)
        return built
    }

    /// Идентификаторы камер маршрута. Карта красит по ним маркеры и строила
    /// этот набор заново внутри `MapContentBuilder` — то есть на каждую
    /// пересборку слоя, а их за поездку тысячи.
    var routeCameraIDs: Set<Int> { routeIndex().ids }

    /// Камера маршрута по идентификатору — O(1).
    func routeCamera(id: Int) -> RouteCamera? { routeIndex().byID[id] }

    /// Маршрут как доказательство для гейтов (RouteProof): линия впереди,
    /// пока мы на ней. Нет — маршрута нет, сход признан или линия строится.
    func routeProof(car: CLLocationCoordinate2D, accuracy: CLLocationAccuracy) -> RouteProof? {
        guard isActive, !isOffRoute, !isProgressFrozen, let selected else { return nil }
        if selectedCumulative.count != selected.points.count {
            selectedCumulative = Self.cumulative(of: selected.points)
        }
        return RouteProof.make(points: selected.points, cumulative: selectedCumulative,
                               progress: progressAlong, car: car, accuracy: accuracy)
    }

    // Живой остаток пути (для компактной панели поездки).
    var remainingDistance: CLLocationDistance {
        guard let selected else { return 0 }
        return max(0, selected.distance - progressAlong)
    }
    var remainingTime: TimeInterval {
        guard selected != nil else { return 0 }
        // Маршрут по своей дороге на работу (8.8.11) — остаток по своим
        // прошлым поездкам (призрак): сами улучшаются прибытие в панели,
        // CarPlay и «Поделиться прибытием».
        if let personal = personalRemaining?() { return personal }
        // Последние 1–2 км — не оптимистичнее нашей средней скорости
        // (ArrivalTail): «0,7 км, прибытие сейчас» на 10 км/ч — снимок 63.
        guard let selected else { return 0 }
        return ArrivalTail.remaining(engine: Self.remainingEstimate(selected, remainingDistance: remainingDistance,
                                                                    liveDelay: remainingTrafficDelay,
                                                                    typicalDelay: remainingTypicalDelay,
                                                                    paceShare: remainingPaceShare),
                                     remainingMeters: remainingDistance,
                                     paceMps: pace.average(now: clock()))
    }

    // MARK: - Часы прибытия (ArrivalClock, 37)

    /// Прибытие на часах — ОДНО для всех выходов: панели, плашки, CarPlay,
    /// «Поделиться прибытием», близких, Siri. Ровно на минуте (ArrivalClock),
    /// пишется только при смене минуты: зрители не будятся каждые 30 с ради
    /// той же цифры. nil — маршрута нет.
    ///
    /// Хранимое, а не вычисляемое: `Date() + remainingTime` в body
    /// обновлялось только с перерисовкой, и стоя в пробке (фиксов нет)
    /// прибытие застывало, пока часы шли.
    private(set) var arrival: Date?

    /// Часы сервиса — подменяются в тестах (сквозной тест прибытия).
    @ObservationIgnored var clock: () -> Date = { Date() }

    /// Минута сменилась — для выходов, которые сами не наблюдают (плашка
    /// Live Activity, близкие): ставит AppEnvironment.
    @ObservationIgnored var onArrivalChanged: (() -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onArrivalChanged,
                                               "RouteService.onArrivalChanged") }
    }

    /// Линия, для которой показана минута: на новой линии удерживать нечего.
    @ObservationIgnored private var arrivalLine: ObjectIdentifier?
    @ObservationIgnored private var arrivalTicker: Task<Void, Never>?

    /// Пересчитать прибытие: на каждом фиксе, на смене маршрута и пробок и
    /// по таймеру `arrivalClockTickSeconds`, пока маршрут есть.
    func refreshArrival() {
        let line = selected.map { ObjectIdentifier($0.polyline) }
        let raw = selected == nil ? nil : ArrivalClock.raw(now: clock(), remaining: remainingTime)
        let next = ArrivalClock.next(shown: arrival, raw: raw, sameRoute: line != nil && line == arrivalLine)
        arrivalLine = line
        if next == nil {
            arrivalTicker?.cancel()
            arrivalTicker = nil
        } else if arrivalTicker == nil {
            // Таймер — только пока маршрут есть; без GPS и сети, один
            // пересчёт остатка раз в полминуты (правило 8).
            arrivalTicker = Task { [weak self] in
                while !Task.isCancelled {
                    await Task.pause(seconds: AppConfig.arrivalClockTickSeconds)
                    guard !Task.isCancelled, let self else { return }
                    self.refreshArrival()
                }
            }
        }
        guard next != arrival else { return }
        arrival = next
        onArrivalChanged?()
    }

    /// «15:56» — прибытие одним форматом на всех экранах (Formatting.clock).
    var arrivalText: String {
        arrival.map(Formatting.clock) ?? "—"
    }

    /// Остаток до показанной минуты — для машины (CarPlay прибавляет его к
    /// своим часам) и для времени до манёвра.
    func arrivalSeconds(now: Date = Date()) -> TimeInterval {
        arrival.map { ArrivalClock.secondsUntil($0, now: now) } ?? 0
    }

    /// Остаток по маршруту до хвоста последних километров: доля времени графа
    /// (по шагам OSRM — RouteTimeline, без них — по расстоянию) с личным
    /// темпом варианта (33E) + пробки остатка. На старте (весь путь,
    /// задержки из `initialRemainingDelays`) — ровно `Variant.shownTime`:
    /// флажок прибытия и крупная цифра — одно время (решение 28.10). Мерка
    /// объезда (`engineRemaining`) темпа не знает.
    static func remainingEstimate(_ variant: Variant, remainingDistance: CLLocationDistance,
                                  liveDelay: TimeInterval, typicalDelay: TimeInterval,
                                  paceShare: Double? = nil) -> TimeInterval {
        guard variant.distance > 0 else { return 0 }
        let graph = graphRemaining(variant, remainingDistance: remainingDistance)
        return graph + graph * (paceShare ?? variant.paceShare) * (variant.paceFactor - 1) + liveDelay + typicalDelay
    }

    /// Время графа на остатке пути, без темпа и пробок.
    static func graphRemaining(_ variant: Variant, remainingDistance: CLLocationDistance) -> TimeInterval {
        variant.travelTime * RouteTimeline.remainingShare(variant.timeline, distance: variant.distance,
                                                          remainingDistance: remainingDistance)
    }

    /// Закрыть наблюдение личного темпа (прибытие, снятие маршрута).
    private func closePaceSample() {
        if let sample = paceTracker.finish() { onPaceSample?(sample) }
    }

    /// Средняя скорость за последние ~2 минуты — для прибытия на последних
    /// километрах. Не наблюдается: остаток пересчитывается на каждом фиксе и
    /// так (прогресс), а лишняя запись в каждый тик будила бы всех зрителей.
    @ObservationIgnored private var pace = ArrivalTail.Pace()

    /// Отметить скорость фикса (каждый фикс, и стоя: стоянка у светофора —
    /// часть средней). Без маршрута не копим.
    func notePace(speedKmh: Double, at time: Date = Date()) {
        guard isActive else {
            if !pace.samples.isEmpty { pace.reset() }
            return
        }
        pace.add(speedKmh: speedKmh, at: time)
    }

    /// Остаток по оценке самого маршрута (движок + пробки) — для сравнения с
    /// другими вариантами (объезд): личное «обычно в этот час» нельзя мерить
    /// против времени OSRM — в час пик это выдумало бы выгодный объезд.
    var engineRemaining: TimeInterval {
        guard let selected, selected.distance > 0 else { return 0 }
        return Self.graphRemaining(selected, remainingDistance: remainingDistance) + remainingTrafficDelay
    }

    /// Личный остаток пути (8.8.11), подаёт AppEnvironment из призрака дороги
    /// на работу; nil — маршрут считает сам (линейная доля + пробки).
    @ObservationIgnored var personalRemaining: (() -> TimeInterval?)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: personalRemaining,
                                               "RouteService.personalRemaining") }
    }

    /// Пересчитать задержку пробками на остатке пути: на новом наборе пробок
    /// (`revision`) или когда проехали `routeTrafficRecomputeMeters`.
    func refreshTrafficDelay(revision: Int, now: Date = Date()) {
        guard let selected else {
            if remainingTrafficDelay != 0 { remainingTrafficDelay = 0 }
            if remainingTypicalDelay != 0 { remainingTypicalDelay = 0 }
            return
        }
        defer { refreshArrival() }
        guard revision != trafficRevisionSeen || typicalRevision != typicalRevisionSeen
                || abs(progressAlong - trafficAlong) >= AppConfig.routeTrafficRecomputeMeters else { return }
        trafficRevisionSeen = revision
        typicalRevisionSeen = typicalRevision
        trafficAlong = progressAlong
        var live: TimeInterval = 0, typical: TimeInterval = 0
        let snapshot = trafficSnapshot?()
        let profile = trafficProfile?()
        // М1: остаток той же моделью рёбер, что время варианта; живая часть —
        // мерка объезда, остальное (опорная против графа) — только прибытие.
        if let edges = selected.edges, selected.distance > 0 {
            let graph = Self.graphRemaining(selected, remainingDistance: remainingDistance)
            var files: [TypicalTraffic.Bucket: TrafficSnapshot] = [:]
            if profile == nil {
                let needed = TrafficForecast.buckets(departure: now, travelTime: graph)
                files = typicalFiles(needed)
                if files.count < needed.count { prefetchTypical?(needed) }
            }
            let at = edges.position(traveled: selected.distance - remainingDistance, lineLength: selected.distance)
            if let model = Self.modelTime(edges, start: at.index, rest: at.rest, now: now, live: snapshot,
                                          profile: profile, typical: files) {
                live = model.liveSeconds
                typical = model.seconds - graph - live
                remainingPaceShare = graph > 0 ? model.pacedSeconds / graph : nil
            } else {
                remainingPaceShare = 1
            }
            if abs(live - remainingTrafficDelay) >= 1 { remainingTrafficDelay = live }
            if abs(typical - remainingTypicalDelay) >= 1 { remainingTypicalDelay = typical }
            return
        }
        let remaining = Self.remaining(selected.points, after: progressAlong)
        if let profile, selected.distance > 0 {
            // 33C: остаток во времени — живое на ближние 15 минут пути,
            // дальше типичная часа недели прибытия. Мерка объезда
            // (engineRemaining) — по-прежнему только живые, разница идёт в
            // прибытие поправкой (может быть и отрицательной: пробка в
            // получасе впереди к нашему приезду обычно уже рассосётся).
            live = snapshot?.delay(along: remaining) ?? 0
            let baseTime = Self.graphRemaining(selected, remainingDistance: remainingDistance)
            let ahead = TrafficTimeAhead.delay(along: remaining, baseTime: baseTime, departure: now, now: now,
                                               live: snapshot, profile: profile)?.seconds ?? live
            typical = ahead - live
        } else if let snapshot {
            live = snapshot.delay(along: remaining)
        } else if selected.distance > 0 {
            // Живых нет (сборщик стоит, now.json старый) — обычная пробка
            // часа по остатку пути, с выездом «сейчас».
            let baseTime = Self.graphRemaining(selected, remainingDistance: remainingDistance)
            let needed = TrafficForecast.buckets(departure: now, travelTime: baseTime)
            let files = typicalFiles(needed)
            if files.count < needed.count { prefetchTypical?(needed) }
            typical = TrafficForecast.delay(along: remaining, baseTime: baseTime, departure: now, now: now,
                                            live: nil, typical: { files[$0] })?.seconds ?? 0
        }
        if abs(live - remainingTrafficDelay) >= 1 { remainingTrafficDelay = live }
        if abs(typical - remainingTypicalDelay) >= 1 { remainingTypicalDelay = typical }
    }

    /// Файлы «обычно» этих часов, которые уже в памяти.
    private func typicalFiles(_ buckets: Set<TypicalTraffic.Bucket>) -> [TypicalTraffic.Bucket: TrafficSnapshot] {
        guard let typicalTraffic else { return [:] }
        var out: [TypicalTraffic.Bucket: TrafficSnapshot] = [:]
        for bucket in buckets {
            if let file = typicalTraffic(bucket) { out[bucket] = file }
        }
        return out
    }

    /// Пришли файлы «обычно» (27.E) или профиль часа недели (33C): время
    /// вариантов пересчитать, а остаток пути — на ближайшем фиксе. Ярлыки
    /// выбора — только пока водитель не коснулся панели (ChoiceRelabelGate,
    /// решение 28.10): после касания «Быстрый» под пальцем не перескакивает.
    func typicalTrafficArrived(now: Date = Date()) {
        typicalRevision &+= 1
        // Пришло во время сборки — варианты сейчас старые или пустые, пересчёт
        // по ним пропал бы (линии сменятся), а новых он бы не увидел: профиль
        // просит сама сборка (`prefetchProfile`), и первый маршрут после
        // запуска показывал время без него (24 мин, в пути — 33).
        guard trafficArrival.arrived(whileBuilding: isBuilding || isRebuilding || isApplying) else { return }
        recomputeVariantTraffic(now: now)
    }

    // MARK: - Выехать позже (М5)

    /// Время вариантов при выезде позже — справка под выбором; выбор
    /// варианта и ярлыки решает «сейчас». Считается сразу на все пункты меню
    /// (рёбра наборов ищутся один раз), так что смена пункта мгновенна. Линии
    /// держим сильной ссылкой: с перестроенным маршрутом они не совпадут.
    struct DeparturePlan {
        let computed: Date
        let lines: [MKPolyline]
        let offsets: [Int]
        /// По пункту меню — время каждого варианта, с.
        let seconds: [[TimeInterval]]
        var chosen: Int

        var departure: Date { computed.addingTimeInterval(TimeInterval(offsets[chosen]) * 60) }
    }

    /// «Если выехать в 18:00 — 42 мин» для выбранного варианта.
    var departureLine: String? {
        guard let plan = departurePlan, let selected,
              let index = plan.lines.firstIndex(where: { $0 === selected.polyline }) else { return nil }
        return DepartureTime.text(departure: plan.departure, seconds: plan.seconds[plan.chosen][index])
    }

    /// nil — «сейчас»: справку убрать.
    func planDeparture(inMinutes minutes: Int?, now: Date = Date()) {
        let offsets = AppConfig.departureOffsetsMinutes
        departureGeneration &+= 1
        let generation = departureGeneration
        guard let minutes, let chosen = offsets.firstIndex(of: minutes), !variants.isEmpty else {
            departurePlan = nil
            return
        }
        let lines = variants.map(\.polyline)
        if var plan = departurePlan, plan.lines.count == lines.count, zip(plan.lines, lines).allSatisfy({ $0 === $1 }),
           now.timeIntervalSince(plan.computed) < AppConfig.departurePlanReuseSeconds {
            plan.chosen = chosen
            departurePlan = plan
            return
        }
        let departures = DepartureTime.departures(now: now, offsets: offsets)
        let live = trafficSnapshot?()
        let profile = trafficProfile?()
        let longest = variants.map(\.travelTime).max() ?? 0
        let files = typicalFiles(departures.reduce(into: Set<TypicalTraffic.Bucket>()) {
            $0.formUnion(TrafficForecast.buckets(departure: $1, travelTime: longest))
        })
        let inputs = variants.map { (points: $0.points, travelTime: $0.travelTime, edges: $0.edges,
                                     paceFactor: $0.paceFactor) }
        Task {
            let byVariant = await offMain { () -> [[TimeInterval]] in
                let sources = Self.modelSources(now: now, live: live, profile: profile, typical: files)
                return inputs.map { input in
                    let coordinates = input.points.map(\.coordinate)
                    let matches = input.edges.map { EdgeSpeedModel.matches($0, sources: sources) }
                    return departures.map { departure in
                        let time = Self.variantTime(points: coordinates, travelTime: input.travelTime,
                                                    edges: input.edges, now: now, departure: departure,
                                                    matches: matches, live: live, profile: profile, typical: files)
                        return DepartureTime.shown(travelTime: input.travelTime, delay: time.delay?.seconds,
                                                   paceShare: time.paceShare, paceFactor: input.paceFactor)
                    }
                }
            }
            guard generation == departureGeneration, variants.count == lines.count,
                  zip(variants, lines).allSatisfy({ $0.polyline === $1 }) else { return }
            let seconds = offsets.indices.map { offset in byVariant.map { $0[offset] } }
            departurePlan = DeparturePlan(computed: now, lines: lines, offsets: offsets, seconds: seconds,
                                          chosen: chosen)
        }
    }

    /// Пришёл новый now.json, пока варианты ещё выбирают (до «Поехали»):
    /// время вариантов — по нему, ярлыки — до касания панели (решение 28.10).
    /// В пути остаток ведёт `refreshTrafficDelay`, варианты не трогаем.
    func liveTrafficArrived(now: Date = Date()) {
        guard isActive, progressAlong == 0 else { return }
        guard trafficArrival.arrived(whileBuilding: isBuilding || isRebuilding || isApplying) else { return }
        recomputeVariantTraffic(now: now)
    }

    /// Время вариантов по пробкам, которые есть в памяти сейчас (живые,
    /// профиль часа недели, файлы «обычно»).
    private func recomputeVariantTraffic(now: Date) {
        guard !variants.isEmpty else { return }
        let live = trafficSnapshot?()
        let profile = trafficProfile?()
        let needed = TrafficForecast.buckets(departure: now, travelTime: variants.map(\.travelTime).max() ?? 0)
        let files = typicalFiles(needed)
        guard live != nil || !files.isEmpty || profile != nil else { return }
        let lines = variants.map { $0.polyline }
        let inputs = variants.map { (points: $0.points, travelTime: $0.travelTime, edges: $0.edges) }
        // Ярлыки — заново, только пока водитель не касался выбора: база
        // выбора та же, время — с новыми пробками, перекрытия — текущие.
        let basis = choiceGate.touched || variants.count < 2 ? nil : choiceBasis
        let events = roadEvents?() ?? []
        Task {
            let (times, verdict) = await offMain { () -> ([VariantTime], RouteChoice.Verdict?) in
                let times = inputs.map { input in
                    Self.variantTime(points: input.points.map(\.coordinate), travelTime: input.travelTime,
                                     edges: input.edges, now: now, live: live, profile: profile, typical: files)
                }
                let forecasts = times.map(\.delay)
                guard let basis, basis.inputs.count == inputs.count else { return (times, nil) }
                let relabeled = basis.inputs.indices.map { index in
                    let base = basis.inputs[index]
                    return RouteChoice.Input(path: base.path, distance: base.distance,
                                             travelTime: inputs[index].travelTime + (forecasts[index]?.seconds ?? 0),
                                             cameraIDs: base.cameraIDs, hardManeuvers: base.hardManeuvers,
                                             closures: RoadEventRules.closures(on: base.path, events: events, now: now),
                                             personal: base.personal)
                }
                return (times, RouteChoice.decide(relabeled, history: basis.history))
            }
            // Пока считали, маршрут могли перестроить или снять.
            guard variants.count == lines.count,
                  zip(variants, lines).allSatisfy({ $0.polyline === $1 }) else { return }
            for index in variants.indices {
                let forecast = times[index].delay
                if variants[index].paceShare != times[index].paceShare { variants[index].paceShare = times[index].paceShare }
                guard forecast?.seconds != variants[index].trafficDelay
                        || forecast?.source != variants[index].trafficSource
                        || forecast?.liveSeconds != variants[index].trafficLiveDelay
                        || forecast?.liveMeasuredShare != variants[index].trafficLiveCoverage else { continue }
                variants[index].trafficDelay = forecast?.seconds
                variants[index].trafficSource = forecast?.source
                variants[index].trafficLiveDelay = forecast?.liveSeconds
                variants[index].trafficLiveCoverage = forecast?.liveMeasuredShare
            }
            // Касание могло случиться, пока считали, — проверяем снова.
            // Поехали или тронулись — выбранный вариант остаётся (план 29.11, М5).
            let moving = isTripActive?() == true || progressAlong > 0
            if let verdict, let fresh = choiceGate.relabel(verdict, variantCount: variants.count, moving: moving) {
                for index in variants.indices where variants[index].assessment != fresh.assessments[index] {
                    variants[index].assessment = fresh.assessments[index]
                }
                if let chosen = fresh.selected, chosen != selectedID {
                    Log.route.notice("варианты: ярлыки по поздним пробкам, выбран \(chosen, privacy: .public)")
                    selectedID = chosen
                    resetProgress()
                }
            }
            // Ещё не тронулись — прибытие с новым временем варианта сразу, а не
            // с ближайшим фиксом (у стоящего телефона его может не быть минутами).
            if progressAlong == 0, let selected {
                let initial = Self.initialRemainingDelays(selected.trafficDelay, source: selected.trafficSource)
                remainingTrafficDelay = initial.live
                remainingTypicalDelay = initial.typical
                remainingPaceShare = nil
            }
            refreshArrival()
        }
    }

    /// Задержка пробками варианта: во времени по профилю часа недели (33C),
    /// когда он есть, иначе прежний прогноз по живым и файлам «обычно» (27.E).
    nonisolated static func variantDelay(points: [CLLocationCoordinate2D], travelTime: TimeInterval, now: Date,
                                         departure: Date? = nil,
                                         live: TrafficSnapshot?, profile: TrafficProfile?,
                                         typical: [TypicalTraffic.Bucket: TrafficSnapshot]) -> TrafficForecast.Delay? {
        let departure = departure ?? now
        if profile != nil, let ahead = TrafficTimeAhead.delay(along: points, baseTime: travelTime, departure: departure,
                                                              now: now, live: live, profile: profile) {
            return TrafficForecast.claimable(ahead)
        }
        return TrafficForecast.claimable(TrafficForecast.delay(along: points, baseTime: travelTime, departure: departure,
                                                               now: now, live: live, typical: { typical[$0] }))
    }

    /// Время варианта против графа и доля темпа (`Variant.paceShare`).
    nonisolated struct VariantTime: Sendable {
        let delay: TrafficForecast.Delay?
        var paceShare: Double = 1
    }

    /// Время варианта по модели рёбер (М1, EdgeSpeedModel), когда OSRM дал
    /// аннотации; без них — прежняя задержка поверх графа (`variantDelay`).
    /// `departure` — выезд позже «сейчас» (М5, «Выехать в…»), по умолчанию сейчас.
    nonisolated static func variantTime(points: [CLLocationCoordinate2D], travelTime: TimeInterval,
                                        edges: EdgeSpeedModel.Route?, now: Date, departure: Date? = nil,
                                        matches: EdgeSpeedModel.Matches? = nil,
                                        live: TrafficSnapshot?, profile: TrafficProfile?,
                                        typical: [TypicalTraffic.Bucket: TrafficSnapshot]) -> VariantTime {
        guard let edges, let model = modelTime(edges, now: now, departure: departure, matches: matches,
                                               live: live, profile: profile, typical: typical) else {
            return VariantTime(delay: variantDelay(points: points, travelTime: travelTime, now: now, departure: departure,
                                                   live: live, profile: profile, typical: typical))
        }
        return VariantTime(delay: TrafficForecast.claimable(model.delay(graph: travelTime)),
                           paceShare: travelTime > 0 ? model.pacedSeconds / travelTime : 1)
    }

    /// Модель рёбер по свежим наборам от отрезка `start`; nil — данных нет
    /// (время тогда графовое: модель без источников с ним совпадает).
    nonisolated static func modelTime(_ edges: EdgeSpeedModel.Route, start: Int = 0, rest: Double = 1, now: Date,
                                      departure: Date? = nil, matches: EdgeSpeedModel.Matches? = nil,
                                      live: TrafficSnapshot?, profile: TrafficProfile?,
                                      typical: [TypicalTraffic.Bucket: TrafficSnapshot]) -> EdgeSpeedModel.Estimate? {
        let sources = modelSources(now: now, live: live, profile: profile, typical: typical)
        guard sources.live != nil || sources.profile != nil || !sources.typical.isEmpty else { return nil }
        let estimate = EdgeSpeedModel.estimate(edges, start: start, rest: rest, departure: departure ?? now, now: now,
                                               sources: sources, matches: matches)
        return estimate.usedLive || estimate.usedReference ? estimate : nil
    }

    /// Свежие наборы для модели рёбер: устаревший — как его нет.
    nonisolated static func modelSources(now: Date, live: TrafficSnapshot?, profile: TrafficProfile?,
                                         typical: [TypicalTraffic.Bucket: TrafficSnapshot]) -> EdgeSpeedModel.Sources {
        EdgeSpeedModel.Sources(live: live.flatMap { $0.isFresh(now: now) ? $0 : nil },
                               profile: profile.flatMap { $0.isFresh(now: now) ? $0 : nil },
                               typical: typical)
    }

    /// Остаток задержки сразу после выбора варианта, до первого фикса:
    /// (живые — мерка объезда, остальное — только прибытие). Смешанное время
    /// (33C: живые на ближние 15 мин + профиль часа недели — обычный случай)
    /// целиком идёт в прибытие: до 27.10 оно обнулялось до ближайшего фикса, а
    /// у стоящего телефона его нет минутами — «34 мин», а прибытие по графу
    /// через 24 (симуляция пробок). Объезд до фикса мерится без него — с
    /// осторожной стороны: выдуманного выигрыша нет.
    nonisolated static func initialRemainingDelays(_ delay: TimeInterval?, source: TrafficForecast.Source?)
        -> (live: TimeInterval, typical: TimeInterval) {
        let total = delay ?? 0
        switch source {
        case .live?: return (total, 0)
        case .typical?, .mixed?: return (0, total)
        case nil: return (0, 0)
        }
    }

    /// Точки маршрута после `along` метров от начала.
    nonisolated static func remaining(_ points: [MKMapPoint], after along: CLLocationDistance) -> [CLLocationCoordinate2D] {
        guard points.count >= 2 else { return [] }
        var acc: CLLocationDistance = 0
        for i in 1..<points.count {
            acc += points[i - 1].distance(to: points[i])
            if acc >= along { return points[(i - 1)...].map(\.coordinate) }
        }
        return []
    }

    /// Путь впереди от машины до `meters` (для проб лимита): от текущей
    /// точки по линии маршрута. nil — маршрута нет.
    func pathAhead(from coordinate: CLLocationCoordinate2D, meters: CLLocationDistance) -> [CLLocationCoordinate2D]? {
        guard let selected else { return nil }
        if selectedCumulative.count != selected.points.count {
            selectedCumulative = Self.cumulative(of: selected.points)
        }
        return Self.ahead(selected.points, cumulative: selectedCumulative, after: progressAlong,
                          from: coordinate, meters: meters)
    }

    /// Направление маршрута чуть впереди машины — карте, когда курса нет
    /// (RouteHeading). nil — маршрута нет, машина далеко от линии или в окне разворот.
    func headingAhead(from car: CLLocationCoordinate2D?) -> Double? {
        guard let selected else { return nil }
        if selectedCumulative.count != selected.points.count {
            selectedCumulative = Self.cumulative(of: selected.points)
        }
        return RouteHeading.bearing(points: selected.points, cumulative: selectedCumulative, along: progressAlong,
                                    car: car)
    }

    /// Путь от `coordinate` вперёд по линии на `meters`: точка начала —
    /// двоичным поиском по кумулятивной длине, дальше только нужный кусок.
    /// До 19.10 весь хвост маршрута проходился от старта и копировался в
    /// массив координат на каждом GPS-тике (аудит энергии), хотя нужны были
    /// первые ~600 м.
    nonisolated static func ahead(_ points: [MKMapPoint], cumulative: [CLLocationDistance],
                                  after along: CLLocationDistance, from coordinate: CLLocationCoordinate2D,
                                  meters: CLLocationDistance) -> [CLLocationCoordinate2D]? {
        guard points.count >= 2, cumulative.count == points.count else { return nil }
        // Первый индекс, где пройденное ≥ along; сегмент, в котором машина, — с предыдущей точки.
        var low = 0, high = cumulative.count - 1
        while low < high {
            let mid = (low + high) / 2
            if cumulative[mid] >= along { high = mid } else { low = mid + 1 }
        }
        guard cumulative[low] >= along else { return nil }
        let start = max(1, low)
        var path = [coordinate]
        var total: CLLocationDistance = 0
        for i in start..<points.count {
            let point = points[i].coordinate
            if let last = path.last {
                total += GeoMath.fastDistance(last.latitude, last.longitude, point.latitude, point.longitude)
            }
            path.append(point)
            if total >= meters { break }
        }
        return path.count >= 2 ? path : nil
    }

    // MARK: - Построение

    /// Касание «построить»: отклик сразу, ещё до GPS и сети. nil — к этой цели
    /// уже строится, второе касание ничего не запускает.
    @discardableResult
    func beginBuild(to coordinate: CLLocationCoordinate2D, name: String,
                    purpose: RouteBuildFlow.Target.Purpose = .route) -> Int? {
        let target = RouteBuildFlow.Target(name: name, latitude: coordinate.latitude,
                                           longitude: coordinate.longitude, purpose: purpose)
        let attempt: Int
        switch buildFlow.begin(target) {
        case .duplicate:
            Log.route.notice("построение: повторное касание той же цели — пропускаю")
            return nil
        case .replaced(let next):
            Log.route.notice("построение: цель сменили — прежняя попытка не нужна")
            cancelBuildWork?()
            cancelBuildWork = nil
            attempt = next
        case .started(let next):
            attempt = next
        }
        errorMessage = nil
        Task { [weak self] in
            await Task.pause(seconds: AppConfig.routeBuildSlowSeconds)
            self?.buildFlow.markSlow(attempt)
        }
        return attempt
    }

    /// «Отмена» под индикатором: прежний маршрут, если он был, остаётся.
    func cancelBuild() {
        guard let stage = buildFlow.cancel() else { return }
        cancelBuildWork?()
        cancelBuildWork = nil
        // Ждали только GPS — считать было нечего, чужие расчёты не трогаем.
        if stage >= .calculating { generation += 1 }
        Log.route.notice("построение: отменено")
    }

    /// Закрыли сообщение об ошибке — маршрут при этом не трогаем.
    func dismissBuildFailure() {
        guard case .failed = buildFlow.state else { return }
        buildFlow.dismissFailure()
        errorMessage = nil
    }

    /// false — попытка уже не текущая, и её ошибка никому не нужна.
    @discardableResult
    private func failBuild(_ attempt: Int, _ failure: RouteBuildFlow.Failure, message: String) -> Bool {
        guard buildFlow.fail(attempt, failure) else { return false }
        errorMessage = message
        return true
    }

    /// Попытку заменили или отменили: что сказать тому, кто её начал.
    private var abandonedOutcome: RouteBuildFlow.Outcome { buildFlow.isWorking ? .superseded : .cancelled }

    /// Живой точки нет — маршрут не строим вовсе, и говорим об этом:
    /// молчаливое «ничего не произошло» после тапа читается как поломка кнопки.
    func reportNoFix(attempt: Int) {
        failBuild(attempt, .noFix, message: String(localized: "Не видим вашего положения — маршрут не построен"))
    }

    /// Убрать заезд не вышло без положения — маршрут при этом остаётся.
    func reportNoFixForStop(attempt: Int) {
        failBuild(attempt, .stopUnchanged, message: String(localized: "Не видим вашего положения — заезд остался"))
    }

    /// `heading` — курс машины, если она едет (`LocationService.routeHeading`,
    /// правило — `requestHeading`): маршрут начнётся туда, куда она едет, а не
    /// с разворота за спиной (20.9). Стоя — nil: поехать можно в любую сторону.
    ///
    /// `attempt` — номер из `beginBuild`, если кнопка уже ответила касанием;
    /// nil — попытка начнётся здесь (Siri, плитка главного экрана).
    @discardableResult
    func build(from source: CLLocationCoordinate2D,
               heading: CLLocationDirection?,
               to destination: CLLocationCoordinate2D,
               name: String, cameras: [Camera],
               alternatives: Bool = true,
               attempt given: Int? = nil) async -> RouteBuildFlow.Outcome {
        let attempt: Int
        if let given {
            guard buildFlow.isCurrent(given) else { return abandonedOutcome }
            attempt = given
        } else {
            guard let started = beginBuild(to: destination, name: name) else { return .duplicate }
            attempt = started
        }
        defer { buildFlow.finish(attempt) }
        // Пульт: если наш OSRM лежит, честное «временно недоступны» лучше, чем
        // спиннер на 20 секунд и «Маршрут не найден» — последнее водитель
        // прочитает как «дороги нет», а не как «сервер чинят».
        guard isRoutingEnabled else {
            failBuild(attempt, .unavailable, message: String(localized: "Маршруты временно недоступны — мы уже чиним"))
            return .failed
        }
        buildFlow.advance(attempt, to: .calculating)
        errorMessage = nil
        generation += 1
        let gen = generation
        resetDetour()

        lastArrival = nil   // новый маршрут — карточка прошлого прибытия неактуальна
        arrivalUndo = nil
        arrivalDoor = nil
        // Профиль часа недели (33C) — параллельно с запросом OSRM, а не после
        // него: успеет — ярлыки («Быстрый») и время вариантов посчитаны по нему
        // сразу; не успеет — время досчитает конец сборки (TrafficArrivalGate).
        prefetchProfile?()
        // Своя дорога (24.4) — при любом построении к дому или работе (3.1):
        // плитка, «Куда едем?», «Куда» на ходу и Siri строят без выбора, и
        // там она тем более нужна. Запрос через её опорные точки идёт рядом
        // с обычным, а не после него.
        let plan = myRoadPlan?(source, destination)
        // Отдельной задачей: «Отмена» обрывает запросы, а не ждёт их таймаута.
        let work = Task { () throws -> ([BuiltVariant], (variant: BuiltVariant, plan: MyRoad.Plan)?) in
            async let engine = calculate(from: source, via: nil, to: destination,
                                         alternatives: alternatives, heading: heading)
            async let ownRoute = myRoadRoute(plan, from: source, to: destination, heading: heading)
            let built = try await engine
            return (built, await ownRoute)
        }
        cancelBuildWork = { work.cancel() }
        do {
            let (built, ownResult) = try await work.value
            guard buildFlow.isCurrent(attempt), gen == generation else { return abandonedOutcome }   // пока считали — маршрут сбросили/заменили
            buildFlow.advance(attempt, to: .comparing)
            let activePlan = ownResult?.plan ?? plan
            let merged = await offMain { Self.merge(built, mine: ownResult?.variant, plan: activePlan) }
            guard buildFlow.isCurrent(attempt), gen == generation else { return abandonedOutcome }
            // Новая цель — остановка прежнего маршрута не её. Забываем ТОЛЬКО
            // после успеха: не построилось — прежняя линия (через остановку)
            // остаётся, и перестроение по ней обязано помнить заезд.
            stop = nil
            myRoadInUse = merged.index == nil ? nil : activePlan
            // Без выбора (3.1): решает тот же выбор, показан один — своя
            // дорога или быстрый, если на ней пробка (3.3); второй хранится
            // рядом для перехода на дорогу водителя (3.6).
            await apply(merged.variants, name: name, destination: destination,
                        cameras: cameras, gen: gen,
                        history: personalHistory?().map { RouteChoice.narrowed($0, to: activePlan?.direction) },
                        myRoad: merged.index.flatMap { index in activePlan.map { (index, $0) } },
                        showOnlyRecommended: !alternatives)
            guard buildFlow.isCurrent(attempt), gen == generation else { return abandonedOutcome }
            resetAdoption(pool: merged.variants, mine: merged.index, plan: activePlan)
            return .built
        } catch RouteError.serverUnreachable {
            // Сеть у телефона есть — не отвечает наш сервер, «проверьте
            // интернет» было бы неправдой (07.12.2026).
            let shown = ServerHealth.pathOnline
                ? failBuild(attempt, .unavailable, message: String(localized: "Маршруты временно недоступны — мы уже чиним"))
                : failBuild(attempt, .network,
                            message: String(localized: "Нет связи с сервером маршрутов — проверьте интернет"))
            return shown ? .failed : abandonedOutcome
        } catch RouteError.serverFailed {
            let shown = failBuild(attempt, .unavailable,
                                  message: String(localized: "Маршруты временно недоступны — мы уже чиним"))
            return shown ? .failed : abandonedOutcome
        } catch {
            let shown = failBuild(attempt, .noRoute, message: String(localized: "Маршрут не найден"))
            return shown ? .failed : abandonedOutcome
        }
    }

    /// Заехать по пути: та же цель, маршрут через `coordinate`.
    ///
    /// Без альтернатив и только своим OSRM: MKDirections промежуточных точек
    /// не знает, а сравнивать варианты заезда незачем — точку человек уже
    /// выбрал сам. Не вышло — старый маршрут остаётся как был, с сообщением.
    func addStop(_ coordinate: CLLocationCoordinate2D, name: String,
                 from source: CLLocationCoordinate2D, heading: CLLocationDirection?,
                 cameras: [Camera], attempt given: Int? = nil) async {
        guard let attempt = stopAttempt(given, to: coordinate, name: name, purpose: .addStop) else { return }
        defer { buildFlow.finish(attempt) }
        guard isActive, let destination = destinationCoordinate else {
            // Маршрут успел закончиться (приехали, сбросили), пока выбирали место.
            failBuild(attempt, .stopUnchanged, message: String(localized: "Маршрута уже нет — заезд не добавлен"))
            return
        }
        guard isRoutingEnabled else {
            failBuild(attempt, .unavailable, message: String(localized: "Маршруты временно недоступны — мы уже чиним"))
            return
        }
        buildFlow.advance(attempt, to: .calculating)
        generation += 1
        let gen = generation
        let destinationName = self.destinationName
        let newStop = Stop(coordinate: coordinate, name: name)
        do {
            let built = try await calculate(from: source, via: newStop, to: destination,
                                            alternatives: false, heading: heading)
            guard buildFlow.isCurrent(attempt), gen == generation else { return }
            buildFlow.advance(attempt, to: .comparing)
            stop = newStop
            await apply(built, name: destinationName, destination: destination,
                        cameras: cameras, gen: gen, history: nil)
        } catch RouteError.serverUnreachable {
            failBuild(attempt, .stopUnchanged, message: ServerHealth.pathOnline
                      ? String(localized: "Маршруты временно недоступны — мы уже чиним")
                      : String(localized: "Нет связи с сервером маршрутов — проверьте интернет"))
        } catch {
            failBuild(attempt, .stopUnchanged, message: String(localized: "Не удалось заехать по пути — маршрут прежний"))
        }
    }

    /// Убрать заезд, оставив цель (5.13): раньше передумавший заезжать на
    /// АЗС сбрасывал весь маршрут и искал адрес заново. Не вышло — заезд и
    /// линия остаются, как были, с сообщением.
    func removeStop(from source: CLLocationCoordinate2D, heading: CLLocationDirection?,
                    cameras: [Camera], attempt given: Int? = nil) async {
        guard let current = stop, isActive, let destination = destinationCoordinate else {
            if let given { buildFlow.finish(given) }
            return
        }
        guard let attempt = stopAttempt(given, to: current.coordinate, name: current.name, purpose: .removeStop)
        else { return }
        defer { buildFlow.finish(attempt) }
        guard isRoutingEnabled else {
            failBuild(attempt, .unavailable, message: String(localized: "Маршруты временно недоступны — мы уже чиним"))
            return
        }
        buildFlow.advance(attempt, to: .calculating)
        generation += 1
        let gen = generation
        let destinationName = self.destinationName
        do {
            let built = try await calculate(from: source, via: nil, to: destination,
                                            alternatives: false, heading: heading)
            guard buildFlow.isCurrent(attempt), gen == generation else { return }
            buildFlow.advance(attempt, to: .comparing)
            stop = nil
            await apply(built, name: destinationName, destination: destination,
                        cameras: cameras, gen: gen, history: nil)
        } catch RouteError.serverUnreachable {
            failBuild(attempt, .stopUnchanged, message: ServerHealth.pathOnline
                      ? String(localized: "Маршруты временно недоступны — мы уже чиним")
                      : String(localized: "Нет связи с сервером маршрутов — проверьте интернет"))
        } catch {
            failBuild(attempt, .stopUnchanged, message: String(localized: "Не удалось убрать заезд — маршрут прежний"))
        }
    }

    /// Попытка заезда: начатая кнопкой или новая; nil — уже идёт такая же.
    private func stopAttempt(_ given: Int?, to coordinate: CLLocationCoordinate2D, name: String,
                             purpose: RouteBuildFlow.Target.Purpose) -> Int? {
        if let given { return buildFlow.isCurrent(given) ? given : nil }
        return beginBuild(to: coordinate, name: name, purpose: purpose)
    }

    func selectVariant(_ id: Int) {
        // Выбор водителя — даже того же варианта: ярлыки больше не двигаются.
        choiceGate.touch()
        guard id != selectedID, let chosen = variants.first(where: { $0.id == id }) else { return }
        selectedID = id
        // Выбрал сам — своей дорогой или нет, так и перестраиваемся (3.7).
        myRoadSticky = chosen.assessment.myRoad != nil
        resetProgress()
        rebuildAdoptionCandidates()
    }

    /// Водитель коснулся панели выбора (жест по карточкам) или поехал:
    /// ярлыки вариантов замерзают до следующего набора (ChoiceRelabelGate).
    func noteChoiceTouched() {
        if !choiceGate.touched { choiceGate.touch() }
    }

    func clear(caller: String = #fileID, line: Int = #line) {
        if isActive {
            RouteLineLog.note("маршрут", "снят (\(caller):\(line))")
            if !arriving { logRouteEnd("ручной (\(caller):\(line))", destinationDistance: nil) }
        }
        onCleared?()
        quietPrevious = nil
        closePaceSample()
        choiceBasis = nil
        generation += 1   // rebuild в полёте не должен вернуть линию на карту
        buildFlow.reset()
        cancelBuildWork?()
        cancelBuildWork = nil
        resetDetour()
        variants = []
        departurePlan = nil
        departureGeneration &+= 1
        selectedID = 0
        destinationName = ""
        destinationCoordinate = nil
        stop = nil
        myRoadInUse = nil
        myRoadIntent = nil
        myRoadSticky = false
        myRoadRerouteFailures = 0
        adoptionPool = []
        poolIsShown = false
        adoptionFrame = nil
        adoptionCandidates = []
        rerouteLoop.reset()
        lineRequestAt = .distantPast
        calmNote = nil
        errorMessage = nil
        selectedCumulative = []
        rerouteGate.reset()
        lastArrivalFix = nil
        arrivalDoor = nil
        arrivalUndo = nil
        resetPhase()
        resetProgress()
    }

    /// Поездка завершена при живом маршруте: у цели — маршрут выполнен
    /// (припарковались и вышли), автоконец вдали от финиша линии — маршрут
    /// остаётся, ведение продолжится, когда поедем (ArrivalReached.onTripEnd).
    func finishIfNearDestination(coordinate: CLLocationCoordinate2D?, end: NavigationFlow.TripEnd) {
        guard isActive, let destination = destinationCoordinate else { return }
        let destinationDistance = coordinate.map {
            MKMapPoint($0).distance(to: MKMapPoint(destination))
        } ?? .greatestFiniteMagnitude
        if let branch = ArrivalReached.onTripEnd(end, remainingAlong: remainingDistance,
                                                 destinationDistance: destinationDistance) {
            arrive(branch.reason, destinationDistance: destinationDistance, here: coordinate, course: -1)
        } else if end == .auto {
            logRouteEnd("автоконец поездки — маршрут оставлен", destinationDistance: destinationDistance,
                        removed: false)
        }
    }

    /// Признак парковки в последних метрах (LocationService, ArrivalPhase.parking).
    func arriveByParking(_ reason: ArrivalPhase.Reason, here: CLLocationCoordinate2D?) {
        guard isActive, arrivalPhase == .lastMeters, let destination = destinationCoordinate else { return }
        let distance = here.map { MKMapPoint($0).distance(to: MKMapPoint(destination)) } ?? .greatestFiniteMagnitude
        arrive(reason, destinationDistance: distance, here: here, course: -1)
    }

    /// До цели по прямой; nil — маршрута или позиции нет.
    func destinationDistance(from here: CLLocationCoordinate2D?) -> CLLocationDistance? {
        guard let here, let destination = destinationCoordinate else { return nil }
        return MKMapPoint(here).distance(to: MKMapPoint(destination))
    }

    var destinationIsKnownPlace: Bool {
        destinationCoordinate.map { isKnownPlace?($0) ?? false } ?? false
    }

    /// «Ещё не приехал»: вернуть маршрут, снятый прибытием, — снова последние
    /// метры к той же цели, а прибытие у точки только заметно ближе.
    func resumeAfterArrival(here: CLLocationCoordinate2D?) {
        guard let undo = arrivalUndo, !isActive, !isBuilding else { return }
        let distance = here.map { MKMapPoint($0).distance(to: MKMapPoint(undo.destination)) }
        Log.route.notice("«Ещё не приехал»: маршрут возвращён через \(Int(Date().timeIntervalSince(undo.at)), privacy: .public) с после прибытия (\(undo.reason.rawValue, privacy: .public)), до цели \(distance.map { "\(Int($0)) м" } ?? "—", privacy: .public)")
        RouteLineLog.note("маршрут", "возвращён («Ещё не приехал»)")
        generation += 1
        variants = undo.variants
        selectedID = undo.selectedID
        destinationName = undo.name
        destinationCoordinate = undo.destination
        stop = undo.stop
        lastArrival = nil
        arrivalDoor = nil
        arrivalUndo = nil
        resetPhase()
        phaseTracker = ArrivalPhase.Tracker(resumedAt: distance ?? 0)
        phaseDestination = undo.destination
        arrivalPhase = .lastMeters
        lastMetersSince = Date()
        lastMetersDistance = distance
        resetProgress()
        if let here { seatProgress(at: here, course: -1) }
    }

    private func arrive(_ reason: ArrivalPhase.Reason, destinationDistance: CLLocationDistance,
                        here: CLLocationCoordinate2D?, course: CLLocationDirection) {
        logRouteEnd(reason.rawValue, destinationDistance: destinationDistance)
        closePaceSample()
        let door = arrivalDoorAfter(here: here, course: course)
        let undo = destinationCoordinate.map {
            ArrivalUndo(variants: variants, selectedID: selectedID, name: destinationName, destination: $0,
                        stop: stop, reason: reason, at: Date())
        }
        lastArrival = ArrivalSummary(name: destinationName, at: Date(),
                                     destination: destinationCoordinate.map {
                                         ArrivalFinish.Point(lat: $0.latitude, lon: $0.longitude)
                                     },
                                     doorSide: door?.side, reason: reason)
        arriving = true
        clear()
        arriving = false
        arrivalDoor = door
        arrivalUndo = undo
        onArrived?()
    }

    private func resetPhase() {
        phaseTracker = ArrivalPhase.Tracker()
        phaseDestination = nil
        if arrivalPhase != .approaching { arrivalPhase = .approaching }
        lastMetersSince = nil
        lastMetersDistance = nil
        lastMetersSide = nil
        lastMetersSpoken = false
        usualSpotCache = nil
    }

    /// Привычное место стоянки у цели (ArrivalMemory) — из кэша на цель.
    private func usualSpot(for destination: CLLocationCoordinate2D) -> CLLocationCoordinate2D? {
        if let cache = usualSpotCache, cache.destination.latitude == destination.latitude,
           cache.destination.longitude == destination.longitude {
            return cache.spot
        }
        let spot = usualParkingSpot?(destination)
        usualSpotCache = (destination, spot)
        return spot
    }

    /// Фаза прибытия на фиксе; true — приехали, маршрут снят.
    private func notePhase(_ fix: ArrivalReached.Fix, destination: CLLocationCoordinate2D,
                           here: CLLocationCoordinate2D, course: CLLocationDirection, announce: Bool) -> Bool {
        if phaseDestination.map({ $0.latitude != destination.latitude || $0.longitude != destination.longitude })
            ?? true {
            resetPhase()
            phaseDestination = destination
        }
        let event = phaseTracker.observe(fix)
        if case .arrived(let reason)? = event {
            arrive(reason, destinationDistance: fix.destinationDistance, here: here, course: course)
            return true
        }
        // Ведём к привычному месту стоянки у этой цели, если оно есть (только в последних метрах).
        let target = phaseTracker.phase == .lastMeters ? (usualSpot(for: destination) ?? destination) : destination
        let targetDistance = target.latitude == destination.latitude && target.longitude == destination.longitude
            ? fix.destinationDistance : MKMapPoint(here).distance(to: MKMapPoint(target))
        // Курс есть — сторона по нему (и «впереди», если цель по курсу); стоя — прежняя.
        if course >= 0, course.isFinite {
            lastMetersSide = ArrivalDoor.side(from: here, course: course, to: target)
        }
        lastMetersDistance = phaseTracker.phase == .lastMeters ? targetDistance : nil
        func meters(_ value: Double) -> Int { Int(value.rounded()) }
        switch event {
        case .lastMeters(let cause)?:
            arrivalPhase = .lastMeters
            lastMetersSince = Date()
            Log.route.notice("прибытие: последние метры (\(cause.rawValue, privacy: .public)); до цели \(meters(fix.destinationDistance), privacy: .public) м, остаток \(meters(fix.remainingAlong), privacy: .public) м, отклонение \(meters(fix.deviation), privacy: .public) м, \(meters(fix.speedKmh), privacy: .public) км/ч")

        case .passed?:
            Log.route.notice("прибытие: проехали цель — не прибытие; до цели \(meters(fix.destinationDistance), privacy: .public) м, ближе всего было \(meters(self.phaseTracker.closest), privacy: .public) м")
        case .left?:
            arrivalPhase = .approaching
            lastMetersSince = nil
            lastMetersSpoken = false
            Log.route.notice("прибытие: уехали из зоны цели — обычное ведение; до цели \(meters(fix.destinationDistance), privacy: .public) м")
        case .arrived?, nil:
            break
        }
        // «Цель справа» — когда поворотов до цели больше нет: раньше сторона
        // по нынешнему курсу поменялась бы на ближайшем повороте.
        if announce, arrivalPhase == .lastMeters, onlyArrivalLeft, !lastMetersSpoken {
            lastMetersSpoken = true
            onLastMeters?(lastMetersSide, targetDistance)
        }
        return false
    }

    /// Хвост до двери: курс машины, без него — направление конца линии.
    private func arrivalDoorAfter(here: CLLocationCoordinate2D?, course: CLLocationDirection) -> ArrivalDoor? {
        guard let variant = selected, let destination = destinationCoordinate,
              let end = variant.points.last else { return nil }
        let lineEnd = course >= 0 && course.isFinite ? course
            : Self.segmentCourse(variant.points, at: variant.points.count - 2)
        return ArrivalDoor.make(routeEnd: end.coordinate, destination: destination,
                                here: here ?? lastArrivalFix?.coordinate, course: lineEnd)
    }

    /// Одна строка о снятии маршрута: ветка, до цели, остаток, отклонение,
    /// скорость, точность — без координат.
    private func logRouteEnd(_ reason: String, destinationDistance: CLLocationDistance?, removed: Bool = true) {
        func meters(_ value: Double?) -> String {
            guard let value, value.isFinite, value < 1e7 else { return "—" }
            return "\(Int(value.rounded())) м"
        }
        let last = lastArrivalFix
        let distance = destinationDistance ?? last?.fix.destinationDistance
        let speed = last.map { "\(Int($0.fix.speedKmh.rounded())) км/ч" } ?? "—"
        let course = last.map { $0.fix.course >= 0 ? "\(Int($0.fix.course))°" : "нет" } ?? "—"
        Log.route.notice("\(removed ? "маршрут снят" : "маршрут не снят", privacy: .public): \(reason, privacy: .public); до цели \(meters(distance), privacy: .public), остаток \(meters(self.remainingDistance), privacy: .public), отклонение \(meters(last?.fix.deviation), privacy: .public), \(speed, privacy: .public), курс \(course, privacy: .public), точность \(meters(last?.accuracy), privacy: .public)")
    }

    private func resetProgress() {
        progressAlong = 0
        displaySnap = nil
        nextCamera = nil
        nextCameraDistance = 0
        nextStep = nil
        nextStepDistance = 0
        laneNotice = nil
        laneNoticeDistance = 0
        rerouteGate.resetTicks()
        phaseTracker.resetFixes()
        isOffRoute = false
        announcedStage = [:]
        laneAdviceSaid = []
        thenSaid = []
        approachLanesByStep = [:]
        approachMissedAt = [:]
        junctionLevelsByStep = [:]
        junctionLevelsMissedAt = [:]
        forkOtherByStep = [:]
        forkOtherMissedAt = [:]
        segmentHint = 0
        adoptionTracker.reset()
        // Задержка пробками — с варианта (посчитана при построении); дальше
        // её ведёт refreshTrafficDelay по ходу и по новым наборам. Живые и
        // обычные врозь (объезд меряется только живыми); смешанное время
        // варианта разложит ближайший фикс — пересчёт сразу, не через 300 м.
        let initial = Self.initialRemainingDelays(selected?.trafficDelay, source: selected?.trafficSource)
        remainingTrafficDelay = initial.live
        remainingTypicalDelay = initial.typical
        remainingPaceShare = nil
        trafficRevisionSeen = -1
        typicalRevisionSeen = -1
        trafficAlong = 0
        refreshArrival()
    }

    // MARK: - Прогресс: прибытие, следующая камера, манёвры, перестроение

    /// Вызывается на каждой GPS-точке. `announce` — озвучивать ли манёвры (в поездке).
    /// `course` — курс, которому МОЖНО верить (его выдаёт LocationFilter);
    /// `-1` означает «курса нет», и тогда он в выборе положения не участвует.
    /// `speedKmh` — когда назвать ряд (LaneAdvice.adviceDistance);
    /// `cameraHolds` — камера впереди держит голос, ранний ряд ждёт её.
    func updateProgress(coordinate: CLLocationCoordinate2D, cameras: [Camera], announce: Bool,
                        course: CLLocationDirection = -1, speedKmh: Double = 0,
                        cameraHolds: Bool = false, accuracy: CLLocationAccuracy? = nil) {
        // Прибытие — на каждом фиксе, на любом выходе отсюда (и после
        // прибытия: маршрут снят — часов нет).
        defer { refreshArrival() }
        if let door = arrivalDoor, !door.keeps(here: coordinate, speedKmh: speedKmh) { arrivalDoor = nil }
        // Перестроение — не повод замирать: до прихода новой линии ведём по
        // старой (76), без второго перестроения поверх первого.
        guard let variant = selected, !isBuilding,
              let destination = destinationCoordinate else { return }
        let point = MKMapPoint(coordinate)

        // Кумулятив ленится к текущему варианту: одна точка самолечения на все
        // пути смены маршрута (apply, выбор варианта, перестроение).
        if selectedCumulative.count != variant.points.count {
            selectedCumulative = Self.cumulative(of: variant.points)
        }
        // Вне линии полный перебор — каждый третий тик, не каждый.
        let (along, deviation) = Self.project(point, onto: variant.points,
                                              cum: selectedCumulative,
                                              hint: &segmentHint,
                                              allowFullScan: rerouteGate.offRouteTicks % 3 == 0,
                                              course: course)
        progressAlong = along
        // Личный темп (33E): проезд по варианту копится, смена варианта
        // (перестроение) закрывает прежний.
        // Ключ — сама линия варианта: номера вариантов (0, 1, 2) повторяются
        // от построения к построению.
        if let sample = paceTracker.note(.init(id: ObjectIdentifier(variant.polyline).hashValue,
                                               distance: variant.distance,
                                               travelTime: variant.travelTime, trafficDelay: variant.trafficDelay),
                                         along: along, at: Date()) {
            onPaceSample?(sample)
        }
        displaySnap = Self.displaySnap(
            deviation: deviation,
            on: deviation <= AppConfig.routeSnapMeters
                ? Self.pointAndCourse(along: along, pts: variant.points, cum: selectedCumulative) : nil,
            course: course)

        // Прибытие: у самой цели и по линии осталось мало (ArrivalReached);
        // линия кончилась или цель рядом — последние метры (ArrivalPhase).
        let destinationPoint = MKMapPoint(destination)
        let destinationDistance = point.distance(to: destinationPoint)
        var fix = ArrivalReached.Fix(destinationDistance: destinationDistance,
                                     remainingAlong: variant.distance - along, deviation: deviation,
                                     speedKmh: speedKmh, course: course)
        // Направления линии нужны только у самой цели — не на каждом тике трассы.
        if destinationDistance <= AppConfig.arrivalRadiusMeters, deviation <= AppConfig.rerouteDriftMeters {
            fix.lineCourse = Self.segmentCourse(variant.points, at: segmentHint)
            fix.approachCourse = ArrivalReached.approachCourse(variant.points, destination: destinationPoint)
        }
        lastArrivalFix = (fix, accuracy, coordinate)
        onlyArrivalLeft = Self.firstStepAhead(variant.steps, along: along)
            .map { $0 == variant.steps.count - 1 && variant.steps[$0].kind == .arrive } ?? true
        if notePhase(fix, destination: destination, here: coordinate, course: course, announce: announce) {
            return
        }

        // Остановка по пути пройдена — дальше перестроение ведёт прямо к цели.
        if let current = stop,
           point.distance(to: MKMapPoint(current.coordinate)) <= AppConfig.routeStopReachedMeters
            || variant.stopAlong.map({ along > $0 + AppConfig.routeStopPassedMeters }) == true {
            stop = nil
        }

        // Следующая камера впереди по маршруту. Доказанно встречная — не
        // «следующая наша» (27.J).
        if let cam = variant.cameras.first(where: {
            $0.countsAsOurs && $0.distanceAlong > along - AppConfig.routeCameraBehindSlackMeters
        }) {
            nextCamera = cam
            nextCameraDistance = max(0, cam.distanceAlong - along)
        } else {
            nextCamera = nil
        }

        updateManeuvers(variant: variant, along: along,
                        announce: announce && Self.voicesOldLine(rebuilding: isRebuilding, deviation: deviation),
                        speedKmh: speedKmh, cameraHolds: cameraHolds)

        // Отклонение → перестроение (с защитой от шума GPS и кулдауном).
        // Пульт выключил маршруты (OSRM лёг) — не перестраиваем: каждая
        // попытка шла в Apple и OSRM, пока владелец гасил именно это (S24).
        // Подтверждение шумом, кулдаун и бэкофф — RerouteGate. Маршрут без
        // сети приблизителен на длину своих прямых подъездов — и съездом
        // считается только уход дальше их (isOffRoute ниже остаётся по 150 м:
        // остатку до камер дальше линии всё равно не верим).
        // Ход навстречу линии (20.9) — по ветке, которую выбрала проекция
        // (`segmentHint` после project — её сегмент): на обратной ветке
        // маршрута-петли курс попутен, и правило молчит.
        guard !isRebuilding else {
            isOffRoute = deviation > AppConfig.rerouteDeviationMeters || rerouteGate.isWrongWay
            return
        }
        // Последние метры: съезд с линии к самой цели (во двор, к шлагбауму) —
        // не повод перестраивать; проехали цель — перестроение ведёт обратно.
        // Пока впереди есть поворот, свернул не туда — перестраиваем как обычно.
        if arrivalPhase == .lastMeters, onlyArrivalLeft, !phaseTracker.passedNoted {
            isOffRoute = deviation > AppConfig.rerouteDeviationMeters
            return
        }
        // Машина едет другой посчитанной дорогой (вариант этого построения
        // или свой путь из профиля) — тихо переходим на неё, а не
        // перестраиваем (3.6). Дёшево: считается, только пока мы дальше
        // `routeAdoptLeaveMeters` от линии.
        if !variant.isOffline, stop == nil, isRoutingEnabled,
           let adopted = noteAdoption(coordinate: coordinate, course: course, deviation: deviation),
           adopt(adopted, at: coordinate, course: course, cameras: cameras) {
            return
        }
        let now = Date()
        let rerouteLimit = variant.isOffline ? AppConfig.offlineRouteRerouteMeters
                                             : AppConfig.rerouteDeviationMeters
        let driftLimit = variant.isOffline ? nil : RerouteGate.driftLimit(accuracy: accuracy)
        // Критерий Вальда (М6) — только маршрут по сети: у маршрута без сети
        // прямые подъезды через кварталы, и боковое отклонение там не мера.
        let motion = variant.isOffline ? nil : OffRouteSPRT.Motion(
            accuracy: accuracy.map(LocationGates.accuracyOrPoorest), speedKmh: speedKmh,
            courseError: RerouteGate.courseError(course: course,
                                                 routeCourse: Self.segmentCourse(variant.points, at: segmentHint)))
        let confirmed = rerouteGate.observe(
            deviation: deviation, limit: rerouteLimit, drift: driftLimit,
            heading: variant.isOffline ? nil : Self.routeHeading(along: along, segment: segmentHint,
                                                                 pts: variant.points,
                                                                 course: course, speedKmh: speedKmh),
            motion: motion)
        // Ушли с новой линии сразу после перестроения — пауза до следующего
        // растёт (3.8); три минуты на линии — снова обычная.
        rerouteLoop.note(onLine: deviation <= (driftLimit ?? rerouteLimit), confirmedOff: confirmed, now: now)
        // Машина уже у другой посчитанной линии и правило перехода копит
        // фиксы — перестроение ждёт его: съезд на 150 м подтверждается за три
        // фикса, переход — за четыре, и известный вариант перестраивался бы.
        let holding = adoptionTracker.candidateID != nil
        let rebuild = confirmed && !holding && rerouteGate.fire(now: now, pause: rerouteLoop.pause)
        if rebuild { lineRequestAt = now }
        // Едем навстречу линии — остаток «по маршруту» до камер значит не
        // больше, чем после съезда: камеры за спиной заслоняли бы настоящую
        // впереди (S7). Пока перестраиваемся, его и так не берут.
        isOffRoute = deviation > AppConfig.rerouteDeviationMeters || rerouteGate.isWrongWay
        guard rebuild, isRoutingEnabled else { return }

        isRebuilding = true
        isRerouting = true
        RouteLineLog.note("маршрут", "перестроение начато, отклонение \(Int(deviation)) м")
        let name = destinationName
        let gen = generation
        let via = stop   // ещё не заехали — объезд всё равно через остановку
        // Ехали своей дорогой — и перестраиваемся ею (24.4), а признак
        // переживает отказы: сдаёмся после `myRoadRerouteMaxFailures` (3.7).
        let ownPlan = via == nil ? ownReroutePlan(from: coordinate, course: course) : nil
        if via == nil, myRoadSticky, ownPlan == nil { noteOwnRerouteFailure("от линии далеко или точек не осталось") }
        // Возврат на прежнюю линию — соперник нового пути (М6). Со своей дорогой
        // и с остановкой — без него: там линию уже выбрал водитель.
        let rejoin = via == nil && ownPlan == nil
            ? Self.rejoinVia(along: along, pts: variant.points, cum: selectedCumulative) : nil
        Log.route.notice("перестроение: съезд \(Int(deviation), privacy: .public) м, пауза \(Int(self.rerouteLoop.pause), privacy: .public) с, своей дорогой \(ownPlan != nil, privacy: .public)")
        Task {
            defer {
                isRebuilding = false
                isRerouting = false
            }
            // Перестраиваем без альтернатив — быстрее, и в движении выбор не нужен.
            var built: [BuiltVariant]?
            let heading = course >= 0 ? course : nil
            // Возврат строится одновременно с новым путём: перестроение не ждёт лишний круг.
            async let back = returnRoute(via: rejoin, from: coordinate, to: destination, heading: heading)
            let own = await rerouteMyRoad(ownPlan, from: coordinate, to: destination, heading: heading)
            if ownPlan != nil, own == nil { noteOwnRerouteFailure("сервер отказал или вышла петля") }
            var failure: Error?
            if let own {
                built = [own.variant]
            } else {
                do {
                    // Курс — чтобы новый маршрут шёл туда, куда машина едет, а не
                    // начинался с разворота за спиной (см. rerouteBearingRangeDegrees).
                    built = try await calculate(from: coordinate, via: via, to: destination, alternatives: false,
                                                heading: heading)
                } catch {
                    failure = error
                }
            }
            let backRoute = await back
            var returned = false
            if let backRoute, own == nil,
               built?.first.map({ $0.offline || !RerouteGate.switchesLine(newTime: $0.travelTime,
                                                                         backTime: backRoute.travelTime) }) ?? true {
                Log.route.notice("перестроение: возврат на прежнюю линию \(Int(backRoute.travelTime), privacy: .public) с, новый путь \(built?.first.map { "\(Int($0.travelTime)) с" } ?? "не построен", privacy: .public) — остаёмся на старой")
                built = [backRoute]
                returned = true
            }
            guard let built else {
                rerouteGate.noteFailure()
                RouteLineLog.note("маршрут", "перестроение не удалось")
                Log.route.error("перестроение маршрута не удалось (\(self.rerouteGate.failures, privacy: .public)-й раз): \(failure?.localizedDescription ?? "—", privacy: .public) — остаёмся на старой линии")
                return
            }
            guard gen == generation else { return }   // маршрут успели сбросить/заменить
            rerouteGate.noteSuccess()
            let previous: AnyObject? = polyline
            RouteLineLog.note("маршрут", returned ? "возврат на прежнюю линию"
                                                  : own == nil ? "перестроено движком" : "перестроено своей дорогой")
            myRoadInUse = own?.plan
            if own != nil { myRoadSticky = true }
            quietPrevious = previous
            await apply(built, name: name, destination: destination,
                        cameras: cameras, gen: gen, history: nil,
                        myRoad: own.map { (0, $0.plan) })
            guard gen == generation else { return }
            poolIsShown = false
            rerouteLoop.rebuilt(at: Date())
            rebuildAdoptionCandidates()
            onRerouted?()
        }
    }

    /// Первый манёвр впереди `along` (с запасом `maneuverAheadSlackMeters`):
    /// пройденные — никогда не «следующий», и голос до них не доходит.
    nonisolated static func firstStepAhead(_ steps: [RouteStep], along: CLLocationDistance) -> Int? {
        steps.firstIndex { $0.distanceAlong > along + AppConfig.maneuverAheadSlackMeters }
    }

    /// Точка возврата на прежнюю линию (М6): `rerouteRejoinAheadMeters` по ней
    /// впереди проекции, с курсом линии — OSRM подъедет к ней попутно. Остаток
    /// линии за точкой короче того же — nil: у цели сравнивать нечего.
    nonisolated static func rejoinVia(along: CLLocationDistance, pts: [MKMapPoint],
                                      cum: [CLLocationDistance]) -> MyRoad.Via? {
        let ahead = AppConfig.rerouteRejoinAheadMeters
        guard let total = cum.last, along + 2 * ahead <= total,
              let found = pointAndCourse(along: along + ahead, pts: pts, cum: cum) else { return nil }
        let bearing = (Int(found.course.rounded()) % 360 + 360) % 360
        return MyRoad.Via(latitude: found.coordinate.latitude, longitude: found.coordinate.longitude,
                          bearing: bearing, along: along + ahead)
    }

    /// Маршрут «вернуться на прежнюю линию и ехать ею»: через точку `via`
    /// проездом (`waypoints` без неё), тем же своим сервером. nil — точки нет
    /// или сервер отказал (причина — в журнал): тогда новый путь без сравнения.
    private func returnRoute(via: MyRoad.Via?, from source: CLLocationCoordinate2D,
                             to destination: CLLocationCoordinate2D,
                             heading: CLLocationDirection?) async -> BuiltVariant? {
        guard let via, isRoutingEnabled else { return nil }
        do {
            guard let built = try await osrmRoute(from: source, via: nil, to: destination, alternatives: false,
                                                  heading: heading, pass: [via]).first else { return nil }
            let path = built.points.map(\.coordinate)
            if let loop = await offMain({ MyRoad.findLoop(in: path) }) {
                Log.route.notice("возврат на прежнюю линию отброшен: петля \(Int(loop.length), privacy: .public) м")
                return nil
            }
            return built
        } catch {
            Log.route.notice("возврат на прежнюю линию не построен: \(error.localizedDescription, privacy: .public)")
            return nil
        }
    }

    /// Где машина на линии, принятой посреди пути (3.6): полный перебор, а не
    /// окно вокруг старта — вариант построен от старта маршрута, машина может
    /// быть в километрах от него.
    nonisolated static func seat(_ p: MKMapPoint, onto pts: [MKMapPoint], cum: [CLLocationDistance],
                                 course: CLLocationDirection = -1)
        -> (along: CLLocationDistance, deviation: CLLocationDistance, segment: Int) {
        var hint = 0
        let found = project(p, onto: pts, cum: cum, hint: &hint, course: course, forceFullScan: true)
        return (found.along, found.deviation, hint)
    }

    /// Сразу после тихого перехода: прогресс — с места машины, следующий
    /// манёвр — впереди неё (без голоса), остаток и пробки — от неё, а не с
    /// нуля до следующего фикса.
    private func seatProgress(at coordinate: CLLocationCoordinate2D, course: CLLocationDirection) {
        guard let variant = selected else { return }
        if selectedCumulative.count != variant.points.count {
            selectedCumulative = Self.cumulative(of: variant.points)
        }
        let seated = Self.seat(MKMapPoint(coordinate), onto: variant.points, cum: selectedCumulative, course: course)
        segmentHint = seated.segment
        progressAlong = seated.along
        updateManeuvers(variant: variant, along: seated.along, announce: false)
        // Пометка «тот же набор пробок» — пересчёт по пройденному пути.
        refreshTrafficDelay(revision: trafficRevisionSeen)
    }

    private func updateManeuvers(variant: Variant, along: CLLocationDistance, announce: Bool,
                                 speedKmh: Double = 0, cameraHolds: Bool = false) {
        // Первый манёвр впереди (с запасом, чтобы не «перескакивал» на повороте).
        let index = Self.firstStepAhead(variant.steps, along: along)
        updateLaneNotice(variant: variant, along: along,
                         before: index.map { variant.steps[$0].distanceAlong } ?? .infinity)
        // Последние метры: вместо «вы прибыли» у конца линии — сторона цели и
        // метры до самой точки (телефон и CarPlay); голос — onLastMeters.
        if arrivalPhase == .lastMeters, let meters = lastMetersDistance,
           index.map({ $0 == variant.steps.count - 1 && variant.steps[$0].kind == .arrive }) ?? true {
            let step = RouteStep(distanceAlong: variant.distance, text: ArrivalDoor.approachText(lastMetersSide),
                                 icon: "flag.checkered", kind: .arrive,
                                 lastMeters: ArrivalDoor.Approach(side: lastMetersSide))
            if nextStep != step { nextStep = step }
            nextStepDistance = meters
            return
        }
        guard let index else {
            nextStep = nil
            return
        }
        var step = variant.steps[index]
        step.approachLanes = approachLanes(step: index, of: variant)
        if step.junction != nil { step.junction?.multiLevel = junctionLevels(step: index, of: variant) }
        if step.junction?.type == "fork", let other = forkOther(step: index, of: variant) {
            step.forkOther = other
            step.forkCaption = ForkBranch.caption(other, language: streetNameLanguage?() ?? "ru", names: streetNames)
        }
        let distance = step.distanceAlong - along
        // Присваиваем только смену: свойство наблюдаемое, а тик — раз в секунду.
        if nextStep != step { nextStep = step }
        nextStepDistance = distance

        guard announce else { return }
        let stage = announcedStage[index] ?? 3
        let advice = step.laneAdvice
        let calls = LaneAdvice.calls(earlyCall: step.kind?.deservesEarlyCall ?? true,
                                     hasAdvice: advice != nil, speedKmh: speedKmh,
                                     cameraHolds: cameraHolds,
                                     advice: advice,
                                     clearApproachMeters: step.clearApproachMeters)
        guard let next = Self.voiceStage(distance: distance, spoken: stage, calls: calls) else { return }
        announcedStage[index] = next
        // Ряд — один раз на манёвр, в первой фразе, которая его несёт.
        let said = LaneAdvice.attaches(stage: next, calls: calls,
                                       alreadySaid: laneAdviceSaid.contains(index))
            ? advice : nil
        if said != nil { laneAdviceSaid.insert(index) }
        // «Затем …» — один раз на манёвр (ManeuverThen). С хвостом фраза не
        // из записанных отрывков — её говорит синтезатор.
        let then = ManeuverThen.voiced(stage: next, alreadySaid: thenSaid.contains(index), cameraHolds: cameraHolds)
            ? ManeuverThen.following(index, in: variant.steps) : nil
        if then != nil { thenSaid.insert(index) }
        // Улика для разбора поездки: какая ступень, где и с рядом ли (фраза
        // целиком не пишется — в ней улица).
        Log.route.notice("манёвр голосом: ступень \(next, privacy: .public), \(Int(distance), privacy: .public) м, \(Int(speedKmh), privacy: .public) км/ч, ряд \(said?.logName ?? "-", privacy: .public), камера держит \(cameraHolds, privacy: .public)")
        if next == 0 {
            onManeuver?(then.map { ManeuverThen.spoken(step.text, then: $0) } ?? step.text,
                        then == nil ? step.voiceEvent(meters: nil) : nil)
        } else {
            let meters = Self.spokenMeters(distance, far: next == 2)
            let phrase = Self.withAdvice(String(format: String(localized: "Через %lld метров — %@"),
                                                meters, step.text), said)
            onManeuver?(then.map { ManeuverThen.spoken(phrase, then: $0) } ?? phrase,
                        then == nil ? step.voiceEvent(meters: meters, advice: said) : nil)
        }
        // Считаем манёвр один раз — при первом объявлении. Хранимые ступени
        // это 0…2, поэтому «было 3» означает «до сих пор не объявляли».
        if stage == 3 {
            onManeuverSpoken?(step.kind?.rawValue ?? "unknown")
        }
    }

    /// Полос в нашу сторону на подъезде к шагу — по своей сети, один раз на
    /// шаг. Не нашли дороги — спросим снова через laneApproachRetrySeconds:
    /// тайлы окрестности могли ещё ехать. Спрашиваем только шаг, которому
    /// край нужен и у которого нет полос OSRM.
    private func approachLanes(step index: Int, of variant: Variant) -> Int? {
        let step = variant.steps[index]
        guard step.lanes.isEmpty, step.edge != nil, let approachRoads else { return nil }
        if let known = approachLanesByStep[index] { return known }
        if let missed = approachMissedAt[index],
           Date().timeIntervalSince(missed) < AppConfig.laneApproachRetrySeconds { return nil }
        if selectedCumulative.count != variant.points.count {
            selectedCumulative = Self.cumulative(of: variant.points)
        }
        for back in AppConfig.laneApproachProbeMeters {
            guard let probe = Self.pointAndCourse(along: step.distanceAlong - back, pts: variant.points,
                                                  cum: selectedCumulative) else { continue }
            let roads = approachRoads(probe.coordinate, AppConfig.laneApproachMatchMeters)
            if let lanes = LaneAdvice.approachLanes(at: probe.coordinate, course: probe.course,
                                                    roads: roads) {
                approachLanesByStep[index] = lanes
                approachMissedAt[index] = nil
                Log.route.notice("полос на подъезде к манёвру \(index, privacy: .public): \(lanes, privacy: .public)")
                return lanes
            }
        }
        approachMissedAt[index] = Date()
        return nil
    }

    /// Разные ли уровни у дорог узла шага — по своей сети, один раз на шаг.
    /// Только для поворота: проезд прямо под эстакадой врезки не просит.
    private func junctionLevels(step index: Int, of variant: Variant) -> Bool? {
        let step = variant.steps[index]
        guard let kind = step.kind, kind != .straight, kind != .arrive, let approachRoads else { return nil }
        if let known = junctionLevelsByStep[index] { return known }
        if let missed = junctionLevelsMissedAt[index],
           Date().timeIntervalSince(missed) < AppConfig.laneApproachRetrySeconds { return nil }
        if selectedCumulative.count != variant.points.count {
            selectedCumulative = Self.cumulative(of: variant.points)
        }
        guard let node = Self.pointAndCourse(along: step.distanceAlong, pts: variant.points,
                                             cum: selectedCumulative)?.coordinate,
              let levels = JunctionInset.multiLevel(roads: approachRoads(node, AppConfig.junctionInsetLevelRadiusMeters))
        else {
            junctionLevelsMissedAt[index] = Date()
            return nil
        }
        junctionLevelsByStep[index] = levels
        junctionLevelsMissedAt[index] = nil
        return levels
    }

    /// Соседняя ветка развилки по своей сети — один раз на шаг (ForkBranch).
    private func forkOther(step index: Int, of variant: Variant) -> ForkBranch.Other? {
        let step = variant.steps[index]
        guard let node = step.junction?.node, let approach = step.approachStreet, let approachRoads else { return nil }
        if let known = forkOtherByStep[index] { return known }
        if let missed = forkOtherMissedAt[index],
           Date().timeIntervalSince(missed) < AppConfig.laneApproachRetrySeconds { return nil }
        if selectedCumulative.count != variant.points.count {
            selectedCumulative = Self.cumulative(of: variant.points)
        }
        guard let point = Self.pointAndCourse(along: step.distanceAlong, pts: variant.points, cum: selectedCumulative),
              let back = Self.pointAndCourse(along: max(0, step.distanceAlong - AppConfig.junctionInsetCourseProbeMeters),
                                             pts: variant.points, cum: selectedCumulative)
        else { return nil }
        let course = GeoMath.bearing(from: back.coordinate, to: point.coordinate)
        let roads = approachRoads(point.coordinate, AppConfig.forkBranchProbeMaxMeters)
        let other = ForkBranch.other(node: point.coordinate, course: course, deviation: node.deviation,
                                     rivals: node.rivals, approachName: approach, takenName: step.street ?? "",
                                     roads: roads)
        // Сеть ещё не знает улицу подъезда (тайлов нет, только индекс лимитов)
        // — повторим позже; знает, а ветка не доказана — запомнили «нет».
        if other == nil, !roads.contains(where: { Self.sameStreet($0.name, approach) }) {
            forkOtherMissedAt[index] = Date()
            return nil
        }
        forkOtherByStep[index] = .some(other)
        forkOtherMissedAt[index] = nil
        return other
    }

    /// Улица после ближайшего манёвра на языке приложения — тем же именем, что
    /// во фразе манёвра и на карте. Плашке экрана блокировки (ActivityGuidance):
    /// туда уходило сырое имя OSM («Abdulla Qodiriy ko'chasi»). nil — улицы нет.
    func nextStepStreetName() -> String? {
        guard let step = nextStep, let variant = selected else { return nil }
        if selectedCumulative.count != variant.points.count {
            selectedCumulative = Self.cumulative(of: variant.points)
        }
        return Self.streetName(of: step, points: variant.points, cumulative: selectedCumulative,
                               book: streetNames, language: streetNameLanguage?() ?? "ru")
    }

    /// Имя улицы шага через словарь (StreetNameBook) у точки манёвра на линии;
    /// без словаря или записи — транслитерация StreetName, как во фразе.
    nonisolated static func streetName(of step: RouteStep, points: [MKMapPoint], cumulative: [CLLocationDistance],
                                       book: StreetNameBook?, language: String) -> String? {
        guard let street = step.street else { return nil }
        let point = JunctionInset.point(at: step.distanceAlong, points, cumulative)?.coordinate
        return StreetNameBook.display(street, book: book, near: point, language: language)
    }

    /// Линия маршрута у манёвра в `along` — для врезки развязки (JunctionInset).
    /// nil — маршрута нет или узла на линии нет.
    func junctionGeometry(along: CLLocationDistance, reason: JunctionInset.Reason?) -> JunctionInset.Geometry? {
        guard let variant = selected else { return nil }
        if selectedCumulative.count != variant.points.count {
            selectedCumulative = Self.cumulative(of: variant.points)
        }
        // Узкая развилка тянет стрелку дальше — по углу между ветками узла.
        // Ближайший манёвр — с соседней веткой, доказанной сетью (forkOther).
        let step = nextStep.flatMap { abs($0.distanceAlong - along) < 1 ? $0 : nil }
            ?? variant.steps.first { abs($0.distanceAlong - along) < 1 }
        guard var geometry = JunctionInset.geometry(along: along, reason: reason, points: variant.points,
                                                    cumulative: selectedCumulative,
                                                    divergence: JunctionInset.divergence(step?.junction?.node))
        else { return nil }
        if let step {
            geometry.lanes = JunctionInset.insetLanes(step.lanes)
            geometry.kind = step.kind
        }
        if let step, step.isFork {
            let language = streetNameLanguage?() ?? "ru"
            if let street = step.street, let tip = geometry.arrow.last {
                geometry.labels.append(.init(coordinate: tip,
                                             text: StreetNameBook.display(street, book: streetNames, near: tip,
                                                                          language: language),
                                             ours: true))
            }
            if let other = step.forkOther {
                geometry.labels.append(.init(coordinate: other.point,
                                             text: StreetNameBook.display(other.name, book: streetNames,
                                                                          near: other.point, language: language),
                                             ours: false))
            }
        }
        return geometry
    }

    /// Голос манёвров старой линии во время перестроения — только если мы
    /// снова на ней: съехав, водитель ждёт новый маршрут, а не старый поворот.
    nonisolated static func voicesOldLine(rebuilding: Bool, deviation: CLLocationDistance) -> Bool {
        !rebuilding || deviation <= AppConfig.rerouteDeviationMeters
    }

    /// Какую ступень голоса манёвра пора произнести: 2 — далеко («через 800
    /// метров»), 1 — близко, 0 — сама команда; nil — молчать. `spoken` — уже
    /// произнесённая ступень (3 — ещё ни одной). Ступень произносится один
    /// раз и только «вниз»: проскочив дальнюю (въехали в маршрут уже у
    /// поворота), сразу говорим ближнюю, а не догоняем пропущенную.
    nonisolated static func voiceStage(distance: CLLocationDistance, spoken: Int,
                                       earlyCall: Bool) -> Int? {
        voiceStage(distance: distance, spoken: spoken, calls: .standard(earlyCall: earlyCall))
    }

    /// То же со ступенями, которые сдвинул совет о ряде (LaneAdvice.calls).
    nonisolated static func voiceStage(distance: CLLocationDistance, spoken: Int,
                                       calls: LaneAdvice.Calls) -> Int? {
        if distance < AppConfig.maneuverNowCallMeters, spoken > 0 { return 0 }
        if distance < calls.near, spoken > 1 { return 1 }
        if let far = calls.far, distance < far, spoken > 2 { return 2 }
        return nil
    }

    /// Расстояние во фразе: дальняя — до 100 м, ближняя — до 50 м, а от
    /// 400 м (ближняя, сдвинутая к окну ряда) — до 100, как у камер:
    /// «через 450 метров» записи нет, и фраза ушла бы синтезатору.
    nonisolated static func spokenMeters(_ distance: CLLocationDistance, far: Bool) -> Int {
        let step: Double = far || distance >= 400 ? 100 : 50
        return Int((distance / step).rounded() * step)
    }

    /// Ограничение полос впереди: до манёвра (его ряд — в баннере манёвра) и
    /// не дальше laneNoticeMeters. Присваиваем только смену: свойство
    /// наблюдаемое, а тик — раз в секунду.
    private func updateLaneNotice(variant: Variant, along: CLLocationDistance,
                                  before maneuver: CLLocationDistance) {
        let notice = variant.laneNotices.first { notice in
            notice.distanceAlong > along + 15
                && notice.distanceAlong < maneuver - AppConfig.laneNoticeBeforeManeuverMeters
                && notice.distanceAlong - along <= AppConfig.laneNoticeMeters
        }
        if notice != laneNotice { laneNotice = notice }
        laneNoticeDistance = notice.map { $0.distanceAlong - along } ?? 0
    }

    /// Заблаговременная фраза манёвра + в какой ряд встать («…на Беруни.
    /// Из двух левых рядов.», «…налево. Перестройтесь в левый ряд»). Только
    /// для ранних объявлений: на «сейчас» перестраиваться уже поздно, и
    /// лишние слова там мешают.
    nonisolated static func withAdvice(_ phrase: String, _ advice: LaneAdvice.Advice?) -> String {
        guard let advice else { return phrase }
        return phrase + ". " + LaneAdvice.spoken(advice)
    }

    // MARK: - Движки

    struct BuiltVariant {
        let points: [MKMapPoint]
        let distance: CLLocationDistance
        let travelTime: TimeInterval
        let steps: [RouteStep]
        var laneNotices: [LaneNotice] = []
        var laneProbes: [LaneProbe] = []
        var stopAlong: CLLocationDistance?
        var offline = false
        var timeline: RouteTimeline?
        var edges: EdgeSpeedModel.Route?
        var snappedWaypoints: [MyRoad.SnappedWaypoint] = []
    }

    /// Маршрут без сети по своему графу трасс (OfflineRouteService, 12б.10).
    /// nil — графа нет (не скачан, не проверен) или точки далеко от трасс.
    @ObservationIgnored var offlinePath: ((CLLocationCoordinate2D, CLLocationCoordinate2D) async
                                          -> OfflineRouteGraph.Path?)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: offlinePath,
                                               "RouteService.offlinePath") }
    }

    /// Выбранный маршрут построен без сети — сеть вернулась, пора заменить.
    var isOfflineRoute: Bool { selected?.isOffline ?? false }

    /// `heading` — курс машины на ходу (перестроение, с 20.9 и первый
    /// маршрут на ходу): OSRM начнёт маршрут в эту сторону. Попутной дороги
    /// рядом нет (NoSegment) или сервер отказал — повтор без курса: маршрут с
    /// разворотом лучше, чем никакого. Запрос не дошёл вовсе — без повтора:
    /// он ждал бы второй таймаут, и «Нет связи» приходило бы через 24 с.
    ///
    /// MKDirections курса не принимает: у `MKDirections.Request` есть только
    /// точки, вид транспорта, время и альтернативы. Внутри Узбекистана он не
    /// строит вовсе, и маршрут с курсом идёт через OSRM; там, где Apple
    /// строит (за границей), курс не учитывается.
    private func calculate(from source: CLLocationCoordinate2D,
                           via stop: Stop?,
                           to destination: CLLocationCoordinate2D,
                           alternatives: Bool,
                           heading: CLLocationDirection? = nil) async throws -> [BuiltVariant] {
        // С остановкой — сразу OSRM: промежуточных точек MKDirections не знает.
        guard stop == nil else {
            return try await ownRoute(from: source, via: stop, to: destination, alternatives: alternatives,
                                      heading: heading)
        }
        // Apple и свой сервер — одновременно: внутри Узбекистана Apple не
        // строит, и ждать его отказа перед запросом OSRM значило прибавлять
        // круг по сети к каждому построению. Apple главнее, но готовый свой
        // ответ ждёт его не дольше `appleRouteWaitSeconds` (RouteRace).
        // Задачи неструктурные: решив, не ждём проигравшего — MKDirections
        // отмену задачи не слышит.
        let (events, sink) = AsyncStream.makeStream(of: RouteRace<[BuiltVariant]>.Event.self)
        let apple = Task {
            let routes = try? await appleRoute(from: source, to: destination, alternatives: alternatives)
            sink.yield(.apple(routes?.isEmpty == false ? routes : nil))
        }
        let own = Task {
            let result = await ownRouteResult(from: source, to: destination, alternatives: alternatives,
                                              heading: heading)
            let weak = (try? result.get())?.contains(where: \.offline) ?? false
            sink.yield(.own(result, weak: weak))
        }
        let wait = AppConfig.appleRouteWaitSeconds
        let deadline = Task {
            try? await Task.sleep(for: .seconds(wait))
            sink.yield(.deadline)
        }
        defer {
            apple.cancel()
            own.cancel()
            deadline.cancel()
            sink.finish()
        }
        return try await withTaskCancellationHandler {
            var race = RouteRace<[BuiltVariant]>()
            var seen = 0
            listening: for await event in events {
                try Task.checkCancellation()
                seen += 1
                switch race.note(event) {
                case .wait:               if seen >= 3 { break listening }
                case .take(let routes):   return routes
                case .fail(let error):    throw error
                }
            }
            try Task.checkCancellation()
            switch race.fallback() {
            case .take(let routes):   return routes
            case .fail(let error):    throw error
            case .wait:               throw RouteError.noRoute
            }
        } onCancel: {
            own.cancel()
            apple.cancel()
            sink.finish()
        }
    }

    private func ownRouteResult(from source: CLLocationCoordinate2D, to destination: CLLocationCoordinate2D,
                                alternatives: Bool,
                                heading: CLLocationDirection?) async -> Result<[BuiltVariant], Error> {
        do {
            return .success(try await ownRoute(from: source, via: nil, to: destination,
                                               alternatives: alternatives, heading: heading))
        } catch {
            return .failure(error)
        }
    }

    private func ownRoute(from source: CLLocationCoordinate2D, via stop: Stop?,
                          to destination: CLLocationCoordinate2D, alternatives: Bool,
                          heading: CLLocationDirection?) async throws -> [BuiltVariant] {
        do {
            if let heading {
                do {
                    return try await osrmRoute(from: source, via: stop, to: destination,
                                               alternatives: alternatives, heading: heading)
                } catch let error where Self.retriesWithoutHeading(after: error) {
                    Log.route.notice("маршрут по курсу не построен — повтор без курса: \(error.localizedDescription, privacy: .public)")
                }
            }
            return try await osrmRoute(from: source, via: stop, to: destination, alternatives: alternatives)
        } catch {
            // Отменили или ответ больше не нужен — свой граф трасс ни к чему.
            guard Self.fallsBackOffline(after: error, taskCancelled: Task.isCancelled) else { throw error }
            // Ни Apple, ни свой сервер — на трассе без связи. Последнее средство —
            // свой граф трасс: приблизительный маршрут лучше, чем никакого
            // (12б.10). С остановкой — нет: заезд по пути без сети не считаем.
            guard stop == nil, let path = await offlinePath?(source, destination), path.points.count >= 2 else {
                if error as? RouteError == .noConnection { throw RouteError.serverUnreachable }
                throw error
            }
            // Сервер только что не ответил — повтор замены не раньше своего срока.
            offlineReplaceAttemptAt = Date()
            Log.route.notice("маршрут без сети: свой граф трасс, \(Int(path.distance / 1000), privacy: .public) км")
            let steps = Self.offlineSteps(path, language: streetNameLanguage?() ?? "ru")
            return [BuiltVariant(points: path.points.map(MKMapPoint.init), distance: path.distance,
                                 travelTime: path.travelTime, steps: steps, offline: true)]
        }
    }

    /// Шаги офлайн-маршрута: развилки графа идут через то же правило, что и
    /// шаги OSRM (ManeuverRule, М2) — «прямо» с геометрией узла; разворот — словом.
    nonisolated static func offlineSteps(_ path: OfflineRouteGraph.Path, language: String) -> [RouteStep] {
        var steps: [RouteStep] = []
        for turn in path.turns {
            let uturn = abs(ManeuverRule.signed(turn.bearingAfter - turn.bearingBefore)) >= AppConfig.offlineUturnDegrees
            let maneuver = OSRMResponse.Maneuver(type: uturn ? "continue" : "turn", modifier: uturn ? "uturn" : "straight",
                                                 exit: nil, bearingBefore: turn.bearingBefore,
                                                 bearingAfter: turn.bearingAfter)
            let node = OSRMResponse.Intersection(lanes: nil, bearings: turn.bearings, entry: turn.entry,
                                                 inIndex: turn.inIndex, outIndex: turn.outIndex)
            let step = OSRMResponse.Step(distance: 0, name: "", maneuver: maneuver, intersections: [node])
            if let built = maneuverStep(step, at: turn.along, language: language) { steps.append(built) }
        }
        steps.append(RouteStep(distanceAlong: path.distance, text: String(localized: "Вы на месте"),
                               icon: "flag.checkered", kind: .arrive))
        return steps
    }

    /// Сеть вернулась, а маршрут построен без неё — молча заменить серверным
    /// той же цели (без альтернатив: человек уже едет). Не вышло — остаётся
    /// приблизительный.
    func replaceOfflineRoute(from coordinate: CLLocationCoordinate2D?, heading: CLLocationDirection?,
                             cameras: [Camera]) {
        guard isOfflineRoute, !isRebuilding, let coordinate, let destination = destinationCoordinate else { return }
        offlineReplaceAttemptAt = Date()
        isRebuilding = true
        let name = destinationName
        let gen = generation
        Task {
            defer { isRebuilding = false }
            let built: [BuiltVariant]
            do {
                built = try await calculate(from: coordinate, via: nil, to: destination, alternatives: false,
                                            heading: heading)
            } catch {
                Log.route.notice("серверный маршрут вместо офлайнового не построен: \(error.localizedDescription, privacy: .public)")
                return
            }
            guard built.contains(where: { !$0.offline }), gen == generation else { return }
            Log.route.notice("маршрут без сети заменён серверным")
            await apply(built, name: name, destination: destination, cameras: cameras, gen: gen, history: nil)
        }
    }

    /// Последняя попытка до сервера для маршрута без сети: его построение
    /// (сервер не ответил) или замена.
    @ObservationIgnored private var offlineReplaceAttemptAt = Date.distantPast

    /// Повтор замены без перехода «нет связи → есть»: для системы связь могла
    /// и не пропадать (слабый сигнал на трассе, лёг сервер маршрутов), и
    /// NetworkMonitor.onOnline тогда не придёт никогда — приблизительный
    /// маршрут без манёвров оставался до конца поездки (ревью 14.2). Зовётся
    /// на уже проснувшемся радио, не чаще `offlineRouteRetrySeconds`.
    /// Маршрут без сети и срок новой попытки серверного подошёл (без сети) —
    /// для планировщика сети (NetScheduler, 36B).
    func isOfflineRetryDue(now: Date = Date()) -> Bool {
        isOfflineRoute && now.timeIntervalSince(offlineReplaceAttemptAt) >= AppConfig.offlineRouteRetrySeconds
    }

    func retryOfflineRouteIfDue(from coordinate: CLLocationCoordinate2D?, heading: CLLocationDirection?,
                                cameras: [Camera], now: Date = Date()) {
        guard isOfflineRetryDue(now: now) else { return }
        replaceOfflineRoute(from: coordinate, heading: heading, cameras: cameras)
    }

    private func appleRoute(from source: CLLocationCoordinate2D,
                            to destination: CLLocationCoordinate2D,
                            alternatives: Bool) async throws -> [BuiltVariant] {
        let request = MKDirections.Request()
        request.source = MKMapItem(placemark: MKPlacemark(coordinate: source))
        request.destination = MKMapItem(placemark: MKPlacemark(coordinate: destination))
        request.transportType = .automobile
        request.requestsAlternateRoutes = alternatives

        let response = try await MKDirections(request: request).calculate()
        guard !response.routes.isEmpty else { throw RouteError.noRoute }
        return response.routes.prefix(3).map { route in
            let points = Array(UnsafeBufferPointer(start: route.polyline.points(),
                                                   count: route.polyline.pointCount))
            // Инструкции Apple уже локализованы системой; позиция шага — накопленная длина.
            var along: CLLocationDistance = 0
            var steps: [RouteStep] = []
            // Линия, пройденная до шага, — для угла поворота (AppleTurn).
            var walked: [CLLocationCoordinate2D] = []
            let last = route.steps.count - 1
            // Шаг без текста тоже занимает дорогу: пропуская его, не прибавляли
            // и его длину — следующие манёвры съезжали назад по маршруту.
            for (index, step) in route.steps.enumerated() {
                let line = Self.coordinates(of: step.polyline)
                if !step.instructions.isEmpty {
                    if index == last, index > 0 {
                        steps.append(RouteStep(distanceAlong: along, text: step.instructions,
                                               icon: "flag.checkered", kind: .arrive))
                    } else {
                        // Тип — из угла между линиями; Apple его не отдаёт.
                        let modifier = index == 0 ? nil : AppleTurn.modifier(incoming: walked, outgoing: line)
                        steps.append(RouteStep(distanceAlong: along, text: step.instructions,
                                               icon: AppleTurn.icon(modifier: modifier),
                                               kind: modifier.map { ManeuverKind.fromOSRM(modifier: $0) }))
                    }
                }
                walked += line
                along += step.distance
            }
            return BuiltVariant(points: points, distance: route.distance,
                                travelTime: route.expectedTravelTime, steps: steps)
        }
    }

    /// Точки линии MKPolyline как координаты.
    private static func coordinates(of polyline: MKPolyline) -> [CLLocationCoordinate2D] {
        var out = [CLLocationCoordinate2D](repeating: kCLLocationCoordinate2DInvalid, count: polyline.pointCount)
        polyline.getCoordinates(&out, range: NSRange(location: 0, length: polyline.pointCount))
        return out
    }

    // MARK: - Своя дорога (24.4)

    /// Своя дорога через опорные точки линии (MyRoad). Тот же свой сервер
    /// маршрутов, что и всегда, без альтернатив. Если OSRM выдал петлю или
    /// съезд с линии (например, опорная точка попала в переулок или спорит с
    /// разворотом у финиша), убираем проблемную точку и делаем ровно одну
    /// повторную попытку. Не вышло — nil: варианты движка остаются чистыми.
    private func myRoadRoute(_ plan: MyRoad.Plan?, from source: CLLocationCoordinate2D,
                             to destination: CLLocationCoordinate2D,
                             heading: CLLocationDirection?) async -> (variant: BuiltVariant, plan: MyRoad.Plan)? {
        guard let plan, !plan.via.isEmpty, isRoutingEnabled else { return nil }
        do {
            guard let first = try await osrmRoute(from: source, via: nil, to: destination, alternatives: false,
                                                  heading: heading, pass: plan.via).first else { return nil }
            let path = first.points.map(\.coordinate)
            let dist = first.distance
            guard let refusal = await offMain({ MyRoad.acceptance(distance: dist, path: path, plan: plan) }) else {
                return (first, plan)
            }
            // Одно хирургическое лечение: снимаем виновную опорную точку и повторяем.
            guard let healed = MyRoad.planWithoutCulprit(plan, refusal: refusal,
                                                         waypoints: first.snappedWaypoints) else {
                Log.route.notice("своя дорога отброшена: \(refusal.logText, privacy: .public)")
                return nil
            }
            Log.route.notice("своя дорога: \(refusal.logText, privacy: .public) — снимаем проблемную точку (\(healed.via.count, privacy: .public) ост.) и повторяем")
            guard let retry = try await osrmRoute(from: source, via: nil, to: destination, alternatives: false,
                                                  heading: heading, pass: healed.via).first else { return nil }
            let retryPath = retry.points.map(\.coordinate)
            let retryDist = retry.distance
            if let retryRefusal = await offMain({ MyRoad.acceptance(distance: retryDist, path: retryPath, plan: healed) }) {
                Log.route.notice("своя дорога после снятия точки тоже отброшена: \(retryRefusal.logText, privacy: .public)")
                return nil
            }
            return (retry, healed)
        } catch {
            Log.route.notice("своя дорога не построена (\(plan.via.count, privacy: .public) точек): \(error.localizedDescription, privacy: .public)")
            return nil
        }
    }

    /// Перестроение своей дорогой: маршрут через оставшиеся опорные точки с
    /// той же защитой от петель и лечением опорных точек, что при построении.
    private func rerouteMyRoad(_ plan: MyRoad.Plan?, from source: CLLocationCoordinate2D,
                               to destination: CLLocationCoordinate2D,
                               heading: CLLocationDirection?) async -> (variant: BuiltVariant, plan: MyRoad.Plan)? {
        guard let plan, let mine = await myRoadRoute(plan, from: source, to: destination, heading: heading)
        else { return nil }
        Log.route.notice("перестроение своей дорогой: точек \(mine.plan.via.count, privacy: .public)")
        return mine
    }

    // MARK: - Дорога водителя (3.6–3.8)

    /// Новый маршрут: пул вариантов построения, путь своей дороги и счёт
    /// отказов — с нуля. Вызывается после `apply` построения.
    private func resetAdoption(pool built: [BuiltVariant], mine: Int?, plan: MyRoad.Plan?) {
        adoptionPool = built.enumerated().filter { $0.element.points.count >= 2 && !$0.element.offline }
            .map { PoolEntry(built: $0.element, mine: $0.offset == mine) }
        // Пул — ровно то, что показали: иначе id варианта ≠ индекс пула
        // (фильтр альтернатив мог выбросить вариант и перенумеровать остальные).
        poolIsShown = adoptionPool.count == built.count && variants.count == built.count
        myRoadIntent = plan
        myRoadSticky = selected?.assessment.myRoad != nil
        myRoadRerouteFailures = 0
        rerouteLoop.reset()
        adoptionFrame = (selected?.points.first?.coordinate).map { CommuteProfile.Frame(latitude: $0.latitude) }
        rebuildAdoptionCandidates()
    }

    /// Кандидаты перехода: варианты пула (кроме показанного, если он из пула)
    /// и пути своей дороги направления. Id ≥ 0 — индекс пула, < 0 — путь
    /// профиля номер −id − 1.
    private func rebuildAdoptionCandidates() {
        adoptionTracker.reset()
        guard let frame = adoptionFrame else {
            adoptionCandidates = []
            return
        }
        var candidates: [RouteAdoption.Candidate] = []
        for (index, entry) in adoptionPool.enumerated() where !(poolIsShown && index == selectedID) {
            candidates.append(RouteAdoption.Candidate(id: index, coordinates: entry.built.points.map(\.coordinate),
                                                      frame: frame))
        }
        for (index, line) in (myRoadIntent?.lines ?? []).enumerated() {
            candidates.append(RouteAdoption.Candidate(id: -index - 1, coordinates: line.coordinates, frame: frame))
        }
        adoptionCandidates = candidates
    }

    /// Фикс для правила перехода; id — машина доказанно на этой линии.
    private func noteAdoption(coordinate: CLLocationCoordinate2D, course: CLLocationDirection,
                              deviation: CLLocationDistance) -> Int? {
        guard let frame = adoptionFrame, !adoptionCandidates.isEmpty else { return nil }
        let fix = RouteAdoption.Fix(point: frame.xy(coordinate.latitude, coordinate.longitude),
                                    course: course, deviation: deviation)
        return adoptionTracker.note(fix, candidates: adoptionCandidates)
    }

    /// Тихий переход на дорогу водителя: посчитанный вариант — выбрать (или
    /// положить заново, если набор уже сменило перестроение), путь профиля —
    /// маршрут через его оставшиеся опорные точки от машины. Без голоса
    /// «маршрут перестроен» — одна спокойная строка.
    /// false — перейти нельзя (путь отсюда не строится, пауза): решает
    /// обычное перестроение.
    private func adopt(_ id: Int, at coordinate: CLLocationCoordinate2D, course: CLLocationDirection,
                       cameras: [Camera]) -> Bool {
        guard let destination = destinationCoordinate else { return false }
        let gen = generation
        let name = destinationName
        let previous: AnyObject? = polyline
        if id >= 0, adoptionPool.indices.contains(id) {
            let entry = adoptionPool[id]
            if poolIsShown, variants.contains(where: { $0.id == id }) {
                myRoadSticky = entry.mine
                myRoadInUse = entry.mine ? myRoadIntent : nil
                Log.route.notice("дорога водителя: перехожу на вариант \(id, privacy: .public) без перестроения")
                selectedID = id
                resetProgress()
                seatProgress(at: coordinate, course: course)
                rebuildAdoptionCandidates()
                noteCalm(replacing: previous)
                return true
            }
            // Время своей дороги — от машины. План от старта построения дал бы
            // время всего пути: отсюда его нет — не переходим, решает
            // обычное перестроение.
            var plan: MyRoad.Plan?
            if entry.mine {
                guard let fresh = myRoadIntent.flatMap({ MyRoad.replan($0, from: coordinate) }) else {
                    Log.route.notice("дорога водителя: вариант \(id, privacy: .public) — своя дорога отсюда не считается, жду перестроения")
                    return false
                }
                plan = fresh
            }
            myRoadSticky = entry.mine
            myRoadInUse = plan
            Log.route.notice("дорога водителя: возвращаю вариант \(id, privacy: .public) построения без запроса")
            isRebuilding = true
            Task {
                defer { isRebuilding = false }
                quietPrevious = previous
                await apply([entry.built], name: name, destination: destination, cameras: cameras, gen: gen,
                            history: nil, myRoad: plan.map { (0, $0) })
                guard gen == generation else { return }
                poolIsShown = false
                seatProgress(at: coordinate, course: course)
                rebuildAdoptionCandidates()
                noteCalm(replacing: nil)
            }
            return true
        }
        let index = -id - 1
        // Путь профиля — это запрос и новая линия: не чаще паузы перестроений,
        // иначе своя дорога через опорные точки, легшая чуть в стороне от
        // того, чем едет водитель, перезапрашивалась бы по кругу (3.8).
        let now = Date()
        guard now.timeIntervalSince(lineRequestAt) > rerouteLoop.pause else {
            Log.route.notice("дорога водителя: свой путь \(index, privacy: .public) — пауза после прошлого запроса")
            return false
        }
        guard let intent = myRoadIntent, intent.lines.indices.contains(index),
              let plan = MyRoad.replan(intent, along: intent.lines[index].id, from: coordinate) else {
            Log.route.notice("дорога водителя: свой путь \(index, privacy: .public) отсюда не построить — ждём обычного перестроения")
            return false
        }
        Log.route.notice("дорога водителя: еду своим путём \(index, privacy: .public), точек \(plan.via.count, privacy: .public)")
        lineRequestAt = now
        isRebuilding = true
        Task {
            defer { isRebuilding = false }
            let heading = course >= 0 ? course : nil
            guard let own = await rerouteMyRoad(plan, from: coordinate, to: destination, heading: heading),
                  gen == generation else { return }
            myRoadInUse = own.plan
            myRoadSticky = true
            quietPrevious = previous
            await apply([own.variant], name: name, destination: destination, cameras: cameras, gen: gen,
                        history: nil, myRoad: (0, own.plan))
            guard gen == generation else { return }
            poolIsShown = false
            rerouteLoop.rebuilt(at: Date())
            rebuildAdoptionCandidates()
            noteCalm(replacing: nil)
        }
        return true
    }

    /// План перестроения своей дорогой (3.7): ведём ею и не сдались — через
    /// оставшиеся впереди опорные точки, иначе план заново от машины по
    /// любому пути направления (до `myRoadStartMeters` от линии). nil — движок.
    private func ownReroutePlan(from coordinate: CLLocationCoordinate2D, course: CLLocationDirection) -> MyRoad.Plan? {
        guard myRoadSticky, myRoadRerouteFailures < AppConfig.myRoadRerouteMaxFailures else { return nil }
        if let inUse = myRoadInUse, let rest = MyRoad.remaining(inUse, from: coordinate, course: course) {
            return rest
        }
        return myRoadIntent.flatMap { MyRoad.replan($0, preferring: myRoadInUse?.variant.id, from: coordinate) }
    }

    private func noteOwnRerouteFailure(_ reason: String) {
        myRoadRerouteFailures += 1
        let left = AppConfig.myRoadRerouteMaxFailures - myRoadRerouteFailures
        Log.route.notice("перестроение своей дорогой не вышло (\(reason, privacy: .public)), попыток осталось \(max(0, left), privacy: .public)")
        if left <= 0 { myRoadSticky = false }
    }

    private func noteCalm(replacing previous: AnyObject?) {
        if let previous { onQuietReplace?(previous) }
        calmCounter += 1
        calmNote = CalmNote(id: calmCounter, text: String(localized: "Едем вашей дорогой"),
                            until: Date().addingTimeInterval(AppConfig.routeCalmNoteSeconds))
    }

    /// Строка, пока она не устарела (`now` — параметром для вью).
    func calmText(now: Date) -> String? {
        guard let calmNote, calmNote.until > now else { return nil }
        return calmNote.text
    }

    /// Варианты движка вместе со своей дорогой: вариант движка, который и
    /// так идёт своим путём, помечается сам; иначе маршрут через опорные
    /// точки — если он та же дорога, а не петля, — встаёт на место самого
    /// долгого. Без сети (свой граф трасс) — без своей дороги: там нет и
    /// выбора вариантов.
    nonisolated static func merge(_ built: [BuiltVariant], mine: BuiltVariant?,
                                  plan: MyRoad.Plan?) -> (variants: [BuiltVariant], index: Int?) {
        guard let plan, !built.contains(where: \.offline) else { return (built, nil) }
        if let match = MyRoad.matching(built.map { $0.points.map(\.coordinate) }, plan: plan) {
            Log.route.notice("своя дорога: вариант движка \(match, privacy: .public) уже по ней")
            return (built, match)
        }
        guard let mine else {
            Log.route.notice("своя дорога: маршрут через опорные точки не пришёл — «Быстрый» без неё")
            return (built, nil)
        }
        if let refusal = MyRoad.acceptance(distance: mine.distance, path: mine.points.map(\.coordinate), plan: plan) {
            Log.route.notice("своя дорога отброшена: \(refusal.logText, privacy: .public) (\(Int(mine.distance), privacy: .public) м против линии \(Int(plan.lineLength + plan.startOffset), privacy: .public) м) — «Быстрый» без неё")
            return (built, nil)
        }
        var variants = built
        if let drop = MyRoad.slotToFree(times: variants.map(\.travelTime)) { variants.remove(at: drop) }
        variants.append(mine)
        return (variants, variants.count - 1)
    }

    private func osrmRoute(from source: CLLocationCoordinate2D,
                           via stop: Stop?,
                           to destination: CLLocationCoordinate2D,
                           alternatives: Bool,
                           heading: CLLocationDirection? = nil,
                           pass: [MyRoad.Via] = []) async throws -> [BuiltVariant] {
        let waypoints = [source] + (stop.map { [$0.coordinate] } ?? []) + pass.map(\.coordinate) + [destination]
        let path = waypoints
            .map { String(format: "%.6f,%.6f", $0.longitude, $0.latitude) }
            .joined(separator: ";")
        // Словарь имён читается с диска, пока сервер считает маршрут.
        let namesTask = streetNameBook.map { lookup in Task { await lookup([source, destination]) } }

        // Отказ сервера на новые параметры (29.E) — один повтор прежним
        // запросом (OSRMQuery.send): маршрут обязан построиться.
        let answer = try await OSRMQuery.send { legacy in
            let query = pass.isEmpty
                ? Self.osrmQueryItems(alternatives: alternatives, heading: heading, waypoints: waypoints.count,
                                      legacy: legacy)
                : Self.osrmQueryItems(heading: heading, via: pass, legacy: legacy)
            do {
                let raw = try await osrm.getRaw("route/v1/driving/" + path, query: query, label: "osrm route",
                                                cachePolicy: .reloadIgnoringLocalCacheData)
                return OSRMQuery.Answer(status: raw.status, data: raw.data)
            } catch {
                Self.noteTransportFailure(error)
                throw Self.transportFailure(error)
            }
        }
        if answer.legacy {
            Log.route.notice("OSRM отверг новые параметры — маршрут прежним запросом")
        }
        // «Пути нет» (NoRoute/NoSegment) — «маршрут не найден»; прочий отказ —
        // сбой сервера, а не «дороги не существует».
        if let refusal = OSRMQuery.refusal(status: answer.status, data: answer.data) {
            Log.route.error("OSRM HTTP \(answer.status, privacy: .public): \(refusal == .noRoute ? "пути нет" : "сбой сервера", privacy: .public)")
            if refusal != .noRoute { FailureTally.shared.note(.routeError) }
            throw refusal == .noRoute ? RouteError.noRoute : RouteError.serverFailed
        }
        let data = answer.data

        // Один язык на весь ответ: фраза баннера и голос получают одно имя.
        let language = streetNameLanguage?() ?? "ru"
        // Готовый словарь (кэш RoadNetworkService) приходит сразу; сборку
        // заново маршрут ждёт не дольше предела — она доедет в кэш сама.
        var names: StreetNameBook?
        if let namesTask {
            names = await valueWithin(AppConfig.routeStreetNamesWaitSeconds, of: namesTask)
        }
        if let names { streetNames = names }
        guard let parsed = await Self.parseOSRM(data, language: language, stopName: stop?.name,
                                                names: names) else {
            throw RouteError.noRoute
        }
        return parsed
    }

    /// Разбор ответа OSRM — ВНЕ главного потока. Междугородний ответ — это
    /// мегабайты GeoJSON (десятки тысяч точек на каждый из трёх вариантов), и
    /// разбор на главном шёл ровно в момент перестроения на ходу: съехал с
    /// маршрута — и карта с голосом замирали на разборе. nil — ответ пуст или
    /// не читается (причина — в журнале).
    ///
    /// Плечи (`legs`) идут подряд: с остановкой по пути их два, и манёвры
    /// второго считаются от начала маршрута, а прибытие первого — это заезд.
    @concurrent
    nonisolated static func parseOSRM(_ data: Data, language: String,
                                              stopName: String?,
                                              names: StreetNameBook? = nil) async -> [BuiltVariant]? {
        let response: OSRMResponse
        do {
            response = try JSONDecoder().decode(OSRMResponse.self, from: data)
        } catch {
            Log.route.error("OSRM: ответ не разобран — \(error.localizedDescription, privacy: .public)")
            return nil
        }
        guard response.code == "Ok", let routes = response.routes, !routes.isEmpty else {
            Log.route.error("OSRM: код \(response.code, privacy: .public), маршрутов нет")
            return nil
        }
        let variants = routes.prefix(3).enumerated().compactMap { variantIndex, route -> BuiltVariant? in
            guard route.geometry.coordinates.count >= 2 else { return nil }
            let path = route.geometry.coordinates.map {
                CLLocationCoordinate2D(latitude: $0[1], longitude: $0[0])
            }
            let points = path.map(MKMapPoint.init)
            // Точка манёвра — вершина линии (location шага), а не сумма длин
            // шагов: та расходится с линией на сотни метров (ManeuverAnchor).
            let cumulative = TurnBend.cumulative(path)
            let flat = route.legs.flatMap(\.steps)
            let lineCumulative = Self.cumulative(of: points)
            let anchors = ManeuverAnchor.positions(locations: flat.map(\.maneuver.location),
                                                   distances: flat.map(\.distance),
                                                   path: path, cumulative: lineCumulative)
            var steps: [RouteStep] = []
            var notices: [LaneNotice] = []
            var probes = LaneProbeCollector(path: path)
            var stopAlong: CLLocationDistance?
            var position = 0
            var journal: [String] = []
            for (legIndex, leg) in route.legs.enumerated() {
                let isLast = legIndex == route.legs.count - 1
                var currentName: String?
                var leftJunctionAlongs: [CLLocationDistance] = []
                // Начало плеча после первого — заезд.
                if legIndex == 1, anchors.indices.contains(position) { stopAlong = anchors[position].along }
                for step in leg.steps {
                    let anchor = anchors[position]
                    position += 1
                    let along = anchor.along
                    var bend: TurnBend.Measure?
                    if step.maneuver.type == "continue" || step.maneuver.type == "new name",
                       let index = anchor.vertex {
                        bend = TurnBend.measure(path: path, cumulative: cumulative, at: cumulative[index])
                    }
                    var built = maneuverStep(step, at: along, language: language,
                                             stopName: isLast ? nil : stopName,
                                             currentName: currentName, bend: bend, names: names)
                    if built != nil,
                       let lastBlocking = leftJunctionAlongs.last(where: {
                           along - $0 > AppConfig.laneAdviceSameJunctionMeters
                       }) {
                        built?.clearApproachMeters = along - lastBlocking
                    }
                    currentName = step.name
                    journal.append(stepLogLine(position, step, built: built))
                    probes.add(step, at: along, built: built, index: steps.count)
                    if let built { steps.append(built) }
                    notices += laneNotices(step, at: along, isManeuver: built != nil)
                    leftJunctionAlongs += leftBlockingJunctions(
                        step, at: along, skipFirst: built != nil || step.maneuver.type == "depart"
                    )
                }
            }
            Log.route.notice("шаги OSRM, вариант \(variantIndex, privacy: .public): \(journal.count, privacy: .public), \(Int(route.distance), privacy: .public) м")
            for line in journal { Log.route.notice("\(line, privacy: .public)") }
            let snapped = (response.waypoints ?? []).map {
                MyRoad.SnappedWaypoint(name: $0.name ?? "", distance: $0.distance ?? 0)
            }
            return BuiltVariant(points: points, distance: route.distance,
                                travelTime: route.duration, steps: steps, laneNotices: notices,
                                laneProbes: probes.probes, stopAlong: stopAlong,
                                timeline: RouteTimeline(starts: anchors.map(\.along),
                                                        durations: flat.map(\.duration),
                                                        length: lineCumulative.last ?? 0),
                                edges: edgeRoute(route, path: path),
                                snappedWaypoints: snapped)
        }
        return variants.isEmpty ? nil : variants
    }

    /// Рёбра маршрута из аннотаций плеч (их подряд столько же, сколько
    /// отрезков геометрии); нет или не сходится — nil, время графовое.
    nonisolated static func edgeRoute(_ route: OSRMResponse.Route, path: [CLLocationCoordinate2D]) -> EdgeSpeedModel.Route? {
        var distances: [Double] = [], durations: [Double] = []
        for leg in route.legs {
            guard let distance = leg.annotation?.distance, let duration = leg.annotation?.duration,
                  distance.count == duration.count else { return nil }
            distances += distance
            durations += duration
        }
        guard !distances.isEmpty else { return nil }
        let edges = EdgeSpeedModel.Route(points: path, distances: distances, durations: durations,
                                         duration: route.duration)
        if edges == nil {
            Log.route.error("OSRM: аннотаций \(distances.count, privacy: .public) на \(path.count, privacy: .public) точек — время по графу")
        }
        return edges
    }

    /// nonisolated: разбирается в фоне (parseOSRM) — изоляция главным потоком
    /// сделала бы и соответствие Decodable главнопоточным.
    nonisolated struct OSRMResponse: Decodable {
        let code: String
        let routes: [Route]?
        let waypoints: [Waypoint]?
        nonisolated struct Waypoint: Decodable {
            let name: String?
            let distance: Double?
        }
        nonisolated struct Route: Decodable {
            let distance: Double
            let duration: Double
            let geometry: Geometry
            let legs: [Leg]
        }
        nonisolated struct Geometry: Decodable {
            let coordinates: [[Double]]   // GeoJSON: [lon, lat]
        }
        nonisolated struct Leg: Decodable {
            let steps: [Step]
            /// По ребру между соседними точками геометрии (`annotations`, М1).
            var annotation: Annotation? = nil
        }
        nonisolated struct Annotation: Decodable {
            let distance: [Double]?
            let duration: [Double]?
        }
        nonisolated struct Step: Decodable {
            let distance: Double
            let name: String
            let maneuver: Maneuver
            /// Полосы приезжают здесь и раньше молча выбрасывались. `var` с
            /// умолчанием, а не `let`: у структуры синтезируется ещё и
            /// memberwise-инициализатор, которым пользуются тесты.
            var intersections: [Intersection]? = nil
            /// Секунды шага по графу — кумулятив времени (RouteTimeline).
            var duration: Double? = nil
        }
        nonisolated struct Maneuver: Decodable {
            let type: String
            let modifier: String?
            let exit: Int?
            /// [lon, lat] точки манёвра — начало шага.
            var location: [Double]? = nil
            var bearingBefore: Double? = nil
            var bearingAfter: Double? = nil

            enum CodingKeys: String, CodingKey {
                case type, modifier, exit, location
                case bearingBefore = "bearing_before"
                case bearingAfter = "bearing_after"
            }
        }
        nonisolated struct Intersection: Decodable {
            let lanes: [Lane]?
            /// Курсы всех дорог узла — сколько их сходится (TurnBend, 29.E).
            var bearings: [Int]? = nil
            /// [lon, lat] перекрёстка.
            var location: [Double]? = nil
            var entry: [Bool]? = nil
            /// Номера в `bearings`: дорога подъезда и выхода.
            var inIndex: Int? = nil
            var outIndex: Int? = nil

            enum CodingKeys: String, CodingKey {
                case lanes, bearings, location, entry
                case inIndex = "in"
                case outIndex = "out"
            }
        }
        nonisolated struct Lane: Decodable {
            let valid: Bool?
            let indications: [String]?
        }
    }

    /// OSRM-манёвр → человеческая фраза + иконка. nil — шаг не озвучиваем (смена названия улицы и т.п.).
    /// `language` — язык приложения («ru»/«uz»): имя улицы во фразе приводится
    /// к нему (StreetName), и ту же фразу произносит голос (onManeuver).
    /// `stopName` — прибытие этого шага не к цели, а к остановке по пути:
    /// «заезд: АЗС Лукойл» вместо «вы прибыли».
    /// `currentName` — улица, по которой едем К манёвру (имя предыдущего
    /// шага OSRM): разворот на ней же — «развернитесь», а не «разворот на
    /// улицу Беруни», когда мы и так на Беруни (снимок 63, 21.10).
    nonisolated static func maneuverStep(_ step: OSRMResponse.Step,
                                         at along: CLLocationDistance,
                                         language: String,
                                         stopName: String? = nil,
                                         currentName: String? = nil,
                                         bend: TurnBend.Measure? = nil,
                                         names: StreetNameBook? = nil) -> RouteStep? {
        let m = step.maneuver
        let osrmType = spokenType(m.type)
        let sameName = sameStreet(step.name, currentName)
        let ruled: (type: String, modifier: String)?
        switch ManeuverRule.decide(type: osrmType, modifier: m.modifier, node: maneuverNode(step),
                                   sameName: sameName, lineBend: bend?.wide) {
        case .silent:                     return nil
        case .announce(let grade, let side): ruled = ManeuverRule.osrmWords(grade, side)
        case .engine:                     ruled = nil
        }
        // Узла в ответе нет: «остаёмся на дороге», а линия на перекрёстке
        // ломается (29.E, TurnBend) — говорим как поворот.
        let bendTurn = ruled == nil && TurnBend.voices(type: osrmType, modifier: m.modifier, bend: bend,
                                                       roads: step.intersections?.first?.bearings?.count ?? 0)
        let type = ruled?.type ?? (bendTurn ? "turn" : osrmType)
        let modifier = ruled?.modifier ?? m.modifier
        var text: String?
        var icon = "arrow.up"

        func turnPhrase(_ modifier: String?) -> (String, String)? {
            switch modifier {
            case "left":         return (String(localized: "поверните налево"), "arrow.turn.up.left")
            case "right":        return (String(localized: "поверните направо"), "arrow.turn.up.right")
            case "slight left":  return (String(localized: "плавно левее"), "arrow.up.left")
            case "slight right": return (String(localized: "плавно правее"), "arrow.up.right")
            case "sharp left":   return (String(localized: "круто налево"), "arrow.turn.up.left")
            case "sharp right":  return (String(localized: "круто направо"), "arrow.turn.up.right")
            case "uturn":        return (String(localized: "разворот"), "arrow.uturn.left")
            default:             return nil
            }
        }

        switch ruled?.type ?? osrmType {
        case "turn", "end of road":
            if let (phrase, symbol) = turnPhrase(modifier) { text = phrase; icon = symbol }
        case "continue":
            // `continue` у OSRM значит «ОСТАВАЙТЕСЬ на своей дороге», а
            // modifier описывает, куда эта дорога изгибается. Стоял он в одной
            // ветке с turn — и «дорога уходит правее» произносилось как
            // «поверните направо». Водитель едет прямо и слышит команду
            // свернуть; каждый такой шаг объявлялся ещё и трижды.
            //
            // Молчим. Разворот — исключение: он требует действия, как его ни
            // назови. И излом на перекрёстке (29.E): OSRM прислал continue, а
            // улица ломается на 60–90° среди других дорог — это поворот.
            if m.modifier == "uturn", let (phrase, symbol) = turnPhrase("uturn") {
                text = phrase; icon = symbol
            } else if bendTurn, let (phrase, symbol) = turnPhrase(m.modifier) {
                text = phrase; icon = symbol
            }
        case "new name":
            // Смена названия молчит — кроме того же излома на перекрёстке.
            if bendTurn, let (phrase, symbol) = turnPhrase(m.modifier) { text = phrase; icon = symbol }
        case "fork":
            switch modifier {
            case "left", "slight left":
                text = String(localized: "держитесь левее"); icon = "arrow.up.left"
            case "right", "slight right":
                text = String(localized: "держитесь правее"); icon = "arrow.up.right"
            default: break
            }
        case "merge":
            text = String(localized: "перестройтесь в поток"); icon = "arrow.merge"
        case "on ramp":
            text = String(localized: "съезд на развязку"); icon = rampIcon(m.modifier)
        case "off ramp":
            text = String(localized: "сверните на съезд"); icon = rampIcon(m.modifier)
        case "roundabout", "rotary":
            // Номер съезда неизвестен — без номера: выдуманный «1-й» уводит
            // с кольца раньше нужного.
            if let exit = m.exit, exit > 0 {
                text = String(format: String(localized: "на кольце %lld-й съезд"), exit)
            } else {
                text = String(localized: "въезжайте на кольцо")
            }
            icon = "arrow.triangle.2.circlepath"
        case "arrive":
            if let stopName {
                text = String(format: String(localized: "заезд: %@"), stopName); icon = "mappin.circle.fill"
            } else {
                text = String(localized: "вы прибыли"); icon = "flag.checkered"
            }
        default:
            // depart; exit roundabout/rotary — съезд уже назван на въезде;
            // use lane — ряд скажут подсказки полос; notification — смена
            // свойств дороги без манёвра.
            break
        }

        // Разворот на той же улице: улицу не называем — водитель на ней и
        // стоит, «на улицу Беруни» звучит как поворот куда-то ещё.
        let uturnInPlace = m.modifier == "uturn" && ["turn", "continue", "end of road"].contains(osrmType)
            && sameName
        if uturnInPlace { text = String(localized: "развернитесь") }
        guard var result = text else { return nil }
        let phrase = result
        // Излом на своей же улице: улицу не называем — «налево на улицу
        // Сеул», когда мы и так на Сеуле, звучит как поворот куда-то ещё.
        let bendInPlace = (bendTurn || ruled != nil) && sameName
        if !step.name.isEmpty, osrmType != "arrive", !uturnInPlace, !bendInPlace {
            // «на улицу Беруни», а не «на Beruniy shoh ko'chasi»: фраза просит
            // винительный падеж. Имя — то же, что на карте (StreetNameBook).
            let place = m.location.flatMap { $0.count == 2
                ? CLLocationCoordinate2D(latitude: $0[1], longitude: $0[0]) : nil }
            let street = StreetNameBook.display(step.name, book: names, near: place, language: language,
                                                grammaticalCase: .accusative)
            result += String(format: String(localized: " на %@"), street)
        }
        // Тип манёвра — отдельно от фразы. Фраза зависит ещё и от типа
        // развязки («держитесь правее» на развилке против «поверните направо»
        // на перекрёстке), а геометрия поворота — только от модификатора.
        let kind: ManeuverKind = osrmType == "arrive" ? .arrive
            : osrmType == "roundabout" || osrmType == "rotary" ? .roundabout
            : ManeuverKind.fromOSRM(modifier: modifier)
        // Тип команды для записанного голоса — только у фразы без имени
        // собственного: улицу и название остановки диктор не записывал.
        let voiceAction = result == phrase && stopName == nil
            ? VoiceEvent.Action(osrmType: type, modifier: modifier, exit: m.exit) : nil
        return RouteStep(distanceAlong: along, text: result, icon: icon,
                         kind: kind, lanes: lanes(of: step),
                         shortText: result == phrase ? nil : phrase,
                         voiceAction: voiceAction,
                         edge: LaneAdvice.edge(osrmType: type, modifier: modifier),
                         street: RouteStep.street(osrmName: step.name, type: osrmType),
                         junction: junctionFacts(step, type: type),
                         approachStreet: currentName.flatMap { RouteStep.street(osrmName: $0, type: osrmType) })
    }

    /// Узел шага для врезки развязки: тип (после правила узла), геометрия,
    /// число дорог и нижняя граница съездов с кольца. Узла в ответе нет —
    /// только тип: съезд и развилка узнаются и по нему.
    nonisolated static func junctionFacts(_ step: OSRMResponse.Step, type: String) -> JunctionInset.Facts {
        let ring = type == "roundabout" || type == "rotary"
        let nodes = step.intersections ?? []
        return JunctionInset.Facts(type: type, node: maneuverNode(step), roads: nodes.first?.bearings?.count,
                                   ringExits: ring ? JunctionInset.ringExits(exit: step.maneuver.exit,
                                                                             ringNodes: max(0, nodes.count - 1)) : nil)
    }

    /// Тип OSRM, как его говорим: малое кольцо (`roundabout turn`) OSRM
    /// велит читать обычным поворотом, устаревший `ramp` — съездом.
    nonisolated static func spokenType(_ type: String) -> String {
        switch type {
        case "roundabout turn": "turn"
        case "ramp":            "off ramp"
        default:                type
        }
    }

    /// Стрелка съезда по стороне: съезд налево — не стрелка направо.
    nonisolated static func rampIcon(_ modifier: String?) -> String {
        switch modifier {
        case "left", "slight left", "sharp left": "arrow.up.left"
        default:                                  "arrow.up.right"
        }
    }

    /// Одна ли это улица: имена OSRM сравниваются без регистра и крайних
    /// пробелов. Пустое имя — не улица: «развернитесь» без доказательства
    /// не говорим (тогда фраза прежняя).
    nonisolated static func sameStreet(_ name: String, _ other: String?) -> Bool {
        func folded(_ text: String) -> String {
            StreetName.normalizeApostrophes(text).trimmingCharacters(in: .whitespaces).lowercased()
        }
        let a = folded(name)
        guard !a.isEmpty, let other else { return false }
        return a == folded(other)
    }

    /// Узел манёвра для ManeuverRule — первый перекрёсток шага.
    nonisolated static func maneuverNode(_ step: OSRMResponse.Step) -> ManeuverRule.Node? {
        guard let first = step.intersections?.first else { return nil }
        return ManeuverRule.node(bearingBefore: step.maneuver.bearingBefore,
                                 bearingAfter: step.maneuver.bearingAfter,
                                 bearings: first.bearings, entry: first.entry,
                                 inIndex: first.inIndex, outIndex: first.outIndex)
    }

    /// Строка журнала на шаг OSRM (М0): без координат.
    nonisolated static func stepLogLine(_ index: Int, _ step: OSRMResponse.Step, built: RouteStep?) -> String {
        let m = step.maneuver
        let first = step.intersections?.first
        let roads = first?.bearings?.count ?? 0
        let open = first?.entry?.filter { $0 }.count ?? roads
        func course(_ value: Double?) -> String { value.map { String(Int($0.rounded())) } ?? "-" }
        let name = step.name.isEmpty ? "-" : step.name
        return "шаг \(index): \(m.type) \(m.modifier ?? "-") «\(name)» \(Int(step.distance.rounded())) м, "
            + "курс \(course(m.bearingBefore))→\(course(m.bearingAfter)), дорог \(roads), въезд \(open) → "
            + (built.map { "«\($0.text)»" } ?? "молчим")
    }

    /// Полосы на подходе к манёвру.
    ///
    /// Берём ПЕРВЫЙ перекрёсток шага: в модели OSRM шаг начинается своим
    /// манёвром, и `intersections[0]` — это как раз тот перекрёсток, на
    /// котором манёвр совершается; его `lanes` описывают полосы на подходе.
    ///
    /// Полоса без единой понятной стрелки отбрасывается целиком, а не
    /// подменяется на «прямо»: пустая клетка в ряду читается как поломка
    /// рендера, а выдуманная стрелка — как указание, которого никто не давал.
    nonisolated static func lanes(of step: OSRMResponse.Step) -> [LaneHint] {
        guard let lanes = step.intersections?.first?.lanes, !lanes.isEmpty else { return [] }
        return hints(lanes)
    }

    /// Ограничения полос на перекрёстках, которые шаг проезжает ПРЯМО.
    ///
    /// Первый перекрёсток шага-манёвра — сам манёвр (его полосы уже в
    /// RouteStep); у шага без манёвра («new name», «continue») он тоже проезд.
    /// Берётся только ряд, где есть и подходящие, и неподходящие полосы: «все
    /// годятся» — сказать нечего. Положение — от точки начала шага по прямой:
    /// внутри шага дорога почти прямая, а подсказке полос хватает и такого.
    nonisolated static func laneNotices(_ step: OSRMResponse.Step, at along: CLLocationDistance,
                                        isManeuver: Bool) -> [LaneNotice] {
        guard let intersections = step.intersections,
              let start = step.maneuver.location, start.count == 2 else { return [] }
        var out: [LaneNotice] = []
        for (index, intersection) in intersections.enumerated() {
            if index == 0, isManeuver { continue }
            guard let lanes = intersection.lanes, !lanes.isEmpty,
                  let point = intersection.location, point.count == 2 else { continue }
            let row = hints(lanes)
            guard row.contains(where: \.isValid), row.contains(where: { !$0.isValid }) else { continue }
            let offset = min(step.distance,
                             GeoMath.fastDistance(start[1], start[0], point[1], point[0]))
            out.append(LaneNotice(distanceAlong: along + offset, lanes: row))
        }
        return out
    }

    /// Позиции (`distanceAlong`) промежуточных перекрёстков шага, на которых
    /// крайний левый ряд может стоять в очереди на левый поворот или разворот:
    /// есть въездной левый/разворотный рукав (`185°…345°` от курса выхода) либо
    /// на крайней левой полосе указана стрелка налево/разворот.
    nonisolated static func leftBlockingJunctions(_ step: OSRMResponse.Step,
                                                  at along: CLLocationDistance,
                                                  skipFirst: Bool) -> [CLLocationDistance] {
        guard let intersections = step.intersections, !intersections.isEmpty,
              let start = step.maneuver.location, start.count == 2 else { return [] }
        var out: [CLLocationDistance] = []
        var prevLat = start[1]
        var prevLon = start[0]
        var offset: CLLocationDistance = 0
        for (index, intersection) in intersections.enumerated() {
            if let point = intersection.location, point.count == 2 {
                offset = min(step.distance, offset + GeoMath.fastDistance(prevLat, prevLon, point[1], point[0]))
                prevLat = point[1]
                prevLon = point[0]
            }
            if index == 0, skipFirst { continue }
            if hasLeftBlockingBranch(intersection) {
                out.append(along + offset)
            }
        }
        return out
    }

    nonisolated static func hasLeftBlockingBranch(_ intersection: OSRMResponse.Intersection) -> Bool {
        if let firstLane = intersection.lanes?.first,
           let indications = firstLane.indications,
           indications.contains(where: { $0 == "left" || $0 == "sharp left" || $0 == "uturn" }) {
            return true
        }
        guard let bearings = intersection.bearings, bearings.count >= 3 else { return false }
        guard let outIdx = intersection.outIndex, bearings.indices.contains(outIdx) else {
            return true
        }
        let forward = bearings[outIdx]
        for (k, bearing) in bearings.enumerated() {
            if k == outIdx || k == intersection.inIndex { continue }
            if let entry = intersection.entry, entry.indices.contains(k), !entry[k] { continue }
            let delta = (bearing - forward + 360) % 360
            if delta >= 185 && delta <= 345 { return true }
        }
        return false
    }

    nonisolated private static func hints(_ lanes: [OSRMResponse.Lane]) -> [LaneHint] {
        let hints = lanes.compactMap { lane -> LaneHint? in
            let arrows = (lane.indications ?? []).compactMap(LaneArrow.fromOSRM)
            guard !arrows.isEmpty else { return nil }
            return LaneHint(arrows: arrows, isValid: lane.valid ?? false)
        }
        // Ряд, из которого выпала хоть одна полоса, врёт про их количество —
        // а водитель считает полосы глазами. Либо весь ряд, либо ничего.
        return hints.count == lanes.count ? hints : []
    }

    /// Где спросить слой полос (20.8): манёвры без полос OSRM и перекрёстки,
    /// которые маршрут проезжает прямо, тоже без них. Собирается при разборе
    /// — точки манёвров и перекрёстков есть только в ответе OSRM, — а сам слой
    /// прикладывается позже (`apply`, `laneOverlayChanged`): он может приехать
    /// и после построения.
    ///
    /// Кольцо и финиш не спрашиваем: ряд на кольце зависит от съезда, а не от
    /// стрелок подхода. Курс въезда — по линии маршрута (RoutePathCursor);
    /// точка без курса (старт маршрута, не у линии) — не спрашиваем: без
    /// курса встречный подход того же перекрёстка неотличим от нашего.
    nonisolated struct LaneProbeCollector {
        private var cursor: RoutePathCursor
        private(set) var probes: [LaneProbe] = []

        init(path: [CLLocationCoordinate2D]) {
            cursor = RoutePathCursor(path: path)
        }

        /// Шаг OSRM по порядку. `built` — манёвр, который из него вышел
        /// (nil — шаг не озвучивается), `index` — его место в `steps`.
        mutating func add(_ step: OSRMResponse.Step, at along: CLLocationDistance,
                          built: RouteStep?, index: Int) {
            if let built, built.lanes.isEmpty, let kind = built.kind,
               kind != .roundabout, kind != .arrive,
               let location = step.maneuver.location, location.count == 2 {
                probe(.step(index), lat: location[1], lon: location[0], along: along, maneuver: kind)
            }
            guard let intersections = step.intersections,
                  let start = step.maneuver.location, start.count == 2 else { return }
            for (position, intersection) in intersections.enumerated() {
                // Первый перекрёсток шага-манёвра — сам манёвр (выше).
                if position == 0, built != nil { continue }
                // Полосы OSRM есть (даже «подходят все») — OSRM главнее.
                guard intersection.lanes?.isEmpty ?? true,
                      let point = intersection.location, point.count == 2 else { continue }
                // Положение — как у ограничений OSRM (laneNotices): от начала шага по прямой.
                let offset = min(step.distance, GeoMath.fastDistance(start[1], start[0], point[1], point[0]))
                probe(.passage(along + offset), lat: point[1], lon: point[0], along: along + offset, maneuver: nil)
            }
        }

        private mutating func probe(_ target: LaneProbe.Target, lat: Double, lon: Double,
                                    along: CLLocationDistance, maneuver: ManeuverKind?) {
            let point = CLLocationCoordinate2D(latitude: lat, longitude: lon)
            guard let bearing = cursor.approachBearing(to: point, estimatedAlong: along) else { return }
            probes.append(LaneProbe(target: target, latitude: lat, longitude: lon,
                                    approachBearing: bearing, maneuver: maneuver))
        }
    }

    // MARK: - Применение результата

    private func apply(_ built: [BuiltVariant], name: String,
                       destination: CLLocationCoordinate2D, cameras: [Camera],
                       gen: Int, history: RouteChoice.History?,
                       myRoad: (index: Int, plan: MyRoad.Plan)? = nil,
                       showOnlyRecommended: Bool = false) async {
        // Камеры по коридору каждого варианта считаем ВНЕ главного потока —
        // длинные маршруты не должны дёргать UI даже на старых устройствах.
        let pool = built.filter { $0.points.count >= 2 }
        guard !pool.isEmpty else { return }
        isApplying = true
        defer { isApplying = false }
        let traffic = trafficSnapshot?()
        let events = roadEvents?() ?? []
        let eventsNow = Date()
        // Обычные пробки часа (27.E) — файлы из памяти; каких нет — попросить,
        // время вариантов досчитает typicalTrafficArrived.
        let neededTypical = TrafficForecast.buckets(departure: eventsNow,
                                                    travelTime: pool.map(\.travelTime).max() ?? 0)
        let typicalFiles = typicalFiles(neededTypical)
        if typicalFiles.count < neededTypical.count { prefetchTypical?(neededTypical) }
        let profile = trafficProfile?()
        prefetchProfile?()
        // Своя дорога — только когда её план передан: при выборе вариантов
        // (если «Учитывать мои поездки» включено) и при перестроении своей
        // дорогой — там ярлык и время по своей истории сохраняются.
        let mine = myRoad.flatMap { pool.indices.contains($0.index) ? $0 : nil }

        // Там же — выбор варианта по своим поездкам: сравнение с сотней
        // треков стоит десятки миллисекунд, главному потоку они не нужны.
        let (variantCameras, verdict, trafficForecasts, variantSpots, choiceInputs, admission) = await offMain {
            let found = pool.map { variant -> [RouteCamera] in
                var bbox = MKMapRect.null
                for p in variant.points { bbox = bbox.union(MKMapRect(origin: p, size: MKMapSize())) }
                let centerLat = variant.points[variant.points.count / 2].coordinate.latitude
                return Self.camerasAlong(pts: variant.points, bbox: bbox,
                                         centerLat: centerLat, cameras: cameras)
            }
            // Пробки — к каждому варианту: «Быстрый» выбирается по времени
            // с пробками, а не по пустым дорогам графа. Живые — на ближние
            // полчаса пути, дальше и без них — обычные для часа (27.E).
            let times = pool.map { variant in
                Self.variantTime(points: variant.points.map(\.coordinate), travelTime: variant.travelTime,
                                 edges: variant.edges, now: eventsNow, live: traffic, profile: profile,
                                 typical: typicalFiles)
            }
            let forecasts = times.map(\.delay)
            let delays = forecasts.map { $0?.seconds }
            // Своя дорога — со временем по своим поездкам этого часа (24.4).
            let personal = mine.map { mine -> RouteChoice.Personal in
                let estimate = MyRoad.estimate(mine.plan, now: eventsNow, snapshot: traffic)
                var personal = RouteChoice.Personal(direction: mine.plan.direction, trips: mine.plan.trips,
                                                    seconds: estimate?.seconds, jamSeconds: estimate?.jamSeconds ?? 0)
                // Подтверждённая медленная часть (3.3) — только живые пробки:
                // толпа сверх своего обычного или живая часть задержки пути.
                personal.liveJamSeconds = max(estimate?.jamSeconds ?? 0, forecasts[mine.index]?.liveSeconds ?? 0)
                return personal
            }
            let all = pool.indices.map { index in
                RouteChoice.Input(path: pool[index].points.map(\.coordinate),
                                  distance: pool[index].distance,
                                  travelTime: pool[index].travelTime + (delays[index] ?? 0),
                                  // Только свои (29.E): встречная камера проспекта
                                  // не делает путь «камерным».
                                  cameraIDs: found[index].filter(\.countsAsOurs).map(\.camera.id),
                                  hardManeuvers: RouteChoice.hardManeuvers(pool[index].steps),
                                  closures: RoadEventRules.closures(on: pool[index].points.map(\.coordinate),
                                                                    events: events, now: eventsNow),
                                  personal: index == mine?.index ? personal : nil)
            }
            // Допуск и фронт Парето (М3): вариант, который нечем объяснить, не показываем.
            let familiarity = pool.count > 1
                ? history.map { RouteChoice.familiarity(of: all.map(\.path), history: $0) } : nil
            let admission = AlternativeFilter.filter(pool.indices.map { index in
                AlternativeFilter.Candidate(
                    path: all[index].path, travelTime: all[index].travelTime,
                    hardManeuvers: all[index].hardManeuvers,
                    uturns: pool[index].steps.filter { $0.kind == .uturn }.map(\.distanceAlong),
                    cameras: all[index].cameraIDs.count,
                    overspeedCameras: history.map { all[index].cameraIDs.filter($0.overspeedCameraIDs.contains).count } ?? 0,
                    familiarShare: familiarity?[index].share ?? 0,
                    closures: all[index].closures,
                    isPersonal: all[index].personal != nil)
            })
            let kept = admission.kept
            let choiceInputs = kept.map { all[$0] }
            let choice = RouteChoice.decide(choiceInputs, history: history,
                                            familiarity: familiarity.map { known in kept.map { known[$0] } })
            // Где рисовать камеры на линии — тем же проходом, раз на маршрут.
            let spots = kept.map { index in
                CameraOnLine.routeSpots(points: pool[index].points,
                                        cameras: found[index].map { ($0.camera, $0.distanceAlong) })
            }
            return (kept.map { found[$0] }, choice, kept.map { times[$0] }, spots, choiceInputs, admission)
        }

        let inputs = admission.kept.map { pool[$0] }
        if !admission.refused.isEmpty {
            let reasons = admission.refused.keys.sorted()
                .map { "\($0): \(admission.refused[$0]?.logText ?? "")" }.joined(separator: "; ")
            Log.route.notice("варианты: показано \(inputs.count, privacy: .public) из \(pool.count, privacy: .public) — \(reasons, privacy: .public)")
        }

        // Второй раз, и это не дублирование проверки у вызывающего: тот
        // сверял поколение ДО входа сюда, а внутри мы сами ушли в await на
        // время подсчёта камер по коридору. Успел человек за это время нажать
        // «отменить» или перестроить — generation вырос, и запись ниже вернула
        // бы на карту маршрут, который уже отменён. Правило 12: после каждого
        // await состояние перепроверяется, а не досчитывается по памяти.
        guard gen == generation else { return }

        // Слой полос — здесь, на главном, а не в фоне вместе с камерами: так
        // берётся слой, действующий СЕЙЧАС (приехавший за время подсчёта не
        // теряется), а стоит это микросекунды на точку (PerformanceBudgetTests).
        let overlay = laneOverlay?()
        var laneStats: [LaneOverlay.Stats] = []
        variants = inputs.enumerated().map { index, variant in
            let lanes = LaneOverlay.attach(steps: variant.steps, notices: variant.laneNotices,
                                           probes: variant.laneProbes, overlay: overlay)
            laneStats.append(lanes.stats)
            return Variant(id: index,
                           points: variant.points,
                           polyline: MKPolyline(points: variant.points, count: variant.points.count),
                           distance: variant.distance,
                           travelTime: variant.travelTime,
                           cameras: variantCameras[index],
                           steps: lanes.steps,
                           assessment: verdict.assessments[index],
                           laneNotices: lanes.notices,
                           laneProbes: variant.laneProbes,
                           stopAlong: variant.stopAlong,
                           isOffline: variant.offline,
                           trafficDelay: trafficForecasts[index].delay?.seconds,
                           trafficSource: trafficForecasts[index].delay?.source,
                           trafficLiveDelay: trafficForecasts[index].delay?.liveSeconds,
                           trafficLiveCoverage: trafficForecasts[index].delay?.liveMeasuredShare,
                           paceFactor: paceFactor?(PersonalPace.roadClass(distance: variant.distance,
                                                                          travelTime: variant.travelTime)) ?? 1,
                           cameraSpots: variantSpots[index],
                           timeline: variant.timeline,
                           edges: variant.edges,
                           paceShare: trafficForecasts[index].paceShare)
        }
        selectedID = verdict.recommended
        // Без выбора (3.1) на экране один вариант — рекомендованный; прочие
        // остаются в пуле перехода на дорогу водителя (3.6).
        if showOnlyRecommended, variants.count > 1 {
            variants = variants.filter { $0.id == verdict.recommended }
            Log.route.notice("без выбора: показан вариант \(verdict.recommended, privacy: .public) из \(inputs.count, privacy: .public)\(verdict.assessments[verdict.recommended].myRoad != nil ? " — своя дорога" : "", privacy: .public)")
        }
        // Линию заменили мы сами — уступка ведения переезжает в том же ходе,
        // до того как её увидят машина и голос (иначе settle снял бы её).
        if let previous = quietPrevious {
            quietPrevious = nil
            onQuietReplace?(previous)
        }
        // Новый набор: ярлыки могут подвинуться за поздними пробками, пока
        // водитель не коснулся выбора (ChoiceRelabelGate, решение 28.10).
        choiceBasis = (choiceInputs, history)
        choiceGate.shown()
        if isTripActive?() == true || choiceShownInCar { choiceGate.touch() }
        // Одна строка на маршрут — для разбора реальной поездки: сколько
        // рядов дал OSRM, сколько слой и где остался только край.
        if laneStats.indices.contains(selectedID) {
            let line = Self.laneLogLine(laneStats[selectedID], overlay: overlay)
            Log.route.notice("\(line, privacy: .public)")
        }
        destinationName = name
        destinationCoordinate = destination
        errorMessage = nil
        resetProgress()
        // Первый манёвр — сразу, а не со следующим фиксом: маршрут начинается
        // там, где стоит машина, а у стоящей машины фикса может не быть минуту
        // (distanceFilter). Всё это время экран машины показывал «Loading…»
        // вместо поворота (CarPlay Simulator, 11.10), а телефон — пустую
        // карточку манёвра. Без голоса: озвучка — дело живого прогресса.
        if let variant = selected { updateManeuvers(variant: variant, along: 0, announce: false) }
        // Профиль или «обычно» пришли, пока считали камеры, — время вариантов
        // досчитать сейчас, по уже записанным линиям.
        if trafficArrival.buildFinished() { recomputeVariantTraffic(now: Date()) }
    }

    // MARK: - Слой полос (20.8)

    /// Слой приехал, сменился или снят пультом — приложить к уже построенному
    /// маршруту сразу, а не со следующим перестроением. Перестроения может не
    /// быть до самого финиша, а первый маршрут после запуска строится раньше,
    /// чем слой поднимается с диска, — и молчал бы на всех поворотах поездки.
    /// Дёшево: точки спроса собраны при разборе, на каждую — поиск по сетке.
    /// Идущее построение не мешает: `apply` возьмёт действующий слой сам.
    func laneOverlayChanged() {
        guard isActive else { return }
        let overlay = laneOverlay?()
        var changed = false
        var stats: LaneOverlay.Stats?
        let updated = variants.map { variant -> Variant in
            let lanes = LaneOverlay.attach(steps: variant.steps, notices: variant.laneNotices,
                                           probes: variant.laneProbes, overlay: overlay)
            if variant.id == selectedID { stats = lanes.stats }
            guard lanes.steps != variant.steps || lanes.notices != variant.laneNotices else { return variant }
            changed = true
            var copy = variant
            copy.steps = lanes.steps
            copy.laneNotices = lanes.notices
            return copy
        }
        // Присваиваем только смену: варианты наблюдаемы.
        guard changed else { return }
        variants = updated
        if let stats {
            let line = Self.laneLogLine(stats, overlay: overlay)
            Log.route.notice("\(line, privacy: .public) — слой обновился")
        }
        // Ряд ближайшего манёвра — сразу, без голоса: озвучка — дело живого прогресса.
        if !isProgressFrozen, let variant = selected {
            updateManeuvers(variant: variant, along: progressAlong, announce: false)
        }
    }

    /// «полосы: OSRM 3, слой 5, край 9 (проезды: OSRM 1, слой 2), слой: 1200 подходов».
    nonisolated static func laneLogLine(_ stats: LaneOverlay.Stats, overlay: LaneOverlay?) -> String {
        stats.logLine + (overlay.map { ", слой: \($0.count) подходов" } ?? ", слоя нет")
    }

    // MARK: - Объезд пробки (DetourAdvisor)

    /// Предложение объезда, ждущее ответа водителя. Маршрут без его нажатия
    /// не меняется никогда.
    struct DetourOffer: Identifiable, Equatable {
        let id: Int
        /// Сколько выигрывает объезд, секунды.
        let saving: TimeInterval
        /// Улица, которой объезд уходит; nil — не назвать.
        let via: String?
        /// С какого момента предложение ждёт экрана (появилось или его
        /// вытеснил баннер камеры).
        var waitingSince: Date
        /// Когда водитель его УВИДЕЛ (карточка на телефоне или баннер в
        /// машине); nil — ещё нет. В машине баннер ждёт за камерой весь её
        /// подъезд (30–50 с), и 20 с от создания истекали раньше, чем он
        /// вставал: голос предлагал, а нажать было некуда, и истёкшее
        /// засчитывалось отказом с 10 минутами тишины (сценарий D1, 20.10).
        var shownAt: Date?

        /// Без ответа до этого момента — «остаёмся» (показано) или тихо
        /// снимаем (так и не показали).
        var expires: Date {
            shownAt.map { $0.addingTimeInterval(AppConfig.detourOfferSeconds) }
                ?? waitingSince.addingTimeInterval(AppConfig.detourOfferUnseenSeconds)
        }

        /// «Есть путь быстрее на 8 мин» — и на телефоне, и в машине.
        var title: String {
            String(format: String(localized: "Есть путь быстрее на %@"),
                   Formatting.unbreakable(Formatting.duration(saving)))
        }
        /// Для узкого экрана машины: «Быстрее на 8 мин».
        var shortTitle: String {
            String(format: String(localized: "Быстрее на %@"), Formatting.unbreakable(Formatting.duration(saving)))
        }
        /// «Объезд пробки · через Шота Руставели».
        var subtitle: String {
            guard let via else { return String(localized: "Объезд пробки") }
            return String(format: String(localized: "Объезд пробки · через %@"), via)
        }
        /// Фраза голосом.
        var spoken: String {
            let head = String(format: String(localized: "Впереди пробка. Есть путь быстрее на %@"),
                              Formatting.duration(saving))
            guard let via else { return head }
            return head + String(format: String(localized: ", через %@"), via)
        }
    }

    private(set) var detourOffer: DetourOffer?
    @ObservationIgnored private var detourVariant: BuiltVariant?
    @ObservationIgnored private var detourCounter = 0
    @ObservationIgnored private var detourCrawl = DetourAdvisor.CrawlWatch()
    @ObservationIgnored private var detourSearchAt: Date?
    @ObservationIgnored private var detourDeclinedAt: Date?
    /// Предложение истекло, так и не дойдя до экрана: голос молчит, открытие — нет.
    @ObservationIgnored private var detourUnseenAt: Date?
    @ObservationIgnored private var detourOpenedAt: Date?
    @ObservationIgnored private var detourOffers = 0
    @ObservationIgnored private var detourSearching = false

    /// На каждом фиксе поездки — и стоя: в пробке машина не сдвигается, и
    /// updateProgress (он ждёт смещения) молчит ровно тогда, когда объезд нужен.
    /// Кроме фиксов — открытие приложения или экрана машины и новый файл
    /// пробок: стоящему телефону фиксов может не прийти минутами.
    /// `course` — достоверный курс (−1 — нет): объезд начинается туда, куда
    /// машина едет, как и перестроение, а не с разворота на встречную.
    func considerDetour(coordinate: CLLocationCoordinate2D, speedKmh: Double, course: CLLocationDirection = -1,
                        now: Date = Date(), trigger: DetourAdvisor.Trigger = .fix) {
        if trigger == .opened { detourOpenedAt = now }
        // Истекло — показанное: это «остаёмся», те же 10 минут тишины. Так и не
        // показанное считается в лимит и глушит голос, но открывшему приложение
        // водителю выгоду показать можно (ревью 20.10: без этого невиданное
        // предложение звучало снова через 3 мин всю пробку).
        if let offer = detourOffer, now >= offer.expires {
            if offer.shownAt == nil {
                detourOffer = nil
                detourVariant = nil
                detourUnseenAt = now
                Log.route.notice("объезд: так и не показано")
            } else {
                declineDetour(now: now, reason: "нет ответа")
            }
        }
        let crawl = detourCrawl.update(speedKmh: speedKmh, at: now)
        // Пульт выключил маршруты (OSRM лёг) — поиск объезда не ходит (S24).
        // Ниже истечения и счёта «ползём»: открытое предложение должно истечь,
        // а не висеть до конца маршрута (ревью S24).
        guard isRoutingEnabled else { return }
        let reason = DetourAdvisor.effective(trigger, sinceOpened: detourOpenedAt.map { now.timeIntervalSince($0) })
        guard let variant = selected, let destination = destinationCoordinate,
              !isBuilding, !isRebuilding, detourOffer == nil, !detourSearching,
              let snapshot = trafficSnapshot?(), snapshot.isFresh(now: now),
              DetourAdvisor.shouldSearch(remainingDistance: remainingDistance,
                                         delayAhead: remainingTrafficDelay,
                                         currentRemaining: engineRemaining,
                                         sinceLastSearch: detourSearchAt.map { now.timeIntervalSince($0) },
                                         sinceDecline: detourDeclinedAt.map { now.timeIntervalSince($0) },
                                         offersOnRoute: detourOffers,
                                         sinceUnseen: detourUnseenAt.map { now.timeIntervalSince($0) },
                                         trigger: reason) else { return }
        detourSearching = true
        detourSearchAt = now
        let gen = generation
        let points = variant.points
        let along = progressAlong
        // Той же меркой, что варианты: движок + пробки, не личный остаток (8.8.11).
        let currentRemaining = engineRemaining
        let via = stop
        let heading = course >= 0 ? course : nil
        Log.route.notice("объезд: ищу (\(String(describing: reason), privacy: .public)) — впереди +\(Int(self.remainingTrafficDelay), privacy: .public) с, ползём \(Int(crawl), privacy: .public) с")
        Task {
            defer { detourSearching = false }
            let built: [BuiltVariant]
            do {
                built = try await calculate(from: coordinate, via: via, to: destination, alternatives: true,
                                            heading: heading)
            } catch {
                Log.route.notice("объезд: варианты не построены — \(error.localizedDescription, privacy: .public)")
                return
            }
            guard gen == generation else { return }
            let found = built
            let offer = await Task.detached(priority: .utility) { () -> DetourAdvisor.Offer? in
                let current = Self.remaining(points, after: along)
                let scored = found.map { variant in
                    let path = variant.points.map(\.coordinate)
                    return DetourAdvisor.Candidate(points: path,
                                                   expectedTime: variant.travelTime + snapshot.delay(along: path),
                                                   steps: variant.steps)
                }
                return DetourAdvisor.decide(currentRemaining: currentRemaining, current: current, candidates: scored)
            }.value
            guard gen == generation, detourOffer == nil else { return }
            guard let offer, built.indices.contains(offer.index) else {
                Log.route.notice("объезд: выгодного нет")
                return
            }
            detourVariant = built[offer.index]
            detourCounter += 1
            detourOffers += 1
            // Срок на ответ пойдёт, когда предложение встанет на экран. Телефон
            // заблокирован, машины нет — услышав голос, водитель успеет открыть
            // приложение: до 09.11 предложение тут же считалось отказом.
            let shown = DetourOffer(id: detourCounter, saving: offer.saving, via: offer.via, waitingSince: Date())
            detourOffer = shown
            Log.route.notice("объезд: предлагаю, выигрыш \(Int(offer.saving), privacy: .public) с")
            onDetourOffer?(shown)
        }
    }

    /// «Объехать»: тот вариант становится маршрутом.
    func acceptDetour(cameras: [Camera]) {
        guard detourOffer != nil, let built = detourVariant, let destination = destinationCoordinate else { return }
        detourOffer = nil
        detourVariant = nil
        generation += 1
        let gen = generation
        let name = destinationName
        Log.route.notice("объезд: принят")
        Task {
            await apply([built], name: name, destination: destination, cameras: cameras, gen: gen, history: nil)
            guard gen == generation else { return }
            onRerouted?()
        }
    }

    /// Предложение на экране — карточка на телефоне или баннер в машине:
    /// отсюда отсчитывается время на ответ.
    func noteDetourShown(id: Int, now: Date = Date()) {
        guard var offer = detourOffer, offer.id == id, offer.shownAt == nil else { return }
        offer.shownAt = now
        detourOffer = offer
    }

    /// Баннер предложения вытеснен (камера впереди) — время на ответ начнётся
    /// заново, когда он снова встанет на экран.
    func noteDetourHidden(id: Int, now: Date = Date()) {
        guard var offer = detourOffer, offer.id == id, offer.shownAt != nil else { return }
        offer.shownAt = nil
        offer.waitingSince = now
        detourOffer = offer
    }

    /// «Остаться» (или нет ответа): 10 минут тишины.
    func declineDetour(now: Date = Date(), reason: String = "остаться") {
        guard detourOffer != nil else { return }
        detourOffer = nil
        detourVariant = nil
        detourDeclinedAt = now
        Log.route.notice("объезд: отказ (\(reason, privacy: .public))")
    }

    #if DEBUG
    /// Скриншот-хук `-demoDetour`: карточка объезда без настоящей пробки.
    /// Варианта за ней нет — «Объехать» ничего не меняет.
    func seedDemoDetourOffer() {
        detourCounter += 1
        detourOffer = DetourOffer(id: detourCounter, saving: 8 * 60, via: "Шота Руставели", waitingSince: Date())
    }

    /// Скриншот-хук `-demoMyRoad` (24.4): варианты движка и своя дорога без
    /// сети — пути подставные, а выбор, ярлыки и время по своим поездкам
    /// идут настоящим путём (`merge` → `apply`).
    func seedDemoMyRoad(name: String, destination: CLLocationCoordinate2D,
                        engine: [(path: [CLLocationCoordinate2D], seconds: TimeInterval)],
                        mine: (path: [CLLocationCoordinate2D], seconds: TimeInterval),
                        plan: MyRoad.Plan, cameras: [Camera]) async {
        func built(_ path: [CLLocationCoordinate2D], _ seconds: TimeInterval) -> BuiltVariant {
            let points = path.map(MKMapPoint.init)
            let length = zip(points, points.dropFirst()).reduce(0) { $0 + $1.0.distance(to: $1.1) }
            let arrive = RouteStep(distanceAlong: length, text: String(localized: "Вы на месте"),
                                   icon: "flag.checkered", kind: .arrive)
            return BuiltVariant(points: points, distance: length, travelTime: seconds, steps: [arrive])
        }
        generation += 1
        let gen = generation
        let merged = Self.merge(engine.map { built($0.path, $0.seconds) }, mine: built(mine.path, mine.seconds),
                                plan: plan)
        await apply(merged.variants, name: name, destination: destination, cameras: cameras, gen: gen,
                    history: personalHistory?() ?? RouteChoice.History(tracks: [], overspeedCameraIDs: []),
                    myRoad: merged.index.map { ($0, plan) })
        guard gen == generation else { return }
        resetAdoption(pool: merged.variants, mine: merged.index, plan: plan)
    }

    /// Тестовый хук (37): маршрут по готовой линии без сети — тот же `apply`,
    /// что у настоящего построения. Сквозной тест часов прибытия.
    func seedRoute(name: String, path: [CLLocationCoordinate2D], seconds: TimeInterval) async {
        await seedRoutes(name: name, variants: [(path, seconds)])
    }

    /// Тестовый хук (40I): несколько вариантов без сети — выбор и ярлыки тем
    /// же `apply`; цель — конец первого.
    func seedRoutes(name: String, variants: [(path: [CLLocationCoordinate2D], seconds: TimeInterval)]) async {
        guard let first = variants.first?.path, !first.isEmpty else { return }
        let built = variants.map { variant -> BuiltVariant in
            let points = variant.path.map(MKMapPoint.init)
            let length = zip(points, points.dropFirst()).reduce(0) { $0 + $1.0.distance(to: $1.1) }
            let arrive = RouteStep(distanceAlong: length, text: String(localized: "Вы на месте"),
                                   icon: "flag.checkered", kind: .arrive)
            return BuiltVariant(points: points, distance: length, travelTime: variant.seconds, steps: [arrive])
        }
        generation += 1
        await apply(built, name: name, destination: first.last ?? first[0], cameras: [], gen: generation,
                    history: nil, myRoad: nil)
    }
    #endif

    private func resetDetour() {
        detourOffer = nil
        detourVariant = nil
        detourSearchAt = nil
        detourDeclinedAt = nil
        detourUnseenAt = nil
        detourOpenedAt = nil
        detourOffers = 0
        detourCrawl.reset()
    }

    // MARK: - Геометрия (фоновые потоки)

    nonisolated static func camerasAlong(pts: [MKMapPoint], bbox: MKMapRect,
                                                 centerLat: CLLocationDegrees,
                                                 cameras: [Camera]) -> [RouteCamera] {
        let n = pts.count
        guard n >= 2 else { return [] }

        // Кумулятивная длина по сегментам (метры).
        var cum = [CLLocationDistance](repeating: 0, count: n)
        for i in 1..<n { cum[i] = cum[i - 1] + pts[i - 1].distance(to: pts[i]) }

        // Расширенный bbox для быстрого отсева 3341 камеры.
        let pad = AppConfig.routeCorridorMeters * MKMapPointsPerMeterAtLatitude(centerLat)
        let rect = bbox.insetBy(dx: -pad, dy: -pad)

        var result: [RouteCamera] = []
        for camera in cameras {
            let mp = MKMapPoint(camera.coordinate)
            guard rect.contains(mp) else { continue }
            var bestMeters = Double.greatestFiniteMagnitude
            var bestAlong: CLLocationDistance = 0
            var bestSegment = 0
            var bestT = 0.0
            for i in 0..<(n - 1) {
                let (closest, t) = closestPoint(mp, pts[i], pts[i + 1])
                let d = mp.distance(to: closest)
                if d < bestMeters {
                    bestMeters = d
                    bestAlong = cum[i] + t * pts[i].distance(to: pts[i + 1])
                    bestSegment = i
                    bestT = t
                }
            }
            if bestMeters <= AppConfig.routeCorridorMeters {
                // За концом линии — не на нашем пути: без этого позади старта
                // прижималась к его точке и звучала как «0 м» (RouteLineEnds).
                if RouteLineEnds.isBeyond(camera, along: bestAlong, points: pts, length: cum[n - 1]) {
                    continue
                }
                // Встречная при доказанно поделённых сторонах — в коридоре, но
                // не наша (27.J); недоказанное — наше, как было.
                let oncoming = RouteCameraDirection.isProvenOncoming(camera, on: pts,
                                                                     segment: bestSegment, t: bestT)
                let crossing = !oncoming && RouteCameraDirection.isProvenCrossing(camera, on: pts,
                                                                                  segment: bestSegment, t: bestT)
                result.append(RouteCamera(camera: camera, distanceAlong: bestAlong,
                                          provenOncoming: oncoming, provenCrossing: crossing))
            }
        }
        return result.sorted { $0.distanceAlong < $1.distanceAlong }
    }

    /// Кумулятивная длина маршрута: cum[i] — метры от старта до точки i.
    /// Считается один раз на маршрут: без неё project честно суммировал длину
    /// от нуля НА КАЖДОМ ТИКЕ — O(позиция), к середине междугородного маршрута
    /// это тысячи sqrt в секунду на main, и чем дольше едешь, тем горячее
    /// телефон. Ровно профиль жалобы «греется в дальней дороге».
    /// Точка и направление на линии через `along` метров от старта.
    nonisolated static func pointAndCourse(along: CLLocationDistance, pts: [MKMapPoint],
                                           cum: [CLLocationDistance])
    -> (coordinate: CLLocationCoordinate2D, course: CLLocationDirection)? {
        let n = pts.count
        guard n >= 2, cum.count == n else { return nil }
        let target = min(max(0, along), cum[n - 1])
        // Двоичный поиск сегмента: cum возрастает.
        var lo = 0, hi = n - 1
        while hi - lo > 1 {
            let mid = (lo + hi) / 2
            if cum[mid] <= target { lo = mid } else { hi = mid }
        }
        let i = lo
        let a = pts[i], b = pts[i + 1]
        let span = cum[i + 1] - cum[i]
        let t = span > 0 ? (target - cum[i]) / span : 0
        let point = MKMapPoint(x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t)
        let from = a.coordinate, to = b.coordinate
        let dLon = (to.longitude - from.longitude) * .pi / 180
        let lat1 = from.latitude * .pi / 180, lat2 = to.latitude * .pi / 180
        let y = sin(dLon) * cos(lat2)
        let x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        let course = (atan2(y, x) * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
        return (point.coordinate, course)
    }

    /// Стрелка на линии маршрута: точка `on` (nil — дальше `routeSnapMeters`),
    /// только пока наш курс с линией согласен (`routeSnapMaxCourseDegrees`).
    /// Курс неизвестен (`-1`) — согласие не проверяем: стоим или едем без
    /// доказанного курса, и линия — лучшее, что есть.
    nonisolated static func displaySnap(deviation: CLLocationDistance,
                                        on snap: (coordinate: CLLocationCoordinate2D, course: CLLocationDirection)?,
                                        course: CLLocationDirection)
    -> (coordinate: CLLocationCoordinate2D, course: CLLocationDirection)? {
        guard deviation <= AppConfig.routeSnapMeters, let snap else { return nil }
        if course >= 0, course.isFinite,
           GeoMath.angleDifference(course, snap.course) > AppConfig.routeSnapMaxCourseDegrees {
            return nil
        }
        return snap
    }

    /// Параметры запроса OSRM — `OSRMQuery` (29.E: число альтернатив,
    /// подъезд к цели с её стороны; `legacy` — запрос до 29.E).
    nonisolated static func osrmQueryItems(alternatives: Bool, heading: CLLocationDirection?,
                                           waypoints: Int, legacy: Bool = false) -> [URLQueryItem] {
        OSRMQuery.items(alternatives: alternatives, heading: heading, waypoints: waypoints, legacy: legacy)
    }

    /// Параметры запроса своей дороги (24.4) — `OSRMQuery.viaItems`.
    nonisolated static func osrmQueryItems(heading: CLLocationDirection?, via: [MyRoad.Via],
                                           legacy: Bool = false) -> [URLQueryItem] {
        OSRMQuery.viaItems(heading: heading, via: via, legacy: legacy)
    }

    /// Курс для маршрута, построенного сейчас (20.9): только на ходу (не
    /// медленнее `directionalMinSpeedKmh`) и с достоверным курсом (`course`
    /// ≥ 0 — его выдаёт LocationFilter). Стоя — nil: водитель может поехать в
    /// любую сторону, и маршрут с разворотом там честен; курс, выдержанный у
    /// светофора, его бы отнял.
    nonisolated static func requestHeading(course: CLLocationDirection,
                                           speedKmh: Double) -> CLLocationDirection? {
        guard course >= 0, course.isFinite, speedKmh >= AppConfig.directionalMinSpeedKmh else { return nil }
        return course
    }

    /// Повторять ли запрос по курсу без курса. Сервер ответил отказом —
    /// да (NoSegment: попутной дороги в радиусе нет); запрос не дошёл — нет:
    /// второй ждал бы тот же таймаут.
    nonisolated static func retriesWithoutHeading(after error: Error) -> Bool {
        !isCancellation(error) && error as? RouteError != .noConnection
    }

    /// Запрос оборвали мы сами (сменили цель, «Отмена»), а не сеть.
    nonisolated static func isCancellation(_ error: Error) -> Bool {
        if case APIClient.Failure.transport(let inner) = error { return isCancellation(inner) }
        return error is CancellationError || (error as? URLError)?.code == .cancelled
    }

    /// Откат маршрута в дневную сводку: таймаут отдельно от прочего; отмена и
    /// отказ без сети — не откат (`FailureTally.counts`).
    nonisolated static func noteTransportFailure(_ error: Error) {
        let blame = ServerHealth.blame(error)
        FailureTally.shared.note(blame == .timeout ? .routeTimeout : .routeError, after: error)
    }

    /// Чем считать сбой запроса к OSRM: отмена остаётся отменой, остальное —
    /// «запрос не дошёл». До 76 отмена уходила как `noConnection`.
    nonisolated static func transportFailure(_ error: Error) -> Error {
        isCancellation(error) ? CancellationError() : RouteError.noConnection
    }

    /// Пробовать ли свой граф трасс после сбоя сервера: после отмены — нет;
    /// сервер ответил «пути нет» — граф трасс знает не больше.
    nonisolated static func fallsBackOffline(after error: Error, taskCancelled: Bool) -> Bool {
        !taskCancelled && !isCancellation(error) && error as? RouteError != .noRoute
    }

    /// Ход по линии для RerouteGate (20.9): курс ветки, которую выбрала
    /// проекция (`segment` — её сегмент), против нашего курса.
    nonisolated static func routeHeading(along: CLLocationDistance, segment: Int, pts: [MKMapPoint],
                                         course: CLLocationDirection,
                                         speedKmh: Double) -> RerouteGate.Heading {
        RerouteGate.Heading(along: along,
                            against: RerouteGate.isAgainst(course: course, speedKmh: speedKmh,
                                                           routeCourse: segmentCourse(pts, at: segment)))
    }

    /// Направление сегмента `index` (0–360°) — по сетке MKMapPoint, как у
    /// штрафа встречным сегментам: Меркатор углы сохраняет. Сегмент нулевой
    /// длины (повтор точки) направления не имеет — берём соседний.
    nonisolated static func segmentCourse(_ pts: [MKMapPoint], at index: Int) -> CLLocationDirection? {
        guard index >= 0, index + 1 < pts.count else { return nil }
        if let course = mercatorBearing(pts[index], pts[index + 1]) { return course }
        for i in (index + 1)..<(pts.count - 1) {
            if let course = mercatorBearing(pts[i], pts[i + 1]) { return course }
        }
        for i in stride(from: index - 1, through: 0, by: -1) {
            if let course = mercatorBearing(pts[i], pts[i + 1]) { return course }
        }
        return nil
    }

    nonisolated static func cumulative(of pts: [MKMapPoint]) -> [CLLocationDistance] {
        guard !pts.isEmpty else { return [] }
        var cum = [CLLocationDistance](repeating: 0, count: pts.count)
        for i in 1..<pts.count { cum[i] = cum[i - 1] + pts[i - 1].distance(to: pts[i]) }
        return cum
    }

    /// Проекция точки на маршрут: (пройдено от старта, отклонение от линии).
    /// `hint` — индекс сегмента с прошлого раза: обычно машина рядом, полный перебор не нужен.
    /// `allowFullScan` — разрешён ли полный перебор при большом отклонении:
    /// пока водитель едет по дублёру, полный перебор всех сегментов шёл каждый
    /// тик (десятки тысяч операций в секунду минутами) — а отклонению для
    /// логики перестроения достаточно оконной оценки, точный индекс нужен реже.
    nonisolated static func project(_ p: MKMapPoint, onto pts: [MKMapPoint],
                                    cum: [CLLocationDistance],
                                    hint: inout Int,
                                    allowFullScan: Bool = true,
                                    course: CLLocationDirection = -1,
                                    forceFullScan: Bool = false)
    -> (along: CLLocationDistance, deviation: CLLocationDistance) {
        let n = pts.count
        guard n >= 2, cum.count == n else { return (0, .greatestFiniteMagnitude) }

        // Выбираем не просто ближайший сегмент, а согласованный с курсом:
        // встречный получает надбавку к расстоянию. Возвращаем при этом
        // ИСТИННОЕ отклонение, а не оценку с надбавкой, — на нём стоит решение
        // о перестроении маршрута.
        func scan(_ range: Range<Int>) -> (Int, Double, CLLocationDistance) {
            var bestIndex = range.lowerBound
            var bestT = 0.0
            var bestScore = Double.greatestFiniteMagnitude
            var bestDist = Double.greatestFiniteMagnitude
            for i in range {
                let (closest, t) = closestPoint(p, pts[i], pts[i + 1])
                let d = p.distance(to: closest)
                let score = d + wrongWayPenalty(from: pts[i], to: pts[i + 1], course: course)
                if score < bestScore {
                    bestScore = score; bestDist = d; bestIndex = i; bestT = t
                }
            }
            return (bestIndex, bestT, bestDist)
        }

        // Окно вокруг прошлой позиции — в МЕТРАХ по кумулятиву, а не в
        // вершинах: у полилинии OSRM их плотность на прямой и в повороте
        // отличается на порядок, и «сорок вершин» означало то сто метров, то
        // три километра (docs/plan_algorithms.md, А1).
        // Назад — от начала сегмента подсказки, вперёд — от его КОНЦА (20.9):
        // машина где-то на нём, и окно вперёд обязано начинаться за ней.
        // От начала сегмент длиннее окна (прямая трассы, 400+ м между
        // узлами) не пускал в окно следующий: за его концом отклонение росло
        // до 200 м, пока не включится полный перебор, — и снос 20.6 (50 м
        // четыре фикса) перестраивал маршрут посреди ровной трассы.
        let anchor = cum[min(max(hint, 0), n - 1)]
        let anchorEnd = cum[min(max(hint, 0) + 1, n - 1)]
        let lo = max(0, lowerBound(cum, anchor - AppConfig.routeProjectBackMeters) - 1)
        let hi = min(n - 1, max(lo + 1,
                                lowerBound(cum, anchorEnd + AppConfig.routeProjectAheadMeters)))
        var (index, t, deviation) = scan(lo..<hi)
        // Далеко от окна — полный перебор: так маршрут ловится заново после
        // объезда. Курс участвует и здесь, иначе перебор сам и притягивал бы
        // точку на обратную ветку.
        if forceFullScan || (deviation > 200 && allowFullScan) {
            (index, t, deviation) = scan(0..<(n - 1))
        }
        hint = index

        let along = cum[index] + t * pts[index].distance(to: pts[index + 1])
        return (along, deviation)
    }

    /// Первый индекс, у которого `cum[i] >= value`. Кумулятив отсортирован,
    /// поэтому двоичный поиск: линейный проход по нему на каждом тике — это то
    /// самое, от чего кумулятив когда-то и завели.
    nonisolated private static func lowerBound(_ cum: [CLLocationDistance],
                                               _ value: CLLocationDistance) -> Int {
        var lo = 0, hi = cum.count
        while lo < hi {
            let mid = (lo + hi) / 2
            if cum[mid] < value { lo = mid + 1 } else { hi = mid }
        }
        return lo
    }

    /// Надбавка сегменту, идущему против нашего курса. `-1` — курса нет, и
    /// тогда никакой надбавки: недостоверный курс не вправе двигать прогресс.
    nonisolated private static func wrongWayPenalty(from a: MKMapPoint, to b: MKMapPoint,
                                                    course: CLLocationDirection)
    -> CLLocationDistance {
        guard course >= 0, let bearing = mercatorBearing(a, b) else { return 0 }
        var diff = abs(bearing - course).truncatingRemainder(dividingBy: 360)
        if diff > 180 { diff = 360 - diff }
        return diff > 90 ? AppConfig.routeWrongWayPenaltyMeters : 0
    }

    /// Направление A→B по сетке MKMapPoint (0–360°, север — минус y); nil —
    /// точки совпали.
    nonisolated private static func mercatorBearing(_ a: MKMapPoint, _ b: MKMapPoint) -> CLLocationDirection? {
        let dx = b.x - a.x, dy = b.y - a.y
        guard dx != 0 || dy != 0 else { return nil }
        return (atan2(dx, -dy) * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
    }

    /// Ближайшая точка на сегменте AB к точке P + параметр t (0…1).
    nonisolated private static func closestPoint(_ p: MKMapPoint, _ a: MKMapPoint, _ b: MKMapPoint) -> (MKMapPoint, Double) {
        let dx = b.x - a.x, dy = b.y - a.y
        let len2 = dx * dx + dy * dy
        if len2 == 0 { return (a, 0) }
        let t = max(0, min(1, ((p.x - a.x) * dx + (p.y - a.y) * dy) / len2))
        return (MKMapPoint(x: a.x + t * dx, y: a.y + t * dy), t)
    }
}
