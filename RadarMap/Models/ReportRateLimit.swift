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

    /// Отказ целиком: причина и, для «рано», сколько ждать по словам сервера.
    struct Refusal: Equatable, Sendable {
        let reason: Reason
        /// `retry_after` (секунды до конца паузы); nil — старый сервер.
        var retryAfter: TimeInterval? = nil
    }

    /// Отказ по телу ответа 429. Нечитаемое тело — `other`: общая фраза
    /// честнее догадки.
    static func refusal(from body: Data) -> Refusal {
        struct Body: Decodable {
            let error: String?
            let reason: String?
            let retry_after: Double?
        }
        let decoded: Body
        do {
            decoded = try JSONDecoder().decode(Body.self, from: body)
        } catch {
            Log.network.notice("429 без читаемого тела: \(error.localizedDescription, privacy: .public)")
            return Refusal(reason: .other)
        }
        let reason = decoded.reason.map { Reason(rawValue: $0) ?? .other } ?? legacy(decoded.error)
        let wait = decoded.retry_after.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
        return Refusal(reason: reason, retryAfter: reason == .tooSoon ? wait : nil)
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

    /// Когда повторить отметку, получившую `answers`-й отказ подряд (живая —
    /// первый); nil — не повторять. Повторяется только «рано»: остальное
    /// временем в пределах срока отметки не лечится, а очередь, копящая
    /// мёртвое, однажды выстрелит залпом. Ждём `retry_after` сервера с
    /// запасом; старый сервер его не шлёт — тогда его полная пауза. Пауза
    /// сервера — от приёма прошлой отметки, поэтому повтор с прежним моментом
    /// касания (`age`) проходит.
    static func retryAt(_ refusal: Refusal, answers: Int, now: Date,
                        maxAnswers: Int = AppConfig.reportTooSoonMaxAttempts,
                        fallback: TimeInterval = AppConfig.reportTooSoonFallbackSeconds,
                        margin: TimeInterval = AppConfig.reportTooSoonMarginSeconds,
                        minimum: TimeInterval = AppConfig.reportTooSoonRetryMinSeconds) -> Date? {
        guard refusal.reason == .tooSoon, answers < maxAnswers else { return nil }
        let wait = refusal.retryAfter.map { $0 + margin } ?? fallback
        return now.addingTimeInterval(max(minimum, wait))
    }
}
