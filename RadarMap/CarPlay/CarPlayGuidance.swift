//
//  CarPlayGuidance.swift
//  RadarMap
//
//  Ведение по маршруту на языке CarPlay: навигационная сессия, карточка
//  манёвра, время в пути, полосы и камеры.
//
//  До 10.10.2026 манёвр рисовался только своим SwiftUI-баннером поверх карты.
//  Пока на экране машины наше приложение, разницы почти нет; но стоит
//  водителю открыть музыку — и ни поворота, ни камеры: системные баннеры
//  CarPlay кормятся только из CPNavigationSession и CPNavigationAlert, а их не
//  было. Приборка и проекция на стекло тоже берут манёвр только отсюда.
//
//  Здесь — только пересказ состояния RouteService и LocationService. Решения
//  «когда предупреждать» остаются в конвейере оповещений: камера, о которой
//  здесь говорится, — та же, о которой уже говорит док.
//
// lint:allow-file R6 временно: UIKit-рисунок CarPlay (UIColor .white/.black), остальные правила действуют

import CarPlay
import MapKit
import UIKit
import os

/// Перевод нашего маршрута в типы CarPlay. Без UIKit-состояния — тестируется.
nonisolated enum CarPlayGuidanceMapping {

    /// Начинать ли сессию, пока наш экран машины в фоне. Старая цель,
    /// висевшая уже при подключении (автостарт поездки), ведение у другого
    /// навигатора не забирает (D1, 20.10) — и перестроение к ней тоже. Цель,
    /// появившаяся после подключения, — это водитель: построил маршрут на
    /// телефоне или приложение поднялось после выгрузки и вернуло его (18.12:
    /// iOS выгрузила RadarMap в 19:09, маршрут вернулся через 7 с после
    /// подключения, и до 19:25 на плитке стояли «Дом / Работа» вместо манёвра).
    static func mayStartInBackground(destinationAtConnect: CLLocationCoordinate2D?,
                                     destination: CLLocationCoordinate2D?) -> Bool {
        guard let destination else { return false }
        guard let before = destinationAtConnect else { return true }
        return GeoMath.fastDistance(before.latitude, before.longitude, destination.latitude, destination.longitude)
            >= AppConfig.carPlaySameDestinationMeters
    }

    /// Варианты фразы манёвра для карточки машины, от полной к короткой.
    /// CarPlay берёт первый, что помещается; без короткого узкая карточка
    /// оставалась пустой. С заглавной буквы — это подпись, а не продолжение
    /// фразы голоса.
    ///
    /// Край без полос OSRM («…, левый ряд») — в каждом варианте, кроме
    /// последнего запасного: в узкой карточке край важнее улицы, и «Поверните
    /// налево, левый ряд» идёт раньше полной фразы без края (20.3 — на месте
    /// схемы развязки владелец просил «с какого края повернуть»).
    static func instructionVariants(text: String, shortText: String?,
                                    advice: LaneAdvice.Advice? = nil) -> [String] {
        var result: [String] = []
        func add(_ variant: String) {
            let trimmed = variant.trimmingCharacters(in: .whitespaces)
            guard !trimmed.isEmpty else { return }
            let capitalized = trimmed.prefix(1).uppercased() + trimmed.dropFirst()
            if !result.contains(capitalized) { result.append(capitalized) }
        }
        let plain = [text, shortText].compactMap { $0 }
        for variant in plain { add(LaneAdvice.instruction(variant, advice: advice)) }
        if let last = plain.last { add(last) }
        return result.isEmpty ? [text] : result
    }

    /// Расстояние до МАНЁВРА (карточка поворота и баннер поверх чужого
    /// приложения). Система печатает Measurement в ТОЙ единице, в которой его
    /// дали, — карточка манёвра средним стилем (`_CPSFormattedDistanceWithMediumUnit`
    /// в CarPlaySupport: «120 m», «120 м»). От километра — километры с десятой
    /// (дальше сотни — целые), ближе — метры, кратные десяти: «47 м» за рулём
    /// не читается точнее, чем «50 м». От километра — ровно то же число, что
    /// у панели прибытия (`tripDistance`).
    static func distance(meters: Double) -> Measurement<UnitLength> {
        let meters = max(0, meters)
        // Порог — по уже округлённому: 995–999 м округлялись в «1000 м»
        // (QA 05.11), а водитель должен увидеть «1 км» и сразу «990 м».
        let tens = (meters / 10).rounded() * 10
        guard tens >= 1000 else { return Measurement(value: tens, unit: CarPlayUnits.meters()) }
        return Measurement(value: kilometers(max(1000, meters)), unit: CarPlayUnits.kilometers())
    }

    /// Остаток ПОЕЗДКИ (панель прибытия «08:29 · 1 мин · 0,8 км» и карточки
    /// выбора маршрута) — всегда в километрах.
    ///
    /// Панель прибытия печатает иначе, чем карточка манёвра: число — своим
    /// NumberFormatter (десятая до сотни, дальше целые), а единицу —
    /// `MeasurementFormatter.string(from: unit)` КОРОТКИМ стилем
    /// (`_CPSFormattedDistanceSepartedShortUnit`, CarPlaySupport iOS 26.2).
    /// Для километров это «km»/«км» во всех языках, а для метров — длинное
    /// слово: «meter» в en_US (поездка 21.10: «780 meter» под карточкой
    /// «120 m»; 11.10 — «12,834 meter»), «metr» в узбекском, «Meter» в
    /// немецком. Печатает система по языку ТЕЛЕФОНА, не приложения, — так что
    /// единственная единица, короткая везде, — километр. Ближе километра —
    /// «0,8 км»; ненулевой остаток не показываем нулём, пока не приехали.
    static func tripDistance(meters: Double) -> Measurement<UnitLength> {
        let meters = max(0, meters)
        guard meters > 0 else { return Measurement(value: 0, unit: CarPlayUnits.kilometers()) }
        return Measurement(value: max(0.1, kilometers(meters)), unit: CarPlayUnits.kilometers())
    }

    /// Километры так, как их напечатает CarPlay: десятая до сотни, дальше
    /// целые — округляем сами, чтобы на экран шло то, что проверено тестом.
    private static func kilometers(_ meters: Double) -> Double {
        let km = meters / 1000
        return km >= 100 ? km.rounded() : (km * 10).rounded() / 10
    }

    /// Угол стрелки полосы, градусы: 0 — прямо, минус — влево, плюс — вправо.
    static func laneAngle(_ arrow: LaneArrow) -> Double {
        switch arrow {
        case .straight:     return 0
        case .slightLeft:   return -45
        case .left:         return -90
        case .sharpLeft:    return -135
        case .uturn:        return -180
        case .slightRight:  return 45
        case .right:        return 90
        case .sharpRight:   return 135
        case .mergeToLeft:  return -30
        case .mergeToRight: return 30
        }
    }

    /// Полоса для CarPlay: все стрелки, подсвеченная — та, что ведёт по
    /// маршруту (её нет у неподходящей полосы).
    struct Lane: Equatable {
        let angles: [Double]
        let highlighted: Double?
    }

    /// Ряд полос. Подсвеченный угол не входит в `angles` — так требует CPLane.
    static func lanes(_ hints: [LaneHint], kind: ManeuverKind?) -> [Lane] {
        hints.map { hint in
            let all = uniqued(hint.arrows.map(laneAngle))
            guard hint.isValid else { return Lane(angles: all, highlighted: nil) }
            let main = laneAngle(hint.primaryArrow(for: kind))
            return Lane(angles: all.filter { $0 != main }, highlighted: main)
        }
    }

    /// Ряд полос имеет смысл, только если есть и куда ехать, и что отличать:
    /// все полосы годятся — подсказка пустая.
    static func isUseful(_ lanes: [Lane]) -> Bool {
        lanes.contains { $0.highlighted != nil } && lanes.contains { $0.highlighted == nil }
    }

    static func maneuverType(_ kind: ManeuverKind?) -> CPManeuverType {
        switch kind {
        case .straight:    return .straightAhead
        case .slightLeft:  return .slightLeftTurn
        case .left:        return .leftTurn
        case .sharpLeft:   return .sharpLeftTurn
        case .uturn:       return .uTurn
        case .slightRight: return .slightRightTurn
        case .right:       return .rightTurn
        case .sharpRight:  return .sharpRightTurn
        case .roundabout:  return .enterRoundabout
        case .arrive:      return .arriveAtDestination
        case nil:          return .noTurn
        }
    }

    // MARK: - Метаданные для приборки и проекции (CarPlayNavigationMetadata)

    /// Тип перекрёстка: кольцо или обычный. Поле, без которого машина с
    /// приборкой рисовала карточку манёвра пустой (2.2.4–2.2.7).
    static func junctionType(_ kind: ManeuverKind?) -> CPJunctionType {
        kind == .roundabout ? .roundabout : .intersection
    }

    /// Угол съезда, градусы: 0 — прямо, минус — влево (то же соглашение, что
    /// у полос). nil — манёвр не поворот (прибытие) или тип неизвестен.
    static func exitAngle(_ kind: ManeuverKind?) -> Double? {
        switch kind {
        case .straight:    return 0
        case .slightLeft:  return -45
        case .left:        return -90
        case .sharpLeft:   return -135
        case .uturn:       return -180
        case .slightRight: return 45
        case .right:       return 90
        case .sharpRight:  return 135
        case .roundabout, .arrive, nil: return nil
        }
    }

    /// Состояние манёвра по мере подъезда — как у встроенных навигаторов:
    /// «едем» вдали, «готовься» на подходе, «выполняй» у самого поворота.
    /// Новый манёвр первые метры — «начальный». `previous` — что ушло в
    /// машину для этого же манёвра: назад к прежнему состоянию — только за
    /// полосой `carPlayManeuverStateHysteresisMeters` (QA 05.11: стоя на
    /// красном в 48–53 м от поворота приборка прыгала «выполняй ↔ готовься»).
    static func maneuverState(distance: Double, sinceShown: TimeInterval,
                              previous: CPManeuverState? = nil) -> CPManeuverState {
        let band = AppConfig.carPlayManeuverStateHysteresisMeters
        let holdsExecute = previous == .execute
        let holdsPrepare = holdsExecute || previous == .prepare
        if distance <= AppConfig.carPlayManeuverExecuteMeters + (holdsExecute ? band : 0) { return .execute }
        if distance <= AppConfig.carPlayManeuverPrepareMeters + (holdsPrepare ? band : 0) { return .prepare }
        if sinceShown < AppConfig.carPlayManeuverInitialSeconds { return .initial }
        return .continue
    }

    /// Время до манёвра — долей оставшегося времени: скорость по маршруту
    /// известна только целиком, а доля пути — честная оценка без выдумки.
    static func timeToManeuver(stepDistance: Double, remainingDistance: Double,
                               remainingTime: Double) -> Double {
        guard remainingDistance > 0, remainingTime > 0 else { return 0 }
        return remainingTime * min(1, max(0, stepDistance / remainingDistance))
    }

    /// Пора ли слать новую оценку в машину. Каждое обновление — сообщение на
    /// головное устройство: шлём, когда цифра на экране правда сменится
    /// (шаг 10 м вблизи, 5 % вдали) или раз в несколько секунд на стоянке.
    /// Слать ли оценки всей поездки (панель «22:02 · 21 min»). Повод — смена
    /// минуты прибытия, минуты на часах (остаток считается от неё —
    /// ArrivalClock.secondsUntil, не больше одного лишнего сообщения в
    /// минуту), строки камеры или шаг расстояния; но не в последние секунды
    /// минуты (ArrivalClock.carMaySend) — тогда в начале следующей.
    enum TripSend: Equatable { case now, at(Date), no }

    /// Почему мы сами закрыли сессию.
    enum OwnCancel: Equatable, Sendable { case preview, restart, tripEnded }

    /// Отзвук нашей отмены ради списка. По заголовку `mapTemplateDidCancelNavigation`
    /// отзвука быть не должно; окно — страховка, пока журнал с устройства этого не
    /// подтвердит: отзвук снял бы маршрут сразу после закрытия списка. Только отмена
    /// ради списка и только один раз: настоящая отмена приходит единожды, и фильтр,
    /// съевший её, оставил бы мёртвую сессию — телефон говорил бы повороты поверх
    /// чужого навигатора. Конец поездки и `restartSession` окна не открывают.
    struct PreviewCancelEcho: Equatable, Sendable {
        private(set) var cancelledAt: Date?

        mutating func note(_ reason: OwnCancel, now: Date) {
            cancelledAt = reason == .preview ? now : nil
        }

        /// Это отзвук? Срабатывает один раз; после окна метки тоже нет.
        mutating func consume(now: Date, window: TimeInterval = AppConfig.carPlayOwnCancelEchoSeconds) -> Bool {
            guard let at = cancelledAt else { return false }
            cancelledAt = nil
            let since = now.timeIntervalSince(at)
            return since >= 0 && since < window
        }
    }

    static func tripSend(due: Bool, now: Date) -> TripSend {
        guard due else { return .no }
        return ArrivalClock.carMaySend(now: now) ? .now : .at(ArrivalClock.nextCarSend(after: now))
    }

    static func shouldUpdate(previous: Double?, current: Double, elapsed: TimeInterval,
                             maxInterval: TimeInterval = AppConfig.carPlayEstimateMaxInterval) -> Bool {
        guard let previous else { return true }
        if elapsed >= maxInterval { return true }
        return abs(previous - current) >= max(AppConfig.carPlayEstimateMinStepMeters, previous * 0.05)
    }

    private static func uniqued(_ values: [Double]) -> [Double] {
        var seen = Set<Double>()
        return values.filter { seen.insert($0).inserted }
    }
}

