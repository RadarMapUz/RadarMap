//
//  CarPlayDashboardSceneDelegate.swift
//  RadarMap
//
//  Приборная панель CarPlay (Dashboard) — главный экран машины, где карта
//  навигатора стоит рядом с музыкой и календарём.
//
//  Без этой сцены RadarMap на главном экране машины не появлялся вовсе:
//  водитель видел там чужой навигатор, а наш — только открыв приложение.
//  Здесь та же карта на движке и маленький прибор (скорость, лимит, камера);
//  манёвр в плитке рисует сама машина — из навигационной сессии
//  (CarPlayGuidance), отдельно его вести не нужно.
//
//  Карта живёт только пока панель на экране: основная сцена CarPlay свою
//  карту в фоне выгружает так же, и две карты на движке разом не работают —
//  это и память (docs/crash_carplay_memory.md), и нагрев.
//

import CarPlay
import SwiftUI
import os

final class CarPlayDashboardSceneDelegate: UIResponder, CPTemplateApplicationDashboardSceneDelegate {
    /// Снос без прыжка на актор — тот же обход бага рантайма, что у моделей.
    nonisolated deinit {}

    private let model = CarPlayMapModel()
    private var controller: CPDashboardController?
    /// Постоянный корень окна плитки (CarPlayWindowRoot) — ставится при
    /// подключении и не меняется; содержимое — только когда плитка на экране
    /// и заново после фона (те же правила, что у основной сцены, 11.10).
    private var windowRoot: CarPlayWindowRoot?
    private var needsFreshHost = true

    private var env: AppEnvironment { .shared }

    func templateApplicationDashboardScene(_ scene: CPTemplateApplicationDashboardScene,
                                           didConnect dashboardController: CPDashboardController,
                                           to window: UIWindow) {
        // Сцена создаётся, только если ключ CPSupportsDashboardNavigationScene
        // лежит ВНУТРИ UIApplicationSceneManifest. С 10.10 по 2.2.4 он стоял
        // уровнем выше, система его не видела, и эта строка журнала не
        // появлялась ни разу — на главном экране машины была чужая карта.
        Log.carplay.notice("CarPlay: приборная панель подключена")
        controller = dashboardController
        let dark = CarThemeSource.dark(from: window.traitCollection.userInterfaceStyle)
        CarThemeSource.shared.connect(main: false, dark: dark)
        model.carIsDark = dark
        model.refreshDaylight(appearance: env.settings.mapAppearance, sunDay: env.sunIsUp)
        // Тема машины меняется на ходу (фары, тоннель). У панели нет
        // contentStyleDidChange, как у основной сцены, — слушаем трейт окна:
        // иначе в «Авто» панель, подключённая днём, оставалась белой всю ночь.
        window.registerForTraitChanges([UITraitUserInterfaceStyle.self]) { [weak self] (window: UIWindow, _: UITraitCollection) in
            guard let self else { return }
            let dark = CarThemeSource.dark(from: window.traitCollection.userInterfaceStyle)
            CarThemeSource.shared.signal(dark: dark, fromMain: false, onScreen: self.model.isOnScreen)
            if self.model.isOnScreen { self.model.carIsDark = dark }
            self.model.refreshDaylight(appearance: self.env.settings.mapAppearance, sunDay: self.env.sunIsUp)
        }
        // Панель подключается и в ФОНЕ (журнал 11.10: BG-Active сразу при
        // открытии приложения), а модель раньше считала себя на экране по
        // умолчанию — и в окне, которое никто не видел, поднималась вторая
        // карта на движке рядом с основной. Корень окна — сразу, содержимое —
        // только на экране.
        let root = CarPlayWindowRoot()
        window.rootViewController = root
        windowRoot = root
        let shown = scene.activationState == .foregroundActive
            || scene.activationState == .foregroundInactive
        model.isOnScreen = shown
        // Карта — только в активном приложении: MapLibre, созданный в фоне,
        // стартует «спящим» (см. CarPlaySceneDelegate.didConnect).
        if shown && UIApplication.shared.applicationState != .background { installHost() }
        env.setCarPlayDashboardConnected(true)
        env.startDrivingServices()
        shortcutsGeneration += 1
        observeShortcuts()
    }

    /// Ярлыки следуют за местами: Дом, заданный поиском в машине или на
    /// телефоне, до 19.10 оставался на плитке «не задан» до переподключения —
    /// синхронизация шла только при подключении и выходе на экран.
    private var shortcutsGeneration = 0
    /// Что уже отправлено в машину: новый массив заменяет кнопки целиком, а
    /// нажатие, пришедшееся на замену, пропало бы.
    private var sentShortcuts: [String]?

