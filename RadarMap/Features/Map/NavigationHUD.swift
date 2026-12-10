//
//  NavigationHUD.swift
//  RadarMap
//
//  Чип камеры под манёвром в навигации — в одной строке с компактным
//  прибором скорости (SpeedHUDView, 10.12).
//
//  В навигации сверху стояли две крупные карточки: манёвр и под ним HUD
//  скорости и камеры. Вместе — треть экрана, и обе спорили за взгляд. У
//  навигаторов верх отдан ОДНОМУ — повороту; скорость с лимитом — круг у
//  нижнего края, его читают боковым зрением; камера всплывает отдельной
//  строкой, только когда она близко (docs/plan_drive_ux_2026-10-07.md, п. 5).
//
//  Обе вью читают пер-тиковые свойства (скорость, дистанция) — поэтому они
//  маленькие и отдельные (ARCHITECTURE.md, правило 13): пересобираются они, а
//  не MapScreen с картой.
//

import SwiftUI

/// Камера впереди — компактным чипом под карточкой манёвра: только на подходе
/// (`AppConfig.tripCameraChipMeters`) или пока камера говорит. Весь список —
/// «Камеры на маршруте» в «…». Правило — в `TripScreenLayout`.
struct TripCameraChip: View {
    @Environment(AppEnvironment.self) private var env
    var isAlertPanelShown = false

    var body: some View {
        let _ = Perf.event(Perf.Name.cameraChip)
        let location = env.location
        let camera = location.displayNearestCamera
        let distance = camera == nil ? nil : location.displayDistanceToNearest
        let shown = TripScreenLayout.showsCameraChip(distance: distance,
                                                     isAlerting: location.alertLevel >= 1,
                                                     isSignalStale: location.isSignalStale)
            && !TripScreenLayout.hidesCameraChipUnderAlert(isAlertPanelShown: isAlertPanelShown,
                                                           isSignalStale: location.isSignalStale)
        ZStack {
            if shown {
                chip
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .motionAnimation(Motion.standard, value: shown)
    }

    /// Тот же облик «до камеры» и та же капсула, что у чипа на стоянке (33H3).
    private var chip: some View {
        NearestCameraReadout()
            .padding(.vertical, 3)
            .mapChip(glyph: true)
            .accessibilityElement(children: .combine)
    }
}
