//
//  MapStatusBanner.swift
//  RadarMap
//
//  Одна плашка сверху на все случаи, когда приложение работает не в полную
//  силу или ему есть что сказать (очередь MapTopQueue, каркас 26а).
//
//  Правило здесь одно: молчаливая деградация читается как поломка. Серая карта
//  без объяснения — «приложение сломалось». Урезанные маркеры в жару —
//  «тормозит». Пустые Итоги без лимитов — «ничего не считает». Человек,
//  который понимает причину, открывает окно или ждёт; человек, который не
//  понимает, удаляет приложение и пишет отзыв.
//
//  Показывается ВСЕГДА одна, самая важная: до 08.12 баннер состояния, баннер
//  доступа, гололёд и подсказки стояли стопкой и закрывали карту, ради
//  которой приложение и открыли. С 10.12 в той же очереди — объявления
//  поездки: пассажир, семья, пробка впереди и «Куда едем?» (дубль 18).
//

import SwiftUI

/// Плашка, у которой причину знает экран (доступ, уведомления): текст и одна кнопка.
struct MapNotice {
    let title: String
    let button: String
    let action: () -> Void
}

struct MapStatusBanner: View {
    @Environment(AppEnvironment.self) private var env
    /// Закрытые крестиком и «что выбрала очередь» — в экранной модели: их
    /// видят обе роли плашки.
    let map: MapState
    /// Справка в покое уступает место (MapCardQueue): выбранная плашка ждёт.
    var yields = false
    /// Сторож очереди: ничего не рисует, только пишет в `map.topCardWanted`,
    /// что выбрала бы очередь, — и пока видимая плашка ждёт. Живёт фоном
    /// верхней стопки: пустая плашка в стопке не оставила бы рамки, к которой
    /// можно привязать отслеживание.
    var reportsOnly = false
    /// На экране новая карта (движок со стилем OpenMapTiles): только она
    /// умеет рисоваться из скачанной области, и только ей есть что предложить.
    var modernMap: Bool = false
    /// Доступ к геопозиции (MapScreen.accessNotice); nil — всё в порядке.
    var access: MapNotice?
    /// Мягкая просьба «Всегда» (MapScreen.accessAlwaysNotice); nil — не нужна.
    var accessAlways: MapNotice?
    /// Уведомления выключены; nil — включены.
    var notifications: MapNotice?
    /// Встроенная база камер не прочиталась (текст ошибки); nil — прочиталась
    /// или плашку скрыли.
    var camerasError: String?
    var onHideCamerasError: () -> Void = {}
    /// Карточке «Сегодня гололёд» есть место (верх без манёвра и прибора внизу).
    var weatherAllowed = false
    /// «Куда едем?» — поездка без маршрута, стоим (WhereToLine); nil — не место.
    var whereTo: WhereToLine.Actions?
    /// Разовая подсказка или «Батарея садится»; nil — нет.
    var hint: String?
    /// Подсказка действительно встала на экран (а не ждёт старших): только
    /// тогда её можно считать показанной и заводить ей срок.
    var onHintShown: () -> Void = {}
    /// Сколько строка «Пробка впереди» уже простояла на экране (JamLineClock).
    @State private var jamClock: JamLineClock?
    @State private var isRetrying = false

    private var inTrip: Bool { env.location.isTripActive }
    /// В поездке — одна строка: пояснение и кнопки ждут остановки.
    private var compact: Bool { MapTopQueue.isCompact(inTrip: inTrip) }

    /// Какую плашку «нет связи» показать. Координата читается только без
    /// связи и грубая (шаг 50 м): на трассе без сети плашка не должна
    /// перерисовываться и искать область на каждом GPS-тике.
    private func offlineNotice(online: Bool) -> OfflineNotice? {
        let serverDown = env.network.isTileServerDown
        guard !online || serverDown else { return nil }
        let here = modernMap ? env.location.coarseCoordinate : nil
        let files = here.flatMap { env.offlineMaps.offlineFiles(at: $0) }
        return OfflineNotice.resolve(online: online, modernMap: modernMap,
                                     hasRegionFiles: files != nil, serverDown: serverDown)
    }