    private func observeShortcuts() {
        let generation = shortcutsGeneration
        syncShortcuts()
        withObservationTracking {
            for slot in PlaceSlot.allCases { _ = env.settings.place(for: slot) }
            _ = env.learnedPlaces
            _ = env.commute
            _ = env.route.buildFlow
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.controller != nil, self.shortcutsGeneration == generation else { return }
                self.observeShortcuts()
            }
        }
    }

    private func installHost() {
        guard let windowRoot else { return }
        let host = UIHostingController(rootView: CarPlayDashboardView(model: model).environment(env))
        host.view.backgroundColor = UIColor(Theme.background)
        windowRoot.setContent(host)
        needsFreshHost = false
    }

    func templateApplicationDashboardScene(_ scene: CPTemplateApplicationDashboardScene,
                                           didDisconnect dashboardController: CPDashboardController,
                                           from window: UIWindow) {
        Log.carplay.notice("CarPlay: приборная панель отключена")
        controller = nil
        model.isOnScreen = false
        windowRoot?.setContent(nil)
        windowRoot = nil
        env.setCarPlayDashboardConnected(false)
    }

    func sceneWillEnterForeground(_ scene: UIScene) {
        if needsFreshHost {
            if UIApplication.shared.applicationState == .background {
                windowRoot?.setContent(nil)   // построим в sceneDidBecomeActive
            } else {
                installHost()
            }
        }
        model.isOnScreen = true
        syncShortcuts(force: true)
    }

    func sceneDidBecomeActive(_ scene: UIScene) {
        if needsFreshHost || windowRoot?.content == nil { installHost() }
        // Плитка инструкций рядом с картой рисует манёвр из навигационной
        // сессии основной сцены — освежаем его на каждый показ панели.
        CarPlaySceneDelegate.refreshGuidance(reason: "главный экран машины")
    }

    func sceneDidEnterBackground(_ scene: UIScene) {
        model.isOnScreen = false
        needsFreshHost = true
    }

    /// Ярлыки «Дом» / «Работа». С маршрутом панель показывает карточку
    /// манёвра сама.
    ///
    /// Раньше незаданный слот просто пропадал, и на главном экране машины у
    /// нас не было ни одной кнопки — рядом с плиткой Amap, где «Home not set»
    /// стоит всегда и ведёт к настройке. Теперь три состояния: адрес задан —
    /// маршрут; не задан, но выучен по поездкам (FrequentPlaces) — маршрут к
    /// выученному; ничего — «не задан», касание открывает поиск в машине, и
    /// выбранное место становится этим слотом.
    private func syncShortcuts(force: Bool = false) {
        guard let controller else { return }
        var key: [String] = []
        let buttons = PlaceSlot.allCases.compactMap { slot -> CPDashboardButton? in
            guard let image = UIImage(systemName: slot.symbol) else { return nil }
            // Выбор «ручное → выученное» и «обычно 39 мин» — те же, что у
            // «Куда» основного экрана (CarPlaySlotTarget).
            let usual = CarPlaySlotTarget.usual(slot, commute: env.commute)
            let target = CarPlaySlotTarget.resolve(slot, manual: env.settings.place(for: slot),
                                                   learned: env.learnedPlaces)
            switch target {
            case .manual(let place)?:
                let subtitles = status(of: place)?.subtitles
                    ?? [usual.map { "\(PlaceName.shown(place.title)) · \($0)" }, PlaceName.shown(place.title)].compactMap { $0 }
                key += [slot.rawValue, Self.pointKey(place)] + subtitles
                return CPDashboardButton(titleVariants: [slot.name], subtitleVariants: subtitles,
                                         image: image) { [weak self] _ in
                    self?.route(to: place, remember: true)
                }
            case .learned(let place)?:
                let subtitles = status(of: place)?.subtitles
                    ?? [usual, String(localized: "по вашим поездкам")].compactMap { $0 }
                // Точка — в ключе: выученное место сдвинулось после поездки, а
                // подписи те же — кнопка вела бы к старому.
                key += [slot.rawValue, Self.pointKey(place)] + subtitles
                return CPDashboardButton(titleVariants: [slot.name], subtitleVariants: subtitles,
                                         image: image) { [weak self] _ in
                    // Выученное в «недавние» не пишем (см. «Куда»).
                    self?.route(to: place, remember: false)
                }
            case nil:
                key += [slot.rawValue, slot.notSetTitle]
                return CPDashboardButton(titleVariants: [slot.name], subtitleVariants: [slot.notSetTitle],
                                         image: image) { [weak self] _ in
                    guard self != nil else { return }
                    // Отвечает основная сцена (поиск стоя, справка на ходу);
                    // плитка говорит, только если та не поднялась — до 08.12
                    // «Дом не задан» звучало дважды (аудит, круг 2).
                    CarPlaySceneDelegate.presentAssignWhenReady(slot) { [weak self] in
                        self?.reply("\(slot.name) \(slot.notSetTitle). " + String(localized: "Откройте RadarMap, чтобы задать адрес"))
                    }
                }
            }
        }
        guard force || key != sentShortcuts else { return }
        sentShortcuts = key
        controller.shortcutButtons = buttons
    }

    /// Ответ плитки на касание: своих баннеров у неё нет — голосом, а при
    /// выключенном звуке — баннером основного экрана машины.
    private func reply(_ text: String) {
        // Основной сцены нет — баннеру негде встать: это прямой ответ на
        // касание, и голос тогда звучит и при выключенном звуке (ревью 08.12).
        guard let main = CarPlaySceneDelegate.activeDelegate, main.model.isOnScreen,
              !CarPlayInfo.speaksReply(voiceEnabled: env.settings.voiceEnabled) else {
            env.alerts.speak(text)
            return
        }
        main.showToast(text)
    }

    private static func pointKey(_ place: SavedPlace) -> String {
        String(format: "%.5f,%.5f", place.lat, place.lon)
    }

    private func status(of place: SavedPlace) -> CarPlayShortcutLook.Status? {
        let status = CarPlayShortcutLook.status(latitude: place.lat, longitude: place.lon,
                                                state: env.route.buildFlow.state)
        return status == .idle ? nil : status
    }

    /// Построение и защита от двойного касания — общие с основным экраном
    /// (CarPlayRouteRequest): два тапа «Дом» — один запрос OSRM.
    private func route(to place: SavedPlace, remember: Bool) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            // Та же цель, пока на экране машины ждёт «Поехали» (выбор — маршрут
            // без поездки): касание — это и есть «поехали», а не новое
            // построение с ожиданием GPS поверх висящего выбора (ревью 08.12).
            if let main = CarPlaySceneDelegate.activeDelegate, main.model.isPreviewing,
               CarPlayShortcutLook.isSameTarget(env.route.destinationCoordinate, place.coordinate) {
                main.endPreview(start: true, keepRoute: true, reason: "та же цель с плитки")
                reply(String(localized: "Поехали"))
                return
            }
            // Касание плитки — водитель: ведение в фоне разрешено и к той же
            // цели (18.12: «Домой» с плитки строил маршрут, а манёвра на ней
            // не было — сессию в фоне держал запрет D1).
            CarPlaySceneDelegate.activeDelegate?.guidance.mayStartSession = true
            switch await CarPlayRouteRequest.run(env: env, to: place, remember: remember) {
            case .busy, .cancelled:
                break
            case .built:
                // Откуда вариант — строкой в баннере основного экрана машины
                // (3.9): своих баннеров у плитки нет.
                if let line = RoutePanel.builtLine(env.route.selected) {
                    CarPlaySceneDelegate.activeDelegate?.showToast(line)
                }
                // Манёвр плитка покажет сама (сессия); итог — голосом.
                guard env.settings.voiceEnabled else { break }
                env.alerts.speak(String(format: String(localized: "Маршрут построен: %@"),
                                        Formatting.duration(env.route.remainingTime)))
            case .alreadyGuiding:
                reply(String(localized: "Маршрут уже идёт"))
            case .reclaimed:
                CarPlaySceneDelegate.activeDelegate?.guidance.refresh(reason: "водитель забрал ведение с плитки")
                reply(String(localized: "Веду сам по этому маршруту"))
            case .noFix:
                // Без точного фикса маршрута нет. Сказать — голосом: у плитки
                // нет своих диалогов, а тап «Домой» без ответа читается как
                // поломка (аудит CarPlay, 12.10).
                Log.carplay.error("маршрут с приборной панели: нет точного фикса")
                reply(String(localized: "Не вижу точного положения — маршрут пока не построить"))
                closeFailureLater()
            case .failed(let error):
                Log.carplay.error("маршрут с приборной панели: \(error, privacy: .public)")
                reply(error.isEmpty ? String(localized: "Маршрут не построился") : error)
                closeFailureLater()
            }
        }
    }

    /// Причина на кнопке — на время; баннер основной сцены закрывает её сам,
    /// но её может не быть на экране.
    private func closeFailureLater() {
        Task { @MainActor [weak self] in
            await Task.pause(seconds: AppConfig.carPlayBuildFailedSeconds)
            self?.env.route.dismissBuildFailure()
        }
    }
}
