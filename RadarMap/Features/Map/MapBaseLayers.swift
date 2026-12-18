//
//  MapBaseLayers.swift
//  RadarMap
//
//  Наша подложка главного экрана отдельной вью — и это не декомпозиция ради
//  декомпозиции.
//
//  Она читает то, что пишется КАЖДЫМ GPS-тиком: дистанцию до камеры, скорость,
//  координату, курс. Пока они лежали кусками `body` в MapScreen, включённая
//  «Своя схема» или «Движок» пересобирали весь экран вместе с картой,
//  панелями и презентациями раз в секунду.
//
//  Защита от этого на экране была — изоляторы `ApproachOverlayGate`,
//  `LocationFollowDriver` и другие, и рядом с каждым написано,
//  почему он существует. Но прикрывали они только подложку Apple: тот, кто
//  включал НАШУ карту, получал ровно ту болезнь, от которой их заводили.
//
//  Теперь чтение тика заперто внутри этих двух вью: `body` MapScreen читает у
//  них только «какая подложка» и «есть ли сцена».
//

import CoreLocation
import SwiftUI

#if canImport(MapLibre)
/// Карта на движке: охват по скорости и дистанции до камеры, поля вида от
/// панелей (MapFrameState), наклон уходит в ноль, когда камера в охвате.
struct EngineBaseLayer: View {
    var onSelectCamera: (Camera) -> Void = { _ in }
    var onSelectTraffic: (TrafficTap) -> Void = { _ in }
    var onLongPress: (CLLocationCoordinate2D) -> Void = { _ in }
    @Environment(AppEnvironment.self) private var env
    let state: MapFrameState
    /// Общий вид главного экрана: ориентация, 3D, масштаб кнопками — одни на
    /// карту Apple и движок, чтобы кнопки на карте значили одно и то же.
    let map: MapState
    /// Карту накрыл лист во всю высоту (MapScreen.fullSheetShown).
    var sheetCovers = false
    @State private var recenterToken = 0
    /// Экран выбора варианта: маршрут есть, вариантов больше одного, не едем.
    private var choosing: Bool { env.route.variants.count > 1 && !env.location.isTripActive }

    /// Лист камеры над картой — для минимального сдвига (CameraDetailLayout).
    private func detailCover(topLimit: CGFloat) -> EngineMapView.DetailCover? {
        guard let camera = map.selectedCamera, let top = map.cameraCoverTop else { return nil }
        return EngineMapView.DetailCover(generation: map.cameraSelection.generation, cameraID: camera.id,
                                         coordinate: camera.coordinate, windowTop: top, topLimit: topLimit)
    }

    /// Поля кадра «весь маршрут» по измеренным панелям (MapFrameState): доли
    /// высоты обратно в точки. Нижняя доля 0 — «ещё не мерили».
    private func overviewPadding(size: CGSize, insets: MapViewport.Insets) -> UIEdgeInsets {
        let height = Double(size.height)
        let p = RoutePreview.padding(width: Double(size.width), height: height,
                                     panelTop: insets.top * height,
                                     panelBottom: insets.bottom > 0 ? height * (1 - insets.bottom) : 0)
        return UIEdgeInsets(top: p.top, left: p.left, bottom: p.bottom, right: p.right)
    }

    /// Где выноске манёвра можно быть (29.G): между панелями, левее колонки
    /// кнопок. Скорость и улица с 10.12 — в панелях (строка под манёвром и
    /// панель поездки), над нижней панелью ничего не стоит.
    private func calloutFrame(size: CGSize, insets: MapViewport.Insets, clearBottom: Double) -> ManeuverCallout.Frame {
        let clear = ManeuverCallout.clearRect(width: Double(size.width), height: Double(size.height),
                                              topShare: insets.safeTop, bottomShare: clearBottom, left: 0,
                                              right: AppConfig.engineKeepSidePoints,
                                              margin: AppConfig.maneuverCalloutMarginPoints)
        return ManeuverCallout.Frame(clear: clear, blocked: [])
    }

