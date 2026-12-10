//
//  EngineRouteLine.swift
//  RadarMap
//
//  Линия маршрута на карте движка: что лежит в её источниках и как режется
//  пройденное (27.A, 22.10; правила — RouteCut).
//
//  Источники пишутся редко: «traveled» (весь маршрут, бледно) и стрелки — раз
//  на маршрут; окно у машины, остаток линии, его пробки и манёвр — когда
//  окно переставляется вперёд (раз в ~150 м) или меняются пробки/манёвр.
//  Каждый кадр меняется только краска окна (line-gradient трёх-шести
//  слоёв) — её движок применяет в тот же кадр, без перетайливания.
//
//  Зоны замера камер (CameraZone, 10.12) — частью линии: в окне — краска двух
//  слоёв жилы, за окном — источник `route-camera-zone` с места остатка;
//  пересчёт — на смене зон (маршрут) или цели, а не на фиксе.
//
//  Перестановка окна — без мигания. Новые данные источника доходят до
//  кадра не сразу (тайлы строятся на воркерах), а краска — сразу; поэтому:
//  сперва пишется новое окно, и краска режет по СТАРОМУ, пока движок не
//  покажет новое (запрос признаков источника видит поколение `g`); затем —
//  остаток линии за новым окном, и до его прихода окно красится только до
//  начала старого остатка. Ни разрыва линии, ни двойной полупрозрачной
//  середины на стыке.
//
//  Подготовленная линия (индекс, срез, стрелки, пробки) переживает
//  перезагрузку стиля и делится между картами процесса (план 29.11, 2.1 и
//  2.6): новый стиль (день ↔ ночь, офлайн, «Места») и новая карта (плитка
//  при возврате на экран) пишут источники в первом же применении из
//  готового — до 29.11 линии не было до конца асинхронной подготовки.
//
//  Только картинка — ни оповещения, ни прогресс маршрута отсюда не читают.
//

#if canImport(MapLibre)
import MapKit
import MapLibre
import os

/// Последняя подготовленная линия процесса — новая карта того же маршрута
/// (плитка, вернувшаяся на экран; экран машины после музыки) рисует её сразу.
/// Маршрута нет (снят) — обнуляется: сверка по объекту линии и так не дала
/// бы чужой, но держать снятый маршрут в памяти незачем.
@MainActor
private enum PreparedRouteShare {
    static var route: MKPolyline?
    static var frame: EngineMapPresentation.CutFrame?
    static var trafficRevision = -1

    static func prepared(for route: MKPolyline?) -> (frame: EngineMapPresentation.CutFrame, trafficRevision: Int)? {
        guard let route, let held = self.route, held === route, let frame else { return nil }
        return (frame, trafficRevision)
    }

    static func store(_ frame: EngineMapPresentation.CutFrame, route: MKPolyline?, trafficRevision: Int) {
        guard let route else { return }
        self.route = route
        self.frame = frame
        self.trafficRevision = trafficRevision
    }

    static func forget() {
        route = nil
        frame = nil
        trafficRevision = -1
    }
}

final class EngineRouteLine {

    private let performanceLog = OSLog(subsystem: "uz.radarmap", category: "MapPerformance")

    // MARK: Маршрут

