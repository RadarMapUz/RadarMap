//
//  MapScreen.swift
//  RadarMap
//
//  Главный экран: тёмная карта с камерами, HUD, контролы, добавление, поиск, список, статистика.
//

import SwiftUI
import MapKit
import CoreLocation
import UIKit

struct MapScreen: View {
    @Environment(AppEnvironment.self) var env
    @State var map = MapState()
    /// Заглушку «Не удалось загрузить камеры» убрали — дальше без базы.
    @State var loadErrorHidden = false
    /// Новый заезд, который вытеснит уже выбранный, — ждёт ответа водителя.
    @State var stopToConfirm: PendingStop?
    @State var dismissedApproachID: Int?
    @State var showRouteCameras = false
    /// «По пути» (19.3): заправки, гостиницы, кафе впереди по маршруту.
    @State var showAlongRoute = false
    @State var showLongTrip = false
    /// «Мои места» из нижнего бара: Дом, Работа, недавние — маршрут в один тап.
    @State var showMyPlaces = false
    /// Лист «Слои» — первая строка меню «…» (каркас 13).
    @State var showLayers = false
    /// Экранная модель своей схемы. Живёт всегда, а считается только когда
    /// схема действительно на экране: пустая модель не стоит ничего.
    /// Поля вида (отступы панелей и якорь машины) — их читает наша карта.
    /// Имя историческое: модель заводилась под самодельную схему, а осталась
    /// от неё только геометрия вида, которой пользуется движок.
    @State var frame = MapFrameState()
    /// Нижняя кромка верхних панелей и верхняя кромка нижних, в пунктах окна.
    /// Меряют сами панели; схема переводит их в доли своей высоты.
    @State var topPanelEdge: CGFloat = 0
    @State var bottomPanelEdge: CGFloat = 0
    /// Верх нижней стопки как есть; кромка — applyBottomEdge.
    @State var bottomStackTop: CGFloat = 0
    /// Верх нижней карточки предупреждения о камере (в навигации), nil — нет.
    @State var alertCardEdge: CGFloat?
    /// Низ верхней карточки предупреждения (выбор маршрута, 28.K), nil — нет.
    @State var alertTopEdge: CGFloat?
    /// Нижняя карточка камеры (навигация) на экране — только смена «есть/нет»:
    /// кромку body не читает, а этот флаг читает верхняя карточка поездки.
    @State var alertCardShown = false
    /// Сколько кнопок помещается в колонку справа (TripScreenLayout.columnSlots).
    /// Отдельно от кромок и только при смене: кромки body не читает, а это
    /// число — читает, и писать его на каждый пиксель высоты панели значило
    /// бы пересобирать весь экран с картой (Perf.mapBody).
    @State var columnSlots: Int?
    /// Разовая подсказка о жесте (см. OneTimeHints): максимум одна за запуск.
    @State var activeHint: OneTimeHints.Hint?
    /// «Что нового» после обновления (WhatsNew) — среди листов карты, чтобы
    /// диплинк виджета закрывал его вместе с остальными.
    @State var showsWhatsNew = false
    @State var hintConsumedThisLaunch = false
    /// Срок показанной подсказки идёт (MapScreen.hintDidAppear).
    @State var hintTimerArmed = false
    /// «Батарея садится — погасите экран»: поездка началась, заряд тает, а
    /// зарядки нет.
    @State var showBatterySaverHint = false
    /// Открытое меню на карте: «Карта» (слои) или «Оповещения» (тап по HUD).
    /// Одно на экран, переходы — MapPopover.next (MapScreen+Popovers).
    @State var popover: MapPopover?
    /// Итог только что завершённой поездки («Поездка сохранена») и деталка из него.
    @State var tripEndRecord: TripRecord?
    @State var tripEndDetail: TripRecord?
    /// Экран «Штрафы» с карты: напоминание об оплате (radarmap://fines).
    @State var showFines = false
    /// Лист камеры уступил другому листу: тот выставят заново, когда лист
    /// камеры уедет (MapScreen+Popovers, yieldCameraDetail).
    @State var cameraYieldPending = false
    /// Лист «Дорога на работу/домой» без «Итогов» — снимки `-openScreen commute` (DEBUG).
    @State var debugCommute: Commute.Summary?
    /// Текст ссылки «Поделиться прибытием» для системного листа.
    @State var etaSharePayload: ActivityTextPayload?
    /// «Задерживаюсь: буду в 9:07» — лист от экрана, а не от плашки (8.8.14).
    @State var lateSharePayload: ActivityTextPayload?
    @Environment(\.scenePhase) var scenePhase
    /// Пикер типа отметки (радар/тренога/пост/ДТП) для выбранной точки.
    @State var reportPoint: MapPoint?
    /// Область карты для системных контролов MapKit. Своих в ней не осталось
    /// (компас убран), но scope нужен `Map(scope:)`.