/// Навигационная сессия CarPlay поверх RouteService. Живёт столько же,
/// сколько подключение к машине.
@MainActor
final class CarPlayGuidance {
    /// Снос без прыжка на актор — тот же обход бага рантайма, что у моделей.
    nonisolated deinit {}

    private weak var template: CPMapTemplate?
    private let model: CarPlayMapModel
    private var session: CPNavigationSession?
    private var trip: CPTrip?
    private var tripDestination: CLLocationCoordinate2D?
    private var maneuver: CPManeuver?
    /// Что ушло в `upcomingManeuvers`: манёвр и, если есть, ряд полос под ним.
    private var upcoming: [CPManeuver] = []
    private var maneuverStep: RouteStep?
    /// CPManeuver держит связанные полосы ссылкой `assign` (не удерживает):
    /// отпустить ряд, пока на него смотрит ещё живой манёвр, значит оставить
    /// машине висячий указатель. Поэтому все ряды сессии живут до её конца.
    private var laneGuidances: [CPLaneGuidance] = []
    private var sentStepDistance: Double?
    private var sentStepTime = Date.distantPast
    private var sentTripDistance: Double?
    private var sentTripTime = Date.distantPast
    /// Минута прибытия, ушедшая в оценки поездки и манёвра (37): стоя в пробке
    /// расстояние не меняется, а прибытие едет — без этого машина отставала
    /// от телефона, пока не тронемся.
    private var sentTripArrival: Date?
    private var sentStepArrival: Date?
    /// Минута часов, от которой ушёл остаток поездки (ArrivalClock.clockMinute).
    private var sentTripClock: Date?
    /// Линия маршрута последних оценок: перестроение к той же цели — новая
    /// линия, и её расстояние уходит сразу, а не через 30 с.
    private var sentRouteLine: ObjectIdentifier?
    /// Отложенная отправка оценок поездки (конец минуты, ArrivalClock.carMaySend).
    private var deferredTrip: Task<Void, Never>?
    /// Строка «📷 400 м» в оценках поездки (iOS 27), что ушла последней.
    private var sentCameraDetail: String?
    /// Баннеры поверх карты — общая очередь подключения (CarPlayBanners).
    private weak var banners: CarPlayBanners?
    /// Камера впереди — системным баннером, на нашем экране тоже.
    private let cameraBanner = CarPlayCameraBanner()
    /// Когда показан текущий манёвр — для состояния «начальный».
    private var maneuverShownAt = Date.distantPast
    /// Метаданные для приборки и HUD (настройка «Манёвры на приборке и HUD»,
    /// 26.4) — ровно то, что ответили системе для ТЕКУЩЕЙ сессии. Система
    /// спрашивает `mapTemplateShouldProvideNavigationMetadata` только внутри
    /// `startNavigationSession` (дизассемблер CarPlay.framework, iOS 26.2:
    /// единственный вызов — в `-[CPMapTemplate startNavigationSessionForTrip:]`,
    /// ответ уходит в `setSendsNavigationMetadata:` сессии и поездки), так что
    /// карточка и состояние манёвра читают этот снимок, а не живую
    /// настройку: иначе после переключения ряд полос ушёл бы в сессию,
    /// которая шлёт метаданные (25.H2).
    private(set) var sessionMetadata = AppConfig.carPlayNavigationMetadata
    private var sentManeuverState: CPManeuverState?
    /// Ведение на паузе: «Перестраиваю маршрут» (.rerouting) или «Нет сигнала
    /// GPS» (.locating, iOS 27) — CarPlayGuidancePause. Плашка «Нет сигнала
    /// GPS» на нашей карте при паузе поиска сигнала уступает карточке системы.
    private var pause: CarPlayGuidancePause.Reason? {
        didSet {
            let locating = pause == .locating
            if model.isLocatingPaused != locating { model.isLocatingPaused = locating }
        }
    }
    /// Панель «…» плашки прибытия (iOS 27) — ставит делегат сцены.
    var optionsPanel: CarPlayOptionsPanel?
    /// Сессия началась или кончилась — ставит делегат сцены.
    var onSessionChanged: (() -> Void)?
    /// Панель «…» сейчас есть у идущей сессии: «Завершить маршрут» и камеры
    /// впереди живут в ней, и сетка «Куда» их не повторяет.
    var hasOptionsPanel: Bool {
        guard #available(iOS 27.0, *) else { return false }
        return session?.optionsPanel != nil
    }
    private var generation = 0
    /// Наше приложение на экране машины. От этого зависит, как долго висит
    /// баннер камеры: на нашем экране — весь подъезд, поверх чужого
    /// приложения — уведомление на несколько секунд. Изначально «нет»: сцена
    /// может подключиться в фоне и так и не стать активной, а
    /// `sceneDidBecomeActive` ставит «да» сам.
    var isOnScreen = false
    /// Можно ли начинать сессию навигации: ведение, подключённое в фоне,
    /// начинает её только при ведении, шедшем уже при подключении.
    var mayStartSession = true
    /// Цель маршрута в момент подключения (nil — маршрута не было):
    /// `mayStartInBackground` сравнивает с ней.
    var destinationAtConnect: CLLocationCoordinate2D?

