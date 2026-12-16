//
//  ReportFlow.swift
//  RadarMap
//
//  Отметка водителя от касания до «Отменить» — один исполнитель черновика
//  (ReportDraft) для телефона, машины, часов, плашки и Siri.
//
//  Черновик — чистая модель; здесь то, что ей нужно от мира: снимок точки в
//  момент касания (сдвинутый по своему треку, ReportTrack), часы отсчёта и
//  окна отмены, отправка через единственную дверь `quickReport` и голос.
//  Плитки телефона и баннер машины только показывают `draft` и зовут
//  `choose` / `cancelChoice` / `undo` — своих флагов и таймеров у них нет,
//  поэтому касание в машине и на телефоне — один и тот же черновик.
//
//  Отдельным сервисом, а не внутри MobileCameraService: тот отвечает за сеть
//  и списки отметок (и уже за тысячу строк), а здесь — разговор с водителем.
//

import CoreLocation
import Foundation
import Observation
import os

@MainActor
@Observable
final class ReportFlow {
    /// Снос без прыжка на актор — тот же обход бага рантайма, что у моделей
    /// (см. MobileCameraService).
    nonisolated deinit {}

    private(set) var draft = ReportDraft()

    @ObservationIgnored weak var mobile: MobileCameraService?
    @ObservationIgnored weak var location: LocationService?
    @ObservationIgnored weak var alerts: AlertPlayer?

    /// Ждём годную точку после касания — второе касание в это время не
    /// заводит второй черновик, а кнопка показывает «Ищу GPS» (до 3 с).
    private(set) var awaitingFix = false
    @ObservationIgnored private let choiceTimer = Deadline()
    @ObservationIgnored private let undoTimer = Deadline()
    @ObservationIgnored private let noticeTimer = Deadline()

    /// Отметка не ушла по вине сервера — причина карточкой на несколько секунд
    /// (голос её уже сказал). Телефон показывает её на месте выбора и
    /// «Отменить» (RoadPromptContent), машина — баннером.
    struct Notice: Equatable {
        let serial: Int
        let text: String
        let until: Date
    }
    private(set) var notice: Notice?

    /// Итог отметки словами на экране телефона (и тостом в машине), пока не
    /// истёк. Отметку, которую можно отменить, показывает карточка черновика
    /// «Отменить», а не это (ReportNotice.showsUndoCard).
    struct Told: Equatable {
        let notice: ReportNotice
        /// Свой у каждого итога: очередь и машина узнают новый.
        let serial: Int
        let until: Date
    }
    private(set) var told: Told?
    @ObservationIgnored private var toldSerial = 0
    @ObservationIgnored private let toldTimer = Deadline()

    /// Чем кончилось касание — для вспышки на кнопке, часов и плашки.
    enum Answer {
        /// Уже идёт отправка или ждём точку — касание проглочено.
        case busy
        /// Открыт выбор: отправит отсчёт, выбор или второе касание.
        case choosing
        /// Выбор закрыт «✕» — не ушло ничего.
        case cancelled
        /// Отправлено (или отказ — внутри итога).
        case done(MobileCameraService.QuickOutcome)

        /// Точка на карте есть или будет: для ✓ там, где голоса не ждут.
        var pointExists: Bool? {
            switch self {
            case .busy: return nil
            case .choosing: return true
            case .cancelled: return false
            case .done(let outcome): return outcome.pointExists
            }
        }
    }

    // MARK: - Входы

    /// Касание «Отметить» (или «Радар!» с часов и плашки). `overCamera` —
    /// касание поверх оповещения о камере (баннер машины): выбор встаёт
    /// поверх него, и подсказка звучит — водитель камеру уже видел и слышал.
    /// Мгновенной треноги у камеры больше нет (10.12): она читалась
    /// «подтверждаю камеру».
    @discardableResult
    func begin(from source: ReportDraft.Source, overCamera: Bool = false,
               speak: Bool = true) async -> Answer {
        // Второе касание во время выбора — тренога сразу, по первой точке.
        if draft.choosing != nil {
            let effect = draft.tap(placeholderTouch(source), refusal: nil, showsChoice: false)
            return await perform(effect, speak: speak)
        }
        guard !draft.isInFlight, !awaitingFix else { return .busy }
        clearNotice()
        let tappedAt = Date()
        awaitingFix = true
        let touch = await snapshot(source: source, at: tappedAt)
        awaitingFix = false
        let refusal = refusalFor(touch, kind: ReportDraft.defaultKind)
        // Три секунды выбора — от показа, а не от касания (Н2).
        let effect = draft.tap(touch, refusal: refusal, showsChoice: source.offersChoice, shownAt: Date())
        return await perform(effect, speak: speak, promptOverCamera: overCamera || source == .phoneAlert)
    }

