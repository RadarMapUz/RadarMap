//
//  MapScreen+Popovers.swift
//  RadarMap
//
//  Главный экран: меню на карте — «Карта» (слои) и «Оповещения» (быстрые
//  тумблеры) — и ловушка касаний под ними (20.10).
//
//  Меню рисуется в слое над ВСЕМ экраном, а не рядом со своей кнопкой. Иначе
//  касание мимо него попадало бы в то, что лежит в стопке выше: нижние
//  панели нарисованы поверх верхних, и «закрыть меню» нажимало бы «Поиск»
//  или «Начать поездку». Под меню — прозрачная ловушка во весь экран: она
//  забирает касание и перетаскивание, закрывает меню и больше ничего не
//  делает — карта не сдвигается, точка долгим нажатием не ставится, кнопка
//  под пальцем не нажимается. Место меню берётся из рамки его кнопки
//  (MapPopoverAnchors), поэтому на экране оно стоит там же, где стояло.
//

import SwiftUI
import MapKit
import os

extension MapScreen {

    /// Событие для открытого меню — через чистую логику MapPopover.next.
    func send(_ event: MapPopover.Event) {
        let next = MapPopover.next(popover, on: event)
        guard next != popover else { return }
        // В журнал — чтобы «меню закрылось само» разбиралось по логу
        // устройства: кнопка, касание мимо, лист или таймер простоя.
        Log.app.debug("меню на карте: \(String(describing: event), privacy: .public) → \(String(describing: next), privacy: .public)")
        withMotion(Motion.standard) { popover = next }
    }

    /// Открыт ли поверх карты какой-нибудь её лист. Меню под листом — это
    /// меню, которое встретит человека после листа, когда он о нём забыл.
    /// Листы открываются кнопками, которые меню и так закрывает ловушкой;
    /// остаются диплинки (виджет, уведомление) и ключи запуска.
    var isSheetShown: Bool {
        map.selectedCamera != nil || map.showNearbySheet || map.showSearch || map.showSettings || showLayers
            || map.showStats || showRouteCameras || showAlongRoute || showLongTrip || showMyPlaces || showsWhatsNew
            || showFines || tripEndDetail != nil || etaSharePayload != nil || lateSharePayload != nil
            || map.showCameraNews
    }

    /// Слой меню: ловушка касаний и открытое меню на месте своей кнопки.
    ///
    /// Пока меню закрыто, слой пуст и касаний не берёт. Нет рамки (кнопка
    /// ушла с экрана) — нет ни меню, ни ловушки: невидимая ловушка без меню
    /// заперла бы весь экран.
    func popoverLayer(_ anchors: [MapPopover: Anchor<CGRect>]) -> some View {
        GeometryReader { proxy in
            let open = popover.flatMap { card in anchors[card].map { (card: card, rect: proxy[$0]) } }
            ZStack(alignment: .topLeading) {
                // Опора во весь слой: направляющие сдвигают меню относительно
                // соседей по стопке, и без соседа во весь экран сдвигать его
                // было бы не от чего. Касаний не берёт.
                Color.clear
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .allowsHitTesting(false)
                if let open {
                    popoverCard(open.card, at: open.rect,
                                topEdge: anchors[.quickToggles].map { proxy[$0].maxY } ?? 0)
                }
            }
            .background {
                if open != nil { outsideCatcher }
            }
        }
    }

    /// Прозрачная ловушка во весь экран под меню.
    ///
    /// Касание закрывает меню; перетаскивание — тоже, с первых пунктов: «взял
    /// карту, чтобы сдвинуть» значит «меню больше не нужно». Сама карта при
    /// этом не едет — её жест забран ловушкой, и второе движение уже двигает
    /// карту без меню. VoiceOver ловушку не видит: у него меню модальное и
    /// закрывается крестиком или жестом «назад» (MapPopoverCard).
    private var outsideCatcher: some View {
        Color.clear
            .contentShape(Rectangle())
            .onTapGesture { send(.outsideTouch) }
            .simultaneousGesture(
                DragGesture(minimumDistance: AppConfig.mapPopoverDragSlop)
                    .onChanged { _ in send(.outsideTouch) })
            .ignoresSafeArea()
            .accessibilityHidden(true)
    }

