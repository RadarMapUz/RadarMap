//
//  FailureTally.swift
//  RadarMap
//
//  Откаты глазами телефона: сколько раз за сутки не вышло то, что сервер
//  считает выданным. Только целые числа по видам; ни адреса, ни времени
//  события, ни текста ошибки (ARCHITECTURE.md, правило про UsageStats).
//
//  Копится в памяти под замком и забирается `UsageStatsService` вместе с
//  очередным счётчиком, поэтому лишней записи на диск ни одно событие не даёт.
//

import Foundation
import os

nonisolated final class FailureTally: Sendable {
    /// Ключи уходят на сервер как есть: закрытый список там же, в `FAILURE_KEYS`.
    nonisolated enum Kind: String, CaseIterable, Sendable {
        case tileSha, tileFetch, rootMissing, dbFetch, dbSignature
        case routeError, routeTimeout, reportSend, trafficSend
        /// Минуты с плашкой «сервер недоступен».
        case bannerMinutes
    }

    private struct State {
        var counts: [Kind: Int] = [:]
        var bannerSince: Date?
    }

    static let shared = FailureTally()
    private let lock = OSAllocatedUnfairLock(initialState: State())

    func note(_ kind: Kind) {
        lock.withLock { $0.counts[kind, default: 0] += 1 }
    }

    /// Плашка «сервер недоступен» появилась или ушла.
    func noteBanner(down: Bool, now: Date = Date()) {
        lock.withLock { state in
            if down {
                if state.bannerSince == nil { state.bannerSince = now }
            } else if let since = state.bannerSince {
                state.counts[.bannerMinutes, default: 0] += Self.minutes(from: since, to: now)
                state.bannerSince = nil
            }
        }
    }

    /// Накопленное с прошлого забора. Идущая плашка засчитывается до `now` и
    /// продолжается с него, чтобы минуты не пропали, если приложение закроют.
    func drain(now: Date = Date()) -> [String: Int] {
        lock.withLock { state in
            if let since = state.bannerSince {
                state.counts[.bannerMinutes, default: 0] += Self.minutes(from: since, to: now)
                state.bannerSince = now
            }
            let out = Dictionary(uniqueKeysWithValues: state.counts.filter { $0.value > 0 }.map { ($0.key.rawValue, $0.value) })
            state.counts = [:]
            return out
        }
    }

    private static func minutes(from start: Date, to end: Date) -> Int {
        max(0, Int((end.timeIntervalSince(start) / 60).rounded()))
    }
}
