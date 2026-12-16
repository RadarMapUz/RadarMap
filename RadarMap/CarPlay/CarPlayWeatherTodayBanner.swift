//
//  CarPlayWeatherTodayBanner.swift
//  RadarMap
//
//  «Сегодня гололёд · до 10:00» на экране машины при старте поездки (этап 3
//  плана 03.12): тот же `WeatherTodayService.carBanner`, что карточка на
//  телефоне, — баннером в общей очереди ниже камеры, объезда и пробки.
//

import CarPlay
import os

@MainActor
final class CarPlayWeatherTodayBanner {
    nonisolated deinit {}

    private var alert: CPNavigationAlert?
    private var shownID: Int?

    func sync(_ banner: WeatherTodayService.CarBanner?, banners: CarPlayBanners, onDark: Bool,
              now: Date = Date()) {
        if let shownID, banner?.id != shownID {
            let shown = alert
            alert = nil
            self.shownID = nil
            if banner == nil, let shown { banners.dismiss(shown) }
        }
        guard let banner, shownID == nil else { return }
        let remaining = banner.until.timeIntervalSince(now)
        guard remaining >= AppConfig.carPlayRoadWeatherMinSeconds else { return }
        let next = CPNavigationAlert(
            titleVariants: [banner.title],
            subtitleVariants: banner.detail.isEmpty ? [] : [banner.detail],
            image: WeatherIconArt.image(banner.symbol, side: 30, ink: CarPlayGuidance.ink(onDark: onDark),
                                        scale: AppConfig.carPlaySymbolScale)
                ?? CarPlayGuidance.symbol(banner.symbol, pointSize: 30, onDark: onDark),
            primaryAction: CPAlertAction(title: String(localized: "Скрыть"), style: .cancel) { _ in
                AppEnvironment.shared.weatherToday.dismissCard()
            },
            secondaryAction: nil,
            duration: remaining)
        guard banners.show(next, kind: .weatherToday) else { return }
        alert = next
        shownID = banner.id
        Log.carplay.notice("погода сегодня: баннер в машине")
    }

    func forget(_ alert: CPNavigationAlert) {
        guard alert === self.alert else { return }
        self.alert = nil
        shownID = nil
    }

    func reset() {
        alert = nil
        shownID = nil
    }
}