    private var env: AppEnvironment { .shared }

    init(model: CarPlayMapModel) {
        self.model = model
    }

    func attach(to template: CPMapTemplate, banners: CarPlayBanners) {
        self.template = template
        self.banners = banners
        cameraBanner.prepare()
        generation &+= 1
        observe()
    }

    /// Водитель ушёл с нашего экрана (главный экран машины, музыка) или
    /// вернулся: манёвр и оценки — заново. Плитка инструкций на главном
    /// экране рисует то, что сессия прислала ПОСЛЕДНИМ (carplay12: на главном
    /// экране «Дом / Работа» при живом маршруте).
    ///
    /// Навигацию забрала система (другой навигатор) — маршрут остаётся, а
    /// ведение уступлено (Р8, NavigationFlow.Yield): сессии по этому маршруту
    /// нет, манёвры молчат. Открытие RadarMap на экране машины ведение назад
    /// НЕ забирает (сценарий D1, 20.10: открыл ради «Радар!» — и Яндекс
    /// остался без ведения); вернут его новый маршрут или поездка.
    func refresh(reason: String) {
        Log.carplay.notice("ведение заново (\(reason, privacy: .public)): маршрут \(self.env.route.isActive, privacy: .public), сессия \(self.session != nil, privacy: .public), манёвр \(self.maneuver != nil, privacy: .public)")
        guard template != nil else { return }
        sentStepDistance = nil
        sentTripDistance = nil
        if let session, !upcoming.isEmpty {
            session.upcomingManeuvers = upcoming
        }
        // Запускает сессию, если её нет, и шлёт оценки (сброшены выше).
        sync()
    }

    /// Водитель открыл выбор маршрута поверх ведения: сессию закрыть ДО показа
    /// списка, а не следующим пересчётом — выбор показывается только без
    /// сессии (как и при «Куда» на стоянке). Новая сессия к той же цели
    /// начнётся сама, когда список закроют (`sync`).
    func yieldToPreview() {
        if let session { dropSession(.cancel, session, reason: .preview) }
    }

    /// Отмена навигации только что — отзвук нашей отмены ради списка?
    func consumePreviewCancelEcho(now: Date = Date()) -> Bool {
        previewCancelEcho.consume(now: now)
    }
    private var previewCancelEcho = CarPlayGuidanceMapping.PreviewCancelEcho()

    /// Навигацию забрала система: сессии нет, и для ЭТОЙ цели её не
    /// перезапускаем — иначе шаблон и система дрались бы за экран до конца
    /// маршрута. Маршрут остаётся (Р8): линия и время на карте, манёвры
    /// молчат. Ведение вернут новый маршрут, поездка, отключение машины,
    /// прибытие или потолок по времени (NavigationFlow.Yield).
    func systemCancelled() {
        // Уступка — ДО сброса сессии: сброс трогает наблюдаемое состояние, и
        // пересчёт по нему не должен успеть начать сессию заново.
        env.yieldGuidance()
        // Сессию закрыла сама система — свои вызовы ей уже не нужны.
        dropSession(.none)
    }

    /// Сессию, начатую, пока корень не был на экране машины (подключение в
    /// фоне), начать заново на показанном корне: в фоне хост мог её и не
    /// принять (2.2.3 — «No active map template found»). Один раз за
    /// подключение; без маршрута — просто обновить.
    func restartSession(reason: String) {
        guard let session else { return refresh(reason: reason) }
        Log.carplay.notice("сессия заново: \(reason, privacy: .public)")
        dropSession(.cancel, session, reason: .restart)
        sync()
    }

    /// Машина отключилась: сессия уходит вместе с шаблоном, держать нечего.
    func detach() {
        generation &+= 1
        // Шаблон уходит вместе с машиной — говорить сессии нечего и некому.
        dropSession(.none)
        template = nil
        banners = nil
        endPending = false
        cameraBanner.reset()
        themed = nil
    }

    /// Карточка манёвра — синяя, как на телефоне (`Theme.accentFill`,
    /// вариант А «Синий навигатор»), днём и ночью: один цвет «куда я еду» на
    /// обоих экранах.
    ///
    /// До 21.10 карточка в машине была чёрной (снимки владельца 63–64), хотя
    /// шаблону ставился синий `accentFill`. Причина — проверка контраста
    /// (CPMapTemplate.h: «если цвет не проходит, берётся системный»), и она
    /// строже, чем казалось: замер 21.10 — сеттеры CPManeuver и CPMapTemplate
    /// принимают фон только при контрасте с белым от 7:1, а у `accentFill`
    /// 5,4:1. Теперь — свой, более тёмный синий (`carPlayCardFillUIColor`,
    /// 7,2:1, один на обе темы), и стоит ещё и на каждом манёвре
    /// (`CPManeuver.cardBackgroundColor`, iOS 15.4 — он старше цвета шаблона).
    func applyTheme(daylight: Bool) {
        template?.guidanceBackgroundColor = Self.cardColor
    }

