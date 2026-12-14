//
//  SearchPatchService.swift
//  RadarMap
//
//  Заплатка поиска (этап 4 плана панели): `search_patch.json` — подписанный
//  конверт (SignedPayload, ключ OTA) с правками адресов и мест. Раз в сутки,
//  условным запросом (ETag: не менялась — 304 без тела), кэш на диске
//  проверяется подписью при каждой загрузке.
//
//  Fail closed, как всё, что применяется без участия пользователя: нет
//  подписи, чужой ключ, битый JSON, абсурдный размер, версия ниже действующей —
//  новое не применяем, остаётся прежняя проверенная заплатка (или своих файлов поиска). Заплатка не касается оповещений о камерах.
//

import CryptoKit
import Foundation
import Observation
import os

@MainActor
@Observable
final class SearchPatchService {

    /// Снос без прыжка на актор — обход бага рантайма (см. HotspotService).
    nonisolated deinit {}

    /// Действующая заплатка; nil — нет или не прошла проверку.
    private(set) var patch: SearchPatch?

    /// Версия для ключа индекса поиска: другая заплатка — индекс пересобрать.
    /// Ключ — хеш полезной нагрузки конверта, а не номер версии: другое содержимое
    /// под тем же номером тоже пересоберёт индекс.
    var version: String { digest.map { "p" + $0 } ?? "p-" }

    @ObservationIgnored private var digest: String?

    nonisolated static func digest(of envelope: SignedPayload<SearchPatch>) -> String {
        SHA256.hash(data: Data(envelope.payload.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
    }

    @ObservationIgnored private let api = APIClient(timeout: 10)
    @ObservationIgnored private var isRefreshing = false
    @ObservationIgnored private var etag: String?

    nonisolated static let path = "search_patch.json"

    private static var cacheURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("search_patch.json")
    }

    init() {
        // Кэш проверяем той же подписью, что и сеть: файл в Documents виден
        // бэкапу и файловому менеджеру и ничем не надёжнее пришедшего по сети.
        if let envelope = JSONFile.load(SignedPayload<SearchPatch>.self, from: Self.cacheURL, log: Log.network),
           let payload = envelope.verified(), payload.isUsable {
            patch = payload
            digest = Self.digest(of: envelope)
            etag = Storage.string(.searchPatchETag)
        } else if FileManager.default.fileExists(atPath: Self.cacheURL.path) {
            JSONFile.remove(at: Self.cacheURL, log: Log.network)
            Storage.remove(.searchPatchETag)
        }
    }

    /// Пора ли спрашивать сервер (без сети): раз в сутки.
    var isCheckDue: Bool {
        guard !isRefreshing else { return false }
        let last = Storage.double(.searchPatchLastCheck)
        return last <= 0 || Date().timeIntervalSince1970 - last >= AppConfig.searchPatchRefreshInterval
    }

    func refreshIfDue() async {
        guard isCheckDue else { return }
        await refresh()
    }

    func refresh() async {
        guard !isRefreshing else { return }
        isRefreshing = true
        defer { isRefreshing = false }
        do {
            // Нет заплатки в памяти — тело нужно в любом случае, отпечаток не шлём.
            guard let answer = try await api.getIfChanged(Self.path, as: SignedPayload<SearchPatch>.self,
                                                          etag: patch == nil ? nil : etag) else {
                Storage.set(Date().timeIntervalSince1970, for: .searchPatchLastCheck)
                return   // 304: то же самое
            }
            Storage.set(Date().timeIntervalSince1970, for: .searchPatchLastCheck)
            guard let payload = answer.value.verified(), payload.isUsable else {
                // Новое не применяем, но прежнюю проверенную заплатку не выбрасываем
                // (как RemoteSyncService с правками); ETag не запоминаем — спросим снова.
                Log.network.error("заплатка поиска: подпись или контракт не сошлись — оставляю прежнюю")
                return
            }
            if let current = patch, payload.version < current.version {
                Log.network.error("заплатка поиска: версия \(payload.version, privacy: .public) ниже действующей \(current.version, privacy: .public) — оставляю текущую")
                return
            }
            if payload != patch { patch = payload }
            digest = Self.digest(of: answer.value)
            etag = answer.etag
            if let tag = answer.etag { Storage.set(tag, for: .searchPatchETag) } else { Storage.remove(.searchPatchETag) }
            JSONFile.save(answer.value, to: Self.cacheURL, log: Log.network)
            Log.network.info("заплатка поиска: версия \(payload.version, privacy: .public), домов \(payload.houses.count, privacy: .public), мест \(payload.venues.count, privacy: .public)")
        } catch {
            // Сети нет — живём на кэше; дату проверки не двигаем.
            Log.network.debug("заплатка поиска не обновилась: \(error.localizedDescription, privacy: .public)")
        }
    }
}
