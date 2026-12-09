//
//  MapScreen+BottomPanels.swift
//  RadarMap
//
//  Главный экран: нижние панели — маршрут, точка на карте, конец поездки, заезд.
//

import SwiftUI
import MapKit
import CoreLocation
import UIKit

extension MapScreen {

    // MARK: - Низ: панель действий / режим добавления

    /// Панели поверх карты снизу: панель поездки, плашки, кнопки действий.
    ///
    /// Отдельным свойством по той же причине, что и верхние: схема обязана
    /// знать, докуда её закрыли снизу, а измерить это можно только у самих
    /// панелей — у стопки с распоркой высота всегда во весь экран.
    @ViewBuilder
    var bottomPanels: some View {
        VStack(spacing: 10) {
            RouteBuildCard { target in
                buildRoute(to: CLLocationCoordinate2D(latitude: target.latitude, longitude: target.longitude),
                           name: target.name)
            }
            if map.isAddingCamera {
                AddCameraBar(
                    tripod: { tripodAvailability },
                    onCancel: { map.isAddingCamera = false },
                    onAdd: { kind, name in addPoint(kind: kind, name: name) }
                )
                .transition(.move(edge: .bottom).combined(with: .opacity))
            } else if let point = map.pressedPoint {
                MapPointBar(
                    title: point.title,
                    coordinate: point.coordinate,
                    onRoute: !env.location.hasLocation ? nil : {
                        buildRoute(to: point.coordinate, name: point.title ?? String(localized: "Точка на карте"))
                        withMotion { map.pressedPoint = nil }
                    },
                    // В поездке с маршрутом «Маршрут сюда» молча заменил бы
                    // маршрут — вместо жёлтой «Заехать по пути» и «Новый маршрут» (8б).
                    onAddStop: !(env.route.isActive && env.location.isTripActive) ? nil : {
                        addStop(point.coordinate, name: point.title ?? String(localized: "Точка на карте"))
                        withMotion { map.pressedPoint = nil }
                    },
                    onRadar: {
                        withMotion {
                            map.pressedPoint = nil
                            reportPoint = point   // дальше — выбор типа отметки
                        }
                    },
                    radarNote: { reportReach(at: point.coordinate).note },
                    onOwnCamera: {
                        // Прицел встаёт на выбранную точку — пользователь при
                        // желании доводит позицию вручную.
                        startAddingPoint(at: point.coordinate)
                    },
                    onCancel: {
                        withMotion { map.pressedPoint = nil }
                    }
                )
            } else if let report = reportPoint {
                ReportPickerBar(
                    roadKinds: env.mobile.roadEventsSupported ? ReportKind.roadOffered : [],
                    onPick: { kind in
                        // Место показано пальцем, тип выбран из списка — это
                        // осознанная постановка: проверку «вы стоите» она
                        // проходит, а защиту от дублей и счётчик получает.
                        // Отклик — ПО ИТОГУ, а не сразу: прежний безусловный
                        // «успех» звучал одинаково и когда отметка ушла, и
                        // когда её отбросили как дубль.
                        let reach = reportReach(at: report.coordinate)
                        if let refusal = reach.note {
                            UINotificationFeedbackGenerator().notificationOccurred(.warning)
                            env.alerts.speak(refusal)
                            withMotion { reportPoint = nil }
                            return
                        }
                        Task {
                            let outcome = await env.mobile.quickReport(
                                kind: kind,
                                coordinate: report.coordinate,
                                speedKmh: env.location.speedKmh,
                                isTripActive: env.location.isTripActive,
                                placement: .deliberate,
                                fix: nil,
                                touchedAt: reach.observedAt ?? Date())
                            UINotificationFeedbackGenerator()
                                .notificationOccurred(outcome.isSuccess ? .success : .warning)
                            // Итог — словами, как у прицела: одна вибрация не
                            // отличает «принято» от «уже отметили здесь» (92).
                            env.alerts.speak(outcome.spoken(for: kind))
                        }
                        withMotion { reportPoint = nil }
                    },
                    onCancel: { withMotion { reportPoint = nil } }
                )
            } else {
                // Вопрос на ходу вне поездки (покой, выбор маршрута) — на месте
                // прежних плашек. В поездке им становится сама панель поездки
                // (вариант B, этап 45); кого показать — RoadPromptDriver.
                RoadPromptStandalone(map: map, tripBarShown: promptsInTripBar, onLateShare: shareLate)
                // Одна карточка снизу (26б): что из карточек вне очереди видно
                // рядом с вопросом — MapBottomSlot.
                let slot = bottomSlot
                // Итог поездки — сразу после стопа, в момент, когда цифры
                // интереснее всего (см. maybeShowTripEnd про условия показа).
                if slot.tripEnd, let record = tripEndRecord {
                    TripEndCard(
                        record: record,
                        onDetail: { chosen in
                            withMotion(Motion.standard) { tripEndRecord = nil }
                            tripEndDetail = chosen
                        },
                        onMerged: { tripEndRecord = env.trip.history.first },
                        onDismiss: {
                            withMotion(Motion.standard) { tripEndRecord = nil }
                        })
                }
                if arrivalShown, let arrival = env.route.lastArrival {
                    // «Вы на месте» — НА МЕСТЕ панели поездки, а не поверх
                    // экрана: у карточки своя «Завершить поездку», и второй
                    // «стоп» рядом с ней означал бы вопрос, какой настоящий.
                    // Вопрос на ходу старше — карточка ждёт под ним.
                    if slot.arrival {
                        ArrivalCardView(arrival: arrival, onDismiss: {
                            withMotion(Motion.standard) { env.route.dismissArrival() }
                        })
                    }
                } else if TripScreenLayout.showsTripBar(mode: mode, arrivalShown: arrivalShown) {
                    // Панель поездки — ниже, после всей цепочки: одна на все
                    // ветки (см. там). Здесь ветка лишь занимает её место,
                    // чтобы маршрут и подсказки не встали вместо неё.
                    EmptyView()
                } else if mode.showsRoutePanel, env.route.isActive {
                    RoutePanel(
                        onShowCameras: { showRouteCameras = true },
                        onTripToggle: { toggleTrip() },
                        onRemoveStop: { removeStop() },
                        onShowLongTrip: { showLongTrip = true },
                        onSelectVariant: { id in
                            env.route.selectVariant(id)
                            showVariantsOverview()
                        }
                    )
                    // Строится новый маршрут: панель показывает старый, и
                    // «Поехали» на ней сейчас уводило бы не туда.
                    .disabled(env.route.isBuilding)
                    .opacity(env.route.isBuilding ? 0.55 : 1)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                } else {
                    // ОДНА плашка, а не четыре разом.
                    //
                    // Каждая заводилась по своей причине и права по
                    // отдельности; вместе они делили внимание на четыре — за
                    // рулём, где на взгляд есть доля секунды. Приоритет
                    // считается один раз (BottomHint.choose) и не
                    // оспаривается: требующее решения старше сообщающего.
                    switch bottomHint {
                    case .driving:
                        // Только старт: подсказка живёт до следующего фикса,
                        // и второе касание через toggle завершало бы поездку.
                        if slot.driving {
                            DrivingHintChip {
                                if !env.location.isTripActive { toggleTrip() }
                            }
                        }
                    case .destinations:
                        // Куда поедем — чипами дока (IdleDock), синим — при
                        // уверенной догадке.
                        // «Карта без интернета?» — по разу на область; ход загрузки там же.
                        // Где оставили машину — капсулой, пока отошли от неё.
                        //
                        // Пока висит вопрос «Радар ещё стоял?» / «Ещё
                        // перекрыто?» (20 с), подсказки уступают ему место: на SE
                        // с крупным шрифтом вопрос, «Машина», «Домой» и бар вместе
                        // загоняли обязательные кнопки колонки под карточку.
                        // Машина и карта без интернета — после всех (26б, №11).
                        if slot.extras {
                            ParkedCarChip(map: map)
                            OfflineOfferCard(ownMap: true)
                        }
                        // «Начать поездку» при ручном старте — кнопкой дока (1в).
                    case .none:
                        EmptyView()
                    }
                }
                // Карточка «Карта по пути» на экране — бар уступает ей место до
                // ответа: на SE иначе ей негде встать, не загнав обязательные
                // кнопки колонки под себя (CorridorOfferPlacement).
                // Пока выбирают маршрут, док уступает место панели маршрута:
                // два слоя по 140 pt зажимали карту маршрута (этап 31).
                if mode.showsActionBar, !map.corridorCardShown, !env.route.isActive {
                    actionBar
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height in
                            if abs(height - map.actionBarHeight) > 0.5 { map.actionBarHeight = height }
                        }
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            // В поездке: компактная строка (прибытие · остаток · камера · стоп) —
            // максимум экрана отдан карте, и она не прячется вместе с кнопками.
            //
            // ОДНА на все ветки и всегда последним ребёнком стопки. Точка на
            // карте или выбор типа отметки встают НАД ней: раньше долгий тап
            // на ходу убирал «Радар!» и «Стоп», а когда панель вернули второй
            // копией в другой ветке, SwiftUI считал их разными видами — на
            // 0,3 с анимации на экране было две панели и сбрасывался
            // взведённый «Стоп».
            // «Сейчас видят: Мама» — над строкой поездки, пока ссылка живая (12б.6).
            // Только в поездке — и демо для снимков тоже: капсула вне поездки
            // висела под нижней панелью простого экрана (ревью 22).
            if env.location.isTripActive { FamilyLiveChip() }
            if !map.isAddingCamera,
               TripScreenLayout.showsTripBar(mode: mode, arrivalShown: arrivalShown) {
                TripLiveBar(
                    map: map,
                    onStop: { toggleTrip() },
                    onLateShare: shareLate,
                    mode: mode,
                    destinations: .init(onSearch: { map.showSearch = true },
                                        onRoute: { coordinate, name in buildRoute(to: coordinate, name: name) },
                                        onMyPlaces: { showMyPlaces = true })
                )
            }
        }
        // «Стоим ли» — одно на экран (строка «Куда едем?» и плитки «…»):
        // скорость читает пустая вью сбоку (правило 13).
        .background { TripParkedDriver(map: map) }
        // Коридор длинного маршрута считается, пока экран на виду: новая
        // линия или Wi-Fi вместо сотовой — пересчёт (RouteCorridorService).
        .task(id: corridorPrepareKey) { await env.corridor.prepare(route: env.route) }
        // «Тронулись» — вопрос о карте по пути закрыт; там же скрытая копия
        // карточки меряет её высоту. Фоном: места в стопке не занимает.
        .background { CorridorOfferBackstage(map: map) }
        // Очередь вопросов на ходу: одна на семь плашек (RoadPromptPolicy).
        // Фоном — пер-тиковые чтения в своей маленькой вью (правило 13).
        .background {
            RoadPromptDriver(map: map, dismissedApproachID: dismissedApproachID,
                             blocked: map.isAddingCamera
                                || (!promptsInTripBar && (map.pressedPoint != nil || reportPoint != nil)),
                             yieldsCorridor: tripEndRecord != nil || arrivalShown,
                             freesActionBar: mode.showsActionBar,
                             floor: MapBottomSlot.promptFloor(arrival: arrivalShown,
                                                              tripEnd: tripEndRecord != nil,
                                                              driving: bottomHint == .driving))
        }
    }

    /// Нижняя кромка для кадра поездки — без строки «Куда едем?»: она
    /// появляется на каждом светофоре, и стрелка прыгала бы вместе с ней.
    /// Колонка строку вычитает сама (TripScreenLayout.columnRoom).
    func applyBottomEdge() {
        bottomPanelEdge = bottomStackTop - 8 + map.tripRowExtra
        applySketchInsets()
        updateColumnSlots()
    }

    /// Карточки вне очереди, видимые рядом с вопросом на экране (26б).
    var bottomSlot: MapBottomSlot.Visible {
        MapBottomSlot.visible(prompt: map.roadPrompt?.kind,
                              arrival: arrivalShown,
                              tripEnd: tripEndRecord != nil,
                              driving: bottomHint == .driving,
                              extrasWanted: bottomHint == .destinations)
    }

    /// Вопрос на ходу встаёт в панель поездки (она на экране) или своей
    /// карточкой на месте прежних плашек.
    var promptsInTripBar: Bool {
        !map.isAddingCamera && TripScreenLayout.showsTripBar(mode: mode, arrivalShown: arrivalShown)
    }

    /// «Задерживаюсь: буду в 9:07» — лист от экрана, а не от вопроса.
    func shareLate(_ text: String) {
        lateSharePayload = ActivityTextPayload(text: text)
    }

    /// Что показать над доком — одно решение на панель и док.
    var bottomHint: BottomHint {
        BottomHint.choose(isProbablyDriving: env.location.isProbablyDriving,
                          showsQuickDestinations: mode.showsQuickDestinations)
    }

    var bottomLayer: some View {
        VStack(spacing: 10) {
            Spacer()
            // Скорость и лимит в навигации — внизу слева, над панелью поездки.
            // Вне замера кромки: это угол, а не полоса поперёк экрана, и
            // карта под ним видна справа.
            // Плашка улицы (29.F) — в той же строке, по центру свободного места
            // справа от скорости; без маршрута (скорость сверху) — по центру.
            if mode.speedPlacement == .bottomLeading || env.location.isTripActive,
               !arrivalShown, !map.isAddingCamera {
                HStack(spacing: 8) {
                    // Карточка камеры несёт скорость и знак сама (6б): одно
                    // число в одном месте.
                    if mode.speedPlacement == .bottomLeading, !alertPanelShown {
                        hudGestures(SpeedHUDView())
                            .transition(.move(edge: .leading).combined(with: .opacity))
                    }
                    // Полоса хода маршрута с 29.G — в самой нижней панели, под
                    // этой строкой: справа место больше не держим.
                    PhoneStreetNamePill(map: map)
                        .frame(maxWidth: .infinity)
                }
            }
            // Карточка камеры в навигации — над панелью поездки, а не поверх
            // неё: «Радар!» и «Стоп» остаются под рукой (каркас 6б). В своей
            // стопке без отступа: пустой гейт не оставляет зазора.
            VStack(spacing: 0) {
                approachAlert(.bottomStack)
                bottomPanels
                    // Рамка стопки — плитки «Ещё» встают над ней (этап 45).
                    .anchorPreference(key: MapPopoverAnchors.self, value: .bounds) { [.tripMenu: $0] }
                    .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minY } action: {
                        bottomStackTop = $0
                        applyBottomEdge()
                    }
            }
            .onChange(of: map.tripRowExtra) { applyBottomEdge() }
        }
        .padding(.horizontal, 16)
        .padding(.bottom, 8)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
        .motionAnimation(Motion.standard, value: map.isAddingCamera)
        .motionAnimation(Motion.standard, value: map.pressedPoint)
        .motionAnimation(Motion.standard, value: reportPoint)
        .motionAnimation(Motion.standard, value: arrivalShown)
        // Варианты маршрута выезжают, а не появляются скачком.
        .motionAnimation(Motion.standard, value: env.route.isActive)
    }