    /// Фон карточки манёвра: синий `Theme.carPlayCardFillUIColor` с
    /// контрастом к белому от 7:1 — иначе CarPlay подменяет
    /// его системным (замер 21.10, CarPlayGuidanceTests).
    static var cardColor: UIColor { Theme.carPlayCardFillUIColor }

    /// Белая ли стрелка на фоне `card` в теме машины `dark`: фон берётся в
    /// той же теме, в какой его нарисует машина, и стрелка — того цвета
    /// (белый или чёрный), что даёт больший контраст. На синей карточке —
    /// белая в обеих темах; окажись фон светлым (системный днём) — чёрная, а
    /// не белая на белом.
    static func whiteArrow(on card: UIColor, dark: Bool) -> Bool {
        let luminance = relativeLuminance(card, dark: dark)
        // Контраст с белым (1.05 / (L + 0.05)) против контраста с чёрным
        // ((L + 0.05) / 0.05) — WCAG, тот же, что в PaletteTests.
        return 1.05 / (luminance + 0.05) >= (luminance + 0.05) / 0.05
    }

    /// Цвет фона так, как его разрешит машина в своей теме, — «#2563D9».
    /// Для журнала: что именно ушло в машину.
    static func hex(_ color: UIColor, dark: Bool) -> String {
        let (r, g, b) = components(color, dark: dark)
        return String(format: "#%02X%02X%02X", Int((r * 255).rounded()), Int((g * 255).rounded()),
                      Int((b * 255).rounded()))
    }

    private static func components(_ color: UIColor, dark: Bool) -> (CGFloat, CGFloat, CGFloat) {
        let resolved = color.resolvedColor(with: UITraitCollection(userInterfaceStyle: dark ? .dark : .light))
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        resolved.getRed(&r, green: &g, blue: &b, alpha: &a)
        return (r, g, b)
    }

    private static func relativeLuminance(_ color: UIColor, dark: Bool) -> Double {
        let (r, g, b) = components(color, dark: dark)
        func channel(_ c: CGFloat) -> Double {
            let v = Double(min(1, max(0, c)))
            return v <= 0.03928 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }

    // MARK: - Наблюдение

    private func observe() {
        let generation = generation
        withObservationTracking {
            sync()
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.generation == generation else { return }
                self.observe()
            }
        }
    }

    /// Тема, под которую нарисованы стрелки: своя карточка (день/ночь
    /// приложения) и баннеры с плиткой приборки (тема машины).
    private var themed: ArrowTheme?
    private struct ArrowTheme: Equatable {
        let daylight: Bool
        let carDark: Bool?
    }

    private func sync() {
        guard let template else { return }
        let theme = ArrowTheme(daylight: model.isDaylight, carDark: model.carIsDark)
        if themed != theme {
            themed = theme
            applyTheme(daylight: model.isDaylight)
            // Стрелка красится под фон карточки — сменился фон, пересобираем.
            maneuverStep = nil
        }
        let route = env.route
        // Выбор маршрута на экране: сессия — только после «Поехали» (так
        // устроен CarPlay: предпросмотр, затем startNavigationSession). Старое
        // ведение к прежней цели при этом заканчиваем: маршрут уже другой.
        if model.isPreviewing {
            if let session { dropSession(.cancel, session, reason: .preview) }
            updateCameraBanner()
            return
        }
        // Новый маршрут (Siri, «Куда», вариант, перестроение) — другой объект
        // линии: отмена системы к нему не относится, это решение водителя.
        let yielded = env.guidanceYielded()
        // Ведём только в поездке (NavigationFlow): маршрут без поездки — это
        // выбор с «Поехали», и на телефоне, и здесь. До 12.10 машина вела по
        // любому маршруту — после «Стоп» и под «Поехали» на телефоне. Ведение
        // уступлено (Р8) — сессии по этому маршруту нет, маршрут на карте остаётся.
        let phase = NavigationFlow.phase(hasRoute: route.isActive, isTripActive: env.location.isTripActive)
        let guides = NavigationFlow.carGuides(phase: phase, choosing: model.isPreviewing, yielded: yielded)
            && route.destinationCoordinate != nil
        if guides, let destination = route.destinationCoordinate {
            let metadataChanged = Self.metadataNeedsNewSession(
                hasSession: session != nil, sessionMetadata: sessionMetadata,
                wanted: env.settings.carPlayNavigationMetadata)
            if metadataChanged {
                Log.carplay.notice("метаданные приборки переключены (\(self.env.settings.carPlayNavigationMetadata ? "вкл" : "выкл", privacy: .public)) — сессия заново")
            }
            let fresh = CarPlayGuidanceMapping.mayStartInBackground(destinationAtConnect: destinationAtConnect,
                                                                    destination: destination)
            if mayStartSession || session != nil || fresh,
               session == nil || metadataChanged || tripDestination.map({ !Self.same($0, destination) }) ?? true {
                start(on: template, to: destination)
            }
            updatePause()
            if pause == nil { updateManeuver() }
            optionsPanel?.refresh()
            updateEstimates(on: template)
        } else if let session {
            // Маршрут снят или поездка кончилась: доехали (фаза arrived
            // телефона) — «завершить», иначе — «отменить». Разница видна
            // водителю: CarPlay по-разному прощается с поездкой.
            switch CarPlayArrival.sessionEnd(guides: guides, arrivedAt: route.lastArrival?.at, now: Date()) {
            case .keep:
                break
            case .finish:
                Log.carplay.notice("CarPlay: навигационная сессия завершена — прибыли (\(route.lastArrival?.reason.rawValue ?? "—", privacy: .public))")
                dropSession(.finish, session, reason: .tripEnded)
            case .cancel:
                Log.carplay.notice("CarPlay: навигационная сессия отменена — без прибытия")
                dropSession(.cancel, session, reason: .tripEnded)
            }
        }
        updateCameraBanner()
    }

    /// Как попрощаться с сессией: доехали, отменили или сказать уже нечего
    /// (сессию закрыла система, машина отключилась).
    private enum SessionEnd { case finish, cancel, none }

    /// Сбросить навигационную сессию — одно место вместо пяти копий
    /// (отчёт качества 22.10, раздел 5, п. 3). Порядок прежний: сперва
    /// попрощаться с поездкой, затем очистить её списки — потом забыть всё,
    /// что держалось ради этой сессии. Ряды полос (`laneGuidances`) уходят
    /// последними: манёвры держат их ссылкой `assign`.
    private func dropSession(_ end: SessionEnd, _ session: CPNavigationSession? = nil,
                             reason: CarPlayGuidanceMapping.OwnCancel = .tripEnded) {
        if let session {
            switch end {
            case .finish: session.finishTrip()
            case .cancel:
                previewCancelEcho.note(reason, now: Date())
                session.cancelTrip()
            case .none: break
            }
            session.upcomingManeuvers = []
            session.currentLaneGuidance = nil
        }
        self.session = nil
        onSessionChanged?()
        trip = nil
        maneuver = nil
        upcoming = []
        maneuverStep = nil
        laneGuidances = []
        pause = nil
        model.hasSystemGuidance = false
    }

    // MARK: - Пауза

    /// Пауза поиска сигнала — с iOS 27 (план 25.H1; сам `.locating` старше,
    /// но поведение на iOS 18–26 оставлено прежним).
    static var pausesForLocating: Bool {
        if #available(iOS 27.0, *) { return true }
        return false
    }