    private var initialized = false
    private var routeObject: MKPolyline?
    private var index: EngineMapPresentation.RouteIndex?
    private var line: RouteCut.Line?
    private var arrows: [RouteCut.Arrow] = []
    /// Пробки на линии с местом в метрах (RouteTraffic.Piece.from/to).
    private var traffic: [RouteTraffic.Piece] = []
    private var trafficRevision = -1
    /// Поколение пробок — входит в ключ краски.
    private var trafficGeneration = 0
    private var maneuver: ClosedRange<Double>?
    /// Зоны камер маршрута (CameraZone.routeZones), цель и жила по ним.
    private var zones: [CameraZone.RouteZone] = []
    private var zoneTarget: Int?
    private var zoneSpans: [CameraZone.RouteSpan] = []
    /// Маршрут, к которому относятся зоны: на линии другого маршрута (замена
    /// ещё идёт) они не рисуются — их места — метры другой линии.
    private weak var zonesRoute: MKPolyline?
    /// Поколение жилы — входит в ключ краски.
    private var zoneGeneration = 0
    /// Что последним ушло в источник жилы за окном (отрезки, обрезанные по
    /// началу остатка); nil — неизвестно (новый стиль, новый маршрут).
    private var zonesWritten: [CameraZone.RouteSpan]?
    private var task: Task<Void, Never>?
    private var generation = 0
    /// Считается новая линия: на карте пока прежняя, её срез не ведём.
    private var replacing = false
    /// Для какого маршрута подготовлены `index`/`line`/`arrows`/`traffic`.
    private var preparedFor: MKPolyline?
    /// В полёте пересчёт одних пробок: отменён — пробки посчитать заново.
    private var reusePending = false

    // MARK: Срез и окно

    private var tracker = RouteCut.Tracker()
    /// Прогресс маршрута на последнем фиксе (RouteService.progressAlong).
    private var fixAlong = 0.0
    /// Последняя точка значка: срез считается и без нового кадра (новые
    /// пробки, манёвр).
    private var lastPose: (coordinate: CLLocationCoordinate2D, course: Double, speed: Double)?
    private var colours = RouteCut.Colours(daylight: true)
    private var daylight: Bool?
    /// Окно, по которому режет краска (его данные уже показаны движком).
    private var window: RouteCut.Window?
    /// Откуда рисуется показанный остаток линии.
    private var farStart = 0.0
    /// Откуда записан остаток (может ещё не дойти до кадра).
    private var farWritten = 0.0
    private var handoff: Handoff?
    private var sourceGeneration = 0

    private struct Handoff {
        enum Phase { case near, far }
        var window: RouteCut.Window
        var generation: Int
        var phase: Phase
        var since: CFTimeInterval
        /// Когда последний раз спрашивали движок о признаках источника.
        var probedAt: CFTimeInterval = 0
    }

    // MARK: Краска

    private struct PaintKey: Equatable {
        var window: RouteCut.Window
        var drawEnd: Double
        var maneuver: ClosedRange<Double>?
        var traffic: Int
        var zones: Int
        var colours: RouteCut.Colours
    }

    private var paintKey: PaintKey?
    private var paintedCut = -Double.infinity
    private var painted = RouteCut.Paint.clear
    private var layers: (glow: MLNLineStyleLayer, casing: MLNLineStyleLayer, body: MLNLineStyleLayer,
                         maneuver: MLNLineStyleLayer, zoneTarget: MLNLineStyleLayer?, zoneOther: MLNLineStyleLayer?)?
    private var arrowLayer: MLNSymbolStyleLayer?
    private var arrowThreshold: Double?

    /// Что последним ушло в источник линии — пустое поверх пустого не пишется.
    private var lineKeys: [String: [Double]] = [:]
    private static let connectorSource = "route-connector"
    private var connector: [CLLocationCoordinate2D]?

    /// Жила для линии на карте: зоны её маршрута или ничего.
    private var drawnSpans: [CameraZone.RouteSpan] {
        zonesRoute != nil && zonesRoute === preparedFor ? zoneSpans : []
    }

    /// Точки жилы цели на линии — их обходит выноска манёвра.
    var targetZoneCoordinates: [CLLocationCoordinate2D] {
        guard let index, let span = drawnSpans.first(where: \.target) else { return [] }
        return index.slice(from: span.from, to: span.to)
    }

    /// Срез под значком на этом кадре, метры маршрута (лента 3D режется по нему же).
    var cutAlong: Double? { line == nil || replacing || lastPose == nil ? nil : tracker.cut }

    /// Пробки на линии с местом в метрах — их же лента 3D кладёт поверх себя.
    var trafficPieces: [RouteTraffic.Piece] { traffic }
    /// Поколение этих пробок: меняется, когда куски уже пришли (а не ревизия
    /// модели, которая опережает расчёт).
    var trafficVersion: Int { trafficGeneration }

