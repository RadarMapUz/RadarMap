//
//  RoadNetworkService.swift
//  RadarMap
//
//  Дорожные тайлы для схемы приборки: подписанный индекс + ленивые тайлы.
//
//  Устройство повторяет остальные молча применяемые данные (правило 19):
//  индекс — SignedPayload, проверяется ДО разбора и на каждой загрузке с
//  диска (файл на диске — такие же чужие байты, как файл из сети); каждый
//  тайл сверяется с sha256 из индекса и при несходстве отбрасывается,
//  а не «спасается». Любая неисправность даёт пустой источник — тогда
//  `vehicleNetwork` отдаёт линии индекса лимитов (FallbackRoadNetwork).
//
//  Ленивость: телефон возит окрестность 3×3 тайла улиц, а не страну.
//  ensureCoverage зовётся на фиксах поездки и с подключённой машиной
//  (AppEnvironment.onAcceptedFix) — скачивание только недостающих тайлов,
//  медианный тайл улиц ~2 КБ.
//

import CoreLocation
import Foundation
import Observation
import os

@MainActor
@Observable
final class RoadNetworkService {

    /// Снос — БЕЗ прыжка на актор, и это не стиль, а обход живого бага рантайма.
    ///
    /// SWIFT_DEFAULT_ACTOR_ISOLATION = MainActor синтезирует isolated deinit
    /// каждому @MainActor-классу, даже когда своего deinit нет. Такой deinit
    /// уходит в swift_task_deinitOnExecutor, тот в синхронном кадре главного
    /// потока (текущей Task нет) заводит TaskLocal::StopLookupScope, а
    /// MarkerItem::create в рантайме iOS 26 берёт память у task-аллокатора
    /// БЕЗУСЛОВНО — при task == nullptr это статический слэб внутри
    /// libswift_Concurrency. Item::destroy потом зовёт free() по этому
    /// указателю: «pointer being freed was not allocated» → SIGABRT.
    ///
    /// Условия сходятся ровно там, где SwiftUI сносит вью с @State-моделью
    /// внутри GraphHost.runTransaction: там жива task-local привязка. В ветке
    /// main рантайма баг уже исправлен; до выхода такой iOS помогает одно —
    /// не синтезировать isolated deinit вовсе.
    nonisolated deinit {}
    /// Растёт при каждой смене снимка сети — по нему схема пересобирает растр.
    private(set) var revision = 0
    /// Сколько файлов окрестности ещё не приехало. Ноль — карта на экране
    /// полная. Наружу это нужно ровно затем, чтобы честно сказать «карта
    /// загружается» вместо пустой земли, которую читают как поломку.
    private(set) var pending = 0
    /// Снимок загруженных тайлов под кэшем окрестности. Пустой, пока тайлы
    /// не приехали, — вызывающий обязан держать фолбэк, а не пустоту.
    private(set) var network: any RoadNetworkSource = EmptyRoadNetwork()
    /// Запасной источник, пока тайлов улиц нет (первый запуск, нет сети,
    /// новая окрестность): индекс лимитов. Ставит AppEnvironment.
    @ObservationIgnored var fallbackSource: (() -> (any RoadNetworkSource)?)?
    /// Проезжие оси вокруг точки: тайлы, где они есть, иначе индекс лимитов.
    /// Для схемы развязки в машине (рисуется — дублей быть не должно).
    var vehicleNetwork: any RoadNetworkSource {
        FallbackRoadNetwork(primary: network, fallback: fallbackSource?() ?? EmptyRoadNetwork())
    }
    /// Для посадки отметки «Радар!»: тайлы И индекс лимитов вместе (см.
    /// UnionRoadNetwork — дворов в тайлах улиц нет).
    var reportNetwork: any RoadNetworkSource {
        UnionRoadNetwork(sources: [network, fallbackSource?() ?? EmptyRoadNetwork()])
    }
    /// Только улицы: костяк района, местность, точки и названия рисовала схема
    /// приборки (удалена 11.10, её разбор вычищен 19.10), а посадке отметки и
    /// схеме развязки нужны оси улиц.
    private static let wantedSets: Swift.Set<RoadTiles.Set> = [.streets]