    /// Перестроение: старый поворот уже неверен — пауза с причиной, как у
    /// Mapbox. Нет сигнала (iOS 27): карточка не ведёт по застывшей точке.
    /// Снимает паузу новый манёвр (upcomingManeuvers), а если перестроить не
    /// удалось — прежний: карточка не застревает ни в одном исходе.
    private func updatePause() {
        guard let session else { return }
        let wanted = CarPlayGuidancePause.wanted(rerouting: env.route.isRerouting,
                                                 signalStale: env.location.isSignalStale,
                                                 hasManeuver: maneuver != nil,
                                                 locatingEnabled: Self.pausesForLocating,
                                                 building: env.route.isBuilding)
        switch CarPlayGuidancePause.step(current: pause, wanted: wanted) {
        case .none:
            return
        case .pause(.rerouting):
            pause = .rerouting
            session.pauseTrip(for: .rerouting, description: String(localized: "Перестраиваю маршрут"))
            Log.carplay.notice("ведение: пауза на перестроение")
        case .pause(.loading):
            pause = .loading
            session.pauseTrip(for: .loading, description: String(localized: "Строим маршрут…"))
            Log.carplay.notice("ведение: пауза на построение нового маршрута")
        case .pause(.locating):
            pause = .locating
            session.pauseTrip(for: .locating, description: String(localized: "Нет сигнала GPS"))
            Log.carplay.notice("ведение: пауза — нет сигнала GPS")
        case .resume:
            let was = pause
            pause = nil
            // Манёвр — заново: это и снимает паузу. Шага может и не быть
            // (последние метры) — тогда прежний список, иначе «нет сигнала»
            // висел бы при живом сигнале.
            maneuverStep = nil
            if env.route.nextStep == nil, !upcoming.isEmpty { session.upcomingManeuvers = upcoming }
            Log.carplay.notice("ведение: пауза снята (\(was == .locating ? "сигнал есть" : "перестроение закончено", privacy: .public))")
        }
    }

    // MARK: - Сессия

    private func start(on template: CPMapTemplate, to destination: CLLocationCoordinate2D) {
        if let session {
            session.upcomingManeuvers = []
            session.currentLaneGuidance = nil
            session.cancelTrip()
        }
        let route = env.route
        let from = env.location.currentCoordinate ?? destination
        let origin = MKMapItem(placemark: MKPlacemark(coordinate: from))
        let target = MKMapItem(placemark: MKPlacemark(coordinate: destination))
        target.name = route.destinationName.isEmpty ? nil : route.destinationName
        let summary = [route.distanceText, route.etaText].filter { !$0.isEmpty }.joined(separator: " · ")
        let choice = CPRouteChoice(summaryVariants: [summary.isEmpty ? route.destinationName : summary],
                                   additionalInformationVariants: [],
                                   selectionSummaryVariants: [])
        let trip = Self.makeTrip(origin: origin, destination: target, choices: [choice])
        self.trip = trip
        tripDestination = destination
        // Ответ на mapTemplateShouldProvideNavigationMetadata — система
        // спросит его прямо внутри startNavigationSession (делегат сцены
        // отдаёт `sessionMetadata`).
        sessionMetadata = env.settings.carPlayNavigationMetadata
        let started = template.startNavigationSession(for: trip)
        // Пока манёвра нет — «загружаю», а не пустая карточка (Руководство
        // CarPlay, стр. 47): снимает паузу первый же upcomingManeuvers.
        started.pauseTrip(for: .loading, description: nil)
        if #available(iOS 27.0, *) { started.optionsPanel = optionsPanel?.attach() }
        session = started
        onSessionChanged?()
        maneuver = nil
        upcoming = []
        maneuverStep = nil
        laneGuidances = []
        pause = nil
        sentStepDistance = nil
        sentTripDistance = nil
        model.hasSystemGuidance = true
        Log.carplay.notice("CarPlay: навигационная сессия начата, метаданные приборки \(self.sessionMetadata ? "вкл" : "выкл", privacy: .public)")
    }

    private func updateManeuver() {
        guard let session else { return }
        let step = env.route.nextStep
        guard step != maneuverStep else { return }
        maneuverStep = step
        sentStepDistance = nil
        guard let step else {
            // Маршрут ещё идёт, а следующего шага нет (пересчёт, последние
            // метры): прежний манёвр ОСТАЁТСЯ. Пустой список манёвров при живой
            // сессии машина читает как «ведения нет» — и плитка главного экрана
            // показывает «Дом / Работа» вместо поворота (carplay12, 12.10).
            // Манёвра ещё не было — сессия так и стоит на паузе «загружаю»
            // (start): пустой список Руководство CarPlay запрещает (стр. 47).
            if maneuver == nil { session.currentLaneGuidance = nil }
            Log.carplay.notice("манёвра нет — в машине остаётся прежний: \(self.maneuver != nil, privacy: .public)")
            return
        }
        let card = Self.card(for: step, carDark: model.carIsDark ?? !model.isDaylight,
                             metadata: sessionMetadata, limitSign: limitSign(for: step),
                             then: env.route.thenStep)
        let next = card.maneuver
        maneuverShownAt = Date()
        sentManeuverState = nil
        if let guidance = Self.laneGuidance(card.lanes, instructions: next.instructionVariants) {
            laneGuidances.append(guidance)
            session.add([guidance])
            next.linkedLaneGuidance = guidance
            session.currentLaneGuidance = guidance
        } else {
            session.currentLaneGuidance = nil
        }
        // Начальная оценка — в самом манёвре, как у Mapbox: карточка не ждёт
        // первого updateEstimates, чтобы показать расстояние до поворота.
        let distance = env.route.nextStepDistance
        next.initialTravelEstimates = Self.estimates(
            meters: distance,
            seconds: CarPlayGuidanceMapping.timeToManeuver(stepDistance: distance,
                                                           remainingDistance: env.route.remainingDistance,
                                                           remainingTime: env.route.arrivalSeconds()))
        let laneRow = card.laneRow
        // Улика на случай пустой карточки: что именно ушло в машину.
        let carDark = model.carIsDark ?? !model.isDaylight
        let background = next.cardBackgroundColor.map { Self.hex($0, dark: carDark) } ?? "системный"
        let arrow = Self.whiteArrow(on: Self.cardColor, dark: carDark) ? "белая" : "чёрная"
        Log.carplay.notice("манёвр в машину: вариантов \(next.instructionVariants.count, privacy: .public), первый \(next.instructionVariants.first?.count ?? 0, privacy: .public) симв., стрелка \(next.symbolImage != nil, privacy: .public) (\(arrow, privacy: .public)), фон карточки \(background, privacy: .public) (\(carDark ? "тёмная" : "светлая", privacy: .public) машина), полосы \(laneRow != nil, privacy: .public), край \(step.laneEdge?.rawValue ?? "-", privacy: .public), \(Int(distance), privacy: .public) м")
        maneuver = next
        upcoming = card.upcoming
        // Каждый манёвр, попадающий в upcomingManeuvers, сначала регистрируется
        // в сессии — ряд полос тоже: заголовок требует этого для ВСЕХ
        // элементов списка (CPNavigationSession.h, iOS 17.4+), а машина вправе
        // отвергнуть список целиком. Ряд уходит, только пока метаданные
        // выключены, так что приборка его вторым поворотом не прочтёт.
        session.add(upcoming)
        session.upcomingManeuvers = upcoming
    }

    /// Настройка «Манёвры на приборке и HUD» сменилась при живой сессии —
    /// нужна новая: система спрашивает о метаданных только при её начале, и
    /// иначе переключатель подействовал бы лишь на следующем маршруте.
    /// Без сессии — ничего: новая и так спросит.
    nonisolated static func metadataNeedsNewSession(hasSession: Bool, sessionMetadata: Bool,
                                                    wanted: Bool) -> Bool {
        hasSession && sessionMetadata != wanted
    }

    // MARK: - Карточка манёвра

    /// Что уходит в машину о манёвре: сам манёвр и, если есть, ряд полос
    /// вторым. Без сессии и состояния — тестируется (CarPlayGuidanceTests).
    struct Card {
        let maneuver: CPManeuver
        /// Ряд полос вторым «манёвром»; nil — полос OSRM нет или выбирать
        /// нечего. Край без полос — в тексте манёвра, картинкой не рисуется.
        let laneRow: CPManeuver?
        /// Полосы для CPLaneGuidance (метаданные приборки).
        let lanes: [CarPlayGuidanceMapping.Lane]
        /// Второй манёвр сразу за первым («Затем …», ManeuverThen, 29.G) —
        /// только когда ряда полос нет: место второго манёвра одно.
        var then: CPManeuver? = nil