    /// Долгий тап: маркер + бар действий (кроме режима прицела добавления камеры).
    func selectPoint(at coordinate: CLLocationCoordinate2D) {
        guard !map.isAddingCamera,
              TripScreenLayout.allowsMapLongPress(isTripActive: env.location.isTripActive,
                                                  speedKmh: env.location.speedKmh,
                                                  isProbablyDriving: env.location.isProbablyDriving)
        else { return }
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        withMotion(Motion.standard) {
            map.pressedPoint = MapPoint(coordinate: coordinate)
        }
    }

    func toggleTrip() {
        if env.location.isTripActive {
            env.location.endTrip()
        } else {
            env.location.startTrip()
        }
        // Вибрацию даёт кнопка (PressableStyle): «Начать поездку» и «Поехали» —
        // средняя, «Стоп» — свой «успех» на подтверждении.
    }

    /// Показать «Поездка сохранена» после стопа. Только на переднем плане
    /// (автозавершение в кармане обслуживает уведомление, а не карточка,
    /// которую никто не видит), только для свежесохранённой записи (короче
    /// 100 м поездка не пишется вовсе — свежести нет, карточки нет) и не
    /// поверх открытых Итогов — там те же цифры уже на экране.
    func maybeShowTripEnd() {
        // Свежесть — по моменту СОХРАНЕНИЯ, а не по endedAt записи: endedAt —
        // это последний фикс, а на стоянке фиксов нет. Минута у подъезда — и
        // только что сохранённая поездка считалась старой, карточка не
        // появлялась, и поездка выглядела пропавшей («после него куда делся»).
        guard scenePhase == .active, !map.showStats,
              TripScreenLayout.isTripEndFresh(savedAt: env.trip.lastSavedAt, now: Date()),
              let record = env.trip.history.first else { return }
        withMotion(.spring(duration: 0.4)) {
            tripEndRecord = record
            // Итог поездки сказал всё, что говорила карточка прибытия, и больше.
            env.route.dismissArrival()
        }
    }

