//
//  OfflineOfferCard.swift
//  RadarMap
//
//  Предложение «Карта без интернета» внизу главного экрана — по разу на
//  область. Когда показывать — решает чистый OfflineOffer; здесь вид и ответ.
//  Любой ответ запоминается для этой области. После «Скачать» карточка
//  показывает ход и обрыв с «Повторить»: иначе человек не узнал бы, что карта
//  не скачалась, — в настройки за этим никто не ходит.
//
//  Строка одна (MapInfoCard, 11.12): значок, «Карта без интернета · Ташкент ·
//  20 МБ», «Скачать», крестик. До 11.12 «Скачать» уходила на свою строку под
//  пустым полем — карточка занимала вдвое больше карты, чем говорила.
//  Видна ли она сейчас — решает MapCardQueue; хочет ли — `offer` (его же
//  читает MapCardWantsReporter, пока карточка ждёт очереди).
//

import SwiftUI

struct OfflineOfferCard: View {
    @Environment(AppEnvironment.self) private var env
    /// Ответы на предложение — в экранной модели: их читает и карточка, и
    /// сторож очереди (MapCardWantsReporter), а Storage не наблюдаемый.
    let map: MapState
    /// Карта на экране — наша (на карте Apple офлайн-файлы ничего не дают).
    let ownMap: Bool

    enum Offer: Equatable {
        case ask(RegionCatalog.Region)
        case downloading(RegionCatalog.Region, Double)
        case failed(RegionCatalog.Region, String)

        static func == (a: Offer, b: Offer) -> Bool {
            switch (a, b) {
            case let (.ask(x), .ask(y)):                       return x.id == y.id
            case let (.downloading(x, p), .downloading(y, q)): return x.id == y.id && p == q
            case let (.failed(x, m), .failed(y, n)):           return x.id == y.id && m == n
            default:                                           return false
            }
        }
    }

