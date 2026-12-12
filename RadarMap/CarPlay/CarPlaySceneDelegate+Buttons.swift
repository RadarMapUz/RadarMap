//
//  CarPlaySceneDelegate+Buttons.swift
//  RadarMap
//
//  Кнопки шаблона: панель, карта, поездка, звук, иконки.
//
// lint:allow-file R6 временно: UIKit-рисунок CarPlay (UIColor .white/.black), остальные правила действуют

import CarPlay
import SwiftUI
import os

extension CarPlaySceneDelegate {

    /// Единая пересборка кнопок: и бар, и кнопки карты зависят от состояния
    /// (идёт поездка, построен маршрут, включён звук). Читаем состояние внутри
    /// withObservationTracking — при любом изменении собираем заново.
    func syncTemplate() {
        guard let mapTemplate else { return }
        // Кнопки шаблона живут на головном устройстве: каждое присваивание —
        // сообщение туда, а не запись в память.
        MainWork.note(MainWork.Name.carButtons)
        defer { MainWork.note(MainWork.idle) }
        let session = session   // подписка живёт до первого изменения — привязываем к сессии
        syncGeneration &+= 1
        let generation = syncGeneration

        withObservationTracking {
            let tripActive = env.location.isTripActive
            let routeActive = env.route.isActive
            // Читает оба тумблера — оба и отслеживаем.
            let sound = CarPlaySoundChoice.current(soundEnabled: env.settings.soundEnabled,
                                                   voiceMode: env.settings.voiceMode)
            let following = model.isFollowing
            let panning = isPanning
            let previewing = model.isPreviewing
            if DriveCamera.biasResets(wasTrip: lastNavigation.trip, isTrip: tripActive) {
                // Без чтения zoomBias: иначе каждое «+/−» перезапускало бы сверку кнопок.
                Log.carplay.notice("поправка зума снята: началась поездка")
                model.zoomBias = 0
            }
            if lastNavigation.trip != tripActive {
                endConfirmAskedAt = nil
                // Новая поездка или её конец — кадр с чистого листа (ступень, удержания).
                model.cameraDirector.reset()
            }
            let navigationChanged = lastNavigation.trip != tripActive || lastNavigation.route != routeActive
            lastNavigation = (tripActive, routeActive)
            if navigationChanged, destinationsGrid != nil {
                // Не здесь же: переписывание сетки читает маршрут и места, а
                // подписка этого замыкания — только на кнопки.
                Task { @MainActor [weak self] in self?.refreshDestinationsGrid() }
            }

            // Осмотр по правилам CarPlay: система своей кнопки выхода не даёт
            // и требует её В БАРЕ (заголовок CPMapTemplate). Раньше «выйти»
            // было кнопкой карты, а бар после осмотра никто не возвращал — и
            // в 2.2.3 он исчезал насовсем: без «Поездки», «Куда» и «Радар!».
            // Лупа — в каждом состоянии (CarPlaySearchEntry).
            let inPanel = guidance.hasOptionsPanel
            let bar = CarPlaySearchEntry.bar(.init(tripActive: tripActive, routeActive: routeActive,
                                                   panning: panning, previewing: previewing,
                                                   routeMenuInPanel: inPanel))
            if bar != sentBar || sound != sentSound {
                sentBar = bar
                sentSound = sound
                Log.carplay.notice("бар шаблона: поездка=\(tripActive), маршрут=\(routeActive), звук=\(String(describing: sound), privacy: .public), осмотр=\(panning), выбор=\(previewing)")
                mapTemplate.leadingNavigationBarButtons = bar.leading.map { barButton($0, sound: sound) }
                mapTemplate.trailingNavigationBarButtons = bar.trailing.map { barButton($0, sound: sound) }
            }
            // Набор — по состоянию (CarPlayMapButtons): первой стоит
            // «Отметить», в осмотре — ровно зум (система показывает там
            // не больше двух и прячет лишние с конца).
            let buttons = CarPlayMapButtons.layout(following: following, panning: panning,
                                                   previewing: previewing)
            if buttons != sentMapButtons {
                sentMapButtons = buttons
                Log.carplay.notice("кнопки карты: \(String(describing: buttons), privacy: .public)")
                mapTemplate.mapButtons = buttons.map(mapButton)
            }
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session,
                      self.syncGeneration == generation else { return }
                self.syncTemplate()
            }
        }
    }

    // MARK: - Кнопки бара

    /// «Поездка» / «Завершить» — главный тумблер: включает активные оповещения.
    /// Кнопки бара — значками, как у Amap и Google на том же экране: в баре
    /// CarPlay с iOS 26 кнопка — стеклянная капсула, и слово в ней читалось
    /// мельче и дольше значка. Фолбэк — словом (`barButton`), а не пустой
    /// картинкой: невидимая нажимаемая кнопка хуже подписи.
    ///
    /// Значки — голые глифы, без своей подложки: капсулу рисует система, и
    /// ▶ в круге, ромб и пузырь внутри неё читались тяжёлыми чёрными кляксами
    /// разной формы («иконки красиво нужно», владелец, 12.10). И те же, что
    /// на телефоне: ▶ / ■ — «Начать поездку» и «Стоп», динамик — звук. Один
    /// глиф на одно действие на обоих экранах. «Отметить» в баре нет — она
    /// одна, кнопкой карты (`reportMapButton`).
    func barButton(symbol: String, title: String,
                           handler: @escaping (CPBarButton) -> Void) -> CPBarButton {
        if let image = buttonImage(symbol) {
            return CPBarButton(image: image, handler: handler)
        }
        return CPBarButton(title: title, handler: handler)
    }

    func barButton(_ kind: CarPlaySearchEntry.Bar, sound: CarPlaySoundChoice) -> CPBarButton {
        switch kind {
        case .trip(let active): tripButton(active: active)
        case .sound: soundButton(sound)
        case .destinations: destinationsButton()
        case .panDone: panDoneButton
        case .cancelPreview: cancelPreviewButton
        }
    }

    func tripButton(active: Bool) -> CPBarButton {
        barButton(symbol: active ? "stop.fill" : "play.fill",
                  title: active ? String(localized: "Завершить")
                                : String(localized: "Поездка")) { [weak self] _ in
            guard let self else { return }
            let location = env.location
            // Без разрешения startTrip выходит первой строкой и молча ничего
            // не делает: заголовок кнопки остаётся «Поездка», водитель жмёт
            // ещё раз и решает, что приложение сломано. Говорим вслух.
            guard location.isAuthorized else { return self.showNoPermissionAlert() }
            // Второе нажатие сразу после переключения — это «нажалось ли?», а
            // не решение. Журнал 12.10 (carplay12): старт и через 0,6–0,9 с
            // конец «0 м, не сохранена», дважды подряд, — водитель не видел
            // ответа на первое нажатие и жал ещё раз, а стоя второе нажатие
            // завершает без вопроса. Кнопка «не работала».
            // Ответ — баннером о том, что уже сделано (CarPlayTripToggle).
            if case .repeated(let message) = CarPlayTripToggle.decide(lastToggle: lastTripToggle, now: Date(),
                                                                     tripActive: location.isTripActive,
                                                                     routeCleared: lastStopClearedRoute) {
                let since = lastTripToggle.map { Date().timeIntervalSince($0) } ?? 0
                Log.carplay.notice("поездка: повторное нажатие через \(since, format: .fixed(precision: 1), privacy: .public) с — не переключаю, отвечаю баннером")
                showToast(message, speakIfHidden: true)
                return
            }
            lastTripToggle = Date()
            lastStopClearedRoute = false
            guard location.isTripActive else {
                location.startTrip()
                // Ответ на нажатие — словами: смена значка в баре доходит до
                // машины не сразу, и одной её мало.
                if location.isTripActive {
                    showToast(String(localized: "Поездка началась — слежу за камерами"), speakIfHidden: true)
                }
                return
            }
            // На ходу — подтверждение: «Завершить» соседствует со звуком, и
            // промах слепого тапа молча снял бы маршрут или выключил бы
            // оповещения о камерах. На стоянке тап осознанный — сразу.
            if location.speedKmh >= AppConfig.carPlayEndTripConfirmKmh {
                confirmEndTrip()
            } else {
                stop()
            }
        }
    }

    /// ■: с маршрутом — снять маршрут, поездка идёт; без — завершить поездку
    /// (CarPlayTripToggle.stop). Решается в момент действия: за время вопроса
    /// маршрут мог кончиться сам.
    func stop(toast: Bool = true) {
        switch CarPlayTripToggle.stop(routeActive: env.route.isActive) {
        case .endRoute:
            lastStopClearedRoute = true
            env.route.clear()
            Log.carplay.notice("стоп из машины: снят маршрут, поездка идёт")
            if toast {
                showToast(CarPlayInfo.routeClearedText(tripActive: env.location.isTripActive), speakIfHidden: true)
            }
        case .endTrip:
            endTripAndRoute(toast: toast)
        }
    }

    /// Конец поездки из машины. Ручной стоп снимает и маршрут, если тот ещё
    /// есть (NavigationFlow): до 12.10 машина вела по нему под тостом «Поездка
    /// завершена». `toast` — ответ словами на слепой тап; после окна
    /// «Завершить?» ответ уже дан, а второй модальный шаблон вслед
    /// закрывающемуся CarPlay отклоняет.
    func endTripAndRoute(toast: Bool = true) {
        let hadRoute = env.route.isActive
        let endedAt = Date()
        env.location.endTrip()   // ручной стоп снимает и маршрут (NavigationFlow)
        Log.carplay.notice("стоп из машины: маршрут \(hadRoute ? "снят" : "не был", privacy: .public)")
        guard toast else { return }
        // Поездка сохраняется сразу, и итог встаёт тем же видом баннера: без
        // этой проверки «Поездка завершена» мелькала и сменялась итогом.
        if showTripSummaryIfFresh(savedSince: endedAt) { return }
        showToast(hadRoute ? String(localized: "Маршрут завершён")
                           : String(localized: "Поездка завершена"), speakIfHidden: true)
    }

    /// «Завершить поездку?» на ходу. Тот же паттерн, что у Apple Maps: конец
    /// маршрута не висит одним тапом на баре.
    ///
    /// С 19.10 — баннер навигатора, а не окно на весь экран: карта и манёвр
    /// под ним остаются (аудит CarPlay 18.10, P0-3; модальное окно на ходу
    /// Руководство оставляет только ошибкам). Окно — запасной путь, если
    /// баннер сейчас не встанет: на экране баннер камеры, он важнее.
    func confirmEndTrip() {
        endConfirmAskedAt = nil
        guidance.endPending = false
        let title = CarPlayTripToggle.endTitle(routeActive: env.route.isActive)
        if let banners {
            let banner = CPNavigationAlert(
                titleVariants: [title],
                subtitleVariants: [],
                image: nil,
                // Словарь баннеров (каркас C14): вопрос — глагол и «Не сейчас»,
                // без красного — конец поездки не разрушение.
                primaryAction: CPAlertAction(title: String(localized: "Завершить"),
                                             style: .default) { [weak self] _ in
                    // Баннер уходит сам — ответ встаёт следующим баннером.
                    self?.stop()
                },
                secondaryAction: CPAlertAction(title: String(localized: "Не сейчас"),
                                               style: .cancel) { _ in },
                duration: AppConfig.carPlayEndConfirmSeconds)
            if banners.show(banner, kind: .request) { return }
            // Камера на экране: вопрос — после неё (bannersFreed), не окном поверх.
            if banners.showingKind == .camera {
                // Голосом не отвечаем: фраза встала бы в общую очередь перед
                // следующей фразой о камере (ревью 08.12) — камера важнее.
                Log.carplay.notice("стоп на ходу: вопрос отложен до конца камеры")
                endConfirmAskedAt = Date()
                guidance.endPending = true
                return
            }
        }
        let alert = CPAlertTemplate(
            titleVariants: [title],
            actions: [
                CPAlertAction(title: String(localized: "Завершить"),
                              style: .default) { [weak self] _ in
                    self?.dismissTopTemplate()
                    self?.stop(toast: false)
                },
                CPAlertAction(title: String(localized: "Не сейчас"),
                              style: .cancel) { [weak self] _ in
                    self?.dismissTopTemplate()
                },
            ])
        interfaceController?.presentTemplate(alert, animated: true) { _, error in
            if let error {
                Log.carplay.error("presentTemplate(завершение): \(error.localizedDescription, privacy: .public)")
            }
        }
    }

    /// Закрыть верхний модальный шаблон, не глотая ошибку.
    func dismissTopTemplate(then: (@MainActor () -> Void)? = nil) {
        interfaceController?.dismissTemplate(animated: true) { _, error in
            if let error {
                Log.carplay.error("dismissTemplate: \(error.localizedDescription, privacy: .public)")
            }
            guard let then else { return }
            Task { @MainActor in then() }
        }
    }

    /// Единственная причина, по которой экран машины может быть мёртв целиком.
    /// Настройки iOS с CarPlay не открыть, поэтому честно объясняем, что
    /// сделать на телефоне.
    func showNoPermissionAlert() {
        showAlert(title: String(localized: "Нет доступа к геопозиции"),
                  message: String(localized: "Откройте RadarMap на телефоне и разрешите доступ «Всегда» — без него я не вижу дорогу и молчу о камерах."))
    }

    /// «Куда» — сетка направлений (с маршрутом — и заезд, и «Завершить
    /// маршрут»). Лупа в обоих состояниях: кнопка на том же месте с тем же
    /// значком находится вслепую; ромб «маршрут» прежде менял её облик
    /// посреди поездки.
    func destinationsButton() -> CPBarButton {
        barButton(symbol: "magnifyingglass",
                  title: CarPlaySearchEntry.destinationsTitle(routeActive: false, routeMenuInPanel: false)) { [weak self] _ in
            self?.openDestinations()
        }
    }

    /// Лупа: из осмотра — через его закрытие.
    func openDestinations() {
        switch CarPlaySearchEntry.open(panning: isPanning) {
        case .now:
            presentDestinations()
        case .afterClosingPanning:
            guard afterPanning == nil else { return }
            afterPanning = { [weak self] in self?.presentDestinations() }
            leavePanning(reason: "Куда")
        }
    }

    // MARK: - Кнопки карты

    func mapButton(_ kind: CarPlayMapButtons.Kind) -> CPMapButton {
        switch kind {
        case .report: reportMapButton
        case .zoomIn: zoomInButton
        case .zoomOut: zoomOutButton
        case .pan: panButton
        case .recenter(let following): recenterButton(following: following)
        }
    }

    /// «Радар!» (вариант B, 02.11; имя — решение владельца 08.12) — единственная на экране машины: крупная
    /// круглая цель у края, куда рука идёт вслепую (25.H3). Касание запоминает
    /// точку и ставит баннер выбора — тренога сама через 3 с, пост и ДТП
    /// кнопкой, крестик — ничего (`beginReport`). Картинка — жёлтый диск
    /// (`CarPlayReportImage`): со словом, если оно читается (≥ 9 pt), иначе
    /// значком треноги; значок волн без подписи читался как AirPlay
    /// (владелец 21.10).
    var reportMapButton: CPMapButton {
        let button = CPMapButton { [weak self] _ in self?.beginReport(source: .carMap) }
        let title = String(localized: "Радар!")
        let scale = interfaceController?.carTraitCollection.displayScale ?? 2
        button.image = CarPlayReportImage.render(title: title, symbol: Icon.reportRadar, scale: scale)
        button.focusedImage = CarPlayReportImage.render(title: title, symbol: Icon.reportRadar, scale: scale,
                                                        focused: true)
        return button
    }

    /// «К себе». Значок показывает СОСТОЯНИЕ, а не только действие: залитый —
    /// карта едет за машиной, контурный — водитель отпанорамировал в сторону и
    /// карта стоит. Раньше значок был один на оба случая, и единственный способ
    /// понять, следит ли карта, был подождать и посмотреть, уехала ли метка.
    func recenterButton(following: Bool) -> CPMapButton {
        let button = CPMapButton { [model] _ in model.recenter() }
        button.image = buttonImage(following ? "location.fill" : "location")
        return button
    }

    /// Вход в осмотр карты. Обязателен: на машинах без сенсора крутилкой
    /// панорамируют только из осмотра. Выход — «Готово» в баре (так требует
    /// CarPlay: своей кнопки выхода система не рисует). Значок — стрелки в
    /// четыре стороны, как у Apple Maps в машине: «рука» читалась как
    /// «рисовать».
    var panButton: CPMapButton {
        let button = CPMapButton { [weak self] _ in
            guard let self, let mapTemplate else { return }
            // Бар «Готово» — ДО входа: если отправка после DidShow потеряется,
            // из осмотра будет не выйти.
            if !isPanning {
                isPanning = true
                syncTemplate()
            }
            mapTemplate.showPanningInterface(animated: true)
            // Таймер бездействия — с открытия: осмотр, в котором ничего не
            // тронули, тоже закроется сам.
            model.panningShown()
        }
        button.image = buttonImage("arrow.up.and.down.and.arrow.left.and.right")
        return button
    }

    /// «Готово» — выход из осмотра, единственная кнопка бара на это время.
    var panDoneButton: CPBarButton {
        CPBarButton(title: String(localized: "Готово")) { [weak self] _ in
            self?.leavePanning(reason: "Готово")
        }
    }

    var zoomInButton: CPMapButton {
        let button = CPMapButton { [model] _ in
            model.zoom(in: true)
        }
        button.image = buttonImage("plus")
        return button
    }

    var zoomOutButton: CPMapButton {
        let button = CPMapButton { [model] _ in
            model.zoom(in: false)
        }
        button.image = buttonImage("minus")
        return button
    }

    /// Звук в машине (10.1): значок — нынешний выбор, нажатие — короткий
    /// список. Раньше кнопка только глушила всё разом; водителю с пассажиром
    /// нужна середина — «при превышении» или «без голоса».
    /// Тишина видна по перечёркнутому динамику на самой кнопке; плашки на карте нет
    /// (правило Apple: в окне карты нет похожего на кнопку).
    func soundButton(_ sound: CarPlaySoundChoice) -> CPBarButton {
        barButton(symbol: sound.symbol, title: sound.shortTitle) { [weak self] _ in
            self?.presentSoundSheet()
        }
    }

    /// Список выбора: три строки, кроме нынешней (она — в заголовке), и
    /// «Отмена». Лист действий — разрешённый навигатору шаблон.
    func presentSoundSheet() {
        let current = CarPlaySoundChoice.current(soundEnabled: env.settings.soundEnabled,
                                                 voiceMode: env.settings.voiceMode)
        var actions = CarPlaySoundChoice.allCases.filter { $0 != current }.map { choice in
            // Без красного: тишина — не разрушение (каркас C10).
            CPAlertAction(title: choice.title, style: .default) { [weak self] _ in
                // Применить, когда лист закрылся: смена настроек пересобирает
                // бар, а кнопки, отправленные под уходящим модальным
                // шаблоном, головное устройство теряет (2.2.1/2.2.3).
                self?.dismissTopTemplate { [weak self] in self?.applySound(choice) }
            }
        }
        // Лист действий в машине кнопку стиля `.cancel` не рисует (CarPlay
        // Simulator, 12.12): без неё лист закрывался только сменой звука.
        actions.append(CPAlertAction(title: String(localized: "Отмена"), style: .default) { [weak self] _ in
            self?.dismissTopTemplate()
        })
        let sheet = CPActionSheetTemplate(
            title: String(localized: "Звук в машине"),
            message: CarPlaySoundChoice.sheetMessage(current: current),
            actions: actions)
        interfaceController?.presentTemplate(sheet, animated: true) { _, error in
            if let error {
                Log.carplay.error("presentTemplate(звук): \(error.localizedDescription, privacy: .public)")
            }
        }
    }

    /// Применить выбор (10.1). Первый за поездку в машине запоминает «до
    /// машины»; каждый — что поставила машина: при выходе вернём только то,
    /// что с тех пор никто не трогал (`restoreCarSound`).
    func applySound(_ choice: CarPlaySoundChoice) {
        let current = CarPlaySoundChoice.Sound(enabled: env.settings.soundEnabled,
                                               voice: env.settings.voiceMode)
        if !Storage.bool(.carPlayMuted) {
            Storage.set(current.enabled, for: .carPlaySoundBeforeMute)
            Storage.set(current.voice.rawValue, for: .carPlayVoiceBeforeMute)
            Storage.set(true, for: .carPlayMuted)
        }
        let next = CarPlaySoundChoice.applying(choice, to: current)
        Storage.set(next.enabled, for: .carPlaySoundSet)
        Storage.set(next.voice.rawValue, for: .carPlayVoiceSet)
        Log.carplay.info("звук в машине: \(String(describing: choice), privacy: .public)")
        env.settings.soundEnabled = next.enabled
        env.settings.voiceMode = next.voice
    }

    /// Вышли из машины: звук — атрибут поездки, а не настройка. Без отката
    /// телефон навсегда оставался бы в «Молча», и человек не связал бы это с
    /// кнопкой в машине. Откатываем только поля, которые и сейчас такие,
    /// какими их поставила машина: выбранное с тех пор руками не трогаем.
    func restoreCarSound() {
        CarPlaySoundChoice.restoreAfterCar(settings: env.settings)
    }

    /// Значок кнопки машины. 24 пункта, а не 20: систему кнопок рисует
    /// CarPlay, и круг под значком крупный — двадцатка сидела в нём мелкой
    /// точкой. Плитки сетки рядом идут на 36, так что 24 — это середина шкалы,
    /// а не выдуманное число.
    func buttonImage(_ symbol: String) -> UIImage? {
        UIImage(systemName: symbol,
                withConfiguration: carConfiguration(pointSize: 24, weight: .semibold))
    }

    /// Иконка плитки сетки: шаблонное изображение — CarPlay сам красит его под
    /// тему машины (днём тёмным по светлому, ночью наоборот).
    /// Значок плитки сетки — не больше `CPGridTemplate.maximumGridButtonImageSize`
    /// (40×40). Символ в 36 pt выходил 52×44 (проверено пробой, 12.10), и
    /// машина ужимала или обрезала его сама. Кегль подбирается по
    /// фактическому размеру: у разных символов разные пропорции.
    func gridImage(_ symbol: String) -> UIImage {
        let limit: CGSize
        if #available(iOS 26.0, *) {
            limit = CPGridTemplate.maximumGridButtonImageSize
        } else {
            limit = CGSize(width: AppConfig.carPlayGridImageMaxPoints, height: AppConfig.carPlayGridImageMaxPoints)
        }
        // Тип камеры — глифом камеры (29.C), шаблоном: цвет даёт система.
        if let camera = CameraGlyph(symbol: symbol) {
            let side = min(limit.width, limit.height, 36).rounded(.down)
            return CameraIconArt.glyph(camera, side: side, ink: .black, scale: AppConfig.carPlaySymbolScale)
                .withRenderingMode(.alwaysTemplate)
        }
        var pointSize: CGFloat = 36
        var image = UIImage(systemName: symbol,
                            withConfiguration: carConfiguration(pointSize: pointSize, weight: .semibold))
        if let size = image?.size, size.width > limit.width || size.height > limit.height,
           size.width > 0, size.height > 0 {
            pointSize *= min(limit.width / size.width, limit.height / size.height) * 0.98
            image = UIImage(systemName: symbol,
                            withConfiguration: carConfiguration(pointSize: pointSize, weight: .semibold))
        }
        return (image ?? UIImage()).withRenderingMode(.alwaysTemplate)
    }

    /// «Отмена» в баре на время выбора — единственная кнопка: выбор закрыт, карта
    /// снова за машиной. Снимает ли она маршрут — CarPlayTripPreview.cancelKeepsRoute.
    var cancelPreviewButton: CPBarButton {
        CPBarButton(title: String(localized: "Отмена")) { [weak self] _ in
            guard let self else { return }
            self.env.route.cancelBuild()
            if self.previewOffer != nil {
                self.closeOfferedPreview()
            } else {
                let keeps = CarPlayTripPreview.cancelKeepsRoute(offered: false,
                                                                tripActive: self.env.location.isTripActive,
                                                                askedInCar: self.previewAskedInCar)
                self.endPreview(start: false, keepRoute: keeps, reason: "Отмена")
            }
        }
    }
}