        /// Что уходит в `upcomingManeuvers`: манёвр и под ним ряд полос или,
        /// без ряда, близкий второй манёвр. С метаданными ряда нет
        /// (`card(metadata:)`) — приборка не прочтёт картинку полос вторым
        /// поворотом; настоящий второй манёвр ей читать можно.
        var upcoming: [CPManeuver] { [maneuver] + ((laneRow ?? then).map { [$0] } ?? []) }
    }

    /// Полосы для метаданных приборки (CPLaneGuidance), nil — выбирать
    /// нечего. Подсвеченный угол не входит в `angles` (CPLane.h), фраза — та
    /// же, что у манёвра: «You must provide at least one variant».
    static func laneGuidance(_ lanes: [CarPlayGuidanceMapping.Lane], instructions: [String]) -> CPLaneGuidance? {
        guard CarPlayGuidanceMapping.isUseful(lanes), !instructions.isEmpty else { return nil }
        let guidance = CPLaneGuidance()
        guidance.lanes = lanes.map { lane in
            let angles = lane.angles.map { Measurement(value: $0, unit: UnitAngle.degrees) }
            guard let highlighted = lane.highlighted else { return CPLane(angles: angles) }
            return CPLane(angles: angles,
                          highlightedAngle: Measurement(value: highlighted, unit: UnitAngle.degrees),
                          isPreferred: true)
        }
        guidance.instructionVariants = instructions
        return guidance
    }