    var body: some View {
        let _ = Perf.event(Perf.Name.engineBody)
        // Без геопозиции («Никогда», ещё нет фикса) карта — не пустая подложка,
        // а город: камеры, поиск и «Итоги» работают и так (12в A10: до 20.10
        // экран был чёрным под двумя баннерами). Значка «я» тогда нет.
        let known = env.location.displayCoordinate ?? env.location.currentCoordinate
        let me = known ?? AppConfig.mapFallbackCenter
        do {
            let insets = state.insets
            let distance = env.location.displayNearestCamera != nil
                ? env.location.displayDistanceToNearest : nil
            let maneuverDistance = env.route.nextStep.map { _ in env.route.nextStepDistance }
            let cameraLine = env.cameraOnLine
            // Размер берётся у КОНТЕЙНЕРА, а не у UIScreen.main.
            //
            // UIScreen.main объявлен устаревшим и вдобавок отвечает неверно
            // ровно там, где это приложение живёт: при подключённом CarPlay
            // «главный экран» может оказаться не телефоном, и курсор машины
            // уехал бы мимо. Геометрия контейнера верна всегда.
            // Без связи — файлы скачанного региона, если машина в нём; со
            // связью — всегда онлайн (свежий выпуск). Отдельной константой:
            // внутри огромного вызова ниже тернарник с опционалом заставлял
            // компилятор выводить типы минутами.
            // Сервер карты лёг при живой связи — тоже на область (S22).
            let offlineFiles: OfflineFiles? = env.network.isMapOnline
                ? nil : env.offlineMaps.offlineFiles(at: env.location.coarseCoordinate ?? me)
            GeometryReader { geo in
                // Что показывать сейчас (MapDetailPolicy, 29.H): вне поездки —
                // всё, как было; в поездке — как в машине, чуть плотнее;
                // «стоим» — гистерезис StopView (29.D).
                let standing = map.stopView.update(speedKmh: env.location.speedKmh,
                                                   active: env.location.isTripActive, at: Date())
                let detail = detail(standing: standing)
                // Низ кадра поездки и место машины — одно значение (10.12):
                // машина прямо над панелью поездки; вне поездки — обзор как был.
                // Доля НЕ обрезана (insets.bottom, не safeBottom): карточка
                // камеры над панелью на SE забирает больше 0,35 высоты, и
                // обрезанная кромка ставила машину под карточку.
                // Строка «Куда едем?» живёт в очереди сверху (4.2): низ кадра —
                // верх панели поездки, без подъёма машины на стоянке.
                let clearBottom = insets.bottom
                let carY = env.location.isTripActive
                    ? TripScreenLayout.phoneMeY(viewHeight: Double(geo.size.height), clearTop: insets.safeTop,
                                                clearBottom: clearBottom,
                                                cursorHalf: env.settings.cursorStyle.screenHalfHeight)
                    : insets.meY
                let liveCourse = map.cameraDirector.parking.course(env.location.displayCourse)
                let cameraCourse: Double? = env.location.isTripActive
                    ? RouteHeading.course(live: liveCourse, route: env.route.headingAhead(from: me)) : nil
                let camera = camera(me: me, size: geo.size, insets: insets, carY: carY, clearBottom: clearBottom,
                                    maneuverDistance: maneuverDistance, keepPoints: detail.keepPoints)
                let inRange = distance.map { $0 <= camera.visibleAhead * AppConfig.engineCameraInRangeShare } ?? false
                let detailCover = detailCover(topLimit: insets.top * geo.size.height)
                ZStack {
                    EngineMapView(
                        coordinate: me,
                        courseDegrees: liveCourse,
                        // Камера: курса нет — по маршруту впереди (только в
                        // поездке); стрелка «я» — живой курс (RouteHeading).
                        cameraCourseDegrees: cameraCourse,
                        spanMeters: camera.spanMeters,
                        anchorY: carY,
                        pitchDegrees: camera.pitchDegrees,
                        // Тот же день/ночь, что у интерфейса (пересчёт раз в
                        // 5 мин и на смене настройки), а не расчёт солнца по
                        // живой координате на каждом фиксе (аудит энергии 19.10).
                        daylight: env.interfaceIsDaylight,
                        // Сумерки «Авто»: подложка перетекает, а не щёлкает (Dusk).
                        duskShare: env.mapDuskShare,
                        houses: env.settings.mapHouses,
                        cameras: [],
                        cameraRevision: env.cameras.revision,
                        liveLookRevision: env.cameras.liveLookRevision,
                        limitRevision: env.speedLimits.indexRevision * 2 + (env.settings.speedLimitsEnabled ? 1 : 0),
                        limitSignIndex: env.settings.speedLimitsEnabled ? env.speedLimits.limitIndex : nil,
                        cameraProvider: { env.cameras.cameras(in: $0, limit: $1) },
                        // Лимит — только у скорости, не под каждой камерой
                        // (владелец, 12.10); заодно нет сотни запросов лимитов
                        // на главном потоке при выезде за край области.
                        limitProvider: nil,
                        alertCameraID: alertCameraID(inRange: inRange),
                        // Вариант B: цвет типа — только у камер на нашем пути;
                        // они же — на линии маршрута (27.B, CameraOnLine).
                        pathCameraIDs: cameraLine.pathIDs,
                        tripCameraScope: env.tripCameraScope,
                        routeCameraIDs: env.routeCameraIDsShown,
                        cameraPoints: cameraLine.points,
                        cameraZone: env.cameraZone(line: cameraLine),
                        tripodZone: env.tripodZone(),
                        familiarCameraIDs: env.location.familiarCameraIDs,
                        ownReportIDs: env.mobile.ownFreshIDs,
                        newCameraIDs: env.roadMemory.newOnMapIDs,
                        route: env.route.routeCoordinates,
                        routeObject: env.route.polyline,
                        routeProgress: env.route.progressAlong,
                        maneuverAlong: env.route.nextStep?.kind?.isDrawable == true ? env.route.nextStep?.distanceAlong : nil,
                        laneFocus: env.route.laneFocusStep,
                        maneuverKind: env.route.nextStep?.kind,
                        // Выноска манёвра (29.G) — в ведении: поездка и маршрут.
                        maneuverCallout: env.location.isTripActive ? ManeuverCallout.content(step: env.route.nextStep) : nil,
                        calloutFrame: calloutFrame(size: geo.size, insets: insets, clearBottom: clearBottom),
                        recenterToken: recenterToken,
                        modernStyle: true,
                        performance: env.thermal.mode,
                        lowPower: ProcessInfo.processInfo.isLowPowerModeEnabled,
                        charging: env.thermal.isCharging,
                        northUp: map.orientation == .following,
                        zoomCommand: map.zoomCommand,
                        zoomDelta: map.lastZoomDelta,
                        offline: offlineFiles,
                        serverEpoch: env.network.serverRecoveries,
                        places: env.settings.mapPlaces,
                        // Ориентиры в поездке (мечеть, больница, ТЦ — как в машине,
                        // план 16.12, Ж): своим слоем поверх «Мест», видимость — по
                        // решению; «Места» выключены — нет и ориентиров.
                        landmarks: env.settings.mapPlaces,
                        driving: env.location.isTripActive,
                        // Хранимый флаг: меняется на въезде и выезде из зоны
                        // камеры, а не на каждом фиксе. Накрыта карта только
                        // полноэкранным окном: в навигации предупреждение —
                        // карточка снизу, при выборе маршрута — сверху, и карта
                        // видна (19.10, 28.K).
                        // Лист во всю высоту — то же: карты под ним не видно.
                        covered: approachCoversMap || sheetCovers,
                        // Ровный ход и развилка — частота кадров (EngineFrames, 36A).
                        maneuverMeters: maneuverDistance,
                        detail: detail.decision,
                        detailMarks: detail.marks,
                        destinationApproach: detail.approach,
                        trafficLines: env.traffic.isShown ? env.traffic.lines : [],
                        trafficLinesRevision: env.traffic.linesRevision * 2 + (env.traffic.isShown ? 1 : 0),
                        trafficRevision: env.traffic.revision &* 2 &+ (env.traffic.isShown ? 1 : 0),
                        trafficSnapshot: env.traffic.isShown ? env.traffic.snapshot : nil,
                        labelLanguage: env.settings.appLanguage.mapCode,
                        cursorStyle: env.settings.cursorStyle,
                        // Знак смены лимита (29.B) — в поездке. Кольца компаса
                        // вокруг машины нет с 10.12: как в машине, карта по ходу.
                        limitAhead: env.location.isTripActive ? env.speedLimits.limitAheadCue : nil,
                        overviewCommand: map.overviewCommand,
                        // Кадр «весь маршрут» — между НАСТОЯЩИМИ панелями (27.D).
                        overviewPadding: overviewPadding(size: geo.size, insets: insets),
                        variants: choosing ? env.route.variants.map {
                            RouteVariantLine(id: $0.id, polyline: $0.polyline, eta: $0.etaText)
                        } : [],
                        selectedVariantID: choosing ? env.route.selectedID : nil,
                        onSelectVariant: { id in
                            env.route.selectVariant(id)
                            UISelectionFeedbackGenerator().selectionChanged()
                        },
                        destination: detail.destination,
                        destinationName: env.route.isActive ? env.route.destinationName : nil,
                        speedKmh: env.location.speedKmh,
                        pressedPoint: map.pressedPoint?.coordinate,
                        roadEvents: env.mobile.roadEvents,
                        cngStations: env.cng.isActive ? env.cng.mapStations : [],
                        parkedCar: env.location.parkedCarOnMap?.coordinate,
                        hotspots: env.settings.tripodHints ? map.visibleHotspots.map(\.coordinate) : [],
                        hotspotLabels: env.settings.tripodHints
                            ? map.visibleHotspots.map { TripodHabit.mapLabel(peak: $0.peak) ?? "" } : [],
                        curbZones: map.curbZones,
                        tripodPlaces: env.tripodPlaces(),
                        centerCommand: map.centerCommand,
                        centerTarget: map.centerTarget,
                        aimPoint: map.isAddingCamera
                            ? AddPointAim.point(width: geo.size.width, height: geo.size.height, insets: insets)
                            : nil,
                        onAim: { map.noteAim($0) },
                        onHeading: { map.noteMapDirection($0) },
                        onBrowse: {
                            map.releaseToFree()
                            returnToFollowLater()
                        },
                        selectedCameraID: map.ringedCameraID,
                        detailGeneration: map.cameraSelection.generation,
                        detailCover: detailCover,
                        onSelectCamera: onSelectCamera,
                        onSelectTraffic: onSelectTraffic,
                        onSelectTripodPlace: { place in map.closeCameraDetailOr { map.selectedTripodPlace = place } },
                        onLongPress: onLongPress,
                        onRegion: { map.updateVisible(for: $0) },
                        onGesture: { map.noteMapTouch() },
                        showsPosition: known != nil,
                        markerMotion: env.location.markerMotion,
                        accuracyHaloMeters: env.location.accuracyHaloMeters(allowed: true),
                        speedRingOver: env.location.speedRingOver(allowed: env.location.isTripActive),
                        // Плашка улицы (29.F): пишет только на смене имени.
                        onStreetName: { map.streetName = $0 },
                        // «Вождение 3D» (43) — только в поездке.
                        drive3D: Drive3D.surface(enabled: env.settings.drive3D,
                                                 phoneTrip: env.location.isTripActive))
                }
                .frame(width: geo.size.width, height: geo.size.height)
                // Подпись данных — над нижней панелью: «i» остаётся, текст
                // тает через пять секунд. Мишень «i» 44 pt, круг 20 — поля
                // считаны от круга: 12 pt от края, 8 pt над панелью; в
                // навигации — над кругом скорости (28.F).
                .overlay(alignment: .bottomLeading) {
                    MapAttribution()
                        .padding(.bottom, max(0, geo.size.height * insets.safeBottom - Theme.Space.tight))
                }
                // Высоту сообщает сама карта: без неё поля панелей не
                // посчитать, и «я» стоял бы под нижней панелью.
                .onAppear { state.setViewHeight(geo.size.height) }
                .onChange(of: geo.size.height) { _, height in state.setViewHeight(height) }
                // Кнопка «моё местоположение» (или «К машине») вывела карту из
                // свободы — движок снова цепляется за машину.
                .onChange(of: map.orientation) { old, new in
                    if old == .free, new != .free { recenterToken += 1 }
                }
            }
        }
    }

