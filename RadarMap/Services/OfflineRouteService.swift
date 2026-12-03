//
//  OfflineRouteService.swift
//  RadarMap
//
//  Граф трасс для маршрута без сети (12б.10). Устройство — как у лимитов
//  скорости: подписан маленький индекс (SignedPayload, ключ владельца, на
//  сервере ключа нет), сам файл в несколько мегабайт едет без подписи и
//  сверяется по sha256 и размеру. Индекс перепроверяется при КАЖДОЙ
//  загрузке с диска; не сошлось — графа нет (fail closed), а значит нет и
//  маршрута без сети — честнее, чем маршрут по подменённому файлу.
//
//  Скачивается раз в неделю проверкой индекса; первый раз — любой связью
//  (без него на трассе нет ничего), обновления — только не по сотовой.
//  Граф собирается в памяти лениво, при первом маршруте без сети, и не
//  на главном потоке.
//

import Foundation
import CoreLocation
import os

/// Подписанный индекс графа: тот же контракт, что у лимитов (format,
/// version, files[name, sha256, bytes]) — server/build_route_graph.py.
nonisolated struct RouteGraphManifest: Decodable, Sendable, Equatable {
    let format: Int
    let version: Int
    let files: [File]

    struct File: Decodable, Sendable, Equatable {
        let format: Int
        let name: String
        let sha256: String
        let bytes: Int
    }

    static let indexFormat = 1
    static let dataFormat = 1
    /// Ориентиры ALT (OfflineLandmarks) — необязательный второй файл: старые
    /// сборки берут из индекса только `dataFormat` и его не замечают.
    static let landmarksFormat = 2

    /// Файл, который умеем читать, если индекс в порядке; nil — не верить.
    var usableFile: File? {
        guard format == Self.indexFormat, version > 0,
              let file = files.first(where: { $0.format == Self.dataFormat }),
              Self.isSafe(file, maxBytes: AppConfig.offlineGraphMaxBytes) else { return nil }
        return file
    }

    /// Файл ориентиров; nil — его нет или индекс не в порядке (тогда поиск —
    /// прежний A*).
    var landmarksFile: File? {
        guard usableFile != nil, let file = files.first(where: { $0.format == Self.landmarksFormat }),
              Self.isSafe(file, maxBytes: AppConfig.offlineLandmarksMaxBytes) else { return nil }
        return file
    }

    private static func isSafe(_ file: File, maxBytes: Int) -> Bool {
        LimitsManifest.isSafeName(file.name) && !file.name.contains("/")
            && file.sha256.count == 64 && file.sha256.allSatisfy({ $0.isHexDigit && !$0.isUppercase })
            && (1...maxBytes).contains(file.bytes)
    }
}

@MainActor
final class OfflineRouteService {
    nonisolated deinit {}

    private let api = APIClient()
    private var graph: OfflineRouteGraph?
    private var loading: Task<OfflineRouteGraph?, Never>?
    /// Растёт с каждой новой версией графа на диске: чтение, начатое до неё,
    /// результат в память не кладёт.
    private var graphGeneration = 0
    private var lastIndexCheck = Date.distantPast
    weak var network: NetworkMonitor?

