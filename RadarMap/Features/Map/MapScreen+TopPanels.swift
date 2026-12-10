//
//  MapScreen+TopPanels.swift
//  RadarMap
//
//  Главный экран: верхние панели — карточка поездки, HUD покоя, строка очереди — и оповещение о камере.
//

import SwiftUI
import MapKit
import CoreLocation
import UIKit

extension MapScreen {

    /// «Вы на месте» на экране — вместо панели поездки (TripScreenLayout).
    var arrivalShown: Bool {
        TripScreenLayout.showsArrival(hasArrival: env.route.lastArrival != nil,
                                      isTripActive: env.location.isTripActive,
                                      showsTripEnd: tripEndRecord != nil)
    }

    /// Окно камеры поверх экрана: весь экран и верхняя карточка.
    var approachOverlay: some View { approachAlert(.overlay) }

    /// Окно камеры в одном из двух мест (ApproachOverlayGate.Placement):
    /// нижняя карточка навигации живёт в нижней стопке, над панелью поездки.
    @ViewBuilder func approachAlert(_ placement: ApproachOverlayGate.Placement) -> some View {
        #if DEBUG
        // -hideCameraAlert: снимаем чистые кадры turn-by-turn (алерт камеры
        // полноэкранный и перекрывает баннер манёвра).
        let arguments = ProcessInfo.processInfo.arguments
        if arguments.contains("-hideCameraAlert") {
            EmptyView()
        } else if arguments.contains("-demoAlert"),
                  let camera = env.location.currentCoordinate.flatMap({ env.cameras.nearest(to: $0, limit: 1).first })
                    ?? env.cameras.cameras.first {
            // Предупреждение на снимок — без поездки и движения. Раскладка —
            // по тому же правилу, что живое окно: с `-demoRoute` это верхняя
            // карточка над панелью маршрута (28.K).
            let layout: ApproachAlertView.Layout = arguments.contains("-demoAlertCard")
                ? .bottomCard
                : .current(isTripActive: env.location.isTripActive, hasRoute: env.route.isActive,
                           isBuildingRoute: env.route.isBuilding)
            if ApproachOverlayGate.shows(layout, in: placement) {
                ApproachAlertView(camera: camera, distance: 240, speedKmh: 67, relativeBearing: 12,
                                  alertRadius: 500, layout: layout,
                                  onCardEdge: setAlertCardEdge,
                                  onTopCardEdge: setAlertTopEdge,
                                  onDismiss: {})
            }
        } else {
            ApproachOverlayGate(dismissedID: $dismissedApproachID, placement: placement,
                                onCardEdge: setAlertCardEdge, onTopCardEdge: setAlertTopEdge)
        }
        #else
        ApproachOverlayGate(dismissedID: $dismissedApproachID, placement: placement,
                            onCardEdge: setAlertCardEdge, onTopCardEdge: setAlertTopEdge)
        #endif
    }

    /// Верхняя карточка предупреждения (выбор маршрута) — «я» и начало
    /// маршрута опускаются под неё (28.K).
    func setAlertTopEdge(_ edge: CGFloat?) {
        guard edge != alertTopEdge else { return }
        alertTopEdge = edge
        applySketchInsets()
    }

    /// Карточка предупреждения закрывает низ карты — «я» и камера встают
    /// над ней, а не под ней (ревью 19.10).
    func setAlertCardEdge(_ edge: CGFloat?) {
        guard edge != alertCardEdge else { return }
        if alertCardEdge == nil, edge != nil { send(.alertCardShown) }
        alertCardEdge = edge
        if (edge != nil) != alertCardShown { alertCardShown = edge != nil }
        applySketchInsets()
    }

    // MARK: - Умные кнопки

    // Автоскрытие интерфейса УДАЛЕНО, и это не упрощение ради упрощения.
    //
    // Механизм заводился правильной мыслью — в поездке максимум экрана отдан
    // карте, — но по факту не делал ничего. Он включался только под `guard
    // env.location.isTripActive`, а прятал ровно три вещи: легенду типов
    // камер, нижний бар действий и разовые подсказки. Все три показываются
    // ТОЛЬКО в покое (MapMode.showsLegend, showsActionBar). Таймер на пять
    // секунд, задача на каждое касание и анимация двух слоёв работали ради
    // состояния, которого не бывает.
    //
    // Проверять такие механизмы надо перебором режимов, а не на глаз: в план
    // я сначала записал «прячет нужное» — и это оказалось неверно.

    // MARK: - Верх: карточка поездки или HUD покоя, под ней одна строка

