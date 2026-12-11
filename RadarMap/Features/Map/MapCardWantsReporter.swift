//
//  MapCardWantsReporter.swift
//  RadarMap
//
//  Сторож нижней справки (MapCardQueue): хотят ли на экран «Машина · 350 м»
//  и «Карта без интернета» — даже пока ждут очереди и не нарисованы. Пустая
//  вью фоном нижней стопки: подсказка о машине меняется ступенями по 10 м,
//  а предложение карты читает координату, — пересобирается только она, не
//  экран с картой (ARCHITECTURE.md, правило 13). Пишет в MapState только смену.
//

import SwiftUI

struct MapCardWantsReporter: View {
    @Environment(AppEnvironment.self) private var env
    let map: MapState

    var body: some View {
        let parked = env.location.parkedCarHint != nil && env.location.parkedCarOnMap != nil
        let offer = OfflineOfferCard.offer(env: env, map: map, ownMap: true)
        let offline = offer != nil
        let busy: Bool = { if case .ask = offer { return false }; return offer != nil }()
        Color.clear
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .onChange(of: parked, initial: true) { _, wanted in
                if map.parkedCarWanted != wanted { map.parkedCarWanted = wanted }
            }
            .onChange(of: offline, initial: true) { _, wanted in
                if map.offlineOfferWanted != wanted { map.offlineOfferWanted = wanted }
            }
            .onChange(of: busy, initial: true) { _, busy in
                if map.offlineOfferBusy != busy { map.offlineOfferBusy = busy }
            }
            // Место заняли панели (маршрут, поездка, прицел) — не хотят и они.
            .onDisappear {
                map.parkedCarWanted = false
                map.offlineOfferWanted = false
                map.offlineOfferBusy = false
            }
    }
}
