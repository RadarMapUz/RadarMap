//
//  CarPlaySceneDelegate+Report.swift
//  RadarMap
//
//  «Радар!» в машине — вариант B (02.11; спецификация CarPlay, часть A;
//  каркас C12a/b 08.12: баннер говорит видом — «Тренога · через 3 с»).
//
//  Касание кнопки бара или карты запоминает точку (ReportFlow — тот же
//  черновик, что у телефона) и ставит над картой баннер «Что отметить?»:
//  iOS 27 — три типа кнопками и крестик, до iOS 27 — «Пост ·
//  ДТП…» (сетка) и «Отмена». Три секунды молчания — тренога; тот же баннер
//  становится «Тренога отмечена · Отменить» на 8 с. Пока выбор не сделан и
//  отсчёт не вышел, на сервер не уходит ничего.
//
//  Баннер — вид черновика, а не его владелец: машина наблюдает
//  `env.reports.draft` и рисует то, что там; отсчёт, отправку и голос ведёт
//  ReportFlow. Поэтому камера, вытеснившая баннер, отсчёт не останавливает
//  (тренога уйдёт и прозвучит), а касание на телефоне видно и в машине.
//
//  Камера всегда сверху (CarPlayBanners): выбор — `.request`, ниже камеры.
//  Камера уже на экране в момент касания — с 10.12 выбор встаёт поверх неё
//  (`.requestOverCamera`), как вне оповещения: мгновенная тренога у камеры
//  читалась «подтверждаю камеру». Баннер камеры вернётся после выбора и окна
//  отмены, пока камера впереди.
//

import CarPlay
import os

extension CarPlaySceneDelegate {

    // MARK: - Касание

    /// Кнопка бара или карты. Двойное касание вслепую — тренога сразу (сам
    /// черновик); отказ (нет точки, дубль) — голосом ReportFlow и баннером
    /// итога (`observeReportTold`).
    func beginReport(source: ReportDraft.Source) {
        // Камера на экране — или её место занято прошлой отметкой поверх неё:
        // новая встаёт туда же, иначе обычный запрос ниже камеры не встал бы.
        let cameraOnScreen = banners?.showingKind == .camera || banners?.showingKind == .requestOverCamera
        // Второе касание при открытом выборе не меняет, где он стоит.
        if env.reports.draft.choosing == nil { reportOverCamera = cameraOnScreen }
        Task { @MainActor [weak self] in
            guard let self else { return }
            await env.reports.begin(from: source, overCamera: cameraOnScreen)
        }
    }

    // MARK: - Итог словами