    var body: some View {
        if let offer = Self.offer(env: env, map: map, ownMap: ownMap) {
            content(offer)
                .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }

    @ViewBuilder
    private func content(_ offer: Offer) -> some View {
        switch offer {
        case .ask(let region):
            MapInfoCard(action: .init(title: String(localized: "Скачать"), perform: { download(region) }),
                        closeLabel: "Не сейчас", onClose: { decline(region) }) {
                icon
            } texts: {
                MapInfoText(title: String(localized: "Карта без интернета"), titleLines: 2,
                            // Узко (SE, узбекский) — один размер: решают по нему.
                            details: [regionTitle(region) + " · " + OfflineMapsView.size(region.totalBytes),
                                      OfflineMapsView.size(region.totalBytes)])
            }
        case .downloading(let region, let fraction):
            MapInfoCard(closeLabel: "Не сейчас", onClose: { decline(region) }) {
                icon
            } texts: {
                VStack(alignment: .leading, spacing: Theme.Space.tight) {
                    MapInfoText(title: String(localized: "Скачиваем карту"),
                                details: [regionTitle(region) + " · \(Int(fraction * 100)) %"])
                    MeterBar(value: fraction)
                }
            }
        case .failed(let region, let message):
            MapInfoCard(action: .init(title: String(localized: "Повторить"),
                                      perform: { env.offlineMaps.download(region) }),
                        closeLabel: "Не сейчас", onClose: { decline(region) }) {
                icon
            } texts: {
                MapInfoText(title: String(localized: "Карта не скачалась"), titleLines: 2,
                            details: [regionTitle(region) + " · " + message, message])
            }
        }
    }

    private func regionTitle(_ region: RegionCatalog.Region) -> String {
        region.title(language: OfflineMapsView.language(env.settings.appLanguage))
    }

    /// Знак карточки — украшение: что предлагают, говорит заголовок.
    private var icon: some View {
        MapInfoGlyph(symbol: "arrow.down.circle.fill")
    }

    private func download(_ region: RegionCatalog.Region) {
        // Демо-карточка ничего не качает: снимок, а не загрузка.
        guard !Self.showsDemo else { return decline(region) }
        remember(region.id)
        env.offlineMaps.download(region)
    }

    /// Что предложить сейчас; nil — карточке не место. Одна функция для
    /// карточки и сторожа очереди: «хочет» и «рисует» не могут разойтись.
    static func offer(env: AppEnvironment, map: MapState, ownMap: Bool) -> Offer? {
        let service = env.offlineMaps
        #if DEBUG
        // Скриншот-хук `-demoOfflineOffer`: карточка мимо «уже ответили» и
        // «спокойного момента» — область из настоящего каталога.
        if showsDemo {
            let anchor = OfflineOffer.offerPoint(
                current: env.location.currentCoordinate,
                home: env.settings.homePlace?.coordinate,
                learnedHome: env.learnedPlaces.first { $0.kind == .home }?.coordinate)
            return map.offlineDemoAnswered
                ? nil : (service.region(containing: anchor) ?? service.catalog?.regions.first).map(Offer.ask)
        }
        #endif
        // За рулём координату не читаем: иначе тело пересобиралось бы на
        // каждом фиксе ради вопроса, который на ходу не задают.
        guard !(env.location.isTripActive || env.location.isProbablyDriving) else { return nil }
        let home = env.settings.homePlace?.coordinate
        let learnedHome = env.learnedPlaces.first { $0.kind == .home }?.coordinate
        guard let region = service.region(containing: OfflineOffer.offerPoint(
            current: env.location.currentCoordinate, home: home, learnedHome: learnedHome)) else { return nil }
        switch service.state(for: region) {
        case .downloading(let fraction): return .downloading(region, fraction)
        case .failed(let message): return .failed(region, message)
        case .ready, .updateAvailable: return nil
        case .notDownloaded:
            return shouldAsk(region, env: env, map: map, ownMap: ownMap,
                             homeRegionID: service.region(containing: home ?? learnedHome)?.id)
                ? .ask(region) : nil
        }
    }

    /// Стоит ли спрашивать про область, ещё не скачанную, в этот момент.
    private static func shouldAsk(_ region: RegionCatalog.Region, env: AppEnvironment, map: MapState,
                                  ownMap: Bool, homeRegionID: String?) -> Bool {
        var situation = OfflineOffer.Situation(
            onboarded: Storage.bool(.hasCompletedOnboarding),
            answered: OfflineOffer.wasAnswered(
                regionID: region.id, answeredRegions: map.offlineAnsweredRegions,
                legacyAnswered: Storage.bool(.offlineOfferAnswered), homeRegionID: homeRegionID),
            ownMap: ownMap,
            driving: false,
            online: env.network.isOnline,
            expensiveNetwork: env.network.isExpensive,
            constrainedNetwork: env.network.isConstrained,
            regionBytes: region.totalBytes,
            regionAvailable: true)
        guard OfflineOffer.shouldOffer(situation) else { return false }
        // Догадка «Домой» считается, только если иначе предложили бы: вопрос
        // почти всегда уже отвечен, а тело перерисовывается на фиксах.
        situation.suggestionShown = IdleDock.guess(env) != nil
        return OfflineOffer.shouldOffer(situation)
    }

    /// «Не сейчас» или ✕ у идущей загрузки: снять её и не спрашивать больше
    /// об этой области.
    private func decline(_ region: RegionCatalog.Region) {
        #if DEBUG
        if Self.showsDemo {
            withMotion(Motion.standard) { map.offlineDemoAnswered = true }
            return
        }
        #endif
        // Не установлена: delete отменит загрузку и сотрёт ошибку.
        env.offlineMaps.delete(region)
        withMotion(Motion.standard) { remember(region.id) }
    }

    private func remember(_ id: String) {
        map.offlineAnsweredRegions.insert(id)
        Storage.set(OfflineOffer.encodeRegions(map.offlineAnsweredRegions), for: .offlineOfferRegions)
    }

    /// Скриншот-хук `-demoOfflineOffer` (DEBUG).
    static var showsDemo: Bool {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains("-demoOfflineOffer")
        #else
        false
        #endif
    }
}
