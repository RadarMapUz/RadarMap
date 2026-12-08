//
//  LongTripMapSection.swift
//  RadarMap
//
//  «Перед дальней дорогой» (12.4): карта без интернета по пути — области
//  коридора по ходу, каждая со своим состоянием, и одна кнопка, которая
//  докачивает всё недостающее (области, граф маршрута без сети, файлы
//  заведений) тем же путём, что карточка «Карта по пути без интернета»
//  (RouteCorridorService.download).
//
//  По мобильной сети кнопка есть, но с размером и словами об этом: здесь
//  человек сам открыл лист и сам решает про мегабайты — в отличие от
//  карточки, которая по сотовой не всплывает вовсе.
//

import SwiftUI

struct LongTripMapSection: View {
    @Environment(AppEnvironment.self) private var env
    /// Файлы заведений впереди, которых нет на телефоне (байты).
    let missingBytes: Int

    var body: some View {
        let regions = env.corridor.regionPlan(route: env.route)
        let offer = env.corridor.offer()
        let pending = (offer?.totalBytes ?? 0) + Int64(missingBytes) > 0
        VStack(alignment: .leading, spacing: 16) {
            GroupTitle(title: String(localized: "Карта без интернета"))
            if let regions {
                VStack(spacing: 0) {
                    ForEach(Array(regions.rows.enumerated()), id: \.element.id) { index, item in
                        if index > 0 { divider }
                        regionRow(item)
                    }
                    if let bytes = offer?.graphBytes {
                        if !regions.rows.isEmpty { divider }
                        row(title: String(localized: "Маршрут без сети"), caption: OfflineMapsView.size(Int64(bytes))) {
                            Image(systemName: "arrow.down.circle")
                                .font(.rounded(19))
                                .foregroundStyle(Theme.textTertiary)
                        }
                    }
                }
                .statCard(padding: 0, radius: Theme.cornerMedium)
            } else {
                Text(env.offlineMaps.catalog == nil
                     ? String(localized: "Список областей не загрузился — проверьте интернет.")
                     : String(localized: "Считаем области по пути…"))
                    .font(.rounded(15))
                    .foregroundStyle(Theme.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .statCard(padding: 16, radius: Theme.cornerMedium)
            }
            if pending {
                downloadButton(total: (offer?.totalBytes ?? 0) + Int64(missingBytes), offer: offer)
                    .id(LongTripSheet.Anchor.download)
            }
            if let status = statusLine(regions: regions, pending: pending) {
                Text(verbatim: status)
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 4)
            }
        }
    }

    /// Состояние сети и карты одной строкой под разделом; общий футер листа — в конце.
    private func statusLine(regions: LongTripBrief.Regions?, pending: Bool) -> String? {
        if pending, !env.network.isOnline {
            return String(localized: "Нет связи — скачать сейчас не выйдет. Камеры предупреждают и без сети.")
        }
        if pending, env.network.isExpensive {
            return String(localized: "Сейчас мобильная сеть — проверьте тариф или дождитесь Wi-Fi.")
        }
        if let regions, regions.allOnPhone, !pending {
            return String(localized: "Карта всего пути на телефоне — без связи дорога не будет серой.")
        }
        return nil
    }

    private var divider: some View {
        Divider().overlay(Theme.stroke)
            .padding(.leading, RowMetrics.horizontal)
    }

    // MARK: - Строки

    private func regionRow(_ row: LongTripBrief.RegionRow) -> some View {
        let title = row.region.title(language: OfflineMapsView.language(env.settings.appLanguage))
        let size = OfflineMapsView.size(row.region.totalBytes)
        // Сбой скачивания сервис помнит по области; в плане он выглядит как «нет».
        let failure = row.status == .missing ? env.offlineMaps.errors[row.region.id] : nil
        return self.row(title: title, caption: failure ?? caption(row.status, size: size)) {
            switch row.status {
            case .ready, .updateAvailable:
                Image(systemName: "checkmark.circle.fill")
                    .font(.rounded(19))
                    .foregroundStyle(Theme.success)
            case .downloading(let share):
                MeterBar(value: share)
                    .frame(width: 64)
            case .missing:
                Image(systemName: failure == nil ? "arrow.down.circle" : "exclamationmark.circle.fill")
                    .font(.rounded(19))
                    .foregroundStyle(failure == nil ? Theme.textTertiary : Theme.warning)
            }
        }
    }

    private func caption(_ status: LongTripBrief.RegionStatus, size: String) -> String {
        switch status {
        case .ready:              return String(localized: "На телефоне")
        case .updateAvailable:    return String(localized: "На телефоне") + " · " + String(localized: "Есть обновление")
        case .downloading(let p): return String(localized: "Скачивается") + " · \(Int(p * 100)) %"
        case .missing:            return size
        }
    }

    private func row<Trailing: View>(title: String, caption: String,
                                     @ViewBuilder trailing: () -> Trailing) -> some View {
        HStack(spacing: RowMetrics.gap) {
            RowContent(title: title, caption: caption)
            trailing()
                .accessibilityHidden(true)
        }
        .padding(.horizontal, RowMetrics.horizontal)
        .padding(.vertical, RowMetrics.vertical)
        .frame(minHeight: Theme.controlSize)
        .accessibilityElement(children: .combine)
    }

    private func downloadButton(total: Int64, offer: RouteCorridor.Offer?) -> some View {
        // Синяя, как у карточки «Карта по пути»: то же действие.
        PillButton(title: String(format: String(localized: "Скачать недостающее · %@"),
                                 Formatting.unbreakable(OfflineMapsView.size(total))),
                   fill: true, isBusy: !env.network.isOnline) {
            guard let points = env.route.selected?.points,
                  let destination = env.route.destinationCoordinate else { return }
            let key = RouteCorridor.routeKey(destination: destination)
            withMotion(Motion.standard) {
                env.corridor.download(offer ?? RouteCorridor.Offer(regions: [], graphBytes: nil),
                                      key: key, points: points)
            }
        }
        .accessibilityLabel(Text(String(format: String(localized: "Скачать недостающее, %@"),
                                        CorridorOfferText.spokenSize(total))))
    }
}
