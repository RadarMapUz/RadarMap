//
//  CarPlaySceneDelegate+Flow.swift
//  RadarMap
//
//  Наблюдатели фазы маршрута: ведение, объезд, итог поездки, «куда едем?», баннеры.
//

import CarPlay
import SwiftUI
import os

extension CarPlaySceneDelegate {

    func attachGuidance(background: Bool) {
        guard !guidanceAttached, let mapTemplate, let banners else { return }
        guidanceAttached = true
        guidanceAttachedInBackground = background
        // В фоне сессию начинаем, только если ведение уже шло, когда машина
        // подключилась (водитель ехал по нашему маршруту): иначе автостарт
        // поездки при старом маршруте молча забрал бы ведение у Яндекса на
        // экране машины (ревью 20.10). Показ корня это ограничение снимает.
        guidance.mayStartSession = !background || guidingAtConnect
        guidance.destinationAtConnect = destinationAtConnect
        Log.carplay.notice("ведение подключено \(background ? "в фоне" : "на экране", privacy: .public)")
        guidance.optionsPanel = optionsPanel
        guidance.attach(to: mapTemplate, banners: banners)
        if !background { offerFasterRouteOnOpen() }
    }

    /// Открыли RadarMap на экране машины или подключились с идущим маршрутом:
    /// показать ждущее предложение и проверить, нет ли пути быстрее.
    func offerFasterRouteOnOpen() {
        guard rootShown else { return }
        syncBuildBanner()
        syncDetourAlert()
        env.checkFasterRoute(trigger: .opened)
    }

    /// Машина подключилась, а на её экране не мы (главный экран, Яндекс):
    /// корень установлен — ведение подключаем, не дожидаясь, пока водитель
    /// откроет RadarMap (сценарий D1, 20.10). Иначе до этого не было ни
    /// манёвра на плитке приборки, ни камер баннером поверх чужого
    /// приложения — только голос. Алерт о разрешении и «куда едем?» — по-
    /// прежнему только на экране; сессию первый показ корня перезапустит.
    func attachGuidanceInBackground() {
        let session = session
        Task { @MainActor [weak self] in
            await Task.pause(seconds: AppConfig.carPlayRootSettleDelay)
            // Сцена успела выйти на экран — подключит показ корня, не фон.
            guard let self, self.session == session, !self.rootShown, !self.model.isOnScreen else { return }
            self.attachGuidance(background: true)
        }
    }