    /// Итог отметки словами (ReportFlow.told) — тот же, что на телефоне:
    /// отказ, «уже отметили здесь», итог по сроку выбора. До 94 баннер
    /// ставился только по ответу на касание в машине, и тренога, ушедшая
    /// молчанием в «своя уже стоит», в машине не объяснялась ничем.
    func observeReportTold() {
        let session = session
        withObservationTracking {
            _ = env.reports.told?.serial
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                self.showReportTold()
                self.observeReportTold()
            }
        }
    }

    private func showReportTold() {
        guard let told = env.reports.told, told.serial != reportToldSerial else { return }
        reportToldSerial = told.serial
        showToast(told.notice.title)
    }

    // MARK: - Баннер — вид черновика

    func observeReportDraft() {
        let session = session
        withObservationTracking {
            _ = env.reports.draft
            _ = env.reports.notice
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, self.session == session else { return }
                self.syncReportBanner()
                self.observeReportDraft()
            }
        }
    }

    func syncReportBanner() {
        guard let banners else { return }
        let draft = env.reports.draft
        switch draft.phase {
        case .choosing(_, _, let silence):
            // Тот же выбор уже показан (или был и вытеснен) — второй раз не
            // ставим: отсчёт идёт и без баннера.
            guard reportShown?.serial != draft.serial, silence == .tripod else { return }
            presentChoice(serial: draft.serial, banners: banners)
        case .sending(_, let kind):
            // Отметка летит (на слабой связи — до 10 с): кнопки выбора больше
            // ничего не значат, и живыми их оставлять нельзя — «✕» или «Пост»
            // молча не сделали бы ничего, а ушла бы тренога (ревью 40b, Н3).
            guard let banner = reportBanner, banners.isShowing(banner) else { return }
            if #available(iOS 27.0, *) {
                banner.updateTitleVariants([ReportWords.sending(kind), String(localized: "Отправляю…")],
                                           subtitleVariants: [], avatarImage: banner.avatarImage, alert: nil,
                                           actions: [], duration: 0)
            } else {
                // Кнопки баннера до iOS 27 не переписать — снимаем; «отмечена»
                // встанет новым баннером, когда придёт ответ.
                banners.dismiss(banner)
                reportBanner = nil
            }
        case .sent(let sent):
            if reportGridOpen { closeReportGrid() }
            guard reportShown.map({ $0.serial != draft.serial || !$0.sent }) ?? true else { return }
            let remaining = sent.undoUntil.timeIntervalSinceNow
            if #available(iOS 27.0, *), let banner = reportBanner, banners.isShowing(banner) {
                // Тот же баннер переписывается, а не ставится новый: новый на
                // месте старого мигнул бы и прошёл бы очередь заново (A4).
                let seconds = CarPlayReportChoice.sentBannerSeconds(remaining: remaining,
                                                                    overCamera: reportOverCamera)
                banner.updateTitleVariants(sentTitles(sent.kind), subtitleVariants: sentSubtitles(sent),
                                           avatarImage: banner.avatarImage, alert: nil,
                                           actions: sentActions(), duration: max(1, seconds))
                reportShown = (draft.serial, true)
                return
            }
            if let banner = reportBanner { banners.dismiss(banner) }
            reportBanner = nil
            guard CarPlayReportChoice.showsUndoBanner(remaining: remaining) else { return }
            presentSent(sent, serial: draft.serial, remaining: remaining, banners: banners)
        case .idle:
            if reportGridOpen { closeReportGrid() }
            if let notice = env.reports.notice, reportNoticeSerial != notice.serial, !reportOverCamera {
                // «Не ушло» с причиной встаёт на место баннера отметки — заменой
                // в очереди, без отдельного снятия (два снятия подряд CarPlay
                // складывает так, что новый не встаёт). Поверх камеры — нет:
                // баннер отметки уходит, камера возвращается, причину сказал голос.
                reportNoticeSerial = notice.serial
                presentNotice(notice, banners: banners)
            } else if let banner = reportBanner {
                banners.dismiss(banner)
            }
            reportBanner = nil
            reportOverCamera = false
        }
    }

    private func presentNotice(_ notice: ReportFlow.Notice, banners: CarPlayBanners) {
        let alert = CPNavigationAlert(
            titleVariants: [notice.text],
            subtitleVariants: [String(localized: "Отметка не ушла")],
            image: nil,
            primaryAction: CPAlertAction(title: String(localized: "Скрыть"), style: .cancel) { _ in },
            secondaryAction: nil,
            duration: max(AppConfig.reportUndoBannerMinSeconds, notice.until.timeIntervalSinceNow))
        // Сообщение, а не запрос: камеру оно не сбивает.
        banners.show(alert, kind: .request)
    }

    /// Место выбора и «Отменить» в очереди баннеров.
    private var reportBannerKind: CarPlayBannerPolicy.Kind {
        reportOverCamera ? .requestOverCamera : .request
    }

    private func presentChoice(serial: Int, banners: CarPlayBanners) {
        // Видом и живым отсчётом (каркас C12a/b): «Тренога · через 3 с».
        let deadline = env.reports.draft.choosing?.deadline ?? Date().addingTimeInterval(AppConfig.reportChooseSeconds)
        let titles = CarPlayReportChoice.countdownTitles(kind: ReportDraft.defaultKind,
                                                         secondsLeft: deadline.timeIntervalSinceNow)
        var maximum: Int?
        if #available(iOS 27.0, *) { maximum = CPNavigationAlert.maximumActionsCount }
        let alert: CPNavigationAlert
        switch CarPlayReportChoice.layout(maximumActions: maximum) {
        case .inBanner(let kinds):
            guard #available(iOS 27.0, *) else { return }
            alert = CPNavigationAlert(
                titleVariants: titles,
                subtitleVariants: [],
                avatarImage: CarPlayBannerArt.avatar(CameraType.tripod,
                                                     size: CarPlayCameraBannerLook.fit(
                                                        AppConfig.carPlayBannerAvatarSize,
                                                        into: CPNavigationAlert.maximumAvatarImageSize)),
                alert: nil,
                actions: kinds.map { kind in
                    // «Выбрана» — цветом: тренога уйдёт сама. Цвет не прошёл
                    // контраст машины — система возьмёт свой, кнопка останется.
                    kind == ReportDraft.defaultKind
                        ? CPAlertAction(title: ReportWords.title(kind), color: Theme.carPlaySelectionUIColor) { [weak self] _ in
                            self?.env.reports.choose(kind)
                        }
                        : CPAlertAction(title: ReportWords.title(kind), style: .default) { [weak self] _ in
                            self?.env.reports.choose(kind)
                        }
                },
                // Срок ведём сами: системный минимум баннера — 5 с, отсчёт — 3.
                duration: 0)
            alert.showsCloseButton = true
        case .viaGrid:
            alert = CPNavigationAlert(
                titleVariants: titles,
                subtitleVariants: [],
                image: nil,
                primaryAction: CPAlertAction(title: String(localized: "Пост · ДТП…"), style: .default) { [weak self] _ in
                    self?.presentReportGrid()
                },
                secondaryAction: CPAlertAction(title: String(localized: "Отмена"), style: .cancel) { [weak self] _ in
                    self?.env.reports.cancelChoice()
                },
                duration: 0)
        }
        reportShown = (serial, false)
        guard banners.show(alert, kind: reportBannerKind) else {
            Log.carplay.notice("выбор отметки не показан: экран занят — отсчёт идёт")
            return
        }
        reportBanner = alert
        Log.carplay.notice("выбор отметки: баннер")
        runChoiceCountdown(alert, serial: serial)
    }

    /// Секунды в заголовке выбора — раз в секунду, пока выбор открыт и молчание
    /// ведёт к треноге. Текст баннера переписывается и до iOS 27 (кнопки — нет).
    /// Свой срок задача не хранит: выходит, как только баннер или выбор сменились.
    private func runChoiceCountdown(_ alert: CPNavigationAlert, serial: Int) {
        Task { @MainActor [weak self] in
            var shown = alert.titleVariants
            while true {
                await Task.pause(seconds: 0.25)
                guard let self, self.reportBanner === alert, self.env.reports.draft.serial == serial,
                      let choosing = self.env.reports.draft.choosing, choosing.silence == .tripod,
                      self.banners?.isShowing(alert) == true else { return }
                let titles = CarPlayReportChoice.countdownTitles(kind: ReportDraft.defaultKind,
                                                                 secondsLeft: choosing.deadline.timeIntervalSinceNow)
                guard titles != shown else { continue }
                alert.updateTitleVariants(titles, subtitleVariants: [])
                shown = titles
            }
        }
    }

    private func presentSent(_ sent: ReportDraft.Sent, serial: Int, remaining: TimeInterval,
                             banners: CarPlayBanners) {
        let actions = sentActions()
        let seconds = CarPlayReportChoice.sentBannerSeconds(remaining: remaining, overCamera: reportOverCamera)
        let alert: CPNavigationAlert
        if #available(iOS 27.0, *) {
            alert = CPNavigationAlert(titleVariants: sentTitles(sent.kind), subtitleVariants: sentSubtitles(sent),
                                      avatarImage: nil, alert: nil, actions: actions, duration: seconds)
        } else {
            alert = CPNavigationAlert(titleVariants: sentTitles(sent.kind), subtitleVariants: sentSubtitles(sent),
                                      image: nil, primaryAction: actions[0],
                                      secondaryAction: actions.count > 1 ? actions[1] : nil,
                                      duration: seconds)
        }
        guard banners.show(alert, kind: reportBannerKind) else { return }
        reportBanner = alert
        reportShown = (serial, true)
    }

    private func sentTitles(_ kind: ReportKind) -> [String] {
        [ReportWords.marked(kind)]
    }

    private func sentSubtitles(_ sent: ReportDraft.Sent) -> [String] {
        [ReportWords.sentDetail(sent)]
    }

    /// «Отменить» — пока можно; точку уже подтвердил другой водитель —
    /// только «Скрыть» (CarPlayReportChoice.sentActions).
    private func sentActions() -> [CPAlertAction] {
        var rewritable = false
        if #available(iOS 27.0, *) { rewritable = true }
        let undo = CPAlertAction(title: String(localized: "Отменить"), style: .default) { [weak self] _ in
            Task { @MainActor [weak self] in await self?.env.reports.undo() }
        }
        let hide = CPAlertAction(title: String(localized: "Скрыть"), style: .cancel) { _ in }
        switch CarPlayReportChoice.sentActions(canUndo: env.reports.canUndo(), rewritable: rewritable) {
        case .undoAndHide: return [undo, hide]
        case .undoOnly: return [undo]
        case .hideOnly: return [hide]
        }
    }

    // MARK: - Закрыт водителем или системой

    /// Баннер отметки ушёл (CarPlaySceneDelegate.didDismiss). Крестик и
    /// кнопка приходят одним `.userDismissed`, а порядок с обработчиком
    /// кнопки не описан: отмену засчитываем с паузой, только если выбор так
    /// и остался открытым (A6).
    func reportBannerDismissed(_ alert: CPNavigationAlert, context: CPNavigationAlert.DismissalContext) {
        guard alert === reportBanner else { return }
        reportBanner = nil
        let serial = env.reports.draft.serial
        guard context == .userDismissed, env.reports.draft.choosing != nil else {
            // Снят системой (камера) — выбор не возвращаем, отсчёт идёт; а
            // «Отменить» вернётся по onIdle, пока окно открыто. Закрытый
            // водителем («ОК») или истёкший — не возвращается.
            if context == .systemDismissed, reportShown?.sent == true { reportShown = nil }
            return
        }
        Task { @MainActor [weak self] in
            await Task.pause(seconds: AppConfig.reportChooseTapGraceSeconds)
            guard let self, !self.reportGridOpen, self.env.reports.draft.serial == serial,
                  self.env.reports.draft.choosing != nil else { return }
            Log.carplay.notice("выбор отметки закрыт крестиком — не отмечено")
            self.env.reports.cancelChoice()
        }
    }

    // MARK: - Сетка до iOS 27

    /// «Пост · ДТП…»: отсчёт треноги стоит — водитель уже сказал «не
    /// тренога»; без выбора 10 с сетка закрывается, ничего не отправив.
    func presentReportGrid() {
        env.reports.holdChoice()
        let buttons = [ReportKind.post, .accident].map { kind in
            gridButton(symbol: kind.symbol, titles: [ReportWords.title(kind)]) { [weak self] in
                self?.reportGridOpen = false
                self?.popToMap { [weak self] in self?.env.reports.choose(kind) }
            }
        } + [gridButton(symbol: "xmark", titles: [String(localized: "Отмена")]) { [weak self] in
            self?.reportGridOpen = false
            self?.popToMap { [weak self] in self?.env.reports.cancelChoice() }
        }]
        guard beginPush("отметка") else { return }
        reportGridOpen = true
        let grid = CPGridTemplate(title: String(localized: "Что там?"), gridButtons: buttons)
        interfaceController?.pushTemplate(grid, animated: true) { [weak self] _, error in
            Task { @MainActor [weak self] in self?.endPush() }
            if let error {
                Log.carplay.error("pushTemplate(отметка): \(error.localizedDescription, privacy: .public)")
            }
        }
    }

    private func closeReportGrid() {
        reportGridOpen = false
        popToMap()
    }
}
