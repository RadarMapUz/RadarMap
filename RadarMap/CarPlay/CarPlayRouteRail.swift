//
//  CarPlayRouteRail.swift
//  RadarMap
//
//  Полоса пути на экране машины (этап Б плана 16.12, снимок Яндекса в машине):
//  весь остаток пути у правого края — пробки цветом, без данных серым, камеры
//  маршрута точками, «я» треугольником. Раскладка и её пересчёт — те же, что у
//  полосы телефона (RouteProgressBar, RouteRailState), место — по раскладке
//  машины (CarPlaySurface.carRail): левее кнопок карты, над доком.
//
//  Отдельная вью — изолятор тика: прогресс маршрута читается здесь, и на фиксе
//  двигается только отметка «я» шагами по 2 pt, а не HUD и не карта.
//

import SwiftUI

struct CarPlayRouteRailGate: View {
    @Environment(AppEnvironment.self) private var env
    let model: CarPlayMapModel
    @State private var state = RouteRailState()

    var body: some View {
        // Только в ведении: при выборе варианта (CPTripPreview) на экране весь
        // маршрут целиком, полоса там ничего не добавляет.
        let shown = NavigationFlow.phase(hasRoute: env.route.isActive,
                                         isTripActive: env.location.isTripActive) == .guiding
            && !model.isPreviewing
        let key = RouteRailState.key(env: env, shown: shown)
        GeometryReader { geo in
            let safe = geo.safeAreaInsets
            if shown, state.layout.length > 0, let rail = CarPlaySurface.carRail(
                windowWidth: Double(geo.size.width + safe.leading + safe.trailing),
                windowHeight: Double(geo.size.height + safe.top + safe.bottom),
                safeTop: Double(safe.top), safeBottom: Double(safe.bottom), safeTrailing: Double(safe.trailing),
                buttonsTrailing: Double(model.mapButtonInsets.trailing),
                hudInset: Double(Theme.Space.inset), buttonGap: Double(Theme.Space.gap)) {
                let progress = RouteProgressBar.fraction(progress: env.route.progressAlong,
                                                         length: state.layout.length)
                RouteProgressRail(layout: state.layout,
                                  progress: RouteProgressBar.step(progress, height: rail.height,
                                                                  points: AppConfig.routeRailStepPoints),
                                  height: rail.height, look: .car)
                    .equatable()
                    .driveFrameProbe("полоса пути", surface: CarPlaySurface.car.healthTag)
                    .position(x: CGFloat(rail.centerX) - safe.leading,
                              y: CGFloat(rail.top + rail.bottom) / 2 - safe.top)
                    .transition(.opacity)
            }
        }
        .allowsHitTesting(false)
        .task(id: key) { await state.sync(key, env: env) }
    }
}
