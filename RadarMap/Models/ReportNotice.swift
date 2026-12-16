//
//  ReportNotice.swift
//  RadarMap
//
//  Итог отметки словами на экране — один на все входы телефона: кнопку
//  «Отметить», прицел и «Радар здесь» (задача 94).
//
//  До 94 отказ виден был только крестиком на кнопке и голосом, а итог прицела
//  и «Радар здесь» — только голосом и вибрацией. Без звука (беззвучный режим,
//  музыка через другое приложение, глухой салон) «Уже отметили здесь» и
//  «Принято» ощущались одинаково — короткой вибрацией. Теперь итог встаёт
//  карточкой своего касания (RoadPromptPolicy.Kind.ownTouch): в поездке —
//  панелью поездки, вне её — на месте плашек, и молча уходит сам.
//
//  Карточка «Тренога отмечена · Отменить» остаётся у отметки, которую можно
//  отменить (своя новая точка или ждущая связи); всё прочее — здесь.
//
//  Чистая логика, покрыта ReportNoticeTests.
//

import Foundation

struct ReportNotice: Equatable {
    /// Как прочитать итог — значок карточки.
    enum Tone: Equatable {
        /// Точка на карте есть: новая, подтверждена или уточнена.
        case done
        /// Точка уже стояла — ничего не изменилось, но и ошибки нет.
        case already
        /// Ждёт связи: уйдёт сама.
        case pending
        /// Не ушло ничего.
        case refused
    }

    let tone: Tone
    /// Главное — то же, что сказал голос.
    let title: String
    /// Что это значит для водителя: ушло или нет, что делать дальше.
    let detail: String?

    /// Итог отправки. `kind` — тип, который отмечали.
    init(_ outcome: MobileCameraService.QuickOutcome, kind: ReportKind) {
        switch outcome {
        case .sent(.created):
            self.init(tone: .done, title: ReportWords.marked(kind),
                      detail: String(localized: "Увидят другие водители"))
        case .sent(.confirmed):
            self.init(tone: .done, title: String(localized: "Уже отмечено — подтвердили, спасибо"),
                      detail: String(localized: "Ваш голос добавлен к отметке другого водителя"))
        case .sent(.amended):
            self.init(tone: .done, title: String(localized: "Тип уточнён"),
                      detail: String(format: String(localized: "Ваша отметка теперь — «%@»"),
                                     ReportWords.title(kind)))
        case .sent(.mine):
            self.init(tone: .already, title: outcome.spoken,
                      detail: String(localized: "Ваша отметка здесь уже стоит — вторая не нужна"))
        case .refused(.duplicate):
            self.init(tone: .already, title: outcome.spoken,
                      detail: String(localized: "Ваша отметка рядом уже на карте — повтор не отправлен"))
        case .refused(.noPosition):
            self.init(tone: .refused, title: outcome.spoken,
                      detail: String(localized: "Нет точного места — отметка не ушла. Нажмите ещё раз"))
        case .refused(.notDriving):
            self.init(tone: .refused, title: outcome.spoken,
                      detail: String(localized: "Стоя отметку ставят долгим нажатием на карте"))
        case .sent(.failed):
            self.init(tone: .refused, title: outcome.spoken,
                      detail: String(localized: "Отметка не ушла"))
        case .queued:
            self.init(tone: .pending, title: outcome.spoken,
                      detail: String(localized: "Отметка ждёт и уйдёт сама"))
        }
    }

    /// Отказ телефона до отправки (прицел далеко, нет положения, отметки
    /// выключены) — `reason` уже сказан голосом.
    init(refusal reason: String) {
        self.init(tone: .refused, title: reason, detail: String(localized: "Отметка не ушла"))
    }

    init(tone: Tone, title: String, detail: String?) {
        self.tone = tone
        self.title = title
        self.detail = detail
    }

    /// Отзыв своей отметки не прошёл: вернуть ли «Отменить». Да — только когда
    /// повтор может пройти (нет связи, сервер лёг). Окончательный отказ (точку
    /// подтвердил другой водитель, окно сервера вышло, отказ устройству) —
    /// итог словами: кнопка, которая не сработает, хуже честного «нельзя».
    static func undoCanRetry(after failure: MobileCameraService.ReportResult.Failure) -> Bool {
        failure.isWorthRetrying
    }

    /// Итог отзыва, отклонённого окончательно: точка осталась у всех.
    init(undoRefused failure: MobileCameraService.ReportResult.Failure) {
        self.init(tone: .refused, title: failure.spoken, detail: String(localized: "Отметка осталась на карте"))
    }

    /// Итог черновика ReportFlow, который показывает своя карточка «Отменить»
    /// (её можно отменить), а не эта: новая своя точка и ждущая связи.
    static func showsUndoCard(_ outcome: MobileCameraService.QuickOutcome) -> Bool {
        switch outcome {
        case .sent(.created), .queued: return true
        default:                       return false
        }
    }
}