    /// Ключ «закрыто» — причина, а не вид: у объявления свой текст.
    private func key(_ item: MapTopQueue.Item, offline: OfflineNotice?) -> String {
        switch item {
        case .announcement:  return "server:\(env.config.announcement?.title ?? "")"
        case .offline, .serverDown:
            switch offline {
            case .general?:          return "offline"
            case .downloadedRegion?: return "offline:region"
            case .noMap?:            return "offline:none"
            case .serverDown?:       return "offline:server"
            case .serverDownRegion?: return "offline:server-region"
            case nil:                return "offline"
            }
        case .hint:          return "hint:\(hint ?? "")"
        default:             return "\(item)"
        }
    }

    var body: some View {
        #if DEBUG
        // Перегрев и обрыв связи на симуляторе не воспроизвести, а посмотреть
        // на плашку глазами надо — как и на скриншоты CarPlay (-hideCameraAlert).
        let arguments = ProcessInfo.processInfo.arguments
        let forcedOffline = arguments.contains("-forceOffline")
        #else
        let forcedOffline = false
        #endif
        let offline = forcedOffline ? (offlineNotice(online: false) ?? .general)
                                    : offlineNotice(online: env.network.isOnline)
        let wanted = wantedItems(offline: offline)
            .filter { !map.dismissedNotices.contains(key($0, offline: offline)) }
        let picked = MapTopQueue.pick(wanted, inTrip: inTrip)
        if reportsOnly {
            Color.clear
                .allowsHitTesting(false)
                .accessibilityHidden(true)
                .onChange(of: picked, initial: true) { _, item in
                    if map.topCardWanted != item { map.topCardWanted = item }
                }
        } else {
            let _ = Perf.event(Perf.Name.statusBanner)
            let shown = yields ? nil : picked
            Group {
                if let item = shown {
                    banner(item, offline: offline)
                        .id(key(item, offline: offline))
                        .transition(.move(edge: .top).combined(with: .opacity))
                }
            }
            .motionAnimation(Motion.standard, value: shown)
        }
    }

    private func wantedItems(offline: OfflineNotice?) -> Set<MapTopQueue.Item> {
        var wanted: Set<MapTopQueue.Item> = []
        if env.config.updateBanner != nil { wanted.insert(.update) }
        if access != nil { wanted.insert(.access) }
        if accessAlways != nil { wanted.insert(.accessAlways) }
        switch offline {
        case .serverDown?, .serverDownRegion?: wanted.insert(.serverDown)
        case .some:                            wanted.insert(.offline)
        case nil:                              break
        }
        if camerasError != nil { wanted.insert(.camerasFailed) }
        if env.config.announcement != nil { wanted.insert(.announcement) }
        if notifications != nil { wanted.insert(.notifications) }
        if weatherAllowed, env.weatherToday.isEnabled, env.weatherToday.card != nil { wanted.insert(.iceToday) }
        if env.thermal.reason == .heat { wanted.insert(.overheated) }
        if env.thermal.reason == .battery { wanted.insert(.savingBattery) }
        if SpeedLimitService.showsMissing(ready: env.speedLimits.isReady, diskChecked: env.speedLimits.diskChecked,
                                          downloading: env.speedLimits.isDownloading) { wanted.insert(.noLimits) }
        if hint != nil { wanted.insert(.hint) }
        if env.location.isPassengerSession { wanted.insert(.passenger) }
        if familyNotice != nil { wanted.insert(.family) }
        if jamNotice != nil { wanted.insert(.jamAhead) }
        if whereTo != nil { wanted.insert(.whereTo) }
        #if DEBUG
        let arguments = ProcessInfo.processInfo.arguments
        if arguments.contains("-forceOverheated") { wanted.insert(.overheated) }
        if arguments.contains("-forceLowBattery") { wanted.insert(.savingBattery) }
        if arguments.contains("-forceNoLimits") { wanted.insert(.noLimits) }
        #endif
        return wanted
    }

    /// Вторая строка офлайн-плашки: что без связи не работает. Граф трасс —
    /// файл на диске, поэтому спрашиваем только на стоянке (в поездке строки нет).
    private var offlineLimits: String? {
        guard !compact else { return nil }
        return env.offlineRoutes.hasGraph
            ? String(localized: "Маршрут — только приблизительный, по трассам. Пробок нет")
            : String(localized: "Маршруты и пробки недоступны без связи")
    }

