//
//  ServerHealth.swift
//  RadarMap
//
//  Жив ли НАШ сервер — один признак на всё приложение (аудит 08.12.2026).
//
//  До этого «сервер не отвечает» знал только сторож тайлов, и только по самим
//  тайлам: 07.12 сервер лежал часами, а корень выпуска и корзины индекса,
//  которые идут ДО тайла, отказывали молча — флаг не поднимался, плашки не
//  было, а маршрут и отметки говорили водителю «проверьте интернет», хотя
//  интернет был. Теперь исходы пишут сторож тайлов, корень выпуска и корзины;
//  маршрут, отметки и база своих исходов сюда не пишут, а только узнают по
//  `blame`, чья вина в их отказе. Логика порога — TileServerHealth.
//
//  Таймаут и обрыв соединения сами по себе — не вина сервера: на слабой
//  сотовой связи они обычны, а ложное «сервер лежит» выключает «Поделиться
//  прибытием», ставит паузы файлам дорог и пишет «Маршруты временно
//  недоступны» (ревью 17.12).
//

import Foundation
import os

nonisolated enum ServerHealth {
    private struct State: Sendable {
        var health = TileServerHealth()
        var notify: (@Sendable (Bool) -> Void)?
        // До первого ответа NWPathMonitor — «не знаем»: ранние отказы без сети
        // не должны сойти за вину сервера.
        var pathOnline = false
    }
    private static let lock = OSAllocatedUnfairLock(initialState: State())

    /// Кому сообщать о смене «сервер доступен / нет» (AppEnvironment).
    static func observe(_ notify: (@Sendable (Bool) -> Void)?) {
        lock.withLock { $0.notify = notify }
    }

    static var isDown: Bool { lock.withLock { $0.health.isDown } }

    /// Сеть у телефона есть: отказ соединения — значит, не отвечает сервер.
    static var pathOnline: Bool { lock.withLock { $0.pathOnline } }

    /// Есть ли у телефона сеть (NWPathMonitor). Без сети отказ — о сети, не о сервере.
    static func setPathOnline(_ online: Bool) {
        lock.withLock { $0.pathOnline = online }
    }

    static func noteSuccess() { apply { $0.noteSuccess() } }

    /// Отказ запроса к нашему серверу; считается только вина сервера (`isServerSide`).
    static func noteFailure(_ error: Error) {
        guard isServerSide(error) else { return }
        apply { $0.noteFailure(at: Date()) }
    }

    /// Отказ, уже признанный отказом сервера (сторож тайлов: не 200 на тайл выпуска).
    static func noteServerFailure() { apply { $0.noteFailure(at: Date()) } }

    /// Ответ сервера по коду: 5xx (и 52x Cloudflare) — отказ, остальное —
    /// сервер жив и ответил (4xx — ответ о запросе, не о сервере).
    static func noteStatus(_ status: Int) {
        if status >= 500 {
            apply { $0.noteFailure(at: Date()) }
        } else {
            noteSuccess()
        }
    }

    /// Сразу «недоступен»: выпуска тайлов нет вовсе, а сервер ОТВЕТИЛ ошибкой
    /// (5xx, 52x) — ждать четырёх отказов незачем, других запросов карта не
    /// сделает. Таймаут сюда не ведёт: на слабой сети он — о сети.
    static func forceDown() {
        apply { health in
            guard !health.isDown else { return false }
            for _ in 0..<AppConfig.tileServerFailureThreshold { _ = health.noteFailure(at: Date()) }
            return health.isDown
        }
    }

    /// Пробный возврат к онлайну (проба AppEnvironment).
    static func resetForProbe() {
        lock.withLock { $0.health.resetForProbe() }
    }

    /// Чья вина в отказе запроса к нашему серверу.
    enum Blame: Equatable, Sendable {
        /// Сервер ответил 5xx или мусором, не соединяется при живой сети.
        case server
        /// Таймаут при живой сети: мог зависнуть сервер, могла и слабая
        /// сотовая — «сервер лежит» по нему не ставится.
        case timeout
        /// Ответ пришёл, но не разобрался — данные сервера.
        case data
        /// Нет сети, обрыв соединения, отмена, ответ 4xx — не о сервере.
        case notServer
    }

    /// Одно правило на всё приложение: кто виноват в отказе. `pathOnline` —
    /// есть ли у телефона сеть (без неё любой отказ транспорта — о сети).
    static func blame(_ error: Error, pathOnline: Bool) -> Blame {
        switch error {
        case APIClient.Failure.transport(let inner): return blame(inner, pathOnline: pathOnline)
        case APIClient.Failure.badStatus(let status): return status >= 500 ? .server : .notServer
        case is DecodingError: return .data
        default: break
        }
        guard let code = (error as? URLError)?.code, pathOnline else { return .notServer }
        switch code {
        case .timedOut:
            return .timeout
        case .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed, .secureConnectionFailed,
             .badServerResponse, .cannotParseResponse, .zeroByteResource:
            return .server
        default:
            return .notServer
        }
    }

    /// То же — по нынешней сети телефона.
    static func blame(_ error: Error) -> Blame {
        blame(error, pathOnline: pathOnline)
    }

    /// Отказ — вина сервера, а не сети телефона: сеть есть, а сервер не
    /// соединяется или отвечает 5xx. Таймаут сюда не входит (`Blame.timeout`).
    static func isServerSide(_ error: Error) -> Bool {
        blame(error) == .server
    }

    private static func apply(_ change: (inout TileServerHealth) -> Bool) {
        let event: (down: Bool, notify: (@Sendable (Bool) -> Void)?)? = lock.withLock { state in
            change(&state.health) ? (state.health.isDown, state.notify) : nil
        }
        if let event { event.notify?(event.down) }
    }
}