    /// Точка маршрута на `along` метрах (подпись у пробки; замер ленты 3D, 85).
    func coordinate(along: Double) -> CLLocationCoordinate2D? { line?.pose(at: along).coordinate }

    /// Пробки линии и место машины на ней (прогресс фикса, та же мера) —
    /// для подписи у пробки (JamEndLabel). nil — линии нет или идёт замена:
    /// куски — прежней линии, а прогресс — уже новой.
    var jamInput: (pieces: [RouteTraffic.Piece], along: Double)? {
        guard line != nil, !replacing, preparedFor != nil, preparedFor === routeObject else { return nil }
        return (traffic, fixAlong)
    }

    /// Где сейчас нарисована граница пройденного (для замера 27.A).
    var paintedCutCoordinate: CLLocationCoordinate2D? {
        guard let line, paintedCut.isFinite else { return nil }
        return line.pose(at: paintedCut).coordinate
    }

    // MARK: - Жизненный цикл

    /// Новый стиль: источники пусты, слои новые — всё заново на ближайшем применении.
    /// Карта для журнала «ЛИНИЯ» (EngineMapView.healthTag).
    private var tag = "телефон"

    /// Подготовленная линия остаётся: ближайшее применение пишет её в
    /// новые источники сразу, без новой подготовки (2.1).
    func styleLoaded() {
        if line != nil { RouteLineLog.note(tag, "стиль перезагружен — линия из готового") }
        cancel()
        initialized = false
        replacing = false
        lineKeys = [:]
        layers = nil
        arrowLayer = nil
        connector = nil
        resetSources()
    }

    func cancel() {
        task?.cancel()
        task = nil
        if reusePending {
            reusePending = false
            trafficRevision = -1
        }
        generation += 1
    }

    func releaseMemory() {
        // Индекс и линия — несколько массивов на маршрут; нужны каждый кадр,
        // поэтому остаются. Освобождать нечего.
    }

    /// Данные прежнего маршрута; источники остаются до записи новых.
    private func forgetRoute() {
        replacing = false
        preparedFor = nil
        index = nil
        line = nil
        arrows = []
        traffic = []
        maneuver = nil
        resetCut()
        lineKeys = [:]
    }

    private func resetCut() {
        tracker.reset()
        resetSources()
    }

    /// Что лежит в источниках — новый стиль их опустошил; срез под машиной
    /// (тот же маршрут) остаётся.
    private func resetSources() {
        window = nil
        handoff = nil
        farStart = 0
        farWritten = 0
        paintKey = nil
        paintedCut = -.infinity
        painted = .clear
        arrowThreshold = nil
        zonesWritten = nil
    }

    // MARK: - Применение модели