    /// Карту сдвинули или отдалили пальцем в поездке: через
    /// `phoneGestureReturnSeconds` без касаний она сама возвращается к «я» с
    /// автомасштабом, как у навигаторов. До 12.12 возвращала только кнопка, и
    /// отдалённая карта так и ехала отдалённой. Вне поездки свободная карта
    /// остаётся свободной.
    private func returnToFollowLater() {
        guard env.location.isTripActive else { return }
        let token = map.armFollowReturn()
        Task { @MainActor in
            while let wait = map.followReturnWait(token: token, after: AppConfig.phoneGestureReturnSeconds) {
                guard env.location.isTripActive else { return }
                if wait <= 0 {
                    map.cycleOrientation(coordinate: env.location.currentCoordinate,
                                         course: env.location.currentCourse, inTrip: true)
                    return
                }
                await Task.pause(seconds: wait)
            }
        }
    }

    /// Окно предупреждения закрывает карту целиком — та же раскладка, что
    /// у самого окна (ApproachAlertView.Layout.current).
    private var approachCoversMap: Bool {
        env.location.isApproachingCamera
            && ApproachAlertView.Layout.current(isTripActive: env.location.isTripActive,
                                                hasRoute: env.route.isActive,
                                                isBuildingRoute: env.route.isBuilding).coversMap
    }