    @ObservationIgnored private var index: RoadTiles.Index?
    /// Распакованные тайлы в памяти (только окрестность — см. eviction).
    @ObservationIgnored private var loaded: [String: [RoadLine]] = [:]
    /// Битые или отсутствующие на сервере — не долбим по кругу до нового индекса.
    @ObservationIgnored private var broken: Set<String> = []
    @ObservationIgnored private var downloading: Set<String> = []
    /// Тайлы, которые не пришли по сети: до какого времени не просить и пауза.
    @ObservationIgnored private var retryAfter: [String: (until: Date, delay: TimeInterval)] = [:]
    /// Очередь закачки: что ещё не отдано соединениям. Порядок значимый —
    /// ближние кольца и важные наборы впереди (см. coverageKeys).
    @ObservationIgnored private var queue: [String] = []
    /// Радиус покрытия прошлой проверки, в тайлах. Гейт обязан пропустить
    /// проверку, когда охват ВЫРОС: иначе отодвинутый вид ждал бы, пока
    /// машина проедет полтайла, — а она стоит.
    @ObservationIgnored private var lastSteps = 0
    /// Когда собирали снимок в прошлый раз: пересборка на каждый долетевший
    /// тайл стоила бы девяносто девять пересборок на одну окрестность.
    @ObservationIgnored private var lastSnapshotAt = Date.distantPast
    @ObservationIgnored private var snapshotKeys: Set<String> = []
    /// Номер последней заказанной сборки сети: применяется только её ответ.
    @ObservationIgnored private var networkGeneration = 0
    @ObservationIgnored private var started = false
    /// Когда индекс последний раз перепроверялся из-за несошедшегося тайла.
    @ObservationIgnored private var staleIndexCheckAt: Date?
    /// Где проверяли покрытие в прошлый раз (гейт ensureCoverage).
    @ObservationIgnored private var lastEnsureAt: CLLocationCoordinate2D?
    /// Один клиент на сервис: новый APIClient — это новый URLSession без
    /// keep-alive, т.е. свежее TCP+TLS-рукопожатие на каждый тайл к тому же
    /// хосту, и никем не закрываемая сессия следом.
    @ObservationIgnored private let api = APIClient(timeout: 30)

