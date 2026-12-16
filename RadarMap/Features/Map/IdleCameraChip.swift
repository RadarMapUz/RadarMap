//
//  IdleCameraChip.swift
//  RadarMap
//
//  Ближайшая камера на стоянке — чип 44 pt слева сверху (этап 31, выбор
//  владельца 26.10). Прежде здесь стоял тот же HUD, что за рулём, — карточка
//  76 pt на всю ширину, «469 м до камеры», когда машина стоит у дома. Стоя
//  смотрят на карту, а не на прибор; в поездке без маршрута тот же чип — в
//  строке под манёвром рядом со скоростью (MapScreen.tripTopRow, 10.12).
//
//  Ночью чип не приглушается прозрачностью: HUD с opacity ≈ 0,61 выглядел
//  выключенным, серые цифры на графите. Ночная тема и так графитовая.
//
//  Касание открывает карточку той же камеры, что и касание её значка на карте
//  (план 16.12, 7.1: без этого чип был «мёртвым»). Камеры нет — нажимать нечего.
//

import SwiftUI

struct IdleCameraChip: View {
    @Environment(AppEnvironment.self) private var env
    /// Открыть карточку камеры (MapState.select — как касание маркера).
    var onOpen: (Camera) -> Void = { _ in }

    var body: some View {
        let location = env.location
        // Нажимается то, что показывает камеру: без сигнала чип говорит о GPS.
        if location.displayNearestCamera != nil, !location.isSignalStale,
           location.authorizationStatus != .notDetermined {
            Button {
                // Камера — та, что на чипе в момент касания, а не при сборке тела.
                if let camera = env.location.displayNearestCamera { onOpen(camera) }
            } label: {
                chip
                    // Справка высотой 36; мишень 44 — шире рамки, не выше вида.
                    .contentShape(Rectangle().inset(by: -(Theme.controlSize - 36) / 2))
            }
            .buttonStyle(PressableStyle())
            .accessibilityHint(Text("Открывает карточку камеры"))
        } else {
            chip
        }
    }

    /// Содержимое — тот же NearestCameraReadout, что в HUD поездки (33H3):
    /// одна цифра, одна подпись, красный и полоса — только в оповещении.
    private var chip: some View {
        NearestCameraReadout()
            .mapChip(glyph: true)
            .accessibilityElement(children: .combine)
    }
}