    /// Что нужно водителю прямо сейчас: правила видимости — в MapMode,
    /// а не россыпью условий по вёрстке (см. MapMode.swift).
    var mode: MapMode {
        MapMode.current(isTripActive: env.location.isTripActive, hasRoute: env.route.isActive)
    }

    var body: some View {
        @Bindable var map = map
        // Событие, а не интервал: у пересборки тела нет длительности, которую
        // мы могли бы измерить изнутри, — ценно её КОЛИЧЕСТВО. Здесь висит
        // карта с двумя сотнями маркеров, и каждая лишняя пересборка стоит
        // дороже всего, что мы считаем на тике. На дорожке приборов частота
        // этих точек и есть ответ, нужна ли изоляция слоя карты.
        //
        // `let _ =` — не стиль, а единственная форма, которую пропускает
        // ViewBuilder: голый вызов в его блоке — это значение типа `()`, а он
        // требует `View`. Тем же приёмом пользуется `Self._printChanges()`.
        let _ = Perf.event(Perf.Name.mapBody)

        // Один расчёт на проход body, а не три. Внутри «Авто» лежит NOAA-счёт
        // восхода: он дешёвый, но вызывать его трижды за кадр незачем.
        let scheme = mapColorScheme

        ZStack {
            // Тема только у карты: интерфейс остаётся тёмным «радар-детектором»,
            // а подложка днём может быть светлой (тёмная на солнце бликует).
            baseLayer(scheme: scheme)

            // Затемнение под статус-баром: часы и батарея не тонут в карте.
            VStack(spacing: 0) {
                LinearGradient(colors: [Theme.background.opacity(0.7), .clear],
                               startPoint: .top, endPoint: .bottom)
                    .frame(height: 110)
                Spacer()
            }
            .ignoresSafeArea(edges: .top)
            .allowsHitTesting(false)

            if map.isAddingCamera { AddPointCrosshair(frame: frame) }

            // Всё, что читает тик GPS, — только пока экран на виду.
            //
            // Профиль свёрнутого приложения в поездке (Time Profiler, 11.10)
            // показал главный поток, занятый SwiftUI: AttributeGraph
            // пересчитывал HUD скорости, панель поездки и плашки на каждом
            // фиксе, хотя экран не видел никто, — ~9 % ядра часами, в кармане
            // и в держателе на солнце. Подложка в фоне уже выгружается
            // (baseLayer); здесь — живые цифры поверх неё. Вернулись — слои
            // собираются заново первым же тиком; листы и маршрут живут не тут.
            if scenePhase != .background {
                // Панели знают, что под ними светлая карта: днём их фон плотнее,
                // иначе белые цифры на солнце тонут в стекле.
                // Полоса пути у правого края — под панелями, над картой.
                RouteProgressRailGate(frame: frame)
                topLayer
                    .environment(\.onLightMap, scheme == .light)
                bottomLayer
                    .environment(\.onLightMap, scheme == .light)

                // Свечения по краям при превышении больше нет (каркас 2):
                // превышение — красная цифра прибора, один сигнал вместо трёх.

                // Следование за GPS: единственный подписчик locationTick.
                LocationFollowDriver(map: map)
                // Камера на подходе — плитки «Ещё» и лист «Слои» уходят: лист
                // лежит над предупреждением и закрыл бы его панель. В поездке
                // уходят и остальные листы: окно оповещения — оверлей экрана,
                // и открытый лист лёг бы поверх него (аудит 07.12).
                CameraAlertWatch {
                    send(.cameraAlert)
                    showLayers = false
                    if env.location.isTripActive { closeSheetsForLink() }
                }
            }
        }
        // Меню на карте — над всеми панелями, но под предупреждением о
        // камере и ошибкой загрузки (оверлеи ниже): касание мимо меню
        // закрывает его и не доходит ни до карты, ни до кнопок (20.10).
        .overlayPreferenceValue(MapPopoverAnchors.self) { anchors in
            popoverLayer(anchors)
        }
        .task {
            map.configure(env.cameras, speedLimits: env.speedLimits, thermal: env.thermal,
                          hotspots: env.hotspots)
            map.filter = env.settings.filter
            // 3D переключается из панели «Карта» и меню «…»: кнопки в колонке
            // нет с этапа 31, и наклон берётся из настройки при старте.
            map.prefers3D = env.settings.map3D
            // Если карта уже отдала регион до конфигурации (статичный старт без геопозиции) —
            // пересчитываем принудительно, иначе аннотации не появятся до первого движения карты.
            map.invalidateVisible()
            if let coordinate = env.location.currentCoordinate {
                map.snapToUserOnce(coordinate)   // геопозиция уже известна — сразу к своим камерам
            }
            followTripOnAppear()
            #if DEBUG
            openScreenFromLaunchArguments()
            // Скриншот-хук: `-demoGhost [late|tight|ok]` — строка «Работа · 9:12 ·
            // +4 мин»; со словом — с запасом до срока «быть к».
            let arguments = ProcessInfo.processInfo.arguments
            if let at = arguments.firstIndex(of: "-demoGhost") {
                let mode = arguments.indices.contains(at + 1) ? arguments[at + 1] : ""
                Task {
                    await Task.pause(seconds: 4)
                    let arrival = Date().addingTimeInterval(22 * 60)
                    let minutes = ["late": -7, "tight": 3, "ok": 9][mode]
                    let slack = minutes.map {
                        CommuteGhost.TargetSlack(state: .raw(minutes: Double($0)), minutes: $0,
                                                 deadline: arrival.addingTimeInterval(Double($0) * 60))
                    }
                    // `shift` — «+6 мин · пробка впереди» и фраза голосом (24.3);
                    // `early` — ранний прогноз с вилкой «± 3 мин».
                    env.commuteLive.showDemo(direction: .toWork, arrival: arrival,
                                             deltaMinutes: mode == "shift" ? 6 : mode == "early" ? 0 : 4,
                                             slack: slack, reason: mode == "shift" ? .jamAhead : nil,
                                             spreadMinutes: mode == "early" ? 3 : nil,
                                             speaksShift: mode == "shift")
                }
            }
            // Скриншот-хук: `-whatsNew` — показать «Что нового» снова.
            if ProcessInfo.processInfo.arguments.contains("-whatsNew") {
                Storage.set(0, for: .whatsNewEdition)
            }
            #endif
            // Подсказка о жесте — после того как карта обжилась: чип поверх
            // стартовой анимации читается как сбой, а не как помощь.
            Task {
                await Task.pause(seconds: 3)
                // «Что нового» — вместо разовой подсказки, а не поверх неё:
                // подсказка под листом сгорела бы, а у обновившихся она одна
                // на всю жизнь (ревью 19.10).
                if !maybeShowWhatsNew() { maybeShowHint() }
                // Каталог областей — маленький подписанный файл: без него
                // нечего предложить ни дома, ни в чужой области.
                if env.offlineMaps.catalog == nil, env.network.isOnline, !env.network.isConstrained {
                    await env.offlineMaps.refreshCatalog()
                }
                env.prefetchOfflineSearchIfNeeded()
            }
        }
        .onChange(of: env.settings.filter) { _, newValue in
            map.filter = newValue
            map.invalidateVisible()
        }
        // «Объёмный вид в поездке» (43) включает и снимает наклон через map3D.
        .onChange(of: env.settings.map3D) { _, on in map.prefers3D = on }
        // Лист камеры встал на новый размер — колонка пересчитывает место.
        .onChange(of: map.cameraCoverTop) { _, _ in updateColumnSlots() }
        // Над листом камеры карта живая: «Куда», «…» и чипы могут попросить
        // свой лист — лист камеры уступает.
        .onChange(of: otherSheetRequested) { _, requested in
            if requested { yieldCameraDetail() }
        }
        .onChange(of: env.cameras.revision) { _, _ in
            // Любое изменение данных (загрузка базы, свои камеры, скрытие) —
            // карта; region-мониторинг пересобирает AppEnvironment.
            map.invalidateVisible()
        }
        .onChange(of: env.speedLimits.indexRevision) { _, _ in
            // База лимитов приехала позже первого слоя — пересобираем маркеры,
            // чтобы появились мини-знаки «60».
            map.invalidateVisible()
        }
        // Один лист на серию выборов (CameraSelection): камера, выбранная
        // через карту под открытым листом, меняет его содержимое, а не
        // закрывает и открывает лист заново.
        .sheet(isPresented: Binding(get: { map.cameraSelection.isPresented },
                                    set: { [generation = map.cameraSelection.generation] shown in
                                        if !shown { map.closeCameraDetail(generation: generation) }
                                    }),
               onDismiss: cameraDetailDidDismiss) {
            CameraDetailHost(map: map,
                             onRoute: !env.location.hasLocation ? nil : { camera in
                                 buildRoute(to: camera.coordinate, name: camera.displayTitle)
                             })
        }
        .sheet(item: $map.selectedTraffic) { tap in
            TrafficTapSheet(tap: tap)
        }
        .sheet(item: $map.selectedTripodPlace) { place in
            TripodPlaceSheet(place: place)
        }
        .sheet(isPresented: $map.showTrafficLegend) {
            TrafficLegendSheet(score: env.traffic.cityScore)
        }
        .sheet(isPresented: $map.showSearch) {
            // Без геопозиции кнопки маршрута прячем, как в соседних шитах:
            // мёртвая кнопка, молча закрывающая поиск, хуже её отсутствия.
            // Выбранное место — точкой на карте с её панелью («Маршрут сюда»,
            // «Радар здесь»): раньше карта только сдвигалась, и что выбрано,
            // оставалось угадывать.
            SearchView(onSelect: { coordinate, title in
                           map.move(to: coordinate)
                           withMotion(Motion.standard) {
                               map.pressedPoint = MapPoint(coordinate: coordinate, title: title)
                           }
                       },
                       onRoute: !env.location.hasLocation ? nil
                           : { coord, name in buildRoute(to: coord, name: name) },
                       onAddStop: !env.location.hasLocation || !env.route.isActive ? nil
                           : { coord, name in addStop(coord, name: name) },
                       mapCenter: map.focus)
        }
        .sheet(isPresented: $showsWhatsNew) { WhatsNewSheet() }
        // «Новые камеры на ваших дорогах» с плашки над картой — тот же экран,
        // что строка в «Итогах» (CameraNewsPage).
        .sheet(isPresented: $map.showCameraNews) {
            SheetPage(title: Text(String(localized: "Новые камеры: \(env.roadMemory.news.count)")),
                      scrolls: false, onClose: { map.showCameraNews = false }) {
                CameraNewsPage(items: env.roadMemory.news)
            }
        }
        // Вопрос называет оба заезда (каркас 25): «Оставить» было двусмысленно.
        .confirmationDialog(Text(String(format: String(localized: "Заменить «%1$@» на «%2$@»?"),
                                        stopToConfirm?.replacing ?? "", stopToConfirm?.name ?? "")),
                            isPresented: Binding(get: { stopToConfirm != nil },
                                                 set: { if !$0 { stopToConfirm = nil } }),
                            titleVisibility: .visible,
                            presenting: stopToConfirm) { pending in
            Button("Заменить") {
                performAddStop(pending.coordinate, name: pending.name)
            }
            Button("Отмена", role: .cancel) {}
        } message: { _ in
            Text("Заезд в маршруте один: новый заменит прежний.")
        }
        .sheet(isPresented: $showRouteCameras) {
            RouteCamerasSheet(onSelect: { focusInTrip($0) })
        }
        .sheet(isPresented: $showAlongRoute) {
            AlongRouteSheet(onPick: { venue in addStop(venue.point, name: venue.title) })
        }
        .sheet(isPresented: $showLongTrip) {
            LongTripSheet(onFocus: { focusInTrip($0) },
                          onPick: { venue in addStop(venue.point, name: venue.title) })
        }
        .sheet(isPresented: $showLayers) {
            MapLayersSheet(traffic: setting(\.trafficShown),
                           places: setting(\.mapPlaces),
                           houses: setting(\.mapHouses),
                           threeD: Binding(get: { env.settings.map3D },
                                           set: { on in
                                               env.settings.map3D = on
                                               map.prefers3D = on
                                           }),
                           drive3D: setting(\.drive3D),
                           zoomButtons: setting(\.mapZoomButtons),
                           trafficPaused: !env.config.current.isTrafficEnabled)
        }
        .sheet(isPresented: $showMyPlaces) {
            // Те же два пути, что у поиска: с геопозицией — маршрут, без неё —
            // точка на карте с её панелью, а не мёртвая строка.
            MyPlacesSheet(onRoute: !env.location.hasLocation ? nil
                              : { coord, name in buildRoute(to: coord, name: name) },
                          onShow: { coordinate, title in
                              map.move(to: coordinate)
                              withMotion(Motion.standard) {
                                  map.pressedPoint = MapPoint(coordinate: coordinate, title: title)
                              }
                          })
        }
        .sheet(isPresented: $map.showSettings) { SettingsView() }
        .sheet(isPresented: $map.showStats) {
            TripStatsSheet(onRoute: !env.location.hasLocation ? nil : { coord, name in
                buildRoute(to: coord, name: name)
            })
        }
        // Деталка из карточки «Поездка сохранена» — без захода в Итоги.
        // «Поделиться прибытием»: ссылка начинает обновляться, только если
        // её действительно отправили.
        .sheet(item: $etaSharePayload) { payload in
            ActivityTextSheet(text: payload.text) { sent in
                sent ? env.etaShare.confirmShared() : env.etaShare.cancelPrepared()
            }
            .presentationDetents([.medium, .large])
        }
        .sheet(item: $lateSharePayload) { payload in
            ActivityTextSheet(text: payload.text) { _ in }
                .presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $showFines) { FinesScreen() }
        .sheet(item: $debugCommute) { CommuteDetailSheet(summary: $0) }
        .sheet(item: $tripEndDetail) { record in
            TripDetailSheet(record: record,
                            onRoute: !env.location.hasLocation ? nil : { coord, name in
                buildRoute(to: coord, name: name)
            })
        }
        // Окно камеры читает дистанцию каждый тик — в фоне его не держим
        // (то же правило, что у слоёв выше).
        .overlay { if scenePhase != .background { approachOverlay } }
        // Диплинки на статистику (DeepLink.parse):
        // radarmap://trip/<id> — пуш «Итоги поездки», открывает ЭТУ поездку;
        // radarmap://trip — виджет недели на локскрине,
        // radarmap://stats — домашний виджет километров,
        // radarmap://fines — напоминание о сроке оплаты штрафа,
        // radarmap://places — виджет «Дорога» без адресов;
        // radarmap://go/home — маршрут, см. handleGoLink.
        .onOpenURL { url in
            if handleGoLink(url) { return }
            guard let link = DeepLink.parse(url) else { return }
            closeSheetsForLink()
            // Деталка — отдельный шит карты: поверх открытых Итогов не встанет.
            if link != .stats { map.showStats = false }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) {
                switch link {
                case .stats:
                    map.showStats = true
                case .trip(let id):
                    // Записи нет (склеена, стёрта) — обзор лучше пустого экрана.
                    if let record = env.trip.history.first(where: { $0.id == id }) {
                        tripEndDetail = record
                    } else {
                        map.showStats = true
                    }
                case .lastTrip:
                    if let last = env.trip.history.first { tripEndDetail = last } else { map.showStats = true }
                case .fines:
                    showFines = true
                case .places:
                    showMyPlaces = true
                }
            }
        }
        .onChange(of: env.location.nearestCamera?.id) { _, _ in
            dismissedApproachID = nil   // новая ближайшая камера — снова показываем предупреждение
        }
        // Меню не переживает лист, старт и конец поездки и уход в фон
        // (MapPopover.Event): после них его никто не ждёт.
        .onChange(of: isSheetShown) { _, shown in
            if shown { send(.sheetOpened) }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background { send(.background) }
            if phase == .active { followTripOnAppear() }
        }
        // Встал вопрос на ходу — меню уходит, первое касание достаётся вопросу.
        .onChange(of: map.roadPrompt) { _, prompt in
            if prompt != nil { send(.promptShown) }
        }
        // Проезд чужой передвижной отметки отслеживает MobileCameraService на
        // каждом фиксе (LocationService.onAcceptedFix) — не вью: вью без
        // экрана не живёт, а onChange(locationTick) прямо здесь делал бы весь
        // body зависимым от тика.
        .onChange(of: env.location.isTripActive) { was, active in
            send(.tripStateChanged)
            if DriveCamera.phoneBiasResets(wasTrip: was, isTrip: active) { map.resetZoomBias() }
            // Карта сама встаёт «по ходу движения» на старте и возвращается на
            // север после — но только если человек не выбирал ориентацию сам.
            // Раньше выбор терялся дважды за поездку, молча и поверх нажатой
            // кнопки (plan_app_ui.md, У10).
            // Ручным считается только выбор внутри поездки (MapState).
            if let next = map.orientationForTripChange(active: active) {
                map.apply(orientation: next,
                          coordinate: env.location.currentCoordinate,
                          course: env.location.currentCourse, inTrip: active)
            }
            if active {
                withMotion { tripEndRecord = nil }   // поехали снова — старый итог не актуален
                // Старт поездки — время для подсказок: про жёлтую кнопку (она
                // видна только в поездке) и про экран, если батарея тает без
                // зарядки. Спидометра, который открывался здесь сам и накрывал
                // карту, больше нет — карта за рулём остаётся картой.
                maybeShowHint()
                maybeSuggestScreenOffForBattery()
            } else {
                maybeShowTripEnd()
            }
        }
    }

    // MARK: - Карта

    /// Поездка уже шла, когда экран появился или сцена ожила: смены
    /// `isTripActive` не было, и без этого карта ехала севером вверх.
    func followTripOnAppear() {
        guard let next = MapState.orientationOnAppear(isTripActive: env.location.isTripActive,
                                                      current: map.orientation,
                                                      chosenByHand: map.tripHandChoice) else { return }
        map.apply(orientation: next, coordinate: env.location.currentCoordinate,
                  course: env.location.currentCourse, inTrip: true)
    }

    /// Тема подложки: авто — по СОЛНЦУ в точке пользователя, не по будильнику.
    /// Прежние часы 6–19 врали дважды в год по часу: в декабре в 18:30 темно,
    /// а карта слепила белым. Без координаты — прежнее грубое правило (Sun).
    var mapColorScheme: ColorScheme {
        switch env.settings.mapAppearance {
        case .dark:  return .dark
        case .light: return .light
        case .auto:
            // Тот же день/ночь, что у интерфейса и CarPlay (AppEnvironment,
            // раз в 5 мин): не NOAA-расчёт в body и не своя точка.
            return env.interfaceIsDaylight ? .light : .dark
        }
    }

    /// Отдать схеме измеренные кромки панелей.
    ///
    /// Одной точкой, а не двумя вызовами из двух замеров: поля приходят
    /// парой, и половина пары — это неверная проекция на один кадр.
    func applySketchInsets() {
        frame.setPanelEdges(top: MapFrameState.topEdge(panel: topPanelEdge, overlay: alertTopEdge),
                            bottom: MapFrameState.bottomEdge(panel: bottomPanelEdge, overlay: alertCardEdge))
    }

    /// Подложка. Сам этот кусок body НЕ читает ничего, что пишется на тике:
    /// наша карта вынесена отдельной вью (MapBaseLayers), и чтение скорости,
    /// дистанции и координаты заперто внутри неё. Пока это лежало здесь,
    /// включённая своя карта пересобирала весь экран раз в секунду.
    @ViewBuilder
    func baseLayer(scheme: ColorScheme) -> some View {
        // В фоне (свёрнуто, экран погашен) карты нет ВОВСЕ: вью карты оставалась
        // смонтированной, движок держал память GPU и тайлов, а body и
        // updateUIView крутились на каждом фиксе — в поездке часами. Фоновая
        // поездка живёт ради предупреждений, и пик памяти в 700+ МБ (jetsam,
        // docs/crash_carplay_memory.md) — ровно то, за что iOS её убивает.
        // `.inactive` (шторка, пункт управления) карту не трогает: это секунды.
        if scenePhase == .background {
            Theme.background.ignoresSafeArea()
        } else {
            mapBase(scheme: scheme)
        }
    }

    /// Открыт лист только на всю высоту (Итоги, Настройки, поиск…): карты
    /// под ним не видно, рисовать её на полной частоте незачем. Листы на
    /// `.medium` сюда не входят — над ними карта видна.
    var fullSheetShown: Bool {
        map.showSettings || map.showStats || map.showSearch || map.showCameraNews
            || showsWhatsNew || showLongTrip || showFines || tripEndDetail != nil || debugCommute != nil
    }

    @ViewBuilder
    func mapBase(scheme: ColorScheme) -> some View {
        #if canImport(MapLibre)
        // Карту рисует движок — единственная подложка с 11.10 (карта Apple и
        // схема убраны по слову владельца). Панели поверх — те же: они про
        // скорость и камеры, а не про подложку.
        EngineBaseLayer(onSelectCamera: { map.select($0) },
                        onSelectTraffic: { tap in
                            // Под открытым листом камеры касание мимо неё
                            // закрывает лист: второй лист поверх не встанет.
                            map.closeCameraDetailOr { map.selectedTraffic = tap }
                        },
                        onLongPress: { selectPoint(at: $0) },
                        state: frame, map: map, sheetCovers: fullSheetShown)
            .ignoresSafeArea()
        #else
        // Без пакета движка карты нет вовсе: это сборочный выключатель, а не
        // режим приложения. Предупреждения о камерах работают и без неё.
        ZStack {
            Theme.background.ignoresSafeArea()
            Text("Карта недоступна в этой сборке")
                .font(.dense(15, .semibold))
                .foregroundStyle(Theme.textSecondary)
        }
        #endif
    }

}

// Изоляторы пер-тиковых чтений (ApproachOverlayGate,
// ManeuverBannerGate, DrivingHintChip, LocationFollowDriver) живут в
// MapTickGates.swift: они ЕДИНСТВЕННЫЕ читают то, что меняется каждый GPS-тик.
// Новое такое чтение добавляется туда, а не в body MapScreen.

/// Однострочная подсказка-капсула под HUD (см. OneTimeHints).
struct HintChip: View {
    let text: String
    /// Справка — текстом интерфейса: синий только у нажимаемого.
    var tint: Color = Theme.textPrimary

    var body: some View {
        Text(text)
            .font(.dense(15, .semibold))
            .foregroundStyle(tint)
            .padding(.vertical, Theme.Space.gap)
            .mapChip()
            .transition(.move(edge: .top).combined(with: .opacity))
    }
}

/// Заезд, ждущий ответа «заменить прежний?».
struct PendingStop: Equatable {
    let coordinate: CLLocationCoordinate2D
    let name: String
    let replacing: String

    static func == (a: PendingStop, b: PendingStop) -> Bool {
        a.name == b.name && a.replacing == b.replacing
            && a.coordinate.latitude == b.coordinate.latitude && a.coordinate.longitude == b.coordinate.longitude
    }
}
