//
//  ReportRateLimit.swift
//  RadarMap
//
//  Отказ сервера «не частите» (429) на отметку водителя: почему и что дальше.
//
//  До 10.12 любой 429 звучал одной фразой «Слишком часто, подождите
//  минуту», и вторая отметка через минуту после первой пропадала молча, хотя
//  сервер просил только подождать. Причины разные, и водителю нужно знать,
//  какая: подождать (отметка уйдёт сама), убрать лишнее или не пытаться вовсе.
//
//  Контракт сервера: `{"error": "rate_limited", "reason": "<код>"}`. Старый
//  сервер шлёт только `error` — его строки сопоставлены тем же причинам.
//
//  Чистая логика — ReportRateLimitTests.
//

import Foundation
import os

nonisolated enum ReportRateLimit {

    enum Reason: String, Equatable, Sendable, CaseIterable {
        /// Своя отметка той же семьи меньше двух минут назад — подождать.
        case tooSoon = "too_soon"
        /// У устройства уже несколько живых отметок.
        case tooManyActive = "too_many_active"
        /// На сегодня лимит отметок исчерпан.
        case dailyCap = "daily_cap"
        /// С этого адреса сети слишком много отметок.
        case ipCap = "ip_cap"
        /// Причина не названа или незнакома этой сборке.
        case other
    }

    /// Причина по телу ответа 429. Нечитаемое тело — `other`: общая фраза
    /// честнее догадки.
    static func reason(from body: Data) -> Reason {
        struct Body: Decodable {
            let error: String?
            let reason: String?
        }
        let decoded: Body
        do {
            decoded = try JSONDecoder().decode(Body.self, from: body)
        } catch {
            Log.network.notice("429 без читаемого тела: \(error.localizedDescription, privacy: .public)")
            return .other
        }
        if let code = decoded.reason { return Reason(rawValue: code) ?? .other }
        return legacy(decoded.error)
    }

    /// Строки старого сервера (до кода `reason`).
    static func legacy(_ error: String?) -> Reason {
        switch error {
        case "too fast":                return .tooSoon
        case "too many active reports": return .tooManyActive
        // Общий потолок страны (500) недостижим на деле — остаётся адрес.
        case "too many active":         return .ipCap
        // Суточная квота адреса на отметки.
        case "too many":                return .dailyCap
        default:                        return .other
        }
    }

    /// Через сколько повторить отметку, получившую этот отказ в `attempts`-й
    /// раз (живая — первый); nil — не повторять. Повторяется только «рано»:
    /// остальное временем в пределах срока отметки не лечится, а очередь,
    /// копящая мёртвое, однажды выстрелит залпом. Потолок попыток — на случай,
    /// если правило сервера разошлось с нашим расчётом момента.
    static func retryDelay(_ reason: Reason, attempts: Int, wait: TimeInterval,
                           maxAttempts: Int = AppConfig.reportTooSoonMaxAttempts,
                           minimum: TimeInterval = AppConfig.reportTooSoonRetryMinSeconds) -> TimeInterval? {
        guard reason == .tooSoon, attempts < maxAttempts else { return nil }
        return max(minimum, wait)
    }

    /// Момент, которым отметку можно предъявить серверу после «рано»: первый
    /// не раньше касания, отстоящий от каждой своей прошлой отметки той же
    /// категории не меньше `pause`. Сервер считает паузу между моментами
    /// отметок (поле `age`), а не приёма, — поэтому повтор с прежним моментом
    /// получал бы «рано» вечно. Сдвиг — не больше паузы на каждую соседку.
    static func sendMoment(touchedAt: Date, previous: [Date],
                           pause: TimeInterval = AppConfig.reportServerPauseSeconds) -> Date {
        var moment = touchedAt
        for at in previous.sorted() where abs(moment.timeIntervalSince(at)) < pause {
            moment = at.addingTimeInterval(pause)
        }
        return moment
    }
}
