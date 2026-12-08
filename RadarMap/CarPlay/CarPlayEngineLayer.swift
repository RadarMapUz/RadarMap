//
//  CarPlayEngineLayer.swift
//  RadarMap
//
//  Наша карта на экране машины — тот же движок (MapLibre), что на телефоне.
//
//  До 10.10.2026 в CarPlay стояла карта Apple (MKMapView), и это была не
//  просто чужая картинка. Метку на ней вёл сам MapKit СВОИМ GPS, а скорость,
//  камеры и док читали наш LocationService: метка ехала даже тогда, когда наш
//  конвейер стоял, — на экране машина двигалась, а км/ч и камеры молчали.
//  Здесь положение и курс одни на всё: displayCoordinate/displayCourse.
//
//  Касаний в окне CarPlay нет: панораму, «+/−» и «к себе» присылает шаблон
//  (CPMapTemplateDelegate) — командами через CarPlayMapModel.
//
//  Отдельная вью — изолятор пер-тиковых чтений, как EngineBaseLayer на
//  телефоне: тик пересобирает её, а не экран с HUD.
//

#if canImport(MapLibre)
import CoreLocation
import SwiftUI

struct CarPlayEngineLayer: View {
    @Environment(AppEnvironment.self) private var env
    let model: CarPlayMapModel
    /// Где стоит карта: экран машины, плитка главного экрана или приборка
    /// (CarPlaySurface — чем они различаются).
    var surface: CarPlaySurface = .car

    var body: some View {
        // Без своей позиции карты нет: центр «где-то в Ташкенте» выдал бы
        // чужой район за место машины. Док при этом честно скажет «нет GPS».
        if let me = env.location.displayCoordinate ?? env.location.currentCoordinate {
            GeometryReader { geo in
                map(me: me, size: geo.size, safe: geo.safeAreaInsets)
                    .ignoresSafeArea()
                    .overlay(alignment: surface.attributionAtLeading ? .bottomLeading : .bottomTrailing) {
                        attribution.padding(.bottom, attributionLift(size: geo.size, safe: geo.safeAreaInsets))
                    }
            }
            .onAppear(perform: adopt)
        } else {
            Theme.background.ignoresSafeArea()
        }
    }

    /// Подпись — у камеры ДЛЯ ПОКАЗА (displayNearestCamera, удержание на
    /// пороге скорости — не мигает в пробке) и только когда это та же камера,
    /// о которой тревога: иначе цифра встала бы у боковой камеры.
    /// Стоит подпись там же, где нарисован значок: на линии маршрута, если
    /// камера на пути (27.B, CameraOnLine), иначе на её координате.
    private func cameraLabel(_ cue: CarPlayCameraCue.Cue, line: CameraOnLine.Display) -> CarPlayCameraCue.Label? {
        guard cue.distanceLabel, let camera = env.location.displayNearestCamera,
              camera.id == cue.mapAlertID,
              let distance = env.location.displayDistanceToNearest,
              !CarPlayCameraCue.passedZero(env.location, camera: camera, distance: distance) else { return nil }
        let at = line.coordinate(of: camera)
        return CarPlayCameraCue.Label(id: camera.id, latitude: at.latitude, longitude: at.longitude,
                                      text: Formatting.distance(distance))
    }