    /// - Parameter routeDaylight: тема линии — в поездке ночная и днём (29.B,
    ///   DriveAsphalt.routeDaylight): светлое тело на тёмном асфальте поездки.
    func update(_ model: EngineMapView, routeDaylight: Bool, in view: MLNMapView) {
        if daylight != routeDaylight {
            daylight = routeDaylight
            colours = RouteCut.Colours(daylight: routeDaylight)
        }
        tag = model.healthTag ?? "телефон"
        // Зоны — до смены линии: новая линия рисует уже свои зоны, а на
        // прежнюю, пока она стоит, чужие не пишутся.
        let zonesChanged = updateZones(model, write: initialized && routeObject === model.routeObject && !replacing,
                                       in: view)
        let fixMoved = fixAlong != model.routeProgress
        fixAlong = model.routeProgress
        if !initialized || routeObject !== model.routeObject {
            let restyled = !initialized
            initialized = true
            routeObject = model.routeObject
            cancel()
            guard model.route.count >= 2 else {
                if line != nil { RouteLineLog.note(tag, "очищено — маршрута нет") }
                trafficRevision = model.trafficRevision
                PreparedRouteShare.forget()
                forgetRoute()
                // Прежний маршрут уходит целиком: источники с поколением
                // (окно, остаток) ключей не ведут, поэтому — без сравнения.
                for name in ["traveled", "route", "maneuver", "route-traffic", EngineMapStyle.routeNearSource,
                             EngineMapStyle.routeArrowsSource, Self.connectorSource, EngineMapStyle.routeZoneSource] {
                    setShape(nil, source: name, in: view)
                    lineKeys[name] = [0]
                }
                zonesWritten = []
                connector = nil
                applyPaint(.clear, in: view)
                return
            }
            // Значка в этой карте ещё не было (новая карта, первое применение) —
            // срез и окно у машины считаются от точки модели, а не ждут кадра.
            if lastPose == nil, model.showsPosition {
                lastPose = (model.coordinate, model.courseDegrees, max(0, model.markerMotion?.speedMps ?? 0))
            }
            if let routeObject = model.routeObject, preparedFor === routeObject, line != nil {
                // Тот же маршрут, новый стиль: линия из готового, сразу.
                drawPrepared(in: view)
            } else if let shared = PreparedRouteShare.prepared(for: model.routeObject) {
                // Маршрут уже подготовила другая карта (или эта до сноса):
                // новая карта рисует его в первом же применении (2.6).
                RouteLineLog.note(tag, "линия взята готовой")
                adopt(shared.frame, route: model.routeObject, in: view)
                trafficRevision = shared.trafficRevision
            } else {
                // Стиль сменился посреди замены: прежняя линия стоит, пока
                // новая не посчитана (её источники новый стиль опустошил).
                if restyled, line != nil { drawPrepared(in: view) }
                // Другая линия (вариант, перестроение): прежняя стоит на карте,
                // пока новая не посчитана, — без кадров вовсе без маршрута.
                replacing = true
                RouteLineLog.note(tag, line == nil ? "новая линия — подготовка" : "замена линии — прежняя стоит")
                prepare(model.route, snapshot: model.trafficSnapshot, reuse: nil,
                        revision: model.trafficRevision, in: view)
                return
            }
        }
        guard !replacing else { return }
        if model.trafficRevision != trafficRevision, let index, let line {
            prepare(model.route, snapshot: model.trafficSnapshot,
                    reuse: (index, line, arrows),
                    revision: model.trafficRevision, in: view)
        }
        let range = EngineMapPresentation.maneuverRange(at: model.maneuverAlong, progress: model.routeProgress)
        if range != maneuver {
            maneuver = range
            if line != nil { writeFarManeuver(in: view) }
        }
        // Новый фикс: значок посчитан раньше (в начале применения), а предел
        // среза держится за прогресс фикса — пересчитать с новым.
        if line != nil, fixMoved || zonesChanged || range != paintKey?.maneuver { frame(in: view) }
        updateConnector(model, in: view)
    }

    /// Зоны камер и цель среди них (тревога, иначе первая впереди). Жила и
    /// её источник за окном — только на смене зон или цели.
    private func updateZones(_ model: EngineMapView, write: Bool, in view: MLNMapView) -> Bool {
        let wanted = model.cameraZone.route
        let target = CameraZone.routeTarget(wanted, progress: model.routeProgress, alert: model.alertCameraID)
        if zonesRoute !== model.routeObject { zonesRoute = model.routeObject }
        guard wanted != zones || target != zoneTarget else { return false }
        zones = wanted
        zoneTarget = target
        zoneSpans = CameraZone.spans(wanted, target: target)
        zoneGeneration += 1
        if write, line != nil, window != nil { writeFarZones(in: view) }
        return true
    }

    /// Пунктир от машины к линии: источник — только на заметном сдвиге концов.
    private func updateConnector(_ model: EngineMapView, in view: MLNMapView) {
        let wanted = line.flatMap { line in
            model.showsPosition
                ? RouteConnector.line(car: model.coordinate, target: line.pose(at: tracker.cut).coordinate, cut: tracker.cut)
                : nil
        }
        guard RouteConnector.needsWrite(written: connector, wanted: wanted) else { return }
        connector = wanted
        setLine(wanted ?? [], source: Self.connectorSource, in: view)
    }