    func removeStop() {
        guard let stop = env.route.stop,
              let attempt = env.route.beginBuild(to: stop.coordinate, name: stop.name, purpose: .removeStop)
        else { return }
        Task {
            guard let from = await env.location.awaitPreciseCoordinate() else {
                env.route.reportNoFixForStop(attempt: attempt)
                return
            }
            await env.route.removeStop(from: from, heading: env.location.routeHeading,
                                       cameras: env.cameras.cameras, attempt: attempt)
        }
    }

    /// Ссылка «Поделиться прибытием» — один путь для меню поездки и панели
    /// маршрута: отправка начнётся, только когда лист скажет, что отправили.
    /// Сервер ссылки не показывает (не выложен) — уходит одно время, без
    /// ссылки и без отправок на сервер.
    func shareArrival() {
        Task {
            if await env.etaShare.ensureServerSupport() {
                if let share = env.etaShare.prepare() { etaSharePayload = ActivityTextPayload(text: share.message) }
            } else if let text = env.etaShare.messageWithoutLink() {
                lateSharePayload = ActivityTextPayload(text: text)
            }
        }
    }

    /// Построить авто-маршрут от текущей позиции и показать все варианты целиком.
    /// Заезд по пути (АЗС, кафе из плитки категории): цель остаётся прежней.
    /// Заезд по пути. Заезд у маршрута один: если он уже есть, новый его
    /// вытеснит — сначала спросить (аудит 07.12). Вопрос — после того, как
    /// уйдёт лист, из которого выбрали место: поверх листа он не покажется.
    func addStop(_ coordinate: CLLocationCoordinate2D, name: String) {
        if let current = env.route.stop, current.name != name {
            Task {
                await Task.pause(seconds: 0.45)
                stopToConfirm = PendingStop(coordinate: coordinate, name: name, replacing: current.name)
            }
            return
        }
        performAddStop(coordinate, name: name)
    }

