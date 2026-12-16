//
//  HotspotService.swift
//  RadarMap
//
//  Загрузка горячих точек треног: подписанный hotspots.json рядом с
//  version.json, раз в неделю. Список меняется медленно — кластеры копятся
//  месяцами, — и ежедневный запрос ради него был бы расходом батареи без
//  пользы.
//
//  Fail closed, как и всё, что применяется без участия пользователя: нет
//  подписи, чужой ключ, испорченный JSON, незнакомая версия контракта —
//  живём вообще без подсказок. Подсказка о треноге не стоит того, чтобы
//  доверять неподписанным данным (ARCHITECTURE.md, правило 19).
//
//  Кэш на диске поднимается сразу при старте: подсказки нужны за рулём, а
//  там связи может не быть вовсе.
//

import Foundation
import Observation
import CoreLocation
import os

@MainActor
@Observable
final class HotspotService {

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
    /// Действующий список. До первой удачной загрузки — пусто.
    private(set) var spots: [TripodHotspots.Spot] = []

    /// Своя память о треногах — её места тоже звучат (HotspotAlert.ownPlaceToAnnounce).
    /// Ставит AppEnvironment; nil — говорим только о серверных точках.
    @ObservationIgnored weak var memory: TripodMemoryStore?

    /// Когда водитель слышал «здесь вечером часто стоит тренога» (TripodHabit,
    /// привыкание). Только на телефоне, вне резервной копии.
    @ObservationIgnored private(set) var habitHeard: [TripodHabit.Heard] = []
    /// Места, о которых без превышения молчим; пересчёт раз в сутки или на записи.
    private(set) var habitQuiet: Set<Int64> = []
    @ObservationIgnored private var habitQuietDay: Date?

    @ObservationIgnored private let api = APIClient(timeout: 10)
    @ObservationIgnored private var isRefreshing = false

    private static var cacheURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("hotspots.json")
    }

    nonisolated private static var heardURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("tripod_habit_heard.json")
    }

    init() {
        // Кэш проверяем той же подписью, что и загрузку: файл в Documents
        // доступен из бэкапа и файлового менеджера, так что «своё» на диске
        // ничем не надёжнее пришедшего по сети.
        if let envelope = JSONFile.load(SignedPayload<TripodHotspots>.self,
                                        from: Self.cacheURL, log: Log.network),
           let payload = envelope.verified(), payload.isUsable {
            spots = payload.spots
        }
        let url = Self.heardURL
        let loaded = JSONFile.orderedSync { JSONFile.load([TripodHabit.Heard].self, from: url, log: Log.trips) } ?? []
        habitHeard = TripodHabit.pruned(loaded, now: Date())
        recomputeQuiet(now: Date())
    }

    /// Места, которые водитель уже знает, — для голоса на тике.
    func habitQuietKeys(now: Date = Date()) -> Set<Int64> {
        if habitQuietDay != Calendar.current.startOfDay(for: now) { recomputeQuiet(now: now) }
        return habitQuiet
    }

    private func recomputeQuiet(now: Date) {
        habitQuietDay = Calendar.current.startOfDay(for: now)
        let fresh = TripodHabit.quietKeys(habitHeard, now: now)
        if fresh != habitQuiet { habitQuiet = fresh }
    }

    /// Фраза о месте прозвучала.
    func noteHabitHeard(_ key: Int64, at date: Date = Date()) {
        habitHeard = TripodHabit.noted(.init(key: key, at: date), into: habitHeard, now: date)
        recomputeQuiet(now: date)
        saveHeard()
    }

    private func saveHeard() {
        let snapshot = habitHeard
        let url = Self.heardURL
        JSONFile.enqueue(wait: false) {
            guard JSONFile.save(snapshot, to: url, log: Log.trips) else { return }
            var file = url
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            do { try file.setResourceValues(values) } catch {
                Log.trips.error("привычные места треног: не исключены из копии — \(error.localizedDescription, privacy: .public)")
            }
        }
    }

    /// Пора ли проверить (без сети) — раз в неделю. Спрашивает планировщик
    /// сети (NetScheduler, 36B).
    var isCheckDue: Bool {
        guard !isRefreshing else { return false }
        let last = Storage.double(.hotspotsLastCheck)
        return last <= 0 || Date().timeIntervalSince1970 - last >= AppConfig.hotspotRefreshInterval
    }

    /// Тихая проверка — не чаще раза в неделю.
    func refreshIfNeeded() async {
        guard isCheckDue else { return }
        await refresh()
    }

    func refresh() async {
        guard !isRefreshing else { return }
        isRefreshing = true
        defer { isRefreshing = false }
        do {
            let envelope = try await api.get("hotspots.json",
                                             as: SignedPayload<TripodHotspots>.self)
            guard let payload = envelope.verified(), payload.isUsable else {
                // Подпись не сошлась или контракт чужой: НОВЫЙ файл не берём
                // целиком — половина списка хуже пустого. Прежний, проверенный
                // нашим ключом, остаётся, а повтор — через несколько часов, не
                // через неделю (аудит 08.12.2026: сбой на сервере стирал
                // подсказки на семь дней).
                Log.network.error("горячие точки: подпись или контракт не сошлись — остаётся прежний список")
                Storage.set(Date().addingTimeInterval(AppConfig.hotspotBadFileRetry
                                                      - AppConfig.hotspotRefreshInterval).timeIntervalSince1970,
                            for: .hotspotsLastCheck)
                return
            }
            spots = payload.spots
            JSONFile.save(envelope, to: Self.cacheURL, log: Log.network)
            Storage.set(Date().timeIntervalSince1970, for: .hotspotsLastCheck)
            Log.network.info("горячие точки: \(payload.spots.count, privacy: .public)")
        } catch {
            // Сети нет — живём на кэше. Дату проверки не двигаем: попробуем
            // при следующем запуске, а не через неделю.
            Log.network.debug("горячие точки не обновились: \(error.localizedDescription, privacy: .public)")
        }
    }

    #if DEBUG
    /// Скриншот-хук `-demoHotspots`: две точки рядом с водителем. Только в
    /// памяти и без записи на диск — подписанного файла на симуляторе нет, а
    /// подделывать его нельзя даже ради снимка экрана.
    func seedDemo(near coordinate: CLLocationCoordinate2D) {
        spots = [
            TripodHotspots.Spot(lat: coordinate.latitude + 0.0045,
                                lon: coordinate.longitude + 0.0012,
                                n: 7, days: 5, peak: 1),
            TripodHotspots.Spot(lat: coordinate.latitude - 0.0030,
                                lon: coordinate.longitude - 0.0040,
                                n: 4, days: 3, peak: -1),
        ]
    }
    #endif

    /// Настройка выключена — данные не нужны ни в памяти, ни на диске.
    func clear() {
        clearHabit()
        guard !spots.isEmpty else { return }
        spots = []
        JSONFile.remove(at: Self.cacheURL, log: Log.network)
    }

    /// Журнал «слышал» — где и когда проезжали места треног: кусок маршрута.
    /// Стирается всегда целиком, и файл тоже (в нём могли остаться старые записи).
    func clearHabit() {
        habitHeard = []
        habitQuiet = []
        habitQuietDay = nil
        JSONFile.removeOrdered(at: Self.heardURL, log: Log.trips)
    }
}