    /// Индекс, линия среза, стрелки и пробки — вне главного потока.
    /// - Parameter revision: ревизия пробок, по которой считаем.
    private func prepare(_ route: [CLLocationCoordinate2D], snapshot: TrafficSnapshot?,
                         reuse: (EngineMapPresentation.RouteIndex, RouteCut.Line, [RouteCut.Arrow])?,
                         revision: Int, in view: MLNMapView) {
        cancel()
        trafficRevision = revision
        reusePending = reuse != nil
        let token = generation
        let target = routeObject
        task = Task { [weak self, weak view] in
            let frame = await EngineMapPresentation.prepareCut(route, reuse: reuse, traffic: snapshot)
            guard !Task.isCancelled, let self, let view, self.generation == token else { return }
            self.task = nil
            self.reusePending = false
            let fresh = reuse == nil
            if fresh {
                RouteLineLog.note(self.tag, "линия записана")
                self.adopt(frame, route: target, in: view)
            } else {
                self.traffic = frame.traffic
                self.trafficGeneration += 1
                self.writeFarTraffic(in: view)
                self.frame(in: view)
            }
            if target === PreparedRouteShare.route || fresh {
                PreparedRouteShare.store(frame, route: target, trafficRevision: revision)
            }
        }
    }

    /// Готовая линия маршрута `route` — в эту карту: данные и источники сразу.
    private func adopt(_ frame: EngineMapPresentation.CutFrame, route: MKPolyline?, in view: MLNMapView) {
        forgetRoute()
        preparedFor = route
        index = frame.index
        line = frame.line
        arrows = frame.arrows
        traffic = frame.traffic
        trafficGeneration += 1
        drawPrepared(in: view)
    }

    /// Источники из подготовленного: бледная линия, стрелки, окно и остаток
    /// (если значок уже стоит). Окна нет — прежняя линия не остаётся.
    private func drawPrepared(in view: MLNMapView) {
        guard let index else { return }
        setLine(index.coordinates, source: "traveled", in: view)
        writeArrows(in: view)
        frame(in: view)
        if window == nil {
            for name in ["route", "maneuver", "route-traffic", EngineMapStyle.routeNearSource,
                         EngineMapStyle.routeZoneSource] {
                setShape(nil, source: name, in: view)
                lineKeys[name] = [0]
            }
            zonesWritten = []
        }
    }

    // MARK: - Кадр

    /// Срез под значком. `pose` — предсказанная точка значка (MarkerPredictor),
    /// nil — прежняя (пересчёт без нового кадра).
    func frame(pose: CLLocationCoordinate2D? = nil, course: Double = -1, speedMps: Double = 0,
               in view: MLNMapView) {
        if let pose { lastPose = (pose, course, speedMps) }
        guard !replacing, let line, let index, let pose = lastPose else { return }
        tracker.advance(pose: pose.coordinate, course: pose.course, fixAlong: fixAlong,
                        speedMps: pose.speed, line: line)
        let cut = tracker.cut
        if window == nil {
            // Первое окно маршрута — сразу: показывать прежнее нечего.
            guard let first = RouteCut.window(nil, cut: cut, routeLength: line.length) else { return }
            sourceGeneration += 1
            writeNear(first, index: index, in: view)
            writeFar(from: first.end, in: view)
            window = first
            farStart = first.end
        } else if handoff == nil, let want = RouteCut.window(window, cut: cut, routeLength: line.length),
                  want != window {
            sourceGeneration += 1
            writeNear(want, index: index, in: view)
            handoff = Handoff(window: want, generation: sourceGeneration, phase: .near,
                              since: CACurrentMediaTime())
        }
        advanceHandoff(in: view)
        paint(cut: cut, in: view)
        updateArrows(cut: cut, in: view)
    }