    /// Меню на месте: «Карта» — слева от кнопки слоёв, вровень с её верхом;
    /// «Оповещения» — под стопкой верхних панелей, во всю её ширину.
    ///
    /// Сдвиг — направляющими, а не отступами: рамка меню остаётся его
    /// собственной, и появление «из кнопки» (масштаб от угла) считается от
    /// угла меню, а не от угла экрана.
    @ViewBuilder
    private func popoverCard(_ card: MapPopover, at rect: CGRect, topEdge: CGFloat) -> some View {
        let gap = AppConfig.mapPopoverGap
        switch card {
        case .quickToggles:
            // Пустая стопка (бывает в навигации без плашек) — меню с её
            // верха, а не на зазор ниже пустоты.
            let top = rect.height < 1 ? rect.minY : rect.maxY + gap
            QuickTogglesBar { send(.dismissed(.quickToggles)) }
                .frame(width: rect.width)
                .alignmentGuide(.leading) { _ in -rect.minX }
                .alignmentGuide(.top) { _ in -top }
                .transition(.move(edge: .top).combined(with: .opacity))
        case .tripMenu:
            // Над нижними панелями, во всю их ширину: палец уже внизу, и
            // плитки встают там же, где «Отметить» и панель поездки.
            // Не выше зазора до верхней стопки: девять строк на SE над
            // панелью маршрута уходили под статус-бар — дальше прокрутка.
            let tripRow = tripDestinationsOnScreen
            TripMenuHost(dockSearchOnScreen: mode.showsActionBar && !map.corridorCardShown && !env.route.isActive,
                         rowOnScreen: tripRow,
                         parked: map.tripParked,
                         maxHeight: max(Theme.controlSize * 3, rect.minY - gap - (topEdge + gap)),
                         onPick: performMenu, onClose: { send(.dismissed(.tripMenu)) })
                .frame(width: rect.width)
                .alignmentGuide(.leading) { _ in -rect.minX }
                .alignmentGuide(.top) { panel in panel.height - (rect.minY - gap) }
                .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }

    /// Строка «Куда едем?» в панели поездки на экране — плитки поиска и «Мои
    /// места» в «…» уступают место «Настройкам» и «Итогам» (одно действие —
    /// одно место).
    /// Читается только при открытом меню.
    var tripDestinationsOnScreen: Bool {
        !map.isAddingCamera && TripScreenLayout.showsTripBar(mode: mode, arrivalShown: arrivalShown)
            && TripScreenLayout.showsTripDestinations(
                mode: mode, standing: map.whereToShown ?? false,
                promptShown: map.roadPrompt.map { TripLiveBar.morphs($0.kind) } ?? false)
    }

    /// «Весь маршрут» — кругом в колонке, пока маршрут есть (каркас 3).
    var routeOverviewAction: (() -> Void)? {
        guard let polyline = env.route.polyline else { return nil }
        return { map.showRouteOverview(rect: polyline.boundingMapRect) }
    }

    /// Плитка выбрана: меню уходит, открывается то, что она обещала.
    func performMenu(_ action: TripMenuSlots.Action) {
        send(.dismissed(.tripMenu))
        switch action {
        case .layers:
            send(.sheetOpened)
            showLayers = true
        case .startTrip:
            if !env.location.isTripActive { toggleTrip() }
        case .search:        map.showSearch = true
        case .myPlaces:      showMyPlaces = true
        case .alongRoute:    showAlongRoute = true
        case .nearbyStops:
            searchCategory = env.settings.vehicleEnergy.stops.first ?? .fuel
            map.showSearch = true
        case .routeCameras:  showRouteCameras = true
        case .nearbyCameras: map.showNearbySheet = true
        case .shareArrival:  shareArrival()
        case .stopSharing:   env.etaShare.stop()
        case .goingHome:     env.family.goingHome()
        case .pauseFamily:   env.family.pause()
        case .stats:         map.showStats = true
        case .addCamera:     startAddingPoint()
        case .settings:      map.showSettings = true
        case .shareChoice, .back: break   // решает сама панель
        }
    }
}