    /// `carDark` — тема МАШИНЫ: в ней рисуются баннер поверх чужого
    /// приложения и плитка панели. `metadata` — метаданные для приборки
    /// (с ними ряд полос не шлём: приборка прочла бы его вторым поворотом).
    ///
    /// `limitSign` — ограничение после манёвра (CarPlayManeuverLimit): на iOS 27
    /// встаёт знаком в конец фразы (`attributedInstructionVariants`), раньше —
    /// не показывается.
    static func card(for step: RouteStep, carDark: Bool,
                     metadata: Bool,
                     limitSign: Int? = nil,
                     then: RouteStep? = nil) -> Card {
        let next = CPManeuver()
        // Край без полос OSRM — своей строкой под карточкой, как на телефоне
        // (19.12): «…Sharof Rashidov ko'chasi tomon, chap qator» растягивал
        // карточку до трёх строк. В баннере поверх чужого приложения и на
        // плитке второй строки нет — там край остаётся в тексте.
        let edgeRow = metadata ? nil : step.laneEdge.map(Self.edgeRow)
        let withEdge = CarPlayGuidanceMapping.instructionVariants(
            text: step.text, shortText: step.shortText, advice: step.laneAdvice)
        next.instructionVariants = edgeRow == nil ? withEdge
            : CarPlayGuidanceMapping.instructionVariants(text: step.text, shortText: step.shortText)
        if #available(iOS 27.0, *), let limitSign {
            next.attributedInstructionVariants = CarPlayBannerArt.instructionVariants(next.instructionVariants,
                                                                                      limit: limitSign)
        }
        // Плитка главного экрана — та же фраза явно, а не через запасной путь.
        next.dashboardInstructionVariants = withEdge
        next.notificationInstructionVariants = withEdge
        // Фон карточки — на самом манёвре: он старше цвета шаблона, и только
        // так карточка синяя, а не системная чёрная (снимки 63–64, 21.10).
        next.cardBackgroundColor = cardColor
        // Цвет стрелки — под фактический фон карточки в теме машины: до
        // машины доезжает одна картинка, та, что создана. Баннеры поверх
        // чужого приложения и плитка панели рисуются в теме МАШИНЫ без нашей
        // карточки — им свой цвет. На развилке — развилка, как на телефоне
        // (CarPlayForkSymbol).
        next.symbolImage = maneuverSymbol(step, pointSize: 34, onDark: whiteArrow(on: cardColor, dark: carDark))
        // Уведомление и плитка — в одной теме машины: одна картинка на обе.
        let carThemed = maneuverSymbol(step, pointSize: 34, onDark: carDark)
        next.notificationSymbolImage = carThemed
        next.dashboardSymbolImage = carThemed
        // Схемы развязки (junctionImage) больше нет (21.10, владелец: «мини-
        // карту убери, там лучше — с какого края нужно повернуть»): грубая
        // схема узла занимала место, где система показывает второй манёвр, —
        // а там теперь ряд полос; без полос край стоит в тексте выше.
        // Последние метры — «цель справа/слева» и типом (CarPlayArrival).
        next.maneuverType = CarPlayArrival.maneuverType(step)
        next.trafficSide = .right
        next.junctionType = CarPlayGuidanceMapping.junctionType(step.kind)
        if let angle = CarPlayGuidanceMapping.exitAngle(step.kind) {
            next.junctionExitAngle = Measurement(value: angle, unit: .degrees)
        }
        let lanes = CarPlayGuidanceMapping.lanes(step.lanes, kind: step.kind)
        // Ряд полос на экране машины — вторым «манёвром» из одной картинки
        // (Руководство CarPlay, стр. 48; стиль — mapTemplate(_:displayStyleFor:)).
        // CPLaneGuidance уходит только в метаданные для приборки, а они по
        // умолчанию выключены (настройка «Манёвры на приборке и HUD», 26.4):
        // до 18.10 полос в машине не было нигде (аудит, п. 5).
        let row = metadata || !CarPlayGuidanceMapping.isUseful(lanes)
            ? nil : laneRow(step.lanes, kind: step.kind)
        // «Затем …» (29.G): второй манёвр близко — как у Apple Maps, вторым
        // в списке (Руководство CarPlay: два манёвра подряд — оба).
        let following = (row ?? edgeRow) == nil ? then.map { thenManeuver($0, carDark: carDark) } : nil
        return Card(maneuver: next, laneRow: row ?? edgeRow, lanes: lanes, then: following)
    }

    /// Строка края под карточкой: значок «к кромке» белой плашкой и фраза
    /// «Перестройтесь в левый ряд» — тот же вид, что на телефоне (RoutePanel).
    /// Ряд стрелок по догадке рисовать нельзя, край — можно (20.3).
    static func edgeRow(_ edge: LaneAdvice.Edge) -> CPManeuver {
        let row = CPManeuver()
        row.instructionVariants = [LaneAdvice.spoken(edge), LaneAdvice.title(edge)]
        row.cardBackgroundColor = cardColor
        row.symbolImage = edgeSymbol(edge)
        row.userInfo = edgeRowTag
        return row
    }

    static let edgeRowTag = "radarmap.edge"

    /// Значок края: синяя стрелка на белой плашке.
    static func edgeSymbol(_ edge: LaneAdvice.Edge) -> UIImage {
        let size = AppConfig.carPlayEdgeSymbolSize
        let format = UIGraphicsImageRendererFormat()
        format.scale = AppConfig.carPlaySymbolScale
        format.opaque = false
        let config = UIImage.SymbolConfiguration(pointSize: size.height * 0.62, weight: .bold)
        let glyph = UIImage(systemName: LaneAdvice.symbol(edge), withConfiguration: config)?
            .withTintColor(cardColor, renderingMode: .alwaysOriginal)
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in
            UIColor.white.setFill()
            UIBezierPath(roundedRect: CGRect(origin: .zero, size: size),
                         cornerRadius: AppConfig.carPlayLaneCellRadius + 2).fill()
            if let glyph {
                glyph.draw(at: CGPoint(x: (size.width - glyph.size.width) / 2,
                                       y: (size.height - glyph.size.height) / 2))
            }
        }.withRenderingMode(.alwaysOriginal)
    }

    /// Второй манёвр карточки: «Затем налево» и его стрелка.
    static func thenManeuver(_ step: RouteStep, carDark: Bool) -> CPManeuver {
        let then = CPManeuver()
        let command = step.shortText ?? step.text
        then.instructionVariants = [String(format: String(localized: "Затем: %@"), command),
                                    String(localized: "Затем")]
        then.cardBackgroundColor = cardColor
        then.symbolImage = maneuverSymbol(step, pointSize: 22, onDark: whiteArrow(on: cardColor, dark: carDark))
        // Плитка рисует в теме машины без нашей синей карточки: белая стрелка
        // на светлом фоне не видна (та же причина, что у первого манёвра).
        then.dashboardInstructionVariants = then.instructionVariants
        then.dashboardSymbolImage = maneuverSymbol(step, pointSize: 22, onDark: carDark)
        then.maneuverType = CarPlayGuidanceMapping.maneuverType(step.kind)
        then.trafficSide = .right
        return then
    }

    /// Знак ограничения после манёвра — только на iOS 27 и только когда он
    /// новость (CarPlayManeuverLimit). Считается раз на манёвр: индекс лимитов
    /// отвечает за микросекунды, линия маршрута — из кэша.
    private func limitSign(for step: RouteStep) -> Int? {
        guard #available(iOS 27.0, *), let index = env.speedLimits.limitIndex else { return nil }
        return CarPlayManeuverLimit.sign(along: step.distanceAlong, kind: step.kind,
                                         path: env.route.routeCoordinates,
                                         current: env.speedLimits.currentLimit) { point, bearing in
            index.match(point, courseDegrees: bearing)
        }
    }

    // MARK: - Ряд полос на экране машины

    /// Метка ряда полос среди upcomingManeuvers — по ней делегат шаблона
    /// отдаёт ему стиль «только картинка».
    static let laneRowTag = "radarmap.lanes"

    static func isLaneRow(_ maneuver: CPManeuver) -> Bool {
        (maneuver.userInfo as? String) == laneRowTag
    }

    /// Второй «манёвр» карточки: картинка ряда полос, текст не показывается
    /// (`.symbolOnly`). Вариант фразы всё же есть: заголовок CPManeuver
    /// требует хотя бы один («You must provide at least one variant»), и с
    /// пустым списком машина вправе выбросить манёвр — а с ним, возможно, и
    /// весь список. До 21.10 ряд уходил с пустым, и владелец полос в машине
    /// не видел ни разу.
    static func laneRow(_ hints: [LaneHint], kind: ManeuverKind?) -> CPManeuver? {
        guard let image = laneImage(hints, kind: kind) else { return nil }
        let row = CPManeuver()
        row.symbolImage = image
        // Тот же синий фон, что у манёвра: ряд белых стрелок рисуется на нём.
        row.cardBackgroundColor = cardColor
        row.instructionVariants = [LaneAdvice.phrase(hints) ?? String(localized: "Ряд полос")]
        row.userInfo = laneRowTag
        return row
    }

    /// Картинка ряда — тем же языком, что на телефоне (19.12): полоса по
    /// маршруту — белая плашка с синей стрелкой, прочие — приглушённые белые
    /// стрелки на синем; разделители — между двумя неподсвеченными. До 19.12
    /// нужная полоса отличалась только яркостью стрелки, и в 18 pt ряда
    /// водитель не видел, какую занять. Не больше `carPlayLaneRowSize`
    /// (Руководство CarPlay: 120×18 pt), фон прозрачный — под ним синяя
    /// карточка манёвра.
    static func laneImage(_ hints: [LaneHint], kind: ManeuverKind?) -> UIImage? {
        guard !hints.isEmpty else { return nil }
        let size = AppConfig.carPlayLaneRowSize
        let cell = min(size.height * AppConfig.carPlayLaneCellAspect, size.width / CGFloat(hints.count))
        let left = (size.width - cell * CGFloat(hints.count)) / 2
        let format = UIGraphicsImageRendererFormat()
        format.scale = AppConfig.carPlaySymbolScale
        format.opaque = false
        let card = cardColor
        let image = UIGraphicsImageRenderer(size: size, format: format).image { context in
            let cg = context.cgContext
            for (index, hint) in hints.enumerated() {
                let x = left + cell * CGFloat(index)
                let box = CGRect(x: x + 1, y: 0, width: cell - 2, height: size.height)
                if index > 0, !hint.isValid, !hints[index - 1].isValid {
                    cg.setFillColor(UIColor(white: 1, alpha: 0.3).cgColor)
                    cg.fill(CGRect(x: x - 0.5, y: size.height * 0.2, width: 1, height: size.height * 0.6))
                }
                if hint.isValid {
                    cg.setFillColor(UIColor.white.cgColor)
                    cg.addPath(UIBezierPath(roundedRect: box, cornerRadius: AppConfig.carPlayLaneCellRadius).cgPath)
                    cg.fillPath()
                    LaneGlyph.draw(hint.glyph(for: kind), in: cg, rect: box.insetBy(dx: 1, dy: 1.5),
                                   lit: card.cgColor, dim: card.withAlphaComponent(0.35).cgColor)
                } else {
                    LaneGlyph.draw(hint.glyph(for: kind), in: cg, rect: box.insetBy(dx: 1, dy: 1.5),
                                   lit: UIColor(white: 1, alpha: 0.55).cgColor,
                                   dim: UIColor(white: 1, alpha: 0.3).cgColor)
                }
            }
        }
        return image.withRenderingMode(.alwaysOriginal)
    }

    private func updateEstimates(on template: CPMapTemplate) {
        let route = env.route
        let now = Date()
        if let session, maneuver != nil, maneuverStep != nil, sessionMetadata {
            let state = CarPlayGuidanceMapping.maneuverState(distance: route.nextStepDistance,
                                                             sinceShown: now.timeIntervalSince(maneuverShownAt),
                                                             previous: sentManeuverState)
            if state != sentManeuverState {
                sentManeuverState = state
                session.maneuverState = state
            }
        }
        // Минута прибытия — та же, что на телефоне (RouteService.arrival):
        // машина сама прибавляет остаток к своим часам, поэтому остаток —
        // до этой минуты (ArrivalClock.secondsUntil), а не сырой. Её смена —
        // повод для отправки, как и смена расстояния: стоя в пробке машина
        // иначе так и показывала бы прежнее прибытие. Чаще раза в 30 с минута
        // не меняется (ArrivalClock удерживает её), так что стоя это не
        // больше отправки в полминуты.
        let arrival = route.arrival
        let remaining = route.arrivalSeconds(now: now)
        let line = route.polyline.map(ObjectIdentifier.init)
        if line != sentRouteLine {
            sentRouteLine = line
            sentStepDistance = nil
            sentTripDistance = nil
        }
        if let session, let maneuver, maneuverStep != nil {
            let distance = route.nextStepDistance
            if arrival != sentStepArrival
                || CarPlayGuidanceMapping.shouldUpdate(previous: sentStepDistance, current: distance,
                                                       elapsed: now.timeIntervalSince(sentStepTime)) {
                sentStepDistance = distance
                sentStepTime = now
                sentStepArrival = arrival
                let time = CarPlayGuidanceMapping.timeToManeuver(stepDistance: distance,
                                                                 remainingDistance: route.remainingDistance,
                                                                 remainingTime: remaining)
                session.updateEstimates(Self.estimates(meters: distance, seconds: time), for: maneuver)
            }
        }
        if let trip {
            let distance = CarPlayArrival.tripMeters(remainingAlong: route.remainingDistance, step: maneuverStep,
                                                     stepDistance: route.nextStepDistance)
            // Камера впереди — строкой в оценках поездки (CPRouteDetail, iOS
            // 27): своя камера и «нет тревоги» — без строки (CarPlayCameraCue).
            let camera = Self.cameraDetail()
            let cameraChanged = camera != sentCameraDetail
                && now.timeIntervalSince(sentTripTime) >= AppConfig.carPlayCameraLabelUpdateSeconds
            // Поездке хватает смены минуты прибытия и шага расстояния: стоя
            // одинаковые оценки уходили в машину раз в 5 с (аудит 05.11, №12).
            let clock = ArrivalClock.clockMinute(now)
            let due = cameraChanged || arrival != sentTripArrival || clock != sentTripClock
                || CarPlayGuidanceMapping.shouldUpdate(previous: sentTripDistance, current: distance,
                                                       elapsed: now.timeIntervalSince(sentTripTime),
                                                       maxInterval: AppConfig.carPlayTripEstimateMaxInterval)
            switch CarPlayGuidanceMapping.tripSend(due: due, now: now) {
            case .no:
                break
            case .at(let when):
                deferTripEstimates(until: when, on: template)
            case .now:
                deferredTrip?.cancel()
                deferredTrip = nil
                sentTripDistance = distance
                sentTripTime = now
                sentTripArrival = arrival
                sentTripClock = clock
                sentCameraDetail = camera
                template.updateEstimates(Self.tripEstimates(meters: distance, seconds: remaining,
                                                            camera: camera),
                                         for: trip)
            }
        }
    }

    /// Конец минуты: оценки поездки — в начале следующей (стоя тика может и
    /// не быть, поэтому своим таймером).
    private func deferTripEstimates(until when: Date, on template: CPMapTemplate) {
        guard deferredTrip == nil else { return }
        let delay = max(0, when.timeIntervalSinceNow) + 0.05
        deferredTrip = Task { @MainActor [weak self, weak template] in
            try? await Task.sleep(for: .seconds(delay))
            guard let self, !Task.isCancelled else { return }
            self.deferredTrip = nil
            if let template { self.updateEstimates(on: template) }
        }
    }

    // MARK: - Камера впереди

    /// Баннер камеры — на каждом пересчёте (CarPlayCameraBanner). Решение
    /// «предупреждать ли» уже приняли гейты оповещений.
    /// «■» на ходу ждёт конца камеры (CarPlaySceneDelegate.endConfirmAskedAt).
    var endPending = false {
        didSet {
            guard endPending != oldValue else { return }
            cameraBanner.endPending = endPending
            updateCameraBanner()
        }
    }

    private func updateCameraBanner() {
        // Возврат карты к машине по камере — тот же признак, что у баннера
        // (CarPlayBrowse.cameraReturn); здесь, а не во вью: ведение
        // пересчитывается и при пересобранном окне, и вне экрана.
        model.noteCamera(CarPlayCameraCue.current(env.location))
        guard let banners else { return }
        cameraBanner.update(banners: banners, onScreen: isOnScreen,
                            onDark: model.carIsDark ?? !model.isDaylight)
    }

    // MARK: - Картинки и оценки

    /// Оценки до манёвра — карточка поворота («120 m»).
    static func estimates(meters: Double, seconds: Double) -> CPTravelEstimates {
        CPTravelEstimates(distanceRemaining: CarPlayGuidanceMapping.distance(meters: meters),
                          timeRemaining: max(0, seconds))
    }

    /// Оценки всей поездки — панель прибытия и выбор маршрута: всегда
    /// километры (CarPlayGuidanceMapping.tripDistance — почему).
    ///
    /// `camera` — «400 м» до камеры впереди: на iOS 27 уходит строкой
    /// `CPRouteDetail` со значком камеры (система решает, показать ли её — по
    /// месту); раньше iOS 27 не уходит никуда.
    static func tripEstimates(meters: Double, seconds: Double, camera: String? = nil) -> CPTravelEstimates {
        let distance = CarPlayGuidanceMapping.tripDistance(meters: meters)
        if #available(iOS 27.0, *), let camera {
            let detail = CPRouteDetail(symbolName: "camera.fill", value: camera)
            // Цвет значка — только динамический (CPRouteDetail.h): красный камеры.
            detail.symbolTintColor = Theme.dangerUIColor
            return CPTravelEstimates(distanceRemaining: distance, distanceRemainingToDisplay: distance,
                                     timeRemaining: max(0, seconds), routeDetails: [detail])
        }
        return CPTravelEstimates(distanceRemaining: distance, timeRemaining: max(0, seconds))
    }

    /// Расстояние до камеры для оценок поездки или nil (CarPlayCameraCue).
    private static func cameraDetail() -> String? {
        let location = AppEnvironment.shared.location
        guard CarPlayCameraCue.current(location).distanceLabel,
              let camera = location.nearestCamera,
              let distance = location.distanceToNearest,
              !CarPlayCameraCue.passedZero(location, camera: camera, distance: distance) else { return nil }
        return Formatting.distance(distance)
    }

    /// Цвет значка в машине: белый на тёмном фоне, чёрный на светлом.
    static func ink(onDark: Bool) -> UIColor { onDark ? .white : .black }

    /// Значок для карточки CarPlay: белый на тёмном фоне, чёрный на светлом.
    ///
    /// Готовая растровая картинка, а не символ: до 2.2.15 здесь собирался
    /// пустой `UIImageAsset()` из двух вариантов символа, и
    /// `asset.image(with:)` возвращал nil (проверено на симуляторе 12.10) —
    /// у карточки манёвра, баннера и плитки панели стрелки не было НИКОГДА
    /// («в карточке одно расстояние», 11.10), а системный алерт камеры шёл
    /// без значка. Журнал carplay11 это и показал: «стрелка false». Отдаётся
    /// один вариант под известный нам фон — варианты внутри одного ассета до
    /// машины не доезжают.
    static func symbol(_ name: String, pointSize: CGFloat, onDark: Bool) -> UIImage? {
        // Тип камеры — глифом камеры (29.C, тот же, что на карте и телефоне).
        if let camera = CameraGlyph(symbol: name) {
            let side = (pointSize * 1.15).rounded()
            return CameraIconArt.glyph(camera, side: side, ink: ink(onDark: onDark),
                                       scale: AppConfig.carPlaySymbolScale).withRenderingMode(.alwaysOriginal)
        }
        let configuration = UIImage.SymbolConfiguration(pointSize: pointSize, weight: .bold)
        guard let base = UIImage(systemName: name, withConfiguration: configuration)
                ?? UIImage(systemName: "arrow.up", withConfiguration: configuration) else { return nil }
        let tinted = base.withTintColor(ink(onDark: onDark), renderingMode: .alwaysOriginal)
        let format = UIGraphicsImageRendererFormat()
        // Экран машины бывает @3x — рисуем с запасом, а не в масштабе телефона.
        format.scale = AppConfig.carPlaySymbolScale
        format.opaque = false
        let image = UIGraphicsImageRenderer(size: base.size, format: format).image { _ in
            tinted.draw(in: CGRect(origin: .zero, size: base.size))
        }
        return image.withRenderingMode(.alwaysOriginal)
    }

    static func same(_ a: CLLocationCoordinate2D, _ b: CLLocationCoordinate2D) -> Bool {
        GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude)
            < AppConfig.carPlaySameDestinationMeters
    }
}

extension CarPlayGuidance {
    /// Поездка для сессии и выбора маршрута (10.11): на iOS 26.4+ — через
    /// точки пути (`CPNavigationWaypoint`; init с MKMapItem там устарел),
    /// раньше — как было.
    static func makeTrip(origin: MKMapItem, destination: MKMapItem, choices: [CPRouteChoice]) -> CPTrip {
        if #available(iOS 26.4, *) {
            return CPTrip(originWaypoint: CPNavigationWaypoint(mapItem: origin, locationThreshold: nil, entryPoints: []),
                          destinationWaypoint: CPNavigationWaypoint(mapItem: destination, locationThreshold: nil,
                                                                    entryPoints: []),
                          routeChoices: choices)
        }
        return CPTrip(origin: origin, destination: destination, routeChoices: choices)
    }
}