    /// Вид устоялся (жест, вписывание, новый масштаб ведения): стоя
    /// кадров среза нет, а ранг видимых стрелок мог смениться.
    func regionChanged(in view: MLNMapView) {
        guard line != nil else { return }
        updateArrows(cut: tracker.cut, in: view)
    }

    private func advanceHandoff(in view: MLNMapView) {
        guard var step = handoff else { return }
        let now = CACurrentMediaTime()
        let waited = now - step.since >= AppConfig.routeCutConfirmSeconds
        // Опрос признаков — синхронный запрос к рендереру на главном (аудит
        // 05.11, №5): не на каждом кадре стрелки (до 30 в секунду), а не
        // чаще routeCutProbeSeconds; ожидание по времени — как было.
        if !waited {
            guard now - step.probedAt >= AppConfig.routeCutProbeSeconds else { return }
            step.probedAt = now
            handoff = step
        }
        switch step.phase {
        case .near:
            guard waited || shown(EngineMapStyle.routeNearSource, generation: step.generation, in: view)
            else { return }
            window = step.window
            writeFar(from: step.window.end, in: view)
            step.phase = .far
            step.since = CACurrentMediaTime()
            handoff = step
        case .far:
            guard waited || shown("route", generation: step.generation, in: view) else { return }
            farStart = step.window.end
            handoff = nil
        }
    }

    /// Движок уже показывает данные этого поколения: все признаки источника
    /// в загруженных тайлах — нового поколения (тайлы, ещё не перестроенные,
    /// отдают старое).
    private func shown(_ source: String, generation: Int, in view: MLNMapView) -> Bool {
        guard let shape = view.style?.source(withIdentifier: source) as? MLNShapeSource else { return true }
        let features = shape.features(matching: nil)
        return !features.isEmpty && features.allSatisfy {
            ($0.attribute(forKey: "g") as? NSNumber)?.intValue == generation
        }
    }

    private func paint(cut: Double, in view: MLNMapView) {
        guard let window else { return }
        let key = PaintKey(window: window, drawEnd: farStart, maneuver: maneuver,
                           traffic: trafficGeneration, zones: drawnSpans.isEmpty ? -1 : zoneGeneration,
                           colours: colours)
        // Шаг перекраски — несколько точек экрана в метрах этого масштаба:
        // срез под значком (корпус — десятки точек), и смена краски чаще,
        // чем видно глазу, — только работа движку (три слоя пересобирают
        // свои отрисовки на каждой смене).
        let step = min(AppConfig.routeCutRepaintMaxMeters,
                       max(AppConfig.routeCutRepaintMeters,
                           view.metersPerPoint(atLatitude: view.centerCoordinate.latitude)
                               * AppConfig.routeCutRepaintPoints))
        guard key != paintKey || abs(cut - paintedCut) >= step else { return }
        paintKey = key
        paintedCut = cut
        applyPaint(RouteCut.paint(window: window, cut: cut, drawEnd: farStart, traffic: traffic,
                                  maneuver: maneuver, zones: drawnSpans, colours: colours), in: view)
    }

    private func applyPaint(_ paint: RouteCut.Paint, in view: MLNMapView) {
        guard let layers = nearLayers(in: view) else { return }
        os_signpost(.begin, log: performanceLog, name: "Route cut paint")
        defer { os_signpost(.end, log: performanceLog, name: "Route cut paint") }
        // Выражение из JSON — самая дорогая часть кадра среза (аудит 26.10:
        // половина applyPaint), поэтому одно на набор ступеней: свечение и
        // тело красятся одним и тем же.
        func expression(_ new: [RouteCut.Stop], _ old: [RouteCut.Stop]) -> NSExpression? {
            new == old ? nil : NSExpression(mglJSONObject: RouteCut.gradient(new))
        }
        let old = painted
        painted = paint
        if let casing = expression(paint.casing, old.casing) { layers.casing.lineGradient = casing }
        // Свечение — ступенями тела: пробка светится своим цветом.
        if let body = expression(paint.body, old.body) {
            layers.glow.lineGradient = body
            layers.body.lineGradient = body
        }
        if let maneuver = expression(paint.maneuver, old.maneuver) { layers.maneuver.lineGradient = maneuver }
        if let zone = expression(paint.zoneTarget, old.zoneTarget) { layers.zoneTarget?.lineGradient = zone }
        if let zone = expression(paint.zoneOther, old.zoneOther) { layers.zoneOther?.lineGradient = zone }
    }

