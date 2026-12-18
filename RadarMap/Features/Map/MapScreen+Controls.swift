//
//  MapScreen+Controls.swift
//  RadarMap
//
//  Главный экран: правая колонка кнопок карты, слои и вид.
//

import SwiftUI
import MapKit
import CoreLocation
import UIKit

extension MapScreen {

    // MARK: - Колонка навигации (компас, локация, зум)

    /// Две кнопки — и обе живут постоянно, не прячась по таймауту.
    ///
    /// Раньше колонка пряталась целиком через 5 секунд бездействия в поездке, и
    /// вместе с ней исчезала кнопка «Радар здесь!» — то есть единственный способ
    /// отметить треногу пропадал ровно тогда, когда мимо треноги едешь. Прятать
    /// нужно хром (легенду, быстрые цели, бар действий), а не органы управления.
    var controlColumn: some View {
        VStack(spacing: AppConfig.mapColumnSpacing) {
            if mode.keepsMapToolsInMenu {
                tripControls
            } else {
                idleControls
            }
            // Зум — щипком, как в Apple Maps: кнопки только занимали место.
        }
        .motionAnimation(Motion.standard, value: mode.keepsMapToolsInMenu)
    }

    /// В поездке — ровно три круга (docs/design_language.md, 4.2): «…»,
    /// «к себе/ориентация» (одно касание — «север / по курсу»; дубль 17:
    /// отдельного компаса нет) и звук. «Весь маршрут» и балл пробок — не
    /// кругами: первый — строкой «…», второй — в покое. Порядок тот же, что
    /// в покое: рука ищет кнопку там, где её только что видела.
    @ViewBuilder var tripControls: some View {
        tripMenu
        orientationControl
        MapMuteButton(map: map)
    }

    /// «Весь маршрут» — пока маршрут есть.
    @ViewBuilder var routeOverviewButton: some View {
        if let overview = routeOverviewAction {
            CircleControl(systemName: "point.topleft.down.to.point.bottomright.curvepath",
                          tint: Theme.textPrimary,
                          accessibilityLabel: "Весь маршрут", action: overview)
                .transition(.scale.combined(with: .opacity))
        }
    }

    /// «…» поездки — на месте «Слоёв»: плитки «Ещё» над нижними панелями
    /// (этап 45, вариант A) вместо системного меню из четырнадцати строк.
    ///
    /// Поиск, «Итоги», «Добавить камеру» и Настройки живут в нижнем баре, а
    /// бар показывается только в покое: стоило поездке начаться — и с
    /// главного экрана они пропадали все разом. Адрес ищут и список камер
    /// смотрят именно в дороге, поэтому плитки, а не пять кнопок в колонке:
    /// в колонке живёт то, чем управляют на ходу (plan_app_ui.md, У6).
    var tripMenu: some View {
        MapMoreButton(isOpen: popover == .tripMenu) { send(.toggle(.tripMenu)) }
            .onDisappear { send(.dismissed(.tripMenu)) }
            .transition(.scale.combined(with: .opacity))
    }

    /// Покой — ТРИ постоянные кнопки (этап 31, каркас 1): «…», «к себе» и
    /// звук. Лист «Слои» — первой строкой «…»; «к себе» нужна после каждого
    /// сдвига карты; звук — то, что выключают на ходу. Масштаб — щипком,
    /// кнопки +/− включаются в «Слоях» (по умолчанию выключены). По делу
    /// появляются компас (карта повёрнута) и «весь маршрут» (маршрут построен).
    @ViewBuilder var idleControls: some View {
        // Остальное — по важности, пока есть место до нижних панелей
        // (TripScreenLayout.columnExtras).
        let extras = TripScreenLayout.columnExtras(
            slots: columnSlots, fixed: AppConfig.mapColumnFixedButtons,
            candidates: (map.isRotated ? [(.compass, 1)] : [])
                + trafficScoreCandidate
                + (env.route.isActive ? [(.overview, 1)] : [])
                + (env.settings.mapZoomButtons ? [(.zoom, 2)] : []))
        // «…» — первой (в ней «Слои», Настройки, «Добавить камеру»): три
        // круга справа вместо четырёх (каркас 1); так же в поездке.
        tripMenu
        // Вид карты, как у навигаторов: 2D/3D, «моё местоположение»
        // (1-й тап — к машине, 2-й — по ходу движения), компас — только
        // когда карта повёрнута, звук.
        orientationControl
        if extras.contains(.compass) {
            MapCompassButton(map: map)
        }
        if extras.contains(.trafficScore) { trafficScoreChip }
        // «Весь маршрут» — пока он есть: посмотреть его целиком до старта.
        if extras.contains(.overview) { routeOverviewButton }
        if extras.contains(.zoom) {
            MapZoomButtons(map: map)
                .transition(.scale.combined(with: .opacity))
        }
        MapMuteButton(map: map)
        // Жёлтой кнопки «Радар здесь» здесь БОЛЬШЕ НЕТ: в поездке их было
        // две с разным поведением, осталась та, что в панели поездки
        // (отправка одним тапом с последующим уточнением).
    }

    /// Балл пробок города (33H, как «9» у Яндекса): только при включённых
    /// пробках и когда балл есть; касание — лист «Пробки» с легендой.
    var trafficScoreCandidate: [(TripScreenLayout.ColumnExtra, Int)] {
        env.traffic.isShown && env.traffic.cityScore != nil ? [(.trafficScore, 1)] : []
    }

    @ViewBuilder var trafficScoreChip: some View {
        if let score = env.traffic.cityScore {
            TrafficScoreChip(score: score) { map.showTrafficLegend = true }
                .transition(.scale.combined(with: .opacity))
        }
    }

    /// Просвет для колонки справа: от нижнего края верхних панелей до
    /// верхнего края нижних (обе кромки уже мерятся для схемы). Пишет число
    /// мест только при его смене — см. `columnSlots`.
    func updateColumnSlots() {
        let room = TripScreenLayout.columnRoom(top: topPanelEdge, bottom: bottomPanelEdge)
        // Кнопки колонки уступают и карточке предупреждения, и листу камеры:
        // под ними кнопку не нажать, а VoiceOver нашёл бы её за листом.
        let bottom = CameraDetailLayout.columnBottom(
            panel: bottomPanelEdge,
            overlays: [alertCardEdge, map.cameraCoverTop.map { $0 - Theme.Space.gap }])
        let slots = TripScreenLayout.columnSlots(room: TripScreenLayout.columnRoom(top: topPanelEdge, bottom: bottom))
        if slots != columnSlots { columnSlots = slots }
        // Просвет до нижних панелей — для карточки «Карта по пути»
        // (CorridorOfferPlacement): лист и предупреждение её не касаются.
        map.setColumnRoom(room)
    }

    var orientationControl: some View {
        MapOrientationControl(orientation: map.orientation) {
            map.cycleOrientation(coordinate: env.location.currentCoordinate,
                                 course: env.location.currentCourse,
                                 inTrip: env.location.isTripActive)
        }
    }

    /// Привязка к настройке без восьми одинаковых `Binding(get:set:)`.
    func setting<Value>(_ keyPath: ReferenceWritableKeyPath<AppSettings, Value>) -> Binding<Value> {
        let settings = env.settings
        return Binding(get: { settings[keyPath: keyPath] },
                       set: { settings[keyPath: keyPath] = $0 })
    }
}