    /// Телефон и машина — в одной фазе: маршрут, построенный на телефоне,
    /// здесь — тот же выбор с «Поехали»; «Поехали» или крестик там закрывают
    /// выбор здесь. Ведение (сессия) следует за той же фазой в CarPlayGuidance.
    func observeFlow() {
        let session = session
        syncChoice()
        withObservationTracking {
            _ = env.route.isActive
            _ = env.route.isBuilding
            _ = env.route.destinationCoordinate
            _ = env.location.isTripActive
            _ = model.isPreviewing
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                self.observeFlow()
            }
        }
    }

    func syncChoice() {
        guard mapTemplate != nil, rootShown else { return }
        let route = env.route
        let phase = NavigationFlow.phase(hasRoute: route.isActive, isTripActive: env.location.isTripActive)
        let building = route.isBuilding
        let moving = !CarPlayTripPreview.shouldPreview(speedKmh: env.location.speedKmh)
        let decision = NavigationFlow.carChoice(from: flowPhase, to: phase,
                                                showing: model.isPreviewing, building: building,
                                                moving: moving)
        // «Поехали» при открытой панели телефона: варианты были перед глазами,
        // и выбор сделан — после остановки о нём не спрашиваем.
        if flowPhase == .choosing, phase == .guiding, env.isPhoneSceneActive, env.phoneMapOverride {
            Self.choiceOffer.spend(route: choiceOfferKey())
        }
        // Пока строится, фаза промежуточная — прошлой её не считаем: иначе
        // маршрут, достроенный на телефоне, не открыл бы выбор здесь.
        if !building { flowPhase = phase }
        switch decision {
        case .none:
            // Тот же выбор, но маршрут заменили на телефоне — показать новый (и
            // поверх ведения: иначе «Поехали» в старом списке выбрал бы чужой вариант).
            if model.isPreviewing, !building, phase != .free,
               let destination = route.destinationCoordinate, let shown = previewDestination,
               !CarPlayGuidance.same(shown, destination) {
                previewAskedInCar = false
                // На ходу нового списка не показываем: читать его нельзя, а
                // MovingWatch принял бы его только через 4 с.
                if moving {
                    endPreview(start: true, keepRoute: true, reason: "цель сменили на ходу — едем к новой")
                } else {
                    showPreview(name: route.destinationName, destination: destination)
                }
            }
        case .show:
            guard let destination = route.destinationCoordinate else { return }
            Log.carplay.notice("выбор маршрута — с телефона или после автостопа")
            model.isPreviewing = true
            showPreview(name: route.destinationName, destination: destination)
        case .close:
            endPreview(start: false, keepRoute: true,
                       reason: phase == .free ? "маршрут снят не в машине" : "поехали не из машины")
        }
    }

    /// Одно состояние на два экрана: предложение живёт в RouteService,
    /// ответ на телефоне снимает баннер здесь, и наоборот.
    func observeDetour() {
        let session = session
        withObservationTracking {
            _ = env.route.detourOffer
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                self.syncDetourAlert()
                self.observeDetour()
            }
        }
    }

    func syncDetourAlert() {
        guard let banners else { return }
        let offer = env.route.detourOffer
        if let shownID = detourAlertID, offer?.id != shownID {
            // Ответили на телефоне или истекло — снять своё. Пришло другое —
            // новое заменит прежнее само (show): два снятия подряд CarPlay
            // мог бы сложить так, что новое не встало бы.
            let shown = detourAlert
            detourAlertID = nil
            detourAlert = nil
            if offer == nil, let shown { banners.dismiss(shown) }
        }
        guard let offer, detourAlertID == nil else { return }
        let alert = CPNavigationAlert(
            titleVariants: [offer.title, offer.shortTitle],
            subtitleVariants: [offer.subtitle, String(localized: "Объезд пробки")],
            image: CarPlayGuidance.symbol("arrow.triangle.branch", pointSize: 30,
                                          onDark: model.carIsDark ?? !model.isDaylight),
            primaryAction: CPAlertAction(title: String(localized: "Объехать"), style: .default) { [weak self] _ in
                guard let self else { return }
                self.env.route.acceptDetour(cameras: self.env.cameras.cameras)
            },
            // «Не сейчас» честно: после отказа DetourAdvisor молчит 10 минут.
            secondaryAction: CPAlertAction(title: String(localized: "Не сейчас"), style: .cancel) { [weak self] _ in
                self?.env.route.declineDetour()
            },
            duration: AppConfig.detourOfferSeconds)
        // Впереди камера — объезд подождёт её и вернётся сам (bannersFreed):
        // до 18.10 он снимал баннер камеры.
        guard banners.show(alert, kind: .detour) else { return }
        detourAlertID = offer.id
        detourAlert = alert
        env.route.noteDetourShown(id: offer.id)
        Log.carplay.notice("объезд: баннер в машине")
    }

    /// Ход построения и его ошибка — то же состояние, что карточка на телефоне.
    func observeBuild() {
        let session = session
        withObservationTracking {
            _ = env.route.buildFlow
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                self.syncBuildBanner()
                self.observeBuild()
            }
        }
    }

    func syncBuildBanner() {
        guard let banners, rootShown else { return }
        buildBanner.sync(env.route.buildFlow, banners: banners, actions: .init(
            cancel: { [weak self] in self?.env.route.cancelBuild() },
            retry: { [weak self] target in
                self?.route(to: SavedPlace(title: target.name, lat: target.latitude, lon: target.longitude))
            }))
    }

    /// Погода на перевале (19.2): тот же баннер, что карточка на телефоне.
    func observeRoadWeather() {
        let session = session
        withObservationTracking {
            _ = env.roadWeather.banner
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                self.syncRoadWeatherBanner()
                self.observeRoadWeather()
            }
        }
    }

    func syncRoadWeatherBanner() {
        guard let banners else { return }
        roadWeatherBanner.sync(env.roadWeather.banner, banners: banners,
                               onDark: model.carIsDark ?? !model.isDaylight)
    }

    /// Погода сегодня (этап 3 плана 03.12): баннер при старте поездки.
    func observeWeatherToday() {
        let session = session
        withObservationTracking {
            _ = env.weatherToday.carBanner
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                self.syncWeatherTodayBanner()
                self.observeWeatherToday()
            }
        }
    }

    func syncWeatherTodayBanner() {
        guard let banners else { return }
        weatherTodayBanner.sync(env.weatherToday.carBanner, banners: banners,
                                onDark: model.carIsDark ?? !model.isDaylight)
    }

    /// Пробка впереди без маршрута (27.E): тот же JamAhead, что голос.
    func observeJam() {
        let session = session
        withObservationTracking {
            _ = env.jamNotice
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                self.syncJamBanner()
                self.observeJam()
            }
        }
    }

    func syncJamBanner() {
        guard let banners else { return }
        jamBanner.sync(env.jamNotice, banners: banners, onDark: model.carIsDark ?? !model.isDaylight)
    }

    // MARK: - Баннеры: что снято и что вернуть

    /// Экран баннеров освободился — показать ждущих: объезд, пробку, погоду и вопрос.
    func bannersFreed() {
        syncBuildBanner()
        syncDetourAlert()
        syncJamBanner()
        syncRoadWeatherBanner()
        syncWeatherTodayBanner()
        // «Отметка · Отменить», вытесненная камерой, — пока окно открыто.
        syncReportBanner()
        presentPendingConfirmIfNeeded()
        // Подтверждения, вытесненные камерой: прибытие и итог поездки.
        showArrivalIfFresh()
        showTripSummaryIfFresh()
        if CarPlayTripToggle.deferredEndStillWanted(askedAt: endConfirmAskedAt, now: Date(),
                                                    tripActive: env.location.isTripActive) {
            confirmEndTrip()
        } else if endConfirmAskedAt != nil {
            endConfirmAskedAt = nil
            guidance.endPending = false
        }
    }

    /// Баннер снят приложением или так и не встал (CarPlayBanners.onDropped):
    /// объезд и вопрос забывают, что были показаны, и вернутся, когда экран
    /// освободится.
    func forgetBanner(_ alert: CPNavigationAlert) {
        if alert === detourAlert {
            // Вытеснен камерой — время на ответ начнётся снова, когда вернётся.
            if let id = detourAlertID { env.route.noteDetourHidden(id: id) }
            detourAlertID = nil
            detourAlert = nil
        }
        if alert === confirmBanner {
            if let id = confirmBannerID, confirmComeback?.id != id { confirmComeback = (id, false) }
            confirmBanner = nil
            confirmBannerID = nil
        }
        if alert === choiceOfferAlert { choiceOfferAlert = nil }
        if alert === destinationAlert {
            // Вытеснен камерой или так и не встал — показ не потрачен.
            destinationAlert = nil
            offeredDestination = false
            Log.carplay.notice("«куда едем?»: вытеснен — вернётся")
            offerDestinationSoon()
        }
        buildBanner.forget(alert)
        roadWeatherBanner.forget(alert)
        weatherTodayBanner.forget(alert)
        jamBanner.forget(alert)
        if alert === reportBanner {
            reportBanner = nil
            // Выбор не возвращаем (отсчёт идёт без него), «Отменить» — да.
            if reportShown?.sent == true { reportShown = nil }
        }
    }

    /// Маршрут тихо перешёл на дорогу водителя (3.6) — «Едем вашей дорогой»
    /// баннером, без голоса: в машине это та же одна спокойная строка.
    func observeCalmNote() {
        let session = session
        withObservationTracking {
            _ = env.route.calmNote
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                if let text = self.env.route.calmText(now: Date()), Self.activeDelegate === self, self.model.isOnScreen {
                    self.showToast(text)
                }
                self.observeCalmNote()
            }
        }
    }

    /// Прибытие — баннером без голоса (голос уже сказал AppEnvironment): со
    /// звуком, выключенным в машине, или во время звонка карточка манёвра
    /// исчезала молча (аудит 08.12, круг 2).
    func observeArrival() {
        let session = session
        withObservationTracking {
            _ = env.route.lastArrival
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                self.showArrivalIfFresh()
                self.observeArrival()
            }
        }
    }

    /// Баннер прибытия, пока оно свежее. Подтверждение уступает камере, и у
    /// цели с камерой рядом «Вы приехали» пропадало молча (12.12) — поэтому
    /// зовётся и из `bannersFreed`, когда экран освободится.
    func showArrivalIfFresh() {
        guard let arrival = env.route.lastArrival, arrival.at != Self.arrivalShownAt,
              Date().timeIntervalSince(arrival.at) < AppConfig.carPlayArrivalBannerSeconds,
              Self.activeDelegate === self, model.isOnScreen, shownTemplate == nil else { return }
        let lines = CarPlayInfo.arrivalLines(name: arrival.name, side: arrival.doorSide)
        if showToast(lines[0], variants: lines) { Self.arrivalShownAt = arrival.at }
    }

    /// Поездка сохранилась — итог одной строкой, пока машина стоит и экран
    /// наш (CarPlayTripSummary). Подробности — на телефоне.
    func observeTripSaved() {
        let session = session
        withObservationTracking {
            _ = env.trip.lastSavedAt
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                self.showTripSummaryIfFresh()
                self.observeTripSaved()
            }
        }
    }

    /// true — итог показан сейчас.
    @discardableResult
    func showTripSummaryIfFresh(savedSince: Date? = nil) -> Bool {
        guard let saved = env.trip.lastSavedAt, saved != summarizedSave,
              savedSince.map({ saved >= $0.addingTimeInterval(-1) }) ?? true,
              Date().timeIntervalSince(saved) < AppConfig.tripEndCardFreshSeconds,
              Self.activeDelegate === self, model.isOnScreen, shownTemplate == nil,
              env.location.speedKmh < AppConfig.carPlayPreviewMaxKmh,
              let record = env.trip.history.first else { return false }
        // Показан — только если очередь баннеров его приняла: занятый камерой
        // или вопросом экран не должен тратить единственный показ (ревью 10.9).
        let lines = CarPlayTripSummary.lines(for: record)
        guard showToast(lines[0], variants: lines) else { return false }
        summarizedSave = saved
        Log.carplay.notice("итог поездки в машине")
        return true
    }

    /// Одноразовые показы ждут экрана (10.9): итог поездки и «Куда едем?»
    /// проверяли «экран наш и шаблон свободен» один раз и, не застав этого
    /// (на экране машины другое приложение, сверху «Куда»), пропадали до
    /// следующего раза. Теперь их пробуют снова, когда карта снова на экране
    /// — у каждого свои условия свежести.
    func retryOneTimeShows() {
        guard Self.activeDelegate === self, model.isOnScreen, shownTemplate == nil else { return }
        // Итог только что встал — предложение подождёт следующего раза, а не
        // вытеснит его тем же вызовом.
        if showTripSummaryIfFresh() { return }
        // «Сели и поехали» — первые минуты подключения (`connectedAt`). Через
        // ту же паузу на точный фикс, что и при подключении: догадка смотрит,
        // где мы стоим, и у дома не предложит «Домой» (ревью 10.9).
        if rootShown, destinationOfferPending { offerDestinationSoon() }
    }

    /// «Куда едем?» ещё ждёт показа в этом подключении.
    var destinationOfferPending: Bool {
        CarPlayInfo.destinationOfferPending(offered: offeredDestination, connectedAt: connectedAt, now: Date())
    }

    /// Сев в машину, водитель чаще всего едет туда же, куда всегда: утром из
    /// дома — на работу, вечером — домой (DestinationGuess — та же догадка,
    /// что строка на телефоне). Одно касание вместо «Куда → Работа».
    /// Пауза — на первый точный фикс: догадка смотрит, где мы стоим. Дальше
    /// попытка повторяется, пока окно не вышло: фикса ещё нет, экран занят
    /// «Куда» или камерой — баннер встанет, когда станет можно (09.12).
    func offerDestinationSoon() {
        guard destinationOfferPending else { return }
        // «Сейчас ~44 мин» в баннере — свежий, а не тот, что строка на
        // телефоне посчитала утром (телефон в кармане, строки нет).
        env.refreshDepartureEstimates()
        offerTask?.cancel()
        offerTask = Task { @MainActor [weak self] in
            await Task.pause(seconds: AppConfig.carPlayDestinationOfferDelay)
            while !Task.isCancelled, self?.tryOfferDestination() == true {
                await Task.pause(seconds: AppConfig.carPlayDestinationOfferRetrySeconds)
            }
        }
    }

    /// Попытка показа; true — ещё ждём (не показан, окно не вышло).
    func tryOfferDestination() -> Bool {
        // «Где сели» — первый точный фикс после подключения; без него не гадаем.
        let location = env.location
        if seatedAt == nil,
           DestinationGuess.seatFixUsable(isCoarse: location.isPositionCoarse,
                                          lastAcceptedAt: location.lastAcceptedAt, connectedAt: connectedAt) {
            seatedAt = location.currentCoordinate
        }
        if seatedAt != nil { offerDestinationIfUseful() }
        return destinationOfferPending
    }

    /// На ходу — до `carPlayDestinationOfferMaxKmh` (09.12): баннер — одно
    /// касание без клавиатуры, а «Поехали» на ходу ведёт рекомендованным
    /// вариантом без списка. Раньше он ждал < 10 км/ч, и тронувшийся сразу
    /// водитель его не видел.
    func offerDestinationIfUseful() {
        guard !offeredDestination, destinationAlert == nil, Self.activeDelegate === self, model.isOnScreen,
              shownTemplate == nil, !model.isPreviewing, !env.route.isActive,
              env.location.speedKmh < AppConfig.carPlayDestinationOfferMaxKmh else { return }
        guard let guess = env.destinationGuess(now: Date(), seatedAt: seatedAt,
                                               connectedAt: connectedAt) else { return }
        let place = SavedPlace(title: guess.placeTitle ?? guess.kind.title,
                               lat: guess.coordinate.latitude, lon: guess.coordinate.longitude)
        let alert = CPNavigationAlert(
            // Время — один раз, в подзаголовке (как на телефоне): до 20.10
            // «сейчас ~52 мин, пробки +8» стояло и в заголовке, и под ним.
            titleVariants: [guess.kind.suggestionQuestion, guess.kind.suggestionTitle],
            subtitleVariants: [guess.subtitle],
            image: CarPlayGuidance.symbol(guess.kind.symbol, pointSize: 30,
                                          onDark: model.carIsDark ?? !model.isDaylight),
            primaryAction: CPAlertAction(title: String(localized: "Поехали"), style: .default) { [weak self] _ in
                Log.carplay.notice("«куда едем?»: принято — \(guess.kind.rawValue, privacy: .public)")
                // Цель подтверждена этим касанием — второй экран выбора не нужен:
                // ведём рекомендованным с учётом пробок.
                self?.route(to: place, allowPreview: false)
            },
            secondaryAction: CPAlertAction(title: String(localized: "Не сейчас"), style: .cancel) { _ in
                Log.carplay.notice("«куда едем?»: отказ")
            },
            duration: AppConfig.carPlayDestinationOfferSeconds)
        // Единственный показ тратится, только когда баннер принят: занятый
        // экран (камера, вопрос) оставляет попытку следующему шагу окна.
        guard banners?.show(alert, kind: .suggestion) == true else { return }
        // Потрачен до ответа или срока; вытеснен камерой — вернётся
        // (forgetBanner снимает отметку).
        offeredDestination = true
        destinationAlert = alert
        Log.carplay.notice("«куда едем?»: предлагаю \(guess.kind.rawValue, privacy: .public)")
    }

    /// Навигацию забрала система (другое приложение, встроенный навигатор
    /// машины). Ведущий может быть один: сессию отдаём, но маршрут остаётся
    /// (Р8, план 29.11) — линия и время на карте, манёвры молчат («тихое
    /// ведение», NavigationFlow.Yield), камеры предупреждают как всегда. С
    /// 20.10 по 29.11 маршрут снимался — линия пропадала посреди пути
    /// (механизм М4). Ведение снова наше только по действию водителя — новый
    /// маршрут («Куда», вариант), «Поехали» — или когда машина отключилась,
    /// приехали, прошло полчаса; открытие RadarMap его не забирает
    /// (сценарий D1, 20.10).
    func mapTemplateDidCancelNavigation(_ mapTemplate: CPMapTemplate) {
        // Отзвук нашей отмены ради списка: по заголовку его быть не должно, а
        // снял бы маршрут сразу после закрытия списка. Отдельная строка журнала —
        // журнал с устройства подтвердит или опровергнет, нужно ли окно вообще.
        if guidance.consumePreviewCancelEcho() {
            Log.carplay.notice("CarPlay: ОТЗВУК отмены ради списка — событие пришло после нашего cancelTrip, маршрут не трогаю")
            return
        }
        // Список открыт, а сессии при нём нет: отменять нечего.
        if model.isPreviewing {
            Log.carplay.notice("CarPlay: отмена навигации при открытом выборе — маршрут не трогаю")
            return
        }
        // Только владелец экрана машины и только наша живая сессия: событие
        // старой сцены после «моргания» кабеля или отмена сессии, которой у
        // нас нет, не вправе снимать общий маршрут (ревью 20.10).
        let hadSession = model.hasSystemGuidance
        guidance.systemCancelled()
        guard Self.activeDelegate === self, hadSession else {
            Log.carplay.notice("CarPlay: отмена навигации без нашей сессии — маршрут не трогаю")
            return
        }
        Log.carplay.notice("CarPlay: навигацию отменила система — уступаем ведение, маршрут остаётся")
        if env.route.isActive { RouteLineLog.note("машина", "навигацию отменила система — линия остаётся, манёвры молчат") }
    }

    /// Метаданные манёвра для приборки и проекции на стекло — по настройке
    /// «Манёвры на приборке и HUD» (Настройки → Для опытных, 26.4), по умолчанию
    /// выключены (`AppConfig.carPlayNavigationMetadata`).
    ///
    /// Включили их в 2.2.4, и карточка манёвра на экране машины показывала
    /// одно расстояние — но виноваты были не они: `CarPlayGuidance.symbol`
    /// до 2.2.15 отдавал nil (аудит 18.10). С 2.2.16 все поля на месте (тип
    /// перекрёстка, угол съезда, состояние манёвра — CarPlayGuidanceMapping);
    /// включение проверяет владелец в своей машине (BYD).
    ///
    /// Когда спрашивает система: только внутри `startNavigationSession`
    /// (CarPlay.framework, iOS 26.2 — единственный вызов в
    /// `-[CPMapTemplate startNavigationSessionForTrip:]`). Отдаём снимок,
    /// который ведение взяло ровно перед этим вызовом, — по нему же решается,
    /// уходит ли ряд полос (25.H2). Смена настройки при живой сессии
    /// начинает сессию заново (CarPlayGuidance.metadataNeedsNewSession).
    func mapTemplateShouldProvideNavigationMetadata(_ mapTemplate: CPMapTemplate) -> Bool {
        let answer = guidance.sessionMetadata
        Log.carplay.notice("система спросила метаданные приборки: \(answer ? "да" : "нет", privacy: .public)")
        return answer
    }

    /// Плитка главного экрана вышла на экран: сессии — свежий манёвр и оценки.
    static func refreshGuidance(reason: String) {
        activeDelegate?.guidance.refresh(reason: reason)
    }
}