    private func nearLayers(in view: MLNMapView)
        -> (glow: MLNLineStyleLayer, casing: MLNLineStyleLayer, body: MLNLineStyleLayer,
            maneuver: MLNLineStyleLayer, zoneTarget: MLNLineStyleLayer?, zoneOther: MLNLineStyleLayer?)? {
        if let layers { return layers }
        guard let style = view.style else { return nil }
        let ids = EngineMapStyle.routeNearLayers
        guard let glow = style.layer(withIdentifier: ids.glow) as? MLNLineStyleLayer,
              let casing = style.layer(withIdentifier: ids.casing) as? MLNLineStyleLayer,
              let body = style.layer(withIdentifier: ids.body) as? MLNLineStyleLayer,
              let maneuver = style.layer(withIdentifier: ids.maneuver) as? MLNLineStyleLayer else { return nil }
        let zones = EngineMapStyle.routeZoneLayers
        // В стиле слои окна пусты (прозрачны): то, что считаем
        // нарисованным, должно совпадать с ними.
        painted = .clear
        layers = (glow, casing, body, maneuver,
                  style.layer(withIdentifier: zones.nearTarget) as? MLNLineStyleLayer,
                  style.layer(withIdentifier: zones.nearOther) as? MLNLineStyleLayer)
        return layers
    }

    /// Стрелки позади среза скрыты фильтром; порог меняется, когда срез
    /// проходит видимую на этом масштабе стрелку (она под значком).
    private func updateArrows(cut: Double, in view: MLNMapView) {
        guard !arrows.isEmpty else { return }
        let threshold = RouteCut.arrowThreshold(arrows, cut: cut,
                                                minRank: RouteCut.arrowMinRank(zoom: view.zoomLevel))
        guard threshold != arrowThreshold else { return }
        if arrowLayer == nil {
            arrowLayer = view.style?.layer(withIdentifier: "route-arrows") as? MLNSymbolStyleLayer
        }
        guard let arrowLayer else { return }
        arrowThreshold = threshold
        arrowLayer.predicate = NSPredicate(mglJSONObject: [">=", ["get", "a"], threshold])
    }

    // MARK: - Источники

    private func writeNear(_ window: RouteCut.Window, index: EngineMapPresentation.RouteIndex,
                           in view: MLNMapView) {
        var coordinates = index.slice(from: window.start, to: window.end)
        guard coordinates.count >= 2 else { return setShape(nil, source: EngineMapStyle.routeNearSource, in: view) }
        let feature = MLNPolylineFeature(coordinates: &coordinates, count: UInt(coordinates.count))
        feature.attributes = ["g": sourceGeneration]
        setShape(feature, source: EngineMapStyle.routeNearSource, in: view)
    }

    /// Остаток линии за окном, его пробки и манёвр.
    private func writeFar(from start: Double, in view: MLNMapView) {
        guard let index else { return }
        farWritten = start
        var coordinates = index.slice(from: start, to: index.length)
        if coordinates.count >= 2 {
            let feature = MLNPolylineFeature(coordinates: &coordinates, count: UInt(coordinates.count))
            feature.attributes = ["g": sourceGeneration]
            setShape(feature, source: "route", in: view)
        } else {
            setShape(nil, source: "route", in: view)
        }
        lineKeys["route"] = nil
        writeFarTraffic(in: view)
        writeFarManeuver(in: view)
        writeFarZones(in: view)
    }

