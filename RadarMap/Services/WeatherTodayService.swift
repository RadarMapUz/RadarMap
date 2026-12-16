//
//  WeatherTodayService.swift
//  RadarMap
//
//  Погода главного экрана (план 03.12, этап 3): чип у HUD, карточка «Сегодня
//  гололёд» раз в день, одна фраза и баннер в машине при старте поездки.
//
//  Приём — как у погоды на перевалах: пока смотрят или едут, weather/today.json
//  раз в 30 минут с ETag, разбор вне главного потока. Решение — в чистом
//  WeatherToday; здесь живые данные, «уже закрыто сегодня» и «уже сказано».
//  Выключатели — настройка и пульт (`features.weatherToday`). На оповещения о
//  камерах не влияет (ARCHITECTURE.md, правило 20).
//

import CoreLocation
import Foundation
import Observation
import os

@MainActor
@Observable
final class WeatherTodayService {
    nonisolated deinit {}

    /// Баннер в машине при старте поездки — в общей очереди ниже камеры и объезда.
    struct CarBanner: Equatable, Sendable {
        let id: Int
        let title: String
        let detail: String
        let symbol: String
        let until: Date
    }

    /// Что показать сейчас; nil — нет данных, выключено, далеко от точек или протухло.
    private(set) var reading: WeatherToday.Reading?
    private(set) var carBanner: CarBanner?
    /// Карточка в поездке — только первые секунды после старта (потом чип).
    private(set) var tripCardUntil: Date?
    private(set) var isTripActive = false
    private var dismissed: String? = Storage.string(.weatherTodayDismissed)

    @ObservationIgnored private(set) var snapshot: WeatherToday.Snapshot?
    @ObservationIgnored private var etag: String?
    @ObservationIgnored private var fetchedAt = Date.distantPast
    @ObservationIgnored private var failedAt = Date.distantPast
    @ObservationIgnored private var position: CLLocationCoordinate2D?
    @ObservationIgnored private var placedAt: (coordinate: CLLocationCoordinate2D, at: Date)?
    /// Поездка началась, а о явлении ещё не сказали.
    @ObservationIgnored private var tripPendingUntil: Date?
    @ObservationIgnored private var cardTask: Task<Void, Never>?
    @ObservationIgnored private var bannerSerial = 0

    private let api = APIClient()
    private let settings: AppSettings

