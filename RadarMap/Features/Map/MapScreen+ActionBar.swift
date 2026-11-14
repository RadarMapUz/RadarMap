//
//  MapScreen+ActionBar.swift
//  RadarMap
//
//  Главный экран: нижняя панель действий, кнопка поездки, меню «…», баннеры.
//

import SwiftUI
import MapKit
import CoreLocation
import UIKit

extension MapScreen {

    /// Поездка начнётся сама (автостарт или «умный»): кнопка старта —
    /// запасной выход, ей место в доке, а не крик над картой.
    var tripStartsByItself: Bool {
        TripStartPrompt.prominence(startsByItself: env.settings.tripStartMode.usesMotion) == .secondary
    }

    /// Док главного экрана (docs/design_language.md, 4.1): поле «Куда
    /// едем?» и плитка «Итоги», под ними чипы мест (IdleDock). Слои, Мои
    /// места, «Добавить камеру» и Настройки — строки «…» (4.4).
    var actionBar: some View {
        IdleDock(onSearch: { map.showSearch = true },
                 onStats: { map.showStats = true },
                 onRoute: { coordinate, name in buildRoute(to: coordinate, name: name) },
                 onMyPlaces: { showMyPlaces = true },
                 onStartTrip: dockStartsTrip ? { toggleTrip() } : nil)
    }

    /// Док на экране: в покое, без карточки «Карта по пути» и без маршрута.
    var dockShown: Bool {
        mode.showsActionBar && !map.corridorCardShown && !env.route.isActive
    }

    /// «Начать поездку» в доке — только при ручном старте (дубль 6) и не под
    /// карточкой «Поездка сохранена»: только что приехали.
    var dockStartsTrip: Bool { !tripStartsByItself && tripEndRecord == nil }

    /// Что меню «…» должно знать о доке (TripMenuSlots.Dock); nil — дока нет.
    var menuDock: TripMenuSlots.Dock? {
        guard dockShown else { return nil }
        return .init(startButton: dockStartsTrip, tripStartsItself: tripStartsByItself,
                     drivingHint: bottomHint == .driving && bottomSlot.driving)
    }

    // MARK: - Действия

    /// Отметка для всех, поставленная пальцем (прицел и «Радар здесь») — одно правило.
    /// Рядом с собой или на своём пути за 3 часа: трек считается, только если рядом не вышло.
    func reportReach(at point: CLLocationCoordinate2D?) -> TripodAvailability {
        let now = Date()
        return TripodAvailability.check(point: point,
                                        driver: env.location.currentCoordinate,
                                        reportsEnabled: env.mobile.isEnabled,
                                        path: env.trip.recentPath(now: now),
                                        now: now)
    }

    var tripodAvailability: TripodAvailability { reportReach(at: map.addPointCoordinate) }

    /// Открыть прицел: под ним — точка долгого нажатия, иначе вы, иначе
    /// нынешний центр карты (движок ставит её под прицел, а не в центр вида).
    func startAddingPoint(at point: CLLocationCoordinate2D? = nil) {
        let target = point ?? env.location.currentCoordinate ?? map.mapCenter
        withMotion {
            map.pressedPoint = nil
            map.isAddingCamera = true
        }
        if let target { map.center(on: target) }
    }

    func addPoint(kind: AddPointKind, name: String) {
        guard let center = map.addPointCoordinate else {
            withMotion { map.isAddingCamera = false }
            return
        }
        switch kind.route {
        case .ownCamera(let type):
            env.cameras.addCamera(at: center, type: type, label: name)   // revision → onChange обновит карту
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        case .report(let reportKind):
            let reach = tripodAvailability
            guard reach.isAvailable else { return }
            // Та же дверь и тот же отклик, что у отметки из поездки; точка — прицел, не GPS.
            // Отмечено по треку — с моментом проезда: срок жизни сервер ведёт от него.
            Task {
                let outcome = await env.mobile.quickReport(
                    kind: reportKind,
                    coordinate: center,
                    speedKmh: env.location.speedKmh,
                    isTripActive: env.location.isTripActive,
                    placement: .deliberate,
                    fix: nil,
                    touchedAt: reach.observedAt ?? Date())
                UINotificationFeedbackGenerator()
                    .notificationOccurred(outcome.isSuccess ? .success : .warning)
                // Итог — голосом и словами на экране: без звука одна вибрация
                // не отличает «принято» от «уже отметили здесь» (94).
                env.reports.present(outcome, kind: reportKind)
            }
        }
        withMotion { map.isAddingCamera = false }
    }

    /// Плашка доступа к геопозиции — №2 очереди сверху (MapTopQueue.access).
    var accessNotice: MapNotice? {
        // Приблизительная — первой: без точной фиксы отбрасываются, и оповещений
        // нет ни при каком уровне доступа.
        if env.location.isAuthorized && !env.location.hasFullAccuracy {
            return MapNotice(title: String(localized: "Включите точную геолокацию, иначе оповещения не сработают."),
                             button: String(localized: "Включить точную"),
                             action: { env.location.requestPreciseLocation() })
        }
        switch env.location.authorizationStatus {
        case .notDetermined:
            return MapNotice(title: String(localized: "Разрешите геолокацию — без неё не будет оповещений о камерах."),
                             button: String(localized: "Разрешить"), action: { env.location.takeAccessStep() })
        case .denied, .restricted:
            if !env.location.locationServicesOn {
                return MapNotice(title: String(localized: "Службы геолокации выключены: Настройки → Конфиденциальность → Службы геолокации."),
                                 button: String(localized: "Настройки"), action: openSettings)
            }
            return MapNotice(title: String(localized: "Геолокация выключена. Включите «Всегда» для оповещений о камерах."),
                             button: String(localized: "Настройки"), action: openSettings)
        default:
            return nil
        }
    }

    /// Мягкая просьба «Всегда» — ниже сети и камер, с крестиком
    /// (MapTopQueue.accessAlways). Через потерю, а не выгоду (40D). «До
    /// поездки» — правда: поездка, начатая на экране, звучит и в фоне (S2),
    /// молчит свёрнутое или погашенное заранее. Кнопка — тот же шаг, что в
    /// онбординге.
    var accessAlwaysNotice: MapNotice? {
        guard accessNotice == nil, env.location.authorizationStatus == .authorizedWhenInUse else { return nil }
        return MapNotice(title: String(localized: "Свернёте или погасите экран до поездки — о камерах промолчу. Нужен доступ «Всегда»."),
                         button: String(localized: "Включить"), action: { env.location.takeAccessStep() })
    }

    /// Уведомления выключены — №7 очереди сверху (MapTopQueue.notifications).
    var notificationsNotice: MapNotice? {
        guard env.notifications.authorizationStatus == .denied else { return nil }
        return MapNotice(title: String(localized: "Уведомления выключены — вы не услышите сигнал о камере."),
                         button: String(localized: "Настройки"), action: openSettings)
    }

    func openSettings() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }
}