    /// Жила зон за окном — с места остатка; признак `t` — цель.
    private func writeFarZones(in view: MLNMapView) {
        guard let index else { return }
        let start = farWritten
        let visible = drawnSpans.compactMap { span -> CameraZone.RouteSpan? in
            span.to > start ? CameraZone.RouteSpan(from: max(span.from, start), to: span.to, target: span.target) : nil
        }
        // Та же жила (окно ушло вперёд, а зоны дальше) и пустое поверх пустого не пишутся.
        guard visible != zonesWritten else { return }
        zonesWritten = visible
        let lines = visible.compactMap { span -> MLNPolylineFeature? in
            var coordinates = index.slice(from: span.from, to: span.to)
            guard coordinates.count >= 2 else { return nil }
            let line = MLNPolylineFeature(coordinates: &coordinates, count: UInt(coordinates.count))
            line.attributes = ["t": span.target ? 1 : 0]
            return line
        }
        setShape(lines.isEmpty ? nil : MLNShapeCollectionFeature(shapes: lines),
                 source: EngineMapStyle.routeZoneSource, in: view)
    }

    private func writeFarTraffic(in view: MLNMapView) {
        guard let index else { return }
        let start = farWritten
        let lines = traffic.compactMap { piece -> MLNPolylineFeature? in
            guard piece.to > start else { return nil }
            var coordinates = index.slice(from: max(piece.from, start), to: piece.to)
            guard coordinates.count >= 2 else { return nil }
            let line = MLNPolylineFeature(coordinates: &coordinates, count: UInt(coordinates.count))
            line.attributes = ["level": piece.level]
            return line
        }
        setShape(lines.isEmpty ? nil : MLNShapeCollectionFeature(shapes: lines), source: "route-traffic", in: view)
    }

    private func writeFarManeuver(in view: MLNMapView) {
        guard let index else { return }
        if let maneuver, maneuver.upperBound > farWritten {
            setLine(index.slice(from: max(maneuver.lowerBound, farWritten), to: maneuver.upperBound),
                    source: "maneuver", in: view)
        } else {
            setLine([], source: "maneuver", in: view)
        }
    }

    /// Стрелки — точки с местом на линии (a), рангом (r) и поворотом картинки (b).
    private func writeArrows(in view: MLNMapView) {
        let points = arrows.map { arrow -> MLNPointFeature in
            let point = MLNPointFeature()
            point.coordinate = arrow.coordinate
            point.attributes = ["a": arrow.along, "r": arrow.rank, "b": arrow.bearing - 90]
            return point
        }
        arrowThreshold = nil
        setShape(points.isEmpty ? nil : MLNShapeCollectionFeature(shapes: points),
                 source: EngineMapStyle.routeArrowsSource, in: view)
    }

    private func setShape(_ shape: MLNShape?, source name: String, in view: MLNMapView) {
        guard let source = view.style?.source(withIdentifier: name) as? MLNShapeSource else { return }
        os_signpost(.begin, log: performanceLog, name: "Route source")
        defer { os_signpost(.end, log: performanceLog, name: "Route source") }
        source.shape = shape
    }

    /// Линия без поколения (бледная, манёвр, очистка): пустое поверх пустого
    /// и та же линия заново не пишутся — запись будит перетайливание.
    private func setLine(_ coordinates: [CLLocationCoordinate2D], source name: String, in view: MLNMapView) {
        guard view.style?.source(withIdentifier: name) is MLNShapeSource else { return }
        let key: [Double] = coordinates.count < 2 ? [0] : [
            Double(coordinates.count),
            coordinates[0].latitude, coordinates[0].longitude,
            coordinates[coordinates.count - 1].latitude, coordinates[coordinates.count - 1].longitude]
        guard lineKeys[name] != key else { return }
        lineKeys[name] = key
        if coordinates.count < 2 { return setShape(nil, source: name, in: view) }
        setShape(coordinates.withUnsafeBufferPointer {
            MLNPolylineFeature(coordinates: $0.baseAddress!, count: UInt($0.count))
        }, source: name, in: view)
    }
}
#endif