    /// Тип назван прямо (Siri «Пост здесь», действие VoiceOver): открытый
    /// выбор закрывается этим типом, без выбора — обычная отметка.
    @discardableResult
    func report(_ kind: ReportKind, from source: ReportDraft.Source, speak: Bool = true) async -> Answer {
        if draft.choosing != nil {
            return await perform(draft.explicit(kind, touch: placeholderTouch(source), refusal: nil), speak: speak)
        }
        guard !draft.isInFlight, !awaitingFix else { return .busy }
        clearNotice()
        let tappedAt = Date()
        awaitingFix = true
        let touch = await snapshot(source: source, at: tappedAt)
        awaitingFix = false
        return await perform(draft.explicit(kind, touch: touch, refusal: refusalFor(touch, kind: kind)),
                             speak: speak)
    }

    /// Плитка или кнопка баннера: этот тип.
    func choose(_ kind: ReportKind) {
        let effect = draft.choose(kind)
        Task { await perform(effect, speak: true) }
    }

    /// «✕» до отправки.
    func cancelChoice() {
        let effect = draft.cancel()
        Task { await perform(effect, speak: true) }
    }

    /// Машина до iOS 27 открыла сетку «Пост ДПС / ДТП»: отсчёт треноги
    /// стоит, а сетка без выбора закрывается, ничего не отправив.
    func holdChoice() {
        guard draft.choosing != nil else { return }
        let deadline = Date().addingTimeInterval(AppConfig.reportGridIdleSeconds)
        draft.hold(until: deadline)
        armChoiceTimer(deadline)
    }

    /// Экран телефона занят оповещением о камере (RoadPromptDriver): срок
    /// выбора и окно «Отменить» стоят — под оповещением их не видно.
    func pauseClocks(now: Date = Date()) {
        guard draft.pause(now: now) else { return }
        choiceTimer.cancel()
        undoTimer.cancel()
    }

    /// Экран освободился: выбор возвращается с остатком срока, не меньше
    /// `reportChooseResumeSeconds`, «Отменить» — не меньше `reportUndoResumeSeconds`.
    func resumeClocks(now: Date = Date()) {
        guard let deadline = draft.resume(now: now, minimum: AppConfig.reportChooseResumeSeconds) else { return }
        if draft.choosing != nil { armChoiceTimer(deadline) } else if draft.sent != nil { armUndoTimer(deadline) }
    }

    /// Можно ли сейчас отменить ушедшую отметку. Под оповещением окно стоит.
    func canUndo(now: Date = Date()) -> Bool {
        guard let sent = draft.sent, sent.canUndo, draft.isPaused || now < sent.undoUntil else { return false }
        // Точку уже подтвердил другой водитель — сервер откажет.
        if let id = sent.serverID { return mobile?.cancellableReportID(now: now) == id }
        return true
    }

    /// «Отменить»: своя новая точка — отзыв на сервере, ждущая связи —
    /// снять из очереди. Возвращает сказанную фразу.
    @discardableResult
    func undo(speak: Bool = true) async -> String {
        guard let sent = draft.sent, canUndo(), let mobile else { return "" }
        draft.undone()
        undoTimer.cancel()
        let why: MobileCameraService.ReportResult.Failure?
        if let id = sent.serverID {
            why = await mobile.cancelReport(id: id)
        } else {
            // Из очереди: снять оттуда, дождаться летящей досылки или отозвать
            // уже ушедшую по id (MobileCameraService.cancelQueued).
            why = await mobile.cancelQueued(touchedAt: sent.touchedAt)
        }
        let text = why?.spoken ?? String(localized: "Отметка убрана")
        if let why, sent.serverID != nil {
            if ReportNotice.undoCanRetry(after: why) {
                // Сервер не ответил — точка на месте: кнопка возвращается со
                // своим сроком (таймер снят ещё на касании).
                if let until = draft.undoFailed(sent, now: Date()) { armUndoTimer(until) }
                Log.network.notice("отмена отметки не дошла до сервера")
            } else {
                tell(ReportNotice(undoRefused: why))
                Log.network.notice("отмена отметки отклонена сервером")
            }
            if speak { alerts?.speak(text) }
            return text
        }
        Log.network.notice("отметка отменена водителем")
        tell(ReportNotice(tone: why == nil ? .done : .refused, title: text, detail: nil))
        if speak { alerts?.speak(text) }
        return text
    }