    private static let indexPath = "routes/route_graph_index.json"
    private var directory: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return base.appendingPathComponent("routes", isDirectory: true)
    }
    private var envelopeURL: URL { directory.appendingPathComponent("route_graph_index.json") }

    // MARK: - Маршрут

    /// Маршрут по своему графу. nil — графа нет или точки далеко от трасс.
    func path(from: CLLocationCoordinate2D, to: CLLocationCoordinate2D) async -> OfflineRouteGraph.Path? {
        guard let graph = await loadedGraph() else { return nil }
        return await Self.solve(graph, from: from, to: to)
    }

    @concurrent
    private static func solve(_ graph: OfflineRouteGraph, from: CLLocationCoordinate2D,
                              to: CLLocationCoordinate2D) async -> OfflineRouteGraph.Path? {
        graph.route(from: from, to: to)
    }

    private func loadedGraph() async -> OfflineRouteGraph? {
        if let graph { return graph }
        if let loading { return await loading.value }
        let envelope = envelopeURL, directory = directory
        let generation = graphGeneration
        let task = Task { await Self.readGraph(envelope: envelope, directory: directory) }
        loading = task
        let result = await task.value
        // Пока читали, пришла новая версия (refreshIfDue) — прочитанный граф
        // уже старый: в память его не кладём, следующий маршрут соберёт новый
        // (правило 12). Иначе старый граф жил бы до перезапуска.
        guard generation == graphGeneration else { return result }
        loading = nil
        graph = result
        return result
    }

    /// С диска: подпись индекса — заново, sha файла — заново.
    @concurrent
    private static func readGraph(envelope: URL, directory: URL) async -> OfflineRouteGraph? {
        // Файла нет — граф ещё не скачан, это штатно.
        guard let data = try? Data(contentsOf: envelope) else { return nil }
        let manifest: RouteGraphManifest
        do {
            let signed = try JSONDecoder().decode(SignedPayload<RouteGraphManifest>.self, from: data)
            guard case .success(let value) = signed.verify() else {
                Log.route.error("граф трасс: подпись индекса на диске не сошлась — без маршрута без сети")
                return nil
            }
            manifest = value
        } catch {
            Log.route.error("граф трасс: индекс на диске не читается — \(error.localizedDescription, privacy: .public)")
            return nil
        }
        guard let file = manifest.usableFile,
              // Итог — одна строка журнала ниже: «файл не сошёлся с индексом».
              let bytes = try? Data(contentsOf: directory.appendingPathComponent(file.name)),
              bytes.count == file.bytes, RoadTiles.sha256Hex(of: bytes) == file.sha256,
              let lines = RoadTiles.decodeTile(bytes) else {
            Log.route.error("граф трасс: файл не сошёлся с индексом — без маршрута без сети")
            return nil
        }
        var graph = OfflineRouteGraph.build(lines)
        if let extra = manifest.landmarksFile {
            graph.landmarks = readLandmarks(extra, directory: directory, graph: graph)
        }
        Log.route.notice("граф трасс: \(graph.nodeCount, privacy: .public) узлов, ориентиров \(graph.landmarks?.count ?? 0, privacy: .public)")
        return graph
    }

    /// Ориентиры не сошлись — маршрут всё равно строится, прежним A*.
    nonisolated private static func readLandmarks(_ file: RouteGraphManifest.File, directory: URL,
                                                  graph: OfflineRouteGraph) -> OfflineLandmarks? {
        let bytes: Data
        do {
            bytes = try Data(contentsOf: directory.appendingPathComponent(file.name))
        } catch {
            Log.route.error("граф трасс: файла ориентиров нет — \(error.localizedDescription, privacy: .public)")
            return nil
        }
        guard bytes.count == file.bytes, RoadTiles.sha256Hex(of: bytes) == file.sha256 else {
            Log.route.error("граф трасс: ориентиры не сошлись с индексом — поиск без них")
            return nil
        }
        do {
            return try OfflineLandmarks.decode(bytes, graph: graph)
        } catch {
            Log.route.error("граф трасс: ориентиры не к этому графу (\(String(describing: error), privacy: .public)) — поиск без них")
            return nil
        }
    }

    // MARK: - Скачивание

    /// Граф на телефоне (лежит его индекс). Подпись здесь не проверяется: это
    /// вопрос «качать ли», а не «верить ли» — верит чтение (readGraph).
    var hasGraph: Bool { FileManager.default.fileExists(atPath: envelopeURL.path) }

    /// Размер графа по проверенному индексу сервера, пока самого файла на
    /// телефоне нет (загрузка сорвалась). nil — граф есть или сервер его не
    /// публикует: предлагать скачать нечего.
    private(set) var pendingBytes: Int?
    private var lastMissingCheck = Date.distantPast

    /// Длинный маршрут, а графа нет (19.3): проверить индекс сейчас, а не
    /// через неделю — неудачная первая попытка иначе оставляла без маршрута
    /// без сети ровно перед дальней дорогой. Правило загрузки прежнее:
    /// первый файл — любой связью. Повтор — не чаще
    /// `offlineGraphMissingRecheckSeconds`; `force` — согласие водителя
    /// («Скачать карту по пути»). Ответ — `pendingBytes`.
    @discardableResult
    func ensureGraph(force: Bool = false, now: Date = Date()) async -> Int? {
        guard !hasGraph else {
            pendingBytes = nil
            return nil
        }
        guard force || now.timeIntervalSince(lastMissingCheck) >= AppConfig.offlineGraphMissingRecheckSeconds
        else { return pendingBytes }
        lastMissingCheck = now
        lastIndexCheck = .distantPast
        await refreshIfDue(now: now)
        if hasGraph { pendingBytes = nil }
        return pendingBytes
    }

    /// Раз в неделю: подписанный индекс; новый файл — скачать, сверить,
    /// положить рядом и только потом индекс.
    /// Пора ли за индексом графа (без сети) — те же сроки и «обновление не
    /// по сотовой». Спрашивает планировщик сети (NetScheduler, 36B).
    func isDue(now: Date = Date()) -> Bool {
        guard now.timeIntervalSince(lastIndexCheck) >= AppConfig.offlineGraphIndexInterval,
              network?.isOnline ?? true else { return false }
        // Обновление — не по сотовой; первый файл — любой связью.
        if FileManager.default.fileExists(atPath: envelopeURL.path), network?.isExpensive ?? true { return false }
        return true
    }

    func refreshIfDue(now: Date = Date()) async {
        guard isDue(now: now) else { return }
        let haveGraph = FileManager.default.fileExists(atPath: envelopeURL.path)
        lastIndexCheck = now
        do {
            let raw = try await api.getData(Self.indexPath, cachePolicy: .reloadIgnoringLocalCacheData)
            let signed = try JSONDecoder().decode(SignedPayload<RouteGraphManifest>.self, from: raw)
            guard case .success(let manifest) = signed.verify(), let file = manifest.usableFile else {
                Log.route.error("граф трасс: индекс сервера не прошёл проверку — не применяем")
                return
            }
            if !haveGraph { pendingBytes = file.bytes }
            for wanted in [file] + [manifest.landmarksFile].compactMap({ $0 }) {
                let target = directory.appendingPathComponent(wanted.name)
                guard !FileManager.default.fileExists(atPath: target.path) else { continue }
                let data = try await api.getData("routes/" + wanted.name)
                guard data.count == wanted.bytes, RoadTiles.sha256Hex(of: data) == wanted.sha256 else {
                    Log.route.error("граф трасс: файл \(wanted.name, privacy: .public) не сошёлся с индексом — не применяем")
                    return
                }
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                try data.write(to: target, options: .atomic)
            }
            try raw.write(to: envelopeURL, options: .atomic)
            pendingBytes = nil
            removeStale(keeping: Set([file.name] + [manifest.landmarksFile?.name].compactMap { $0 }))
            graph = nil   // следующий маршрут без сети соберёт новый
            loading = nil
            graphGeneration += 1
            Log.route.notice("граф трасс: версия \(manifest.version, privacy: .public)")
        } catch {
            Log.route.notice("граф трасс: индекс не получен — \(error.localizedDescription, privacy: .public)")
        }
    }

    private func removeStale(keeping names: Set<String>) {
        // Каталога нет — чистить нечего.
        let present = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
        for stale in present where stale.hasPrefix("route_graph.") && !names.contains(stale) {
            do {
                try FileManager.default.removeItem(at: directory.appendingPathComponent(stale))
            } catch {
                Log.route.error("граф трасс: старый файл не удалён — \(error.localizedDescription, privacy: .public)")
            }
        }
    }
}