    private var directory: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("roads", isDirectory: true)
    }
    private var indexURL: URL {
        directory.appendingPathComponent(indexVersion >= RoadTiles.formatVersionV2
                                         ? "roads_index_v2.json" : "roads_index.json")
    }
    /// Версия действующего индекса. Старый формат остаётся рабочим: сервер
    /// публикует оба, пока в проде есть сборки, знающие только его.
    /// Монитор сети — слабо, как у отметок: тайлы обязаны отдаваться с диска и
    /// когда монитора нет вовсе.
    @ObservationIgnored weak var connectivity: NetworkMonitor?

    @ObservationIgnored private var indexVersion = RoadTiles.formatVersionV2

    // MARK: - Старт и индекс

    /// Вызывается при старте приложения: локальный индекс сразу, сервер — раз
    /// в неделю (дорожная сеть меняется медленнее камер).
    func start() {
        guard !started else { return }
        started = true
        excludeFromBackup()
        Task {
            await loadLocalIndex()
            localLoaded = true
            await loadCountry()
            await refreshIndexIfNeeded()
        }
    }

    /// Локальный индекс прочитан: до этого «индекса нет» не значит «пора качать».
    @ObservationIgnored private var localLoaded = false
    @ObservationIgnored private var indexChecking = false

    /// Пора ли спросить сервер об индексе (без сети): нет индекса или прошли
    /// сутки (с 14.12; были трое). Спрашивает планировщик сети (NetScheduler, 36B).
    var isIndexCheckDue: Bool {
        guard localLoaded, !indexChecking else { return false }
        let deadline = Date().timeIntervalSince1970 - AppConfig.roadsIndexRecheckSeconds
        return index == nil || Storage.double(.roadsIndexLastCheck) < deadline
    }

    /// Проверка индекса по сроку — та же подпись, те же sha.
    func refreshIfDue() async {
        guard isIndexCheckDue else { return }
        await refreshIndexIfNeeded()
    }

    /// Тайлы — ВНЕ резервной копии, и это не гигиена, а правило платформы.
    ///
    /// В папке лежит до 347 МБ (столько весит вся страна по подписанному
    /// индексу), и всё это скачано с нашего же сервера: восстановимое
    /// содержимое в iCloud-копии пользователя. Apple такое отдельно запрещает
    /// в Data Storage Guidelines — а расплачивается за это человек, у которого
    /// копия перестала влезать в бесплатные пять гигабайт.
    ///
    /// Ставится на ПАПКУ и на старте: флаг наследуется файлами, созданными
    /// внутри, и один вызов закрывает вопрос для всех тайлов сразу — включая
    /// те, что уже лежат с прошлых версий.
    private func excludeFromBackup() {
        var url = directory
        do {
            try FileManager.default.createDirectory(at: url,
                                                    withIntermediateDirectories: true)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try url.setResourceValues(values)
        } catch {
            Log.route.error("папка тайлов не исключена из копии: \(error.localizedDescription, privacy: .public)")
        }
    }

    private func loadLocalIndex() async {
        // Сперва новый формат, потом старый: если на диске лежат оба, работать
        // надо по новому.
        for version in [RoadTiles.formatVersionV2, RoadTiles.formatVersion] {
            indexVersion = version
            let url = indexURL
            let loaded = await Task.detached(priority: .utility) { () -> RoadTiles.Index? in
                // Файла нет — первый запуск; битый отсеет подпись ниже.
                guard let data = try? Data(contentsOf: url),
                      let envelope = try? JSONDecoder().decode(
                          SignedPayload<RoadTiles.Index>.self, from: data)
                else { return nil }
                return envelope.verified()
            }.value
            if let loaded, loaded.version == version {
                index = loaded
                return
            }
        }
        indexVersion = RoadTiles.formatVersionV2
    }

    /// Перепроверять ли индекс после тайла, не сошедшегося с ним по sha.
    ///
    /// Несошедшийся тайл почти всегда значит, что набор перевыложен, а у
    /// телефона индекс прошлой публикации: подпись индекса верна, хэши в нём
    /// старые. Ждать плановой проверки — значит несколько дней показывать
    /// пустую схему. Подменённый тайл при этом так и остаётся битым: свежий
    /// индекс его не оправдает, а повтор не чаще `interval`.
    nonisolated static func shouldRecheckIndex(lastCheck: Date?, now: Date,
                                               interval: TimeInterval = AppConfig.roadsStaleIndexRecheck) -> Bool {
        guard let lastCheck else { return true }
        return now.timeIntervalSince(lastCheck) >= interval
    }

    private func recheckIndexAfterStaleTile() async {
        let now = Date()
        guard Self.shouldRecheckIndex(lastCheck: staleIndexCheckAt, now: now) else { return }
        staleIndexCheckAt = now
        Log.route.notice("тайл дорог не сошёлся с индексом — перепроверяю индекс")
        await refreshIndexIfNeeded(force: true)
    }

    /// Отпечаток индекса, записанный вместе с файлом, — только для того же имени.
    nonisolated static func storedETag(for name: String) -> String? {
        guard let stored = Storage.string(.roadsIndexETag), stored.hasPrefix(name + "|") else { return nil }
        return String(stored.dropFirst(name.count + 1))
    }

    private func refreshIndexIfNeeded(force: Bool = false) async {
        // Раз в сутки (решение владельца 14.12; до этого трое суток, а раньше
        // семь): правка модератора доходит до карты на следующий день. Дёшево,
        // потому что запрос условный — индекс не менялся, сервер отвечает 304
        // без тела, и качаются только изменившиеся файлы.
        let lastCheck = Storage.double(.roadsIndexLastCheck)
        let deadline = Date().timeIntervalSince1970 - AppConfig.roadsIndexRecheckSeconds
        guard force || index == nil || lastCheck < deadline else { return }
        indexChecking = true
        defer { indexChecking = false }

        // Недельная фоновая проверка: сбой сети не критичен, попробуем позже.
        // Новый формат спрашиваем первым; сервер отдаёт оба, пока в проде есть
        // сборки, знающие только старый.
        var payload: Data?
        var freshETag: String?
        for version in [RoadTiles.formatVersionV2, RoadTiles.formatVersion] {
            indexVersion = version
            let name = version >= RoadTiles.formatVersionV2
                ? "roads_index_v2.json" : "roads_index.json"
            // Сбой сети APIClient уже записал сам; пробуем индекс другого формата.
            // Отпечаток прошлого ответа — только при индексе в памяти: без него
            // тело нужно в любом случае.
            let known = index == nil ? nil : Self.storedETag(for: name)
            let answer: (data: Data, etag: String?)?
            do {
                answer = try await api.getRawIfChanged(name, etag: known)
            } catch {
                continue
            }
            if let answer {
                payload = answer.data
                freshETag = answer.etag.map { "\(name)|\($0)" }
                break
            }
            // 304: индекс не менялся — проверка состоялась, качать нечего.
            Storage.set(Date().timeIntervalSince1970, for: .roadsIndexLastCheck)
            Log.route.debug("индекс дорог не менялся (304)")
            return
        }
        guard let data = payload else { return }
        let expectedVersion = indexVersion

        let url = indexURL, directory = self.directory
        let fresh = await Task.detached(priority: .utility) { () -> RoadTiles.Index? in
            // Не прошёл — nil, и строка журнала ниже, после задачи.
            guard let envelope = try? JSONDecoder().decode(
                      SignedPayload<RoadTiles.Index>.self, from: data),
                  let value = envelope.verified(),
                  value.version == expectedVersion else { return nil }
            do {
                try FileManager.default.createDirectory(at: directory,
                                                        withIntermediateDirectories: true)
                try data.write(to: url, options: .atomic)
            } catch {
                // Индекс уже в памяти — без кэша просто перекачаем через неделю.
                Log.route.error("индекс дорог не записался: \(error.localizedDescription, privacy: .public)")
            }
            return value
        }.value
        guard let fresh else {
            Log.route.error("индекс дорог с сервера не прошёл проверку подписи или версии — остаёмся на прежнем")
            return
        }
        let replacing = index != nil && index != fresh
        index = fresh
        if let freshETag { Storage.set(freshETag, for: .roadsIndexETag) } else { Storage.remove(.roadsIndexETag) }
        // Новый индекс — новый набор тайлов; проверить покрытие заново, не
        // дожидаясь, пока машина отъедет на километр.
        lastEnsureAt = nil
        Storage.set(Date().timeIntervalSince1970, for: .roadsIndexLastCheck)
        if replacing {
            // Хэши могли смениться — всё загруженное перечитается и переверится.
            loaded.removeAll()
            broken.removeAll()
            retryAfter.removeAll()
            snapshotKeys.removeAll()
            country = nil
            countryAsked = false
        }
        collectGarbage(keeping: fresh)
        await loadCountry()
    }

    /// Убрать с диска файлы, которых больше нет в индексе.
    ///
    /// Раньше это была гигиена, теперь необходимость: смена сетки с 0.5° на
    /// 0.05° делает мусором ВСЕ старые тайлы разом — до двадцати четырёх
    /// мегабайт, которые никто никогда больше не прочитает и которые не
    /// исчезнут сами. Индекс подписан и знает полный состав набора, так что
    /// «нет в индексе» — это надёжный признак, а не догадка.
    private func collectGarbage(keeping index: RoadTiles.Index) {
        let directory = self.directory
        let live = Set(index.tiles.keys.map {
            RoadTiles.fileName(key: $0, version: index.version)
        })
        Task.detached(priority: .background) {
            let manager = FileManager.default
            // Каталога нет — чистить нечего.
            guard let names = try? manager.contentsOfDirectory(atPath: directory.path)
            else { return }
            var removed = 0
            for name in names where name.hasPrefix("tile_") || name.hasPrefix("road2_") {
                guard !live.contains(name) else { continue }
                // Чистка мусора: не удалился — уберётся при следующем индексе.
                try? manager.removeItem(at: directory.appendingPathComponent(name))
                removed += 1
            }
            if removed > 0 {
                Log.route.notice("тайлы дорог вне индекса удалены: \(removed, privacy: .public)")
            }
        }
    }

    // MARK: - Ленивое покрытие

    /// Обеспечить тайлы вокруг точки (3×3). Дёргается тиком приборки: дёшево,
    /// когда всё на месте; скачивает только недостающее.
    func ensureCoverage(around coordinate: CLLocationCoordinate2D,
                        radiusMeters: Double = 0) {
        guard let index else { return }
        let steps = RoadTiles.steps(forRadius: radiusMeters,
                                    tileDegrees: index.tileDegrees,
                                    latitude: coordinate.latitude)
        // Гейт: состав окрестности меняется раз в десятки минут, а тик
        // приборки дёргает нас каждую секунду. Порог — доля СТОРОНЫ ТАЙЛА, а
        // не круглый километр: сетка сменилась с 0,5° на 0,05°, и километр из
        // «шестидесятой доли тайла» превратился в его пятую часть — то есть в
        // полосу, которую можно проехать, оставшись без покрытия.
        //
        // Условия «есть снимок» тут намеренно НЕТ: там, где под машиной
        // тайлов нет вовсе (сеть молчала, sha не сошлась), snapshotKeys
        // остаётся пустым — и гейт, зависящий от него, не срабатывал бы
        // никогда, то есть ровно в самом плохом случае мы бы и работали
        // каждую секунду. Пересборку снимка после долетевшего тайла даёт
        // finish(), он же сбрасывает lastEnsureAt.
        let gate = index.tileDegrees * 111_320.0 * 0.15
        if let last = lastEnsureAt, steps <= lastSteps,
           downloading.isEmpty, queue.isEmpty,
           GeoMath.fastDistance(last.latitude, last.longitude,
                                coordinate.latitude, coordinate.longitude) < gate {
            return
        }
        lastEnsureAt = coordinate
        lastSteps = steps
        // Тайлы, которых нет в подписанном индексе, не существуют и не
        // запрашиваются: индекс — единственный источник правды о наборе.
        let ordered = coverageKeys(around: coordinate, index: index, steps: steps)
        let wanted = Set(ordered)

        // Очередь, а не залп. Раньше каждый недостающий файл уходил в сеть
        // своей Task немедленно: в центре Ташкента это до девяноста девяти
        // одновременных запросов и 13,86 МБ — сотовый канал делится на всех,
        // и первый нужный тайл приезжал последним.
        let now = Date()
        queue = ordered.filter { !isLoaded($0) && !broken.contains($0)
                                 && !downloading.contains($0) && !isCoolingDown($0, at: now) }
        pending = queue.count + downloading.count
        pump(index: index)

        // Снимок пересобирается, когда состав окрестности изменился и всё,
        // что можно было получить, получено.
        let ready = wanted.filter { isLoaded($0) }
        if queue.isEmpty, downloading.isEmpty, ready != snapshotKeys {
            rebuildSnapshot(keys: ready)
        }
    }

    /// Сколько соединений держим разом.
    ///
    /// Шесть — не подобранное число, а то же, что держит любой браузер на
    /// хост, и по той же причине: на сотовом канале семнадцатый запрос не
    /// ускоряет первый, он его замедляет. Тайл нужен ЦЕЛИКОМ, чтобы сойтись
    /// по sha, поэтому половина каждого из девяноста девяти файлов не рисует
    /// ничего, а шесть законченных рисуют шесть тайлов.
    private static let maxInFlight = 6

    /// Занять свободные соединения следующими тайлами очереди.
    private func pump(index: RoadTiles.Index) {
        while downloading.count < Self.maxInFlight, !queue.isEmpty {
            let key = queue.removeFirst()
            guard !isLoaded(key), !broken.contains(key),
                  !downloading.contains(key), !isCoolingDown(key, at: Date()),
                  let expected = index.tiles[key]
            else { continue }
            downloading.insert(key)
            Task { await load(key: key, expected: expected) }
        }
        pending = queue.count + downloading.count
    }

    /// Какие файлы нужны вокруг точки.
    ///
    /// В старом формате это девять тайлов окрестности. В новом у каждого тайла
    /// три набора, и берём мы не все: костяк и улицы нужны всегда, дворовые
    /// проезды — только когда схема их показывает. Половина всех дорог
    /// перестаёт ехать на телефон ради случая, который наступает под конец
    /// поездки.
    private func coverageKeys(around coordinate: CLLocationCoordinate2D,
                              index: RoadTiles.Index, steps: Int) -> [String] {
        let tiles = RoadTiles.coverage(of: coordinate,
                                       tileDegrees: index.tileDegrees, steps: steps)
        guard index.version >= RoadTiles.formatVersionV2 else {
            return tiles.filter { index.tiles[$0] != nil }
        }
        // Порядок двойной: сперва кольцо (тайл под машиной раньше угла
        // окрестности), внутри тайла — набор по loadRank. Так первым на экране
        // появляется костяк того места, где мы стоим, а не дома соседнего
        // района.
        let sets = Self.wantedSets.sorted { $0.loadRank < $1.loadRank }
        return tiles.flatMap { tile in
            sets.map { RoadTiles.setKey(tile, $0) }
        }.filter { index.tiles[$0] != nil }
    }

    /// Тайл: сперва диск, затем сеть; в обоих случаях sha256 сверяется с
    /// подписанным индексом, несходство — «тайла нет», не «сойдёт и так».
    private func load(key: String, expected: RoadTiles.Index.TileMeta) async {
        // Соединение освободилось — занимаем его следующим тайлом очереди.
        // Без этого очередь встала бы после первых шести файлов: никто не
        // спрашивал бы её до следующего ensureCoverage, то есть до километра
        // пути или до смены охвата.
        defer {
            downloading.remove(key)
            if let index { pump(index: index) } else { pending = queue.count }
        }
        let fileURL = directory.appendingPathComponent(
            RoadTiles.fileName(key: key, version: indexVersion))

        let fromDisk = await Task.detached(priority: .utility) { () -> [RoadLine]? in
            // Нет файла или sha не тот — промах кэша, тайл скачаем заново.
            guard let data = try? Data(contentsOf: fileURL),
                  RoadTiles.sha256Hex(of: data) == expected.sha256 else { return nil }
            return RoadTiles.decodeTile(data)
        }.value
        if let fromDisk {
            // Снять с полёта ДО finish, а не в defer на выходе: finish
            // собирает снимок только когда полёт пуст, а defer срабатывает
            // позже него — то есть на последнем тайле пачки снимок не
            // собирался никогда.
            downloading.remove(key)
            finish(key: key, lines: fromDisk)
            return
        }

        // Связи нет — в сеть не идём вовсе.
        //
        // Комментарий ниже («попробуем при следующем ensureCoverage») описывал
        // правильное поведение при ОДИНОЧНОЙ ошибке, но на дороге без покрытия
        // оборачивался другим: десятки непокрытых тайлов пробовались заново на
        // каждом тике приборки, по шесть соединений разом, час за часом. Это
        // ровно та дорога между городами, ради которой заведён NetworkMonitor.
        // Диск при этом читается как читался — кэш работает и без сети.
        guard connectivity?.isOnline ?? true else { return }
        // Сервер известно лежит — не стучимся, пауза как у отказа.
        guard !ServerHealth.isDown else {
            coolDown(key)
            return
        }
        // Сбой сети APIClient уже записал сам.
        guard let data = try? await api.getData(
            "roads/" + RoadTiles.fileName(key: key, version: indexVersion)) else {
            // Одиночная ошибка — не приговор, но и не повод просить снова на
            // следующем фиксе: пауза с удвоением.
            coolDown(key)
            return
        }
        let directory = self.directory
        // Причина отказа нужна: sha — признак устаревшего индекса (лечится
        // его перепроверкой), формат — битый файл (не лечится ничем).
        let (decoded, shaMatches) = await Task.detached(priority: .utility) { () -> ([RoadLine]?, Bool) in
            guard RoadTiles.sha256Hex(of: data) == expected.sha256 else { return (nil, false) }
            guard let value = RoadTiles.decodeTile(data) else { return (nil, true) }
            do {
                try FileManager.default.createDirectory(at: directory,
                                                        withIntermediateDirectories: true)
                try data.write(to: fileURL, options: .atomic)
            } catch {
                Log.route.error("тайл дорог не записался: \(error.localizedDescription, privacy: .public)")
            }
            return (value, true)
        }.value
        guard let decoded else {
            broken.insert(key)
            Log.route.error("тайл дорог \(key, privacy: .public) не сошёлся по \(shaMatches ? "формату" : "sha", privacy: .public) — отброшен")
            if !shaMatches { Task { await recheckIndexAfterStaleTile() } }
            return
        }
        downloading.remove(key)
        finish(key: key, lines: decoded)
    }

    // MARK: - Адреса

    /// Файл адресов города: с диска, иначе с сервера, и в обоих случаях sha256
    /// сверяется с подписанным индексом.
    ///
    /// Отдельным входом, а не через покрытие: адреса не окрестность. Их просят
    /// один раз на город и по имени клетки, а не по рамке экрана, поэтому
    /// ensureCoverage о них ничего не знает и знать не должен.
    ///
    /// nil — «адресов нет»: индекс их не знает, сеть не ответила или файл не
    /// сошёлся по подписи. Честный пустой ответ здесь лучше половины списка:
    /// поиск после него уходит к Apple, а не показывает неполный город как
    /// полный.
    ///
    /// Вместе с файлом улиц клетки (7.1): улицы без домов с адресом и
    /// перекрёстки — записями без номера дома. Нет адресов, но есть улицы —
    /// книга из одних улиц; нет файла улиц (старый индекс) — как раньше.
    ///
    /// `allowDownload: false` — только то, что уже на диске (словарь имён
    /// улиц для манёвров: ради имени радио не будим).
    func addressBook(for coordinate: CLLocationCoordinate2D, allowDownload: Bool = true) async -> AddressBook? {
        let book = await cellFile(key: AddressBook.key(for: coordinate), what: "адреса", decode: AddressBook.decode,
                                  allowDownload: allowDownload)
        guard let extras = await cellFile(key: AddressBook.streetsKey(for: coordinate), what: "улицы",
                                          decode: AddressBook.decodeExtras, allowDownload: allowDownload),
              !extras.isEmpty else { return book }
        let base = book ?? AddressBook(addresses: [])
        return await Task.detached(priority: .utility) { base.adding(extras) }.value
    }

    /// Словарь имён улиц (StreetNameBook) по клеткам точек — из файлов
    /// поиска на диске. Собирается один раз на набор клеток, их sha и то, что
    /// из них лежит на диске: перестроение маршрута на ходу файл заново не
    /// читает, а скачанный поиском файл попадает в словарь. nil — файлов нет.
    func streetNameBook(around points: [CLLocationCoordinate2D]) async -> StreetNameBook? {
        var cells: [CLLocationCoordinate2D] = []
        for point in points where !cells.contains(where: { AddressBook.key(for: $0) == AddressBook.key(for: point) }) {
            cells.append(point)
        }
        let keys = cells.flatMap { [AddressBook.key(for: $0), AddressBook.streetsKey(for: $0)] }
        let directory = self.directory, format = indexVersion
        let version = Self.nameBookVersion(keys: keys, sha: { index?.tiles[$0]?.sha256 }, savedAt: { key in
            let url = directory.appendingPathComponent(RoadTiles.fileName(key: key, version: format))
            // Нет файла — nil, и это ответ, а не ошибка.
            return try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
        })
        if let cached = nameBook, cached.version == version { return cached.book }
        var books: [AddressBook] = []
        for cell in cells {
            if let book = await addressBook(for: cell, allowDownload: false) { books.append(book) }
        }
        guard !books.isEmpty else { return nil }
        // Ждёт построение маршрута — приоритет вызывающего, не utility.
        let book = await offMain { StreetNameBook(books) }
        nameBook = (version, book)
        return book
    }

    /// Последний собранный словарь имён и версия его файлов.
    @ObservationIgnored private var nameBook: (version: String, book: StreetNameBook)?

    /// Версия словаря имён: sha файла по индексу и когда он лёг на диск (nil —
    /// файла нет). Только sha мало: файл, которого при сборке не было, после
    /// скачивания в словарь не попадал до смены индекса (ревью 17.12).
    nonisolated static func nameBookVersion(keys: [String], sha: (String) -> String?,
                                            savedAt: (String) -> Date?) -> String {
        keys.map { key in
            "\(key):\(sha(key) ?? "-"):\(savedAt(key).map { String($0.timeIntervalSince1970) } ?? "-")"
        }.joined(separator: "|")
    }

    /// Версия файлов поиска клетки и соседних у границы 0,5° (sha по
    /// подписанному индексу): по ней SearchIndexStore понимает, что собранный
    /// индекс устарел.
    func searchFilesVersion(for coordinate: CLLocationCoordinate2D) -> String {
        let tiles = index?.tiles
        var keys: [String] = []
        for point in AddressBook.borderCoordinates(around: coordinate) {
            keys.append(AddressBook.key(for: point))
            keys.append(AddressBook.streetsKey(for: point))
            keys.append(VenueBook.key(for: point))
        }
        keys.append(VenueBook.countryKey)
        return keys.map { tiles?[$0]?.sha256 ?? "-" }.joined(separator: "|")
    }

    /// Справочник страны сам по себе — поиску вне опубликованной клетки:
    /// «Самарканд» находится и там, где своего файла заведений нет.
    func countryBook() async -> VenueBook? {
        await loadCountry()
        return country
    }

    /// Заведения клетки (АЗС, парковки…) — тем же путём, что адреса.
    ///
    /// Со справочником страны (7.4), если он уже на телефоне: города и
    /// крупные объекты других клеток. Только к существующей клетке — «клетки
    /// нет» для коридора маршрута и вопроса о метане значит «качать», а не
    /// «пусто».
    func venueBook(for coordinate: CLLocationCoordinate2D, allowDownload: Bool = true,
                   includeCountry: Bool = true) async -> VenueBook? {
        let cell = VenueBook.key(for: coordinate)
        if allowDownload, includeCountry { await loadCountry() }
        guard let book = await cellFile(key: cell, what: "заведения", decode: VenueBook.decode,
                                        allowDownload: allowDownload) else { return nil }
        guard includeCountry, let country else { return book }
        return await Task.detached(priority: .utility) { book.adding(country: country, cell: cell) }.value
    }

    /// Справочник страны в памяти: читается один раз на индекс.
    @ObservationIgnored private var country: VenueBook?
    @ObservationIgnored private var countryAsked = false

    /// Забрать справочник страны (с диска, иначе с сервера) — один раз на
    /// индекс: ~70 КБ, без него «Самарканд» без сети не находится.
    func loadCountry() async {
        guard !countryAsked, index != nil else { return }
        countryAsked = true
        country = await cellFile(key: VenueBook.countryKey, what: "справочник страны", decode: VenueBook.decode)
        // Сети не было — попробуем при следующем индексе или запуске поиска.
        if country == nil { countryAsked = false }
    }

    /// Размер файла заведений клетки по подписанному индексу. nil — клетки в
    /// индексе нет (не опубликована) или индекса ещё нет: качать нечего.
    /// Им «По пути» говорит, сколько весит недостающее, до того, как качать.
    func venueCellBytes(for coordinate: CLLocationCoordinate2D) -> Int? {
        guard indexVersion >= RoadTiles.formatVersionV2 else { return nil }
        return index?.tiles[VenueBook.key(for: coordinate)]?.bytes
    }

    /// Положить файл заведений клетки на диск, не разбирая (коридор длинного
    /// маршрута по Wi-Fi, 19.3): sha сверяется так же, разбор — при чтении.
    /// true — файл на телефоне.
    @discardableResult
    func prefetchVenues(for coordinate: CLLocationCoordinate2D) async -> Bool {
        await cellFile(key: VenueBook.key(for: coordinate), what: "заведения",
                       decode: { _ in true }) ?? false
    }

    /// Адреса и заведения скачанной области — чтобы поиск работал без связи
    /// (раньше файл клетки появлялся только после поиска в ней со связью).
    /// Файл на месте — сверится и останется; индекса ещё нет — подождём его.
    func prefetchSearchFiles(at centers: [CLLocationCoordinate2D]) async {
        var waited = 0
        while !localLoaded, waited < 50 {
            await Task.pause(seconds: 0.2)
            waited += 1
        }
        await loadCountry()
        for center in centers {
            guard connectivity?.isOnline ?? true else { return }
            for key in [AddressBook.key(for: center), AddressBook.streetsKey(for: center), VenueBook.key(for: center)] {
                _ = await cellFile(key: key, what: "файл поиска области", decode: { _ in true })
            }
        }
    }

    /// Файл крупной клетки из подписанного индекса: с диска, если sha сошёлся,
    /// иначе с сервера (только со связью) — и на диск. Не сошёлся sha или
    /// формат — клетка помечается битой до следующего индекса.
    private func cellFile<T: Sendable>(key: String, what: StaticString,
                                       decode: @escaping @Sendable (Data) -> T?,
                                       allowDownload: Bool = true) async -> T? {
        guard indexVersion >= RoadTiles.formatVersionV2,
              let expected = index?.tiles[key], !broken.contains(key)
        else { return nil }

        let fileURL = directory.appendingPathComponent(
            RoadTiles.fileName(key: key, version: indexVersion))
        if let fromDisk = await Task.detached(priority: .utility, operation: { () -> T? in
            // Нет файла или sha не тот — промах кэша.
            guard let data = try? Data(contentsOf: fileURL),
                  RoadTiles.sha256Hex(of: data) == expected.sha256 else { return nil }
            return decode(data)
        }).value {
            return fromDisk
        }

        // Только с диска (вопрос о метане на стоянке): ради него радио в
        // поездке не будим — нет файла, нет и вопроса.
        guard allowDownload, connectivity?.isOnline ?? true,
              // Сбой сети APIClient уже записал сам.
              let data = try? await api.getData(
                "roads/" + RoadTiles.fileName(key: key, version: indexVersion))
        else { return nil }
        let directory = self.directory
        let (decoded, shaMatches) = await Task.detached(priority: .utility) { () -> (T?, Bool) in
            guard RoadTiles.sha256Hex(of: data) == expected.sha256 else { return (nil, false) }
            guard let book = decode(data) else { return (nil, true) }
            do {
                try FileManager.default.createDirectory(
                    at: directory, withIntermediateDirectories: true)
                try data.write(to: fileURL, options: .atomic)
            } catch {
                Log.route.error("\(what, privacy: .public) не записались: \(error.localizedDescription, privacy: .public)")
            }
            return (book, true)
        }.value
        if decoded == nil {
            broken.insert(key)
            Log.route.error("\(what, privacy: .public) \(key, privacy: .public) не сошлись по \(shaMatches ? "формату" : "sha", privacy: .public) — отброшены")
            // Тот же признак перевыложенного набора, что у тайлов дорог.
            if !shaMatches { Task { await recheckIndexAfterStaleTile() } }
        }
        return decoded
    }

    /// Тайл уже разобран и лежит в памяти.
    private func isLoaded(_ key: String) -> Bool { loaded[key] != nil }

    /// Сервер вернулся — паузы отказов больше не нужны.
    func serverRecovered() {
        retryAfter.removeAll()
        lastEnsureAt = nil
    }

    private func isCoolingDown(_ key: String, at now: Date) -> Bool {
        guard let entry = retryAfter[key] else { return false }
        return entry.until > now
    }

    private func coolDown(_ key: String) {
        let previous = retryAfter[key]?.delay ?? 0
        let delay = min(max(previous * 2, AppConfig.roadTileRetryMinSeconds), AppConfig.roadTileRetryMaxSeconds)
        retryAfter[key] = (Date().addingTimeInterval(delay), delay)
    }

    private func finish(key: String, lines: [RoadLine]) {
        retryAfter[key] = nil
        loaded[key] = lines
        // Состав окрестности изменился — следующий тик обязан пройти гейт,
        // иначе новый тайл ждал бы километра пути.
        lastEnsureAt = nil
        // Снимок собирается ПО МЕРЕ ПРИЛЁТА, а не когда долетит вся пачка.
        //
        // Ждали всю: `guard downloading.isEmpty else { return }`. В центре
        // Ташкента пачка — это 13,86 МБ и до девяноста девяти файлов, и до
        // последнего дома на экране не было НИ ОДНОЙ дороги, только земля.
        // Ровно это и называют словами «карта не рисует остальное место»:
        // данные уже на телефоне, а показать их некому.
        //
        // Порог по ВРЕМЕНИ, а не по числу тайлов: пересборка стоит одинаково,
        // сколько бы тайлов ни прибавилось, и на быстром Wi-Fi без порога мы
        // заплатили бы её девяносто девять раз подряд.
        let last = downloading.isEmpty && queue.isEmpty
        let now = Date()
        guard last || now.timeIntervalSince(lastSnapshotAt) >= Self.snapshotThrottle
        else { return }
        lastSnapshotAt = now
        // Выселение — только на ПОСЛЕДНЕМ проходе. На промежуточных «ключи
        // снимка» это половина окрестности, и выселение по ним выбросило бы
        // из памяти тайлы, которые уже приехали и вот-вот понадобятся.
        rebuildSnapshot(keys: Set(loaded.keys), evict: last)
    }

    /// Не чаще этого собираем снимок во время закачки пачки.
    private static let snapshotThrottle: TimeInterval = 0.5

    private func rebuildSnapshot(keys: Set<String>, evict: Bool = true) {
        // Дальние тайлы — вон из памяти (файлы остаются на диске). Порог — от
        // размера окрестности плюс запас: разворот через границу тайла не
        // должен перечитывать файлы с диска заново.
        if evict, loaded.count > keys.count + 9 {
            for key in loaded.keys where !keys.contains(key) {
                loaded.removeValue(forKey: key)
            }
        }
        snapshotKeys = keys
        let tiles = keys.compactMap { loaded[$0] }
        // Поколение: сборка идёт в фоне, и две подряд (машина пересекла край
        // клетки дважды) могли закончиться в обратном порядке — поздний ответ
        // по старым клеткам затирал свежую сеть.
        networkGeneration &+= 1
        let generation = networkGeneration
        Task.detached(priority: .utility) { [tiles] in
            let near = TileRoadNetwork.build(tiles)
            await MainActor.run {
                guard self.networkGeneration == generation else { return }
                self.network = CachedRoadNetwork(near)
                self.revision += 1
                Log.route.info("сеть дорог: \(near.lines.count) линий")
            }
        }
    }
}