    /// «Отмени отметку» голосом: последняя своя отметка в окне СЕРВЕРА
    /// (`cancellableReportID`, 10 мин), а не в 8-секундном окне экрана. Ждущая
    /// связи — как «Отменить» на экране. nil — отменять нечего.
    func undoLatest(speak: Bool = true) async -> String? {
        if canUndo() { return await undo(speak: speak) }
        guard let mobile, let id = mobile.cancellableReportID() else { return nil }
        if draft.sent?.serverID == id {
            draft.undone()
            undoTimer.cancel()
        }
        let why = await mobile.cancelReport(id: id)
        let text = why?.spoken ?? String(localized: "Отметка убрана")
        tell(ReportNotice(tone: why == nil ? .done : .refused, title: text, detail: nil))
        if speak { alerts?.speak(text) }
        return text
    }

    // MARK: - Исполнение

    /// `promptOverCamera` — подсказку «Что отметить?» говорить и при камере
    /// впереди: касание сделано поверх её оповещения.
    @discardableResult
    private func perform(_ effect: ReportDraft.Effect, speak: Bool,
                         promptOverCamera: Bool = false) async -> Answer {
        switch effect {
        case .none:
            return .busy
        case .busy:
            return .busy
        case .refused(let why):
            let outcome = MobileCameraService.QuickOutcome.refused(why)
            tell(ReportNotice(outcome, kind: ReportDraft.defaultKind))
            if speak { alerts?.speak(outcome.spoken) }
            return .done(outcome)
        case .choose(let deadline):
            // Новое касание — прежний итог больше не про него.
            forgetTold()
            armChoiceTimer(deadline)
            // Голос подсказки не перебивает голос камеры: впереди камера —
            // молчим, плитки и отсчёт остаются (CarPlay, A7). Касание поверх
            // оповещения — другое дело: о камере уже сказано, а выбор встал
            // поверх неё и без голоса за рулём незаметен.
            if speak, promptOverCamera || location?.isApproachingCamera != true {
                alerts?.speak(ReportWords.choosePrompt)
            }
            return .choosing
        case .cancelled:
            choiceTimer.cancel()
            if speak { alerts?.speak(ReportWords.notMarked) }
            return .cancelled
        case .send(let touch, let kind):
            choiceTimer.cancel()
            return .done(await send(touch, kind: kind, speak: speak))
        }
    }

    private func send(_ touch: ReportDraft.Touch, kind: ReportKind,
                      speak: Bool) async -> MobileCameraService.QuickOutcome {
        guard let mobile else {
            draft.finished(delivered: false, serverID: nil, queued: false, now: Date())
            return .sent(.failed(.disabled))
        }
        let outcome = await mobile.quickReport(kind: kind, coordinate: touch.coordinate,
                                               speedKmh: touch.speedKmh, isTripActive: touch.isTripActive,
                                               placement: .blind, fix: touch.fix, course: touch.course,
                                               touchedAt: touch.at)
        var queued = false
        var waitsForPause = false
        var serverID: Int?
        switch outcome {
        case .sent(.created): serverID = mobile.lastSentID
        case .queued(let why):
            queued = true
            if case .rateLimited = why { waitsForPause = true }
        default: break
        }
        // Карточка «Отменить» — только у того, что можно отменить. Влитая в
        // чужую, уточнённая и «своя уже стоит» отменить нельзя, и «Тренога
        // отмечена» над ними говорило неправду (94) — их итог словами.
        let undoable = ReportNotice.showsUndoCard(outcome)
        draft.finished(delivered: undoable, serverID: serverID, queued: queued,
                       waitsForPause: waitsForPause, now: Date())
        if let sent = draft.sent {
            forgetTold()
            armUndoTimer(sent.undoUntil)
        } else if case .sent(.failed) = outcome {
            forgetTold()
            showNotice(outcome.spoken)
        } else {
            tell(ReportNotice(outcome, kind: kind))
        }
        Log.network.notice("отметка (\(touch.source.rawValue, privacy: .public)): \(kind.rawValue, privacy: .public) — \(outcome.isSuccess ? "ушла" : "нет", privacy: .public)")
        if speak { alerts?.speak(outcome.spoken(for: kind)) }
        return outcome
    }

    // MARK: - Итог словами