    /// После каждого приёма (и снятия по выключателю) — пересчёт утреннего
    /// уведомления (Р2); вешает AppEnvironment.
    @ObservationIgnored var onRefreshed: (() -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onRefreshed,
                                               "WeatherTodayService.onRefreshed") }
    }
    @ObservationIgnored var allowedByConfig: () -> Bool = { true }
    @ObservationIgnored var isOnline: () -> Bool = { true }
    /// Сменилось главное явление — снимок виджета (3.7). Вешает AppEnvironment.
    @ObservationIgnored var onHazardChanged: (() -> Void)? {
        didSet { Wiring.assertSingleAssignment(previous: oldValue, current: onHazardChanged,
                                               "WeatherTodayService.onHazardChanged") }
    }

    init(settings: AppSettings) {
        self.settings = settings
    }

    var isEnabled: Bool { settings.weatherToday && allowedByConfig() }

    /// Генерация файла — для «до 10:00» против края прогноза.
    var generated: Date? { snapshot?.generated }

    /// Карточка одной строкой: явление есть, сегодня не закрыто, и не поездка —
    /// или первые секунды поездки.
    var card: WeatherToday.Window? {
        let now = Date()
        guard let main = reading?.main, main.to > now, isHazardFresh(now: now),
              WeatherToday.dismissKey(main, now: now) != dismissed else { return nil }
        if isTripActive { return tripCardUntil == nil ? nil : main }
        return main
    }

    /// Чип: без поездки — всегда, когда есть данные; в поездке — только при явлении.
    var showsChip: Bool {
        let now = Date()
        guard let reading, let generated = snapshot?.generated,
              now.timeIntervalSince(generated) <= AppConfig.weatherTodayTemperatureMaxAge else { return false }
        let hazard = reading.main.map { $0.to > now && isHazardFresh(now: now) } ?? false
        return isTripActive ? hazard : (reading.temperature != nil || hazard)
    }

    /// Явление, пока оно не кончилось и файл свежий, — для дока машины и
    /// виджета (3.6, 3.7): «Понятно» прячет карточку, а не само явление.
    var liveHazard: WeatherToday.Window? {
        let now = Date()
        guard isEnabled, let main = reading?.main, main.to > now, isHazardFresh(now: now) else { return nil }
        return main
    }

    /// Пересчёт идёт по фиксам и загрузкам; на экране без них явление
    /// перепроверяется по часам при каждом показе.
    private func isHazardFresh(now: Date) -> Bool {
        guard let generated = snapshot?.generated else { return false }
        return now.timeIntervalSince(generated) <= AppConfig.weatherTodayHazardMaxAge
    }

    func dismissCard() {
        hideTripCard()
        guard let main = reading?.main else { return }
        let key = WeatherToday.dismissKey(main, now: Date())
        dismissed = key
        Storage.set(key, for: .weatherTodayDismissed)
    }

    /// Тап по чипу с явлением после «Понятно» — карточка снова (без поездки).
    func reopenCard() {
        guard !isTripActive, reading?.main != nil else { return }
        dismissed = nil
        Storage.remove(.weatherTodayDismissed)
    }

    // MARK: - Приём

    var isFetchDue: Bool {
        let next = max(fetchedAt.addingTimeInterval(AppConfig.weatherTodayRefreshInterval),
                       failedAt.addingTimeInterval(AppConfig.weatherTodayRetrySeconds))
        return next <= Date()
    }

    func clearIfDisabled() {
        guard !isEnabled, snapshot != nil || reading != nil || etag != nil else { return }
        forget()
        onRefreshed?()
    }

    private func forget() {
        snapshot = nil
        etag = nil
        setReading(nil)
        hideTripCard()
    }

    func refresh() async {
        let now = Date()
        defer { onRefreshed?() }
        guard isEnabled else {
            forget()
            fetchedAt = now
            return
        }
        guard isOnline() else {
            failedAt = now
            recompute(now: now)
            return
        }
        do {
            guard let fresh = try await Self.fetch(api: api, etag: etag) else {
                fetchedAt = now
                recompute(now: now)
                return
            }
            guard let decoded = fresh.snapshot else {
                // Не тот вид: прежний снимок живёт по своему сроку, повтор — как у сбоя.
                failedAt = now
                Log.network.notice("погода главного экрана: файл не того вида — остаётся прежний")
                return
            }
            fetchedAt = now
            etag = fresh.etag
            snapshot = decoded
            recompute(now: Date())
            let risky = decoded.points.filter { !$0.windows.isEmpty }.count
            Log.network.info("погода главного экрана: точек \(decoded.points.count, privacy: .public), с явлениями \(risky, privacy: .public)")
        } catch {
            failedAt = now
            recompute(now: now)
            Log.network.notice("погода главного экрана не загрузилась: \(error.localizedDescription, privacy: .public)")
        }
    }

    @concurrent
    private static func fetch(api: APIClient, etag: String?) async throws
        -> (snapshot: WeatherToday.Snapshot?, etag: String?)? {
        guard let answer = try await api.getRawIfChanged("weather/today.json", etag: etag) else { return nil }
        return (WeatherToday.decode(answer.data), answer.etag)
    }

    // MARK: - Место

    /// Фикс телефона. Пересчёт — через `weatherTodayReplaceMeters` или
    /// `weatherTodayReplaceSeconds`: точки — города, каждый фикс экрану не нужен.
    func place(_ coordinate: CLLocationCoordinate2D, now: Date = Date()) {
        position = coordinate
        if let placedAt,
           GeoMath.fastDistance(placedAt.coordinate.latitude, placedAt.coordinate.longitude,
                                coordinate.latitude, coordinate.longitude) < AppConfig.weatherTodayReplaceMeters,
           now.timeIntervalSince(placedAt.at) < AppConfig.weatherTodayReplaceSeconds {
            return
        }
        placedAt = (coordinate, now)
        recompute(now: now)
    }

    private func setReading(_ next: WeatherToday.Reading?) {
        guard next != reading else { return }
        let hazardChanged = next?.main != reading?.main
        reading = next
        if hazardChanged { onHazardChanged?() }
    }

    private func recompute(now: Date) {
        guard isEnabled, let snapshot, let position else {
            setReading(nil)
            return
        }
        let next = WeatherToday.reading(snapshot, at: position, now: now)
        setReading(next)
    }

    // MARK: - Поездка

    func tripStarted(now: Date = Date()) {
        isTripActive = true
        tripPendingUntil = now.addingTimeInterval(AppConfig.weatherTodayTripWaitSeconds)
    }

    func tripEnded() {
        isTripActive = false
        tripPendingUntil = nil
        hideTripCard()
    }

    /// Фраза при старте поездки или nil. Пока камера занята — ждём (не дольше
    /// первых минут поездки); сказали — показываем карточку и баннер в машине.
    func tripNotice(cameraBusy: @autoclosure () -> Bool, now: Date = Date()) -> String? {
        guard let until = tripPendingUntil else { return nil }
        guard now <= until else {
            tripPendingUntil = nil
            return nil
        }
        guard isEnabled, isHazardFresh(now: now), let snapshot, let main = reading?.main,
              main.from.timeIntervalSince(now) <= AppConfig.weatherTodaySpeakLeadSeconds else { return nil }
        // Раз в день на вид явления: вторая поездка за день и склейка поездок молчат.
        let spokenKey = WeatherToday.dismissKey(main, now: now)
        guard Storage.string(.weatherTodaySpoken) != spokenKey else {
            tripPendingUntil = nil
            return nil
        }
        if cameraBusy() { return nil }
        tripPendingUntil = nil
        Storage.set(spokenKey, for: .weatherTodaySpoken)
        let shownUntil = now.addingTimeInterval(AppConfig.weatherTodayTripCardSeconds)
        tripCardUntil = shownUntil
        bannerSerial &+= 1
        carBanner = CarBanner(id: bannerSerial, title: main.title(now: now),
                              detail: main.detail(now: now, generated: snapshot.generated),
                              symbol: WeatherToday.symbol(main.hazard), until: shownUntil)
        cardTask?.cancel()
        cardTask = Task { [weak self] in
            await Task.pause(seconds: AppConfig.weatherTodayTripCardSeconds)
            guard !Task.isCancelled else { return }
            self?.hideTripCard()
        }
        Log.alerts.notice("погода сегодня: \(main.hazard.rawValue, privacy: .public) у \(self.reading?.pointID ?? "-", privacy: .public)")
        return main.spoken(now: now, generated: snapshot.generated)
    }

    func hideTripCard() {
        cardTask?.cancel()
        cardTask = nil
        if tripCardUntil != nil { tripCardUntil = nil }
        if carBanner != nil { carBanner = nil }
    }

    #if DEBUG
    /// Скриншот-хук `-demoWeatherToday [-demoWeatherHazard snow]`: явление в точке телефона.
    func seedDemo(at coordinate: CLLocationCoordinate2D, hazard: WeatherToday.Hazard = .ice) {
        let now = Date()
        let ice = WeatherToday.Window(hazard: hazard, level: 1, from: now.addingTimeInterval(-3600),
                                      to: now.addingTimeInterval(3 * 3600))
        snapshot = WeatherToday.Snapshot(generated: now, points: [
            .init(id: "demo", nameRu: "Ташкент", nameUz: "Toshkent", latitude: coordinate.latitude,
                  longitude: coordinate.longitude, code: 73, temperature: -2, tmin: -4, tmax: 1, windows: [ice]),
        ])
        position = coordinate
        dismissed = nil
        recompute(now: now)
    }
    #endif
}