    /// Большая красная булавка с ореолом — тем же фактом, что окно тревоги и
    /// красный чип (isApproachingCamera): стоя без движения её нет.
    private func alertCameraID(inRange: Bool) -> Int? {
        guard inRange, env.location.isApproachingCamera else { return nil }
        return env.location.displayNearestCamera?.id
    }

    /// Решение «что показывать» для телефона (MapDetailPolicy, 29.H). «Стоим»
    /// — гистерезис StopView; накрыта карта — тем же правилом, что
    /// `covered` у движка.
    private func detail(standing: Bool) -> MapDetailInput.Output {
        let trip = env.location.isTripActive
        let covered = approachCoversMap
        return MapDetailInput.read(&map.detailArriving, env: env, surface: .phone, tripActive: trip,
                                   standing: standing, night: !env.interfaceIsDaylight, covered: covered)
    }

    /// Камера карты. В поездке — DriveCamera (общая с машиной): ступень
    /// масштаба по скорости (в городе видны полосы), один наклон, у развилки —
    /// только крупнее, стоя кадр заморожен; плавно во времени.
    /// Вне поездки — обзор города, как раньше. «+ / −» сдвигают масштаб на
    /// ступень за нажатие. Наклон в поездке — как в машине, по скорости
    /// (DriveCamera); «Карта стоя» в «Слоях» решает только обзор вне поездки:
    /// с «Плоской» телефон ехал плоско, а CarPlay рядом — с наклоном (12.12).
    /// На горячем телефоне — плоско: наклон тянет к горизонту втрое больше тайлов.
    private func camera(me: CLLocationCoordinate2D, size: CGSize, insets: MapViewport.Insets,
                        carY: Double, clearBottom: Double, maneuverDistance: Double?,
                        keepPoints: [CLLocationCoordinate2D] = []) -> (spanMeters: Double, pitchDegrees: Double,
                                                                         visibleAhead: Double) {
        let pitchAllowed = env.thermal.mode == .full && (env.location.isTripActive || map.prefers3D)
        let viewHeight = max(1, Double(size.height))
        guard env.location.isTripActive else {
            map.cameraDirector.reset()
            map.noteFrameParked(nil)
            #if DEBUG
            // Показ пробок 33H: ровно заданный масштаб, сверху.
            if let zoom = TrafficDemo.zoom {
                return (DriveCamera.span(zoom: zoom, viewHeight: viewHeight, latitude: me.latitude), 0,
                        DriveCamera.visibleAhead(zoom: zoom, pitchDegrees: 0, viewHeight: viewHeight,
                                                 carY: carY, latitude: me.latitude))
            }
            #endif
            let span = AppConfig.engineOverviewSpan * pow(2, -map.zoomBias)
            let pitch = pitchAllowed ? AppConfig.engineOverviewPitchDegrees : 0
            let zoom = log2(DriveCamera.span(zoom: 0, viewHeight: viewHeight, latitude: me.latitude) / span)
            return (span, pitch, DriveCamera.visibleAhead(zoom: zoom, pitchDegrees: pitch, viewHeight: viewHeight,
                                                          carY: carY, latitude: me.latitude))
        }
        // Ближайшая камера в 500 м — в кадре всегда и в любую сторону: «368 м
        // до радара» над картой, на которой радара не видно, — «куда пропал
        // радар?» (владелец, 12.10); стоя курса нет, и камера бывает сбоку.
        // Поворот — тот, что у карты: север, курс или последний (движок).
        let now = Date()
        // Старт поездки стоя (или без фиксов) — «стоим» для строки сразу,
        // кадр замирает по своему правилу (Director.standing).
        let course = map.cameraDirector.observe(speedKmh: env.location.speedKmh,
                                                course: env.location.displayCourse, at: now, standsAtStart: true)
        map.noteFrameParked(map.cameraDirector.standing)
        // Курс по маршруту — только поворот кадра (поездка; здесь она всегда).
        let heading = RouteHeading.course(live: course, route: env.route.headingAhead(from: me))
        let bearing: Double = map.orientation == .following ? 0
            : (heading >= 0 ? heading : map.displayedDirection)
        // Своя камера («без голоса») — не цель (снимок 63, 21.10).
        let keep = env.location.displayNearestCamera.flatMap {
            DriveCamera.keep(camera: $0.id, at: CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon),
                             familiar: env.location.familiarCameraIDs, from: me, bearing: bearing)
        }
        let clear = DriveCamera.Clear(top: insets.safeTop, bottom: clearBottom,
                                      width: Double(size.width), side: AppConfig.engineKeepSidePoints)
        // У цели кадр держит и её, и ближайшие парковки (29.H) — вместе с камерой.
        let arrivalKeep = keepPoints.map { DriveCamera.Keep.offset(from: me, to: $0, bearing: bearing) }
        let (target, frame) = map.cameraDirector.step(
            speedKmh: env.location.speedKmh, maneuverDistance: maneuverDistance, pitchAllowed: pitchAllowed,
            keep: keep, alsoKeep: arrivalKeep, viewHeight: viewHeight, latitude: me.latitude,
            clear: clear, carY: { _ in carY }, at: now)
        #if DEBUG
        DriveFrameLog.note("телефон", standing: map.cameraDirector.parked, maneuver: maneuverDistance, keep: keep,
                           also: arrivalKeep.count, target: target, frame: frame, bias: map.zoomBias)
        #endif
        let zoom = frame.zoom + map.zoomBias
        return (DriveCamera.span(zoom: zoom, viewHeight: viewHeight, latitude: me.latitude),
                frame.pitchDegrees,
                DriveCamera.visibleAhead(zoom: zoom, pitchDegrees: frame.pitchDegrees, viewHeight: viewHeight,
                                         carY: carY, latitude: me.latitude))
    }
}
#endif