    /// Отметка пальцем на карте (прицел, «Радар здесь») — тот же итог, что у
    /// кнопки: голосом и словами на экране.
    func present(_ outcome: MobileCameraService.QuickOutcome, kind: ReportKind, speak: Bool = true) {
        tell(ReportNotice(outcome, kind: kind))
        if speak { alerts?.speak(outcome.spoken(for: kind)) }
    }

    /// Отказ телефона до отправки (прицел далеко, нет положения).
    func presentRefusal(_ reason: String, speak: Bool = true) {
        tell(ReportNotice(refusal: reason))
        if speak { alerts?.speak(reason) }
    }

    private func tell(_ notice: ReportNotice, now: Date = Date()) {
        toldSerial &+= 1
        let serial = toldSerial
        let until = now.addingTimeInterval(AppConfig.reportNoticeSeconds)
        told = Told(notice: notice, serial: serial, until: until)
        toldTimer.arm(until) { [weak self] in
            guard let self, self.told?.serial == serial else { return }
            self.told = nil
        }
    }

    private func forgetTold() {
        toldTimer.cancel()
        told = nil
    }

    // MARK: - Точка касания

    /// Снимок мгновения касания. Нет годной точки — ждём до срока входа;
    /// время касания остаётся прежним (сдвиг считается от него).
    private func snapshot(source: ReportDraft.Source, at tappedAt: Date) async -> ReportDraft.Touch {
        if let location, !ReportGuard.isTrusted(location.reportFix) {
            _ = await location.awaitReportCoordinate(timeout: source.fixWaitSeconds)
        }
        guard let location, let raw = location.currentCoordinate else {
            return ReportDraft.Touch(latitude: 0, longitude: 0, speedKmh: 0, course: -1, isTripActive: false,
                                     fix: location?.reportFix, at: tappedAt, source: source)
        }
        let origin = ReportTrack.origin(points: location.reportTrack.points, touch: tappedAt,
                                        reaction: source.reactionSeconds, coordinate: raw,
                                        course: location.currentCourse, speedKmh: location.speedKmh)
        // Курс — отрезка трека в точке сдвига, а не касания (Н6): он уходит в
        // снап и на сервер.
        return ReportDraft.Touch(latitude: origin.latitude, longitude: origin.longitude,
                                 speedKmh: location.speedKmh, course: origin.course,
                                 isTripActive: location.isTripActive, fix: location.reportFix,
                                 at: tappedAt, source: source)
    }

    /// Касание, когда выбор уже открыт: его точка не нужна — черновик берёт
    /// первую.
    private func placeholderTouch(_ source: ReportDraft.Source) -> ReportDraft.Touch {
        ReportDraft.Touch(latitude: 0, longitude: 0, speedKmh: 0, course: -1, isTripActive: false,
                          fix: nil, at: Date(), source: source)
    }

    private func refusalFor(_ touch: ReportDraft.Touch, kind: ReportKind) -> ReportGuard.Refusal? {
        let point: CLLocationCoordinate2D? = touch.latitude == 0 && touch.longitude == 0 ? nil : touch.coordinate
        return ReportGuard.check(kind: kind, coordinate: point, speedKmh: touch.speedKmh,
                                 isTripActive: touch.isTripActive, placement: .blind, fix: touch.fix,
                                 lastSent: mobile?.lastSent, now: touch.at)
    }

    // MARK: - Часы

    /// Срок выбора: молчание отправляет треногу — в своей задаче (Deadline),
    /// иначе `perform` снимал бы таймер вместе с собственной отправкой (92).
    private func armChoiceTimer(_ deadline: Date) {
        choiceTimer.arm(deadline) { [weak self] in
            guard let self else { return }
            // Сон кончается не секунда в секунду — срок считаем наступившим.
            await self.perform(self.draft.expire(now: max(Date(), deadline)), speak: true)
        }
    }

    private func showNotice(_ text: String) {
        let until = Date().addingTimeInterval(AppConfig.reportFailureNoticeSeconds)
        notice = Notice(serial: draft.serial, text: text, until: until)
        noticeTimer.arm(until) { [weak self] in
            guard let self, self.notice?.until == until else { return }
            self.notice = nil
        }
    }

    /// Карточку «не ушло» убрали раньше срока (новое касание).
    private func clearNotice() {
        guard notice != nil else { return }
        notice = nil
        noticeTimer.cancel()
    }

    private func armUndoTimer(_ until: Date) {
        undoTimer.arm(until) { [weak self] in
            self?.draft.closeUndo(now: max(Date(), until))
        }
    }
}
