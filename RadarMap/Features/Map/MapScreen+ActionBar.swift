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

    /// «Начать поездку» там, где без нажатия поездки не будет вовсе (ручной
    /// старт): та же главная кнопка, что «Поехали» и «Отправить», — жёлтая
    /// PrimaryButton над доком. Где поездка начнётся и сама, отдельной кнопки
    /// нет: старт — пятая кнопка дока (`tripStartsByItself`).
    var tripButtonPrimary: some View {
        PrimaryButton(title: "Начать поездку", systemImage: "play.fill") { toggleTrip() }
            .typeDensity(.dense)
            .liftAccent()
    }

    /// Поездка начнётся сама (автостарт или «умный»): кнопка старта —
    /// запасной выход, ей место в доке, а не крик над картой.
    var tripStartsByItself: Bool {
        TripStartPrompt.prominence(startsByItself: env.settings.tripStartMode.usesMotion) == .secondary
    }

    /// Док главного экрана (этап 45, вариант A, выбор владельца 05.11):
    /// поле «Куда едем?» и квадрат «Итоги», под ними чипы «Домой» / «На
    /// работу» и звезда «Мои места» (IdleDock). Поиск, «Рядом», «Добавить
    /// камеру» и Настройки — плитки круга «…» в колонке справа, те же, что в
    /// поездке. При ручном старте над доком — жёлтая «Начать поездку»; где
    /// поездка начнётся сама, запасной старт — круг ▶ в строке чипов.
    var actionBar: some View {
        IdleDock(onSearch: { map.showSearch = true },
                 onStats: { map.showStats = true },
                 onRoute: { coordinate, name in buildRoute(to: coordinate, name: name) },
                 onMyPlaces: { showMyPlaces = true },
                 onStartTrip: tripStartsByItself ? { toggleTrip() } : nil)
    }

    @ViewBuilder var permissionBanner: some View {
        if let banner = bannerInfo {
            // Та же форма, что у баннеров состояния (5.10); без крестика —
            // без доступа приложение не делает главного.
            StatusBanner(symbol: "exclamationmark.triangle.fill", tint: Theme.warning,
                         title: banner.message,
                         action: StatusBanner.Action(title: banner.button, perform: banner.action))
        }
    }

    /// Встроенная база не читается — повтор не поможет (файл тот же), а сервер
    /// отдаст ту же версию. Поэтому честно: что делать и «Скрыть» — карта,
    /// маршруты и отметки водителей работают и без базы (аудит 07.12: заглушка
    /// во весь экран без кнопок была тупиком).
    @ViewBuilder var loadErrorOverlay: some View {
        if let error = env.loadError, !loadErrorHidden {
            ContentUnavailableView {
                Label("Не удалось загрузить камеры", systemImage: "exclamationmark.triangle")
            } description: {
                Text(error + " " + String(localized: "Карта, маршруты и отметки водителей работают."))
            } actions: {
                SecondaryButton(title: "Скрыть") {
                    withMotion { loadErrorHidden = true }
                }
                .frame(maxWidth: 220)
            }
            .background(Theme.background.opacity(0.94))
        }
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
                env.alerts.speak(outcome.spoken(for: reportKind))
            }
        }
        withMotion { map.isAddingCamera = false }
    }

    var bannerInfo: (message: String, button: String, action: () -> Void)? {
        // Приблизительная — первой: без точной фиксы отбрасываются, и оповещений
        // нет ни при каком уровне доступа.
        if env.location.isAuthorized && !env.location.hasFullAccuracy {
            return (String(localized: "Включите точную геолокацию, иначе оповещения не сработают."),
                    String(localized: "Включить точную"), { env.location.requestPreciseLocation() })
        }
        switch env.location.authorizationStatus {
        case .notDetermined:
            return (String(localized: "Разрешите геолокацию — без неё не будет оповещений о камерах."),
                    String(localized: "Разрешить"), { env.location.takeAccessStep() })
        case .denied, .restricted:
            if !env.location.locationServicesOn {
                return (String(localized: "Службы геолокации выключены: Настройки → Конфиденциальность → Службы геолокации."),
                        String(localized: "Настройки"), openSettings)
            }
            return (String(localized: "Геолокация выключена. Включите «Всегда» для оповещений о камерах."),
                    String(localized: "Настройки"), openSettings)
        case .authorizedWhenInUse:
            // Через потерю, а не выгоду (40D). «До поездки» — правда: поездка,
            // начатая на экране, звучит и в фоне (S2), молчит свёрнутое или
            // погашенное заранее.
            // Кнопка — тот же шаг, что в онбординге: окно iOS, пока его ещё
            // покажут, потом Настройки.
            return (String(localized: "Свернёте или погасите экран до поездки — о камерах промолчу. Нужен доступ «Всегда»."),
                    String(localized: "Включить"), { env.location.takeAccessStep() })
        default:
            break
        }
        if env.notifications.authorizationStatus == .denied {
            return (String(localized: "Уведомления выключены — вы не услышите сигнал о камере."),
                    String(localized: "Настройки"), openSettings)
        }
        return nil
    }

    func openSettings() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }
}