    func performAddStop(_ coordinate: CLLocationCoordinate2D, name: String) {
        guard let attempt = env.route.beginBuild(to: coordinate, name: name, purpose: .addStop) else { return }
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        Task {
            guard let from = await env.location.awaitPreciseCoordinate() else {
                env.route.reportNoFixForStop(attempt: attempt)
                return
            }
            await env.route.addStop(coordinate, name: name, from: from,
                                    heading: env.location.routeHeading,
                                    cameras: env.cameras.cameras, attempt: attempt)
        }
    }

    /// Камера из списка: карта едет к ней, а в поездке сама возвращается к
    /// «я» через `phoneFollowReturnSeconds` без касаний — иначе слежение
    /// терялось до конца поездки.
    func focusInTrip(_ camera: Camera) {
        map.focus(on: camera)
        guard env.location.isTripActive else { return }
        let token = map.armFollowReturn()
        Task { @MainActor in
            while let wait = map.followReturnWait(token: token) {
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

    func buildRoute(to coordinate: CLLocationCoordinate2D, name: String) {
        // Отклик — сейчас, до GPS и сети. Второе касание той же цели — не
        // второе построение: карточка уже говорит, что идёт работа.
        guard let attempt = env.route.beginBuild(to: coordinate, name: name) else { return }
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        Task {
            // Только от ЖИВОЙ точки. Раньше здесь стоял currentCoordinate без
            // проверки isPositionCoarse — а в него пишется и грубая точка
            // фонового режима, из-за чего маршрут «начинал считаться» за
            // километры от машины (plan_drive_complaints.md, Ж5).
            guard let from = await env.location.awaitPreciseCoordinate() else {
                env.route.reportNoFix(attempt: attempt)
                return
            }
            // Курс — только на ходу: маршрут пойдёт туда, куда едем (20.9).
            let outcome = await env.route.build(from: from, heading: env.location.routeHeading,
                                                to: coordinate, name: name,
                                                cameras: env.cameras.cameras,
                                                alternatives: env.settings.routeAlternatives,
                                                attempt: attempt)
            guard outcome == .built else { return }
            env.settings.addRecent(title: name, lat: coordinate.latitude, lon: coordinate.longitude)
            showVariantsOverview()
        }
    }

    /// Кадр «весь маршрут» по ВСЕМ вариантам, чтобы выбор был виден сразу.
    /// Это уже не слежение за точкой: карта держит кадр (поля панелей,
    /// смена выбора — плавно, 27.D), пока её не тронут.
    func showVariantsOverview() {
        var rect = MKMapRect.null
        for variant in env.route.variants { rect = rect.union(variant.polyline.boundingMapRect) }
        map.showRouteOverview(rect: rect)
    }
}