    @ViewBuilder
    private func banner(_ item: MapTopQueue.Item, offline: OfflineNotice?) -> some View {
        let id = key(item, offline: offline)
        switch item {
        case .update:
            if let message = env.config.updateBanner {
                // Без крестика: сборка не работает, откладывать нечего.
                StatusBanner(symbol: "arrow.down.app.fill", tint: Theme.warning,
                             title: message.title, detail: message.body)
            }
        case .access:
            if let access {
                // Без крестика — без доступа приложение не делает главного.
                // В поездке одной строкой: кнопка ждёт остановки.
                StatusBanner(symbol: Icon.noLocationAccess, tint: Theme.warning, title: access.title,
                             action: compact ? nil
                                 : StatusBanner.Action(title: access.button, perform: access.action))
            }
        case .accessAlways:
            if let accessAlways {
                // Мягкая просьба: приложение работает — можно отложить крестиком.
                StatusBanner(symbol: Icon.noLocationAccess, tint: Theme.warning, title: accessAlways.title,
                             action: StatusBanner.Action(title: accessAlways.button, perform: accessAlways.action),
                             onDismiss: { dismiss(id) })
            }
        case .offline, .serverDown:
            offlineBanner(offline ?? .general, id: id)
        case .camerasFailed:
            if let camerasError {
                StatusBanner(symbol: Icon.hazard, tint: Theme.warning,
                             title: String(localized: "Камеры не загрузились"),
                             detail: compact ? nil
                                 : camerasError + " " + String(localized: "Карта, маршруты и отметки водителей работают."),
                             action: compact ? nil
                                 : StatusBanner.Action(title: String(localized: "Скрыть"),
                                                       perform: onHideCamerasError))
            }
        case .announcement:
            if let message = env.config.announcement {
                shell(symbol: "megaphone.fill", tint: Theme.warning,
                      title: message.title, body: message.body, id: id)
            }
        case .notifications:
            if let notifications {
                StatusBanner(symbol: "bell.slash.fill", tint: Theme.warning, title: notifications.title,
                             action: StatusBanner.Action(title: notifications.button, perform: notifications.action),
                             onDismiss: { dismiss(id) })
            }
        case .iceToday:
            WeatherTodayCard()
        case .overheated:
            shell(symbol: "thermometer.high", tint: Theme.warning,
                  title: String(localized: "Телефон перегрелся"),
                  body: String(localized: "Упростили карту, чтобы не тормозило. Оповещения работают полностью"),
                  id: id)
        case .savingBattery:
            // Одна строка и за рулём: заголовок сам говорит главное.
            shell(symbol: "battery.25percent", tint: Theme.warning,
                  title: String(localized: "Экономим батарею"),
                  body: String(localized: "Мало заряда: карта плоская и проще. Оповещения о камерах работают полностью"),
                  id: id)
        case .noLimits:
            shell(symbol: "speedometer", tint: Theme.textSecondary,
                  title: String(localized: "Ограничения скорости не загрузились"),
                  body: String(localized: "Без них не считаются превышения, рейтинг и штрафы"),
                  id: id,
                  action: (String(localized: "Повторить"), retryLimits))
        case .hint:
            if let hint { HintChip(text: hint).onAppear(perform: onHintShown) }
        case .passenger:
            // «Я в такси»: приложение молчит осознанно — человек должен видеть
            // почему и уметь передумать одним касанием. Тот же путь, что «Я за
            // рулём» из уведомления: сброс флага, запоминание магнитолы, старт.
            NoticeLine(symbol: "figure.seated.seatbelt",
                       title: String(localized: "Вы пассажир — оповещения выключены"),
                       action: .init(title: String(localized: "Я за рулём"),
                                     perform: { env.location.confirmDriver() }))
        case .family:
            if let text = familyNotice {
                // «Мама увидит, что вы едете домой» — раз в день. VoiceOver
                // проговаривает: незрячий водитель тоже должен знать, кому видно.
                NoticeLine(symbol: "person.2.fill", title: text)
                    .onAppear { AccessibilityNotification.Announcement(text).post() }
            }
        case .jamAhead:
            if let jam = jamNotice {
                NoticeLine(symbol: "car.2.fill", tint: Theme.warning, title: jam.jam.bannerTitle)
                    // Срок идёт, только пока строка на экране: вытеснили —
                    // задача отменится, отсчёт встанет до возвращения.
                    .task(id: jam.id) { await showJam(jam.id) }
                    .onDisappear { jamClock?.stop(now: Date()) }
            }
        case .whereTo:
            if let whereTo { WhereToLine(actions: whereTo) }
        }
    }