    private func map(me: CLLocationCoordinate2D, size: CGSize, safe: EdgeInsets) -> some View {
        let maneuverDistance = env.route.nextStep.map { _ in env.route.nextStepDistance }
        // Камера поездки (DriveCamera) — общая с телефоном: масштаб, а не
        // охват, поэтому полоса одного размера на любом экране машины, а
        // большой экран показывает больше дороги. Стоя — крупно и с лёгким
        // наклоном (полосы, стрелки полос; 27.L), на скорости — наклон и столько обзора,
        // сколько нужно секунд пути, у развилки — вид развилки, и она в кадре.
        // Всегда «в движении»: машина подключена — значит едем (плитка панели
        // показывала город целиком, а значки камер рисуются с z14.5 — «камер
        // нет», владелец, 12.10). На горячем телефоне — плоско: наклон тянет
        // к горизонту втрое больше тайлов, а картинка в машину рисуется на
        // телефоне.
        let height = Double(size.height + safe.top + safe.bottom)
        // Ближайшая камера в 500 м — в кадре всегда и в любую сторону, и на
        // плитке, и на карте машины: стоя карта видела 60 м, а камера стояла
        // в 128 («радары не показывает», carplay12; «куда пропал радар?»,
        // 12.10). Без курса карта держит прежний поворот, которого мы не
        // знаем, — тогда камера обязана влезть в любую сторону.
        let now = Date()
        model.cameraParking.update(speedKmh: env.location.speedKmh, course: env.location.displayCourse, at: now)
        let course = model.cameraParking.course(env.location.displayCourse)
        let bearing = model.mapDirection ?? (course >= 0 ? course : nil)
        // Своя камера («без голоса») — не цель: водитель её знает, и ради неё
        // кадр уходил в район (снимок 63, 21.10).
        let keep = env.location.displayNearestCamera.flatMap {
            DriveCamera.keep(camera: $0.id, at: CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon),
                             familiar: env.location.familiarCameraIDs, from: me, bearing: bearing)
        }
        let width = Double(size.width + safe.leading + safe.trailing)
        let cursor = env.settings.cursorStyle
        // Док и плашка улицы в строке машины (29.11) — по той же раскладке, что
        // HUD (CarPlayOverlay): камера сбоку держится между ними. Вторая капсула
        // дока — по тому же правилу, что в HUD (CarPlayCameraCue.dock).
        let dockPhase = NavigationFlow.phase(hasRoute: env.route.isActive, isTripActive: env.location.isTripActive)
        let dockItems = CarPlayCameraCue.dock(
            ownArrival: CarPlayCameraCue.ownsArrival(phase: dockPhase,
                                                     systemDraws: model.hasSystemGuidance || model.isPreviewing),
            hasRoute: env.route.isActive, hasGhost: env.commuteLive.display != nil,
            tripActive: env.location.isTripActive, fitsSecond: true)
        let carCorners = CarPlaySurface.carCorners(
            windowWidth: width, hudLeading: Double(safe.leading) + 14,
            dockTrailing: Double(max(safe.trailing + 14, model.mapButtonInsets.trailing + 8)),
            cursorWidth: cursor.screenWidth,
            secondShown: dockItems.count > 1,
            weatherShown: env.weatherToday.liveHazard != nil)
        // Верх окна машины — бар с кнопками, низ под «я» — плашка улицы, справа — кнопки карты и док.
        // Приборка: края окна кластера закрывают стрелки приборов машины —
        // это его safe area; камера впереди держится внутри неё.
        let clear = surface == .dashboard
            ? CarPlaySurface.dashboardClear(width: width, height: height, safeLeading: Double(safe.leading),
                                            safeTrailing: Double(safe.trailing), safeBottom: Double(safe.bottom),
                                            cursorWidth: cursor.screenWidth)
            : surface == .cluster
            ? DriveCamera.Clear(top: Double(safe.top) / max(1, height),
                                bottom: Double(safe.bottom) / max(1, height),
                                width: width,
                                side: Double(max(safe.leading, safe.trailing)) + AppConfig.engineKeepSidePoints)
            : CarPlaySurface.carClear(width: width, height: height, safeTop: Double(safe.top),
                                      safeBottom: Double(safe.bottom),
                                      side: Double(max(safe.leading, safe.trailing, model.mapButtonInsets.trailing)),
                                      dock: carCorners.dock, street: carCorners.street)
        // Вид на остановке (29.D): на светофоре в машине развилка в 200 м
        // была за краем экрана (105 м обзора стоя). Машина подключена —
        // значит едем: вид работает и без начатой поездки.
        let stop = StopViewInput.read(&model.stopView, env: env, maneuverDistance: maneuverDistance,
                                      active: true)
        // Что показывать сейчас (MapDetailPolicy, 29.H): на ходу — дорога,
        // маршрут, камеры и заправки по пути; стоя — окрестность; у цели —
        // номера домов, ореол цели, парковки; плитка и приборка — маршрут и
        // камеры. «Стоим» — тот же гистерезис, что у кадра остановки
        // (StopView): окрестность и кадр меняются одним моментом. Приборка —
        // «на ходу» всегда.
        // «Вождение 3D» и ступень плитки (48): плитка упрощается первой — на
        // тёплом телефоне рисует как горячая, на горячем — плоско и без ленты.
        let drive3D = Drive3D.surface(enabled: env.settings.drive3D, car: surface)
        let lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled
        let tile = surface == .dashboard
            ? Drive3D.tileLevel(performance: env.thermal.mode, warm: env.thermal.isWarm, lowPower: lowPower)
            : .full
        // Р5 (план 29.11): стоя и до 10 км/ч — номера домов и все ориентиры;
        // возвращённое — только на полной ступени плитки.
        let standing = !surface.alwaysDeclutter && stop.state.standing
        let slow = model.detailSlow.update(speedKmh: env.location.speedKmh, standing: standing, at: now)
        let detail = MapDetailInput.read(&model.detailArriving, env: env, surface: MapDetailPolicy.Surface(surface),
                                         tripActive: true, standing: standing,
                                         night: !model.isDaylight,
                                         slow: !surface.alwaysDeclutter && slow, tile: tile)
        // У цели кадр держит и её, и ближайшие парковки — вместе с камерой.
        let arrivalKeep = detail.keepPoints.map { DriveCamera.Keep.offset(from: me, to: $0, bearing: bearing) }
        let performance = surface == .dashboard
            ? Drive3D.tilePerformance(tile, mode: env.thermal.mode) : env.thermal.mode
        // Профиль экрана машины: впереди секунды пути, а не 100 м разметки
        // (аудит 18.10, «при езде нормального вида нет»).
        let inputs = model.cameraParking.inputs(.init(speedKmh: env.location.speedKmh,
                                                      maneuverDistance: maneuverDistance, keep: keep,
                                                      alsoKeep: arrivalKeep, jamEnd: stop.jamEnd), at: now)
        let target = DriveCamera.target(
            speedKmh: inputs.speedKmh, maneuverDistance: inputs.maneuverDistance,
            pitchAllowed: surface.pitchAllowed(performance: env.thermal.mode),
            maxPitch: surface.maxPitch(drive3D: drive3D != nil),
            screen: .car, keep: inputs.keep,
            stop: stop.state, jamEnd: inputs.jamEnd,
            alsoKeep: inputs.alsoKeep,
            viewHeight: height, latitude: me.latitude, clear: clear,
            carY: { Self.meY(surface: surface, size: size, safe: safe, cursor: cursor, share: $0) })
        let frame = model.cameraSmoother.step(toward: target, at: now)
        let bias = model.isFollowing
            ? DriveCamera.effectiveBias(model.zoomBias, speedKmh: inputs.speedKmh,
                                        maneuverDistance: inputs.maneuverDistance)
            : model.zoomBias
        model.inApproachWindow = model.isFollowing
            && DriveCamera.effectiveBias(-1, speedKmh: inputs.speedKmh, maneuverDistance: inputs.maneuverDistance) == 0
        let cue = CarPlayCameraCue.current(env.location)
        let ribbon = drive3D.map { Drive3D.ribbon(surface: $0) } ?? false
        #if DEBUG
        DriveFrameLog.note(surface.healthTag, stop: stop.state, maneuver: maneuverDistance, keep: keep,
                           also: arrivalKeep.count, target: target, frame: frame, bias: bias) {
            frameShot(me: me, size: size, safe: safe, cursor: cursor, frame: frame, clear: clear,
                      courseKnown: course >= 0, alertID: cue.mapAlertID, ribbon: ribbon)
        }
        #endif
        let carStyle = CarMapStyle.style(for: surface)
        let cameraLine = env.cameraOnLine
        let offlineFiles: OfflineFiles? = env.network.isMapOnline
            ? nil : env.offlineMaps.offlineFiles(at: me)
        return EngineMapView(
            coordinate: me,
            courseDegrees: course,
            // «+/−» сдвигают масштаб на ступень за нажатие поверх динамики.
            spanMeters: DriveCamera.span(zoom: frame.zoom + bias, viewHeight: height,
                                         latitude: me.latitude),
            anchorY: Self.meY(surface: surface, size: size, safe: safe, cursor: cursor, share: frame.carShare),
            pitchDegrees: frame.pitchDegrees,
            daylight: model.isDaylight,
            houses: surface.houses(setting: env.settings.mapHouses, drive3D: drive3D != nil),
            cameras: [],
            cameraRevision: env.cameras.revision,
            limitRevision: env.speedLimits.indexRevision * 2 + (env.settings.speedLimitsEnabled ? 1 : 0),
            cameraProvider: { env.cameras.cameras(in: $0, limit: $1) },
            // Лимит под значком камеры не рисуется: он один — у скорости
            // («в одном месте со скоростью хватит» — владелец, 12.10).
            limitProvider: nil,
            // Тревожный облик и подпись «400 м» — по CarPlayCameraCue: своя
            // камера остаётся значком с галочкой, без тревоги и цифры.
            alertCameraID: cue.mapAlertID,
            // Вариант B: цвет типа — только у камер на нашем пути; они же —
            // на линии маршрута, и подпись «400 м» там же (27.B).
            pathCameraIDs: cameraLine.pathIDs,
            cameraPoints: cameraLine.points,
            cameraZone: env.cameraZone(line: cameraLine),
            tripodZone: env.tripodZone(),
            familiarCameraIDs: env.location.familiarCameraIDs,
            ownReportIDs: env.mobile.ownFreshIDs,
            // На плитке подписи нет: число уже в приборе (план 29.11, 4.2).
            cameraLabel: CarMapStyle.showsCameraLabel(on: surface) ? cameraLabel(cue, line: cameraLine) : nil,
            route: env.route.routeCoordinates,
            routeObject: env.route.polyline,
            routeProgress: env.route.progressAlong,
            maneuverAlong: env.route.nextStep?.kind?.isDrawable == true ? env.route.nextStep?.distanceAlong : nil,
            laneFocus: env.route.laneFocusStep,
            // Стрелка манёвра на линии (29.G) — и в машине; выноски полос нет:
            // ряд полос там в карточке манёвра системы (laneRow).
            maneuverKind: env.route.nextStep?.kind,
            maneuverStreet: env.route.nextStep?.street,
            recenterToken: model.recenterRequests,
            modernStyle: true,
            performance: performance,
            lowPower: lowPower,
            // В машине карта всегда «по ходу»: это навигатор. Без курса
            // (стоим) движок карту не крутит и держит последний поворот.
            northUp: false,
            zoomCommand: model.zoomCommand,
            zoomDelta: model.zoomDelta,
            offline: offlineFiles,
            places: false,
            // Ориентиры (мечеть, больница, торговый центр) — экран машины и
            // плитка, по решению (Р5); приборке — нет.
            landmarks: surface != .cluster,
            // Режим «в поездке» всегда: без кафе, номеров домов и подписей
            // дорожек — экран машины читают боковым зрением.
            driving: true,
            // Приборка — малая частота кадров всегда (CarPlaySurface.lowFrameRate):
            // тот же режим, что под полноэкранной тревогой.
            covered: surface.lowFrameRate,
            maneuverMeters: maneuverDistance,
            detail: detail.decision,
            detailMarks: detail.marks,
            destinationApproach: detail.approach,
            // Плитка и приборка — только смотреть: случайный жест снимал
            // слежение, а вернуть его там нечем.
            interactive: surface.interactive,
            healthTag: surface.healthTag,
            inCar: true,
            trafficLines: env.traffic.isShown ? env.traffic.lines : [],
            trafficLinesRevision: env.traffic.linesRevision * 2 + (env.traffic.isShown ? 1 : 0),
            trafficRevision: (env.traffic.revision &* 4_096 &+ env.traffic.usualRevision) &* 2
                &+ (env.traffic.isShown ? 1 : 0),
            trafficSnapshot: env.traffic.isShown ? env.traffic.snapshot : nil,
            trafficUsual: env.traffic.isShown ? env.traffic.usualSnapshot : nil,
            labelLanguage: env.settings.appLanguage.mapCode,
            cursorStyle: env.settings.cursorStyle,
            // Компас вокруг машины и знак смены лимита (29.B) — на карте
            // машины; плитка и приборка малы, там они закрыли бы дорогу.
            compass: surface == .car && carStyle?.compass(daylight: model.isDaylight) != nil,
            compassLook: carStyle?.compass(daylight: model.isDaylight) ?? .phone,
            limitAhead: surface == .car ? env.speedLimits.limitAheadCue : nil,
            // Выбор маршрута: линия целиком, слева — место под карточку
            // вариантов, справа — под кнопки карты.
            overviewCommand: model.overviewCommand,
            // Сверху, снизу и справа — с запасом на полподписи «24 мин»
            // варианта (27.D): подпись встаёт у края кадра и срезалась; снизу
            // ещё и док скорости.
            overviewPadding: UIEdgeInsets(top: safe.top + 40, left: size.width * 0.45,
                                          bottom: safe.bottom + 40 + AppConfig.carPlayDockHeight,
                                          right: model.mapButtonInsets.trailing + 60),
            // Выбор маршрута в машине (CPTripPreview): другие варианты —
            // бледной линией под выбранным, с временем, как на телефоне (27.D).
            // Касаний в окне машины нет — выбирает список шаблона.
            variants: model.isPreviewing && env.route.variants.count > 1 ? env.route.variants.map {
                RouteVariantLine(id: $0.id, polyline: $0.polyline, eta: $0.etaText)
            } : [],
            selectedVariantID: model.isPreviewing ? env.route.selectedID : nil,
            panTotal: model.panTotal,
            // Флаг цели (с 29.H и в машине): у цели — с ореолом и пунктиром.
            destination: detail.destination,
            // Перекрытия и ремонт (12б.5) — в машине тоже: о ремонте говорит
            // голос, и значок должен стоять там, где о нём сказали.
            roadEvents: env.mobile.roadEvents,
            // Места треног (этап 4): серый ромб и в машине, и на плитке.
            tripodPlaces: env.tripodPlaces(),
            onHeading: { model.mapDirection = $0 },
            onBrowse: { model.mapStartedBrowsing() },
            // Значок и камера — по оценке «где машина сейчас» (MarkerPredictor).
            markerMotion: env.location.markerMotion,
            // Плашка улицы и крупные подписи (29.F) — на карте машины и на
            // плитке, где улице есть место левее машины (tileLayout);
            // узкой плитке и приборке она закрыла бы дорогу.
            onStreetName: surface == .car
                || (surface == .dashboard
                    && CarPlaySurface.tileLayout(width: width, height: height, safeLeading: Double(safe.leading),
                                                 safeTrailing: Double(safe.trailing), safeBottom: Double(safe.bottom),
                                                 cursorWidth: cursor.screenWidth).streetWidth != nil)
                ? { model.streetName = $0 } : nil,
            // Крупнее телефона и свой стиль (40J, CarMapStyle) — экран машины
            // и плитка; приборка — как карта поездки.
            carScale: CarMapStyle.scale(for: surface),
            carStyle: carStyle,
            // «Вождение 3D» (43) — та же палитра, что на телефоне, поверх
            // масштаба машины; плитка с 48 — тоже, по своему бюджету. Маршрут
            // в машине — линией, без ленты (Р4, 29.11); приборка — карта поездки.
            drive3D: drive3D,
            drive3DRibbon: ribbon)
    }

    #if DEBUG
    /// Кадр целиком для строки «КАДР» (этап А плана 29.11): те же формулы,
    /// по которым карта ставит «я» и масштаб, — не измерение картинки.
    private func frameShot(me: CLLocationCoordinate2D, size: CGSize, safe: EdgeInsets, cursor: CursorStyle,
                           frame: DriveCamera.Frame, clear: DriveCamera.Clear, courseKnown: Bool,
                           alertID: Int?, ribbon: Bool) -> DriveFrameLine.Shot {
        let width = Double(size.width + safe.leading + safe.trailing)
        let height = Double(size.height + safe.top + safe.bottom)
        let meY = Self.meY(surface: surface, size: size, safe: safe, cursor: cursor, share: frame.carShare)
        let ahead = DriveCamera.visibleAhead(zoom: frame.zoom + model.zoomBias, pitchDegrees: frame.pitchDegrees,
                                             viewHeight: height, carY: meY, latitude: me.latitude,
                                             clearTop: clear.top)
        let alertCamera = alertID.flatMap { id in
            env.location.displayNearestCamera.flatMap { $0.id == id ? $0 : nil }
                ?? env.cameras.cameras.first { $0.id == id }
        }
        let alertSide = alertCamera.map {
            CameraMarkerLook.shownSide(CameraMarkerLook.figure(CameraGlyph(symbol: $0.kind.symbolName) ?? .camera),
                                       tier: .alert, markers: CarMapStyle.scale(for: surface)?.markers ?? 1)
        }
        let tile = surface == .dashboard
            ? CarPlaySurface.tileLayout(width: width, height: height, safeLeading: Double(safe.leading),
                                        safeTrailing: Double(safe.trailing), safeBottom: Double(safe.bottom),
                                        cursorWidth: cursor.screenWidth)
            : nil
        return DriveFrameLine.Shot(
            scene: CarSceneDebug.scene?.rawValue, size: CGSize(width: width, height: height),
            daylight: model.isDaylight, speedKmh: env.location.speedKmh, courseKnown: courseKnown,
            meY: meY, pitch: frame.pitchDegrees, ahead: ahead, alertSide: alertSide,
            routeActive: env.route.isActive,
            line: env.route.isActive && !env.route.routeCoordinates.isEmpty, ribbon: ribbon,
            carAboveGauge: tile?.carAboveGauge,
            me: DriveFrameLine.me(width: width, height: height, meY: meY, cursorWidth: cursor.screenWidth,
                                  cursorHalfHeight: cursor.screenHalfHeight),
            panels: DriveFrameLog.panels(surface: surface.healthTag,
                                         offset: CGPoint(x: safe.leading, y: safe.top)))
    }
    #endif

    /// Новая карта (вернулись из музыки, из схемы) стартует со слежения —
    /// модель обязана сказать то же: иначе после давней панорамы «+/−» шли
    /// в «свободную карту», которой нет, а «к себе» показывал «не следим».
    private func adopt() {
        model.adoptFollowing()
    }

    /// Подпись данных: пять секунд при показе карты, затем тает
    /// (MapAttribution). Нажать кнопку атрибуции в машине нельзя — поэтому
    /// текстом.
    private func attributionLift(size: CGSize, safe: EdgeInsets) -> CGFloat {
        guard surface == .dashboard else { return 0 }
        let bottom = CarPlaySurface.tileAttributionBottom(
            width: Double(size.width + safe.leading + safe.trailing), height: Double(size.height + safe.top + safe.bottom),
            safeLeading: Double(safe.leading), safeTrailing: Double(safe.trailing), safeBottom: Double(safe.bottom),
            cursorWidth: env.settings.cursorStyle.screenWidth)
        return CGFloat(bottom) - 4
    }

    private var attribution: some View {
        MapAttribution(interactive: false)
            .padding(.horizontal, 6)
            .padding(.vertical, 4)
    }

    /// Где «я» по высоте всего окна: приборка — своя доля; экран машины —
    /// CarPlaySurface.carMeY, плитка — tileMeY (29.11, низ по центру). Окно на
    /// всю высоту, доля считается от полной высоты с safe area; `share` —
    /// доля кадра (DriveCamera.Frame.carShare).
    static func meY(surface: CarPlaySurface = .car, size: CGSize, safe: EdgeInsets, cursor: CursorStyle = .arrow,
                    share: Double = AppConfig.carPlayMeShare) -> Double {
        if let fixed = surface.fixedMeY { return fixed }
        let height = Double(size.height + safe.top + safe.bottom)
        if surface == .dashboard {
            return CarPlaySurface.tileMeY(width: Double(size.width + safe.leading + safe.trailing), height: height,
                                          safeLeading: Double(safe.leading), safeTrailing: Double(safe.trailing),
                                          safeBottom: Double(safe.bottom), cursor: cursor, share: share)
        }
        return CarPlaySurface.carMeY(height: height, safeTop: Double(safe.top), safeBottom: Double(safe.bottom),
                                     share: share, cursorHalf: cursor.screenHalfHeight)
    }
}
#endif