    /// Панели поверх карты сверху (docs/design_language.md, 4.2): в поездке —
    /// одна карточка (манёвр, скорость, камера), в покое — прибор «похоже,
    /// едем» и чип камеры; под ними ОДНА строка из очереди MapTopQueue —
    /// состояние приложения, пассажир, семья, пробка, «Куда едем?».
    ///
    /// Отдельным свойством не ради красоты, а ради ЗАМЕРА: схеме нужно знать,
    /// докуда её закрыли, и мерить надо ровно эти панели — без кнопок справа
    /// (они не поперёк экрана) и без распорки.
    @ViewBuilder
    var topPanels: some View {
        VStack(spacing: Theme.Space.gap) {
            if mode.speedPlacement == .tripRow {
                TripTopCard(alertCardShown: alertCardShown)
            }
            // Вне поездки — прибор сверху, пока «похоже, едем».
            if mode.speedPlacement == .top, !Self.screenshotHidesIdleHUD {
                // «Похоже, едем» — прибор скорости и под ним чип камеры;
                // стоя — только чип.
                VStack(alignment: .leading, spacing: Theme.Space.gap) {
                    if TripSpeedBlock.showsSpeed(isTripActive: env.location.isTripActive,
                                                 isProbablyDriving: env.location.isProbablyDriving) {
                        SpeedHUDView()
                    }
                    HStack(alignment: .center, spacing: Theme.Space.gap) {
                        // Чип камеры и погода — одна строка справки (4.1);
                        // пока сверху карточка погоды, градусы несёт она.
                        IdleCameraChip()
                        WeatherTodayChip(cardShown: weatherCardShown)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            // ОДНА строка сверху (очередь MapTopQueue, каркас 26а и дубль 18):
            // обновление, доступ, пассажир, семья, сеть, сервер карты, камеры,
            // объявление, уведомления, гололёд, перегрев, батарея, лимиты,
            // пробка, «Куда едем?», подсказки — по старшинству, остальные
            // ждут. Второго слоя нет: семья и пассажир — в той же очереди.
            MapStatusBanner(modernMap: true,
                            access: accessNotice,
                            accessAlways: accessAlwaysNotice,
                            notifications: notificationsNotice,
                            camerasError: loadErrorHidden ? nil : env.loadError,
                            onHideCamerasError: { withMotion { loadErrorHidden = true } },
                            // Погода (гололёд сегодня) — и в поездке без маршрута;
                            // в навигации сверху только дорога.
                            weatherAllowed: mode != .navigating && !Self.screenshotHidesIdleHUD,
                            onWeatherCard: { shown in
                                if shown != weatherCardShown { weatherCardShown = shown }
                            },
                            whereTo: whereToActions,
                            hint: activeHint?.text
                                ?? (showBatterySaverHint
                                    ? String(localized: "Батарея садится — погасите экран, о камерах скажу голосом")
                                    : nil),
                            onHintShown: hintDidAppear)
            // Быстрых тумблеров («Звук и сигнал») здесь нет — они в слое меню
            // над экраном (MapScreen+Popovers) и встают под этой стопкой по
            // её рамке: ничто над ними не двигается, манёвр остаётся под
            // взглядом (plan_app_ui.md, У11).
        }
    }

    /// «Куда едем?» в очереди — поездка без маршрута, стоим (4.2, дубль 19);
    /// nil — строке не место.
    var whereToActions: WhereToLine.Actions? {
        guard TripScreenLayout.showsWhereTo(mode: mode, standing: map.whereToShown ?? false) else { return nil }
        return WhereToLine.Actions(onSearch: { map.showSearch = true },
                                   onRoute: { coordinate, name in buildRoute(to: coordinate, name: name) })
    }

    /// DEBUG `-hideIdleHUD`: кадр выбора маршрута для App Store без карточки
    /// «444 м до радара» — в покое ближайшая камера есть всегда (окно — 150
    /// ближайших, без предела по расстоянию), и снять экран выбора без неё
    /// иначе нельзя. В релизе всегда false.
    static var screenshotHidesIdleHUD: Bool {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains("-hideIdleHUD")
        #else
        false
        #endif
    }

    var topLayer: some View {
        VStack(spacing: Theme.Space.gap) {
            topPanels
                // Рамка стопки — меню «Звук и сигнал» встаёт под ней (20.10).
                .anchorPreference(key: MapPopoverAnchors.self, value: .bounds) { [.quickToggles: $0] }
                // Кромка панелей — схеме.
                //
                // Схема лежит во весь экран, а видно из неё столько, сколько
                // оставили панели: 17 % высоты забирает карточка скорости, 26 %
                // — она же с объявлением о перегреве. Пока проекция считала от
                // ПОЛНОГО экрана, тревожная камера садилась на 12 % сверху, то
                // есть ПОД карточкой: на снимке живой поездки «344 м до камеры»
                // в карточке и ни одной камеры на карте.
                .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).maxY } action: {
                    topPanelEdge = $0 + 8
                    applySketchInsets()
                    updateColumnSlots()
                }
            // Кнопки навигации — сразу под HUD справа. Не прячутся по таймеру
            // (см. controlColumn), но уходят под карточкой прибытия: это
            // последний экран поездки, и крутить карту в этот момент незачем.
            if TripScreenLayout.showsControlColumn(arrivalShown: arrivalShown,
                                                   isAddingCamera: map.isAddingCamera) {
                HStack {
                    Spacer()
                    controlColumn
                }
                .transition(.move(edge: .trailing).combined(with: .opacity))
            }
            Spacer()
        }
        .padding(.horizontal, Theme.Space.edge)
        .padding(.top, Theme.Space.tight)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
    }
}