    /// «Мама увидит…» — только в поездке (FamilyShareService ставит её на
    /// старте поездки домой).
    private var familyNotice: String? {
        guard inTrip else { return nil }
        if let notice = env.family.notice { return notice }
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-demoFamilyNotice") {
            return FamilyShare.noticeText(names: ["Мама"])
        }
        #endif
        return nil
    }

    /// Пробка впереди — поездка без маршрута (с маршрутом её несёт объезд),
    /// пока её строка не простояла на экране свой срок.
    private var jamNotice: JamAhead.Notice? {
        guard inTrip, !env.route.isActive, let notice = env.jamNotice else { return nil }
        if let clock = jamClock, clock.id == notice.id,
           clock.isExpired(total: AppConfig.carPlayJamBannerSeconds, now: Date()) { return nil }
        return notice
    }

    /// Строка пробки на экране: отсчёт идёт, по сроку — уходит.
    private func showJam(_ id: Int) async {
        if jamClock?.id != id { jamClock = JamLineClock(id: id) }
        jamClock?.start(now: Date())
        let left = jamClock?.remaining(total: AppConfig.carPlayJamBannerSeconds, now: Date()) ?? 0
        await Task.pause(seconds: max(0, left))
        guard !Task.isCancelled else { return }
        withMotion(Motion.standard) { jamClock?.stop(now: Date()) }
    }

    @ViewBuilder
    private func offlineBanner(_ notice: OfflineNotice, id: String) -> some View {
        switch notice {
        case .general:
            // Кнопки здесь нет: экрана, который честно заменил бы серую карту,
            // у этой подложки нет. Главное плашка и так говорит: камеры
            // предупреждают. В поездке — одна строка (ревью 19.10).
            shell(symbol: "wifi.slash", tint: Theme.textSecondary,
                  title: compact ? String(localized: "Нет сети — камеры предупреждают")
                                 : String(localized: "Карта не загружается — нет сети"),
                  body: String(localized: "Камеры предупреждают как обычно: база хранится на телефоне"),
                  id: id)
        case .downloadedRegion:
            shell(symbol: "wifi.slash", tint: Theme.textSecondary,
                  title: String(localized: "Офлайн-режим: карта и камеры работают"),
                  body: offlineLimits, id: id)
        case .noMap:
            shell(symbol: "wifi.slash", tint: Theme.textSecondary,
                  title: String(localized: "Офлайн-режим: камеры работают, карты здесь нет"),
                  body: offlineLimits, id: id)
        case .serverDown:
            shell(symbol: "server.rack", tint: Theme.textSecondary,
                  title: String(localized: "Сервер карты не отвечает — камеры предупреждают"),
                  body: nil, id: id)
        case .serverDownRegion:
            shell(symbol: "server.rack", tint: Theme.textSecondary,
                  title: String(localized: "Сервер карты не отвечает — карта из скачанной области"),
                  body: nil, id: id)
        }
    }

    private func dismiss(_ id: String) {
        withMotion(Motion.quick) { _ = map.dismissedNotices.insert(id) }
    }

    private func retryLimits() {
        guard !isRetrying else { return }
        isRetrying = true
        Task {
            await env.speedLimits.retryDownload()
            isRetrying = false
        }
    }

    private func shell(symbol: String, tint: Color, title: String, body rawBody: String?,
                       id: String, action rawAction: (String, () -> Void)? = nil) -> some View {
        let body = compact ? nil : rawBody
        let action = compact ? nil : rawAction
        return StatusBanner(symbol: symbol, tint: tint, title: title, detail: body,
                            action: action.map { StatusBanner.Action(title: $0.0, isBusy: isRetrying,
                                                                     perform: $0.1) },
                            onDismiss: { dismiss(id) })
    }
}
