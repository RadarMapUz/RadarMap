//
//  OfflineMapsView.swift
//  RadarMap
//
//  «Офлайн-карты»: скачать область, чтобы карта рисовалась без связи.
//
//  Первой — область, где человек сейчас (без точки — дом): её и скачивают в
//  девяти случаях из десяти. Остальные — списком, с размером; по мобильной
//  сети это сказано в подписи области. Удалить одну — смахиванием, все —
//  красной строкой с подтверждением.
//
//  Камеры и оповещения от этого экрана не зависят никак — база камер и так
//  целиком на телефоне. Здесь только картинка карты.
//

import CoreLocation
import SwiftUI

struct OfflineMapsView: View {
    @Environment(AppEnvironment.self) private var env
    @State private var confirmsDeleteAll = false

    var body: some View {
        let service = env.offlineMaps
        List {
            if let catalog = service.catalog {
                let mine = recommended(in: catalog)
                if let mine {
                    Section {
                        row(mine)
                    } header: {
                        FormHeader("Ваша область")
                    } footer: {
                        FormFooter("Карта и поиск без интернета.")
                    }
                }
                Section {
                    ForEach(sorted(catalog.regions).filter { $0.id != mine?.id }) { row($0) }
                } header: {
                    FormHeader(mine == nil ? "Области" : "Остальные области")
                } footer: {
                    if service.usedBytes > 0 {
                        FormFooter(verbatim: String(format: String(localized: "Занято %@."),
                                                    Formatting.unbreakable(Self.size(service.usedBytes))))
                    }
                }
                if service.usedBytes > 0 {
                    Section {
                        SettingsDangerRow(title: "Удалить все карты") { confirmsDeleteAll = true }
                    }
                }
            } else if service.isLoadingCatalog {
                Section {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text("Загружаем список областей…")
                            .foregroundStyle(Theme.textSecondary)
                    }
                }
            } else {
                Section {
                    RowContent(symbol: "wifi.slash", tint: Theme.warning,
                               title: String(localized: "Не удалось загрузить список областей."),
                               titleWeight: .regular)
                    Button("Повторить") {
                        Task { await service.refreshCatalog() }
                    }
                }
            }
        }
        .navigationTitle("Офлайн-карты")
        .task { await service.refreshCatalog() }
        .confirmationDialog("Удалить все карты?", isPresented: $confirmsDeleteAll, titleVisibility: .visible) {
            Button("Удалить все карты", role: .destructive) { deleteAll() }
            Button("Отмена", role: .cancel) {}
        } message: {
            Text("Карта без интернета станет серой; камеры предупреждают и без неё.")
        }
    }

    private func deleteAll() {
        let service = env.offlineMaps
        for region in service.catalog?.regions ?? [] {
            switch service.state(for: region) {
            case .ready, .updateAvailable: service.delete(region)
            case .downloading: service.cancel(region)
            case .notDownloaded, .failed: break
            }
        }
    }

    // MARK: - Строка области

    private func row(_ region: RegionCatalog.Region) -> some View {
        let service = env.offlineMaps
        let state = service.state(for: region)
        return HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(region.title(language: Self.language(env.settings.appLanguage)))
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Text(caption(region, state: state))
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textSecondary)
            }
            Spacer(minLength: 8)
            control(region, state: state)
        }
        .padding(.vertical, 4)
        .swipeActions {
            if state == .ready || state == .updateAvailable {
                Button(role: .destructive) {
                    service.delete(region)
                } label: {
                    Label("Удалить", systemImage: "trash")
                }
            }
        }
    }

    private func caption(_ region: RegionCatalog.Region, state: OfflineMapService.State) -> String {
        // Слово переводится, число пристраивается: без процента внутри ключа
        // перевода, где его легко сломать экранированием.
        let size = Self.size(region.totalBytes)
        switch state {
        case .ready:              return String(localized: "смахните, чтобы удалить") + " · " + size
        case .updateAvailable:    return String(localized: "есть обновление") + " · " + size
        case .downloading(let p): return String(localized: "скачивается") + " · \(Int(p * 100)) %"
        case .failed:
            return env.network.isOnline
                ? String(localized: "загрузка прервалась")
                : String(localized: "загрузка прервалась — нет сети")
        case .notDownloaded:
            // Объём по мобильной сети — в подписи той области, которую качают.
            return env.network.isExpensive ? size + " " + String(localized: "по мобильной сети") : size
        }
    }

    @ViewBuilder
    private func control(_ region: RegionCatalog.Region, state: OfflineMapService.State) -> some View {
        let service = env.offlineMaps
        switch state {
        case .failed:
            PillButton(title: String(localized: "Повторить")) { service.download(region) }
        case .notDownloaded:
            Button {
                service.download(region)
            } label: {
                Image(systemName: "arrow.down.circle.fill")
                    .font(.rounded(24))
                    .foregroundStyle(Theme.accent)
            }
            .buttonStyle(PressableStyle())
            .tapTarget()
            .accessibilityLabel(Text("Скачать"))
        case .downloading(let fraction):
            HStack(spacing: 10) {
                MeterBar(value: fraction)
                    .frame(width: 64)
                CloseButton(label: "Отменить загрузку") { service.cancel(region) }
            }
        case .updateAvailable:
            PillButton(title: String(localized: "Обновить")) { service.download(region) }
        case .ready:
            Image(systemName: "checkmark.circle.fill")
                .font(.rounded(24))
                .foregroundStyle(Theme.success)
                .accessibilityLabel(Text("Скачано"))
        }
    }

    // MARK: - Помощники

    /// Та же область, что предлагает карточка: где человек сейчас, иначе дом.
    private func recommended(in catalog: RegionCatalog) -> RegionCatalog.Region? {
        let anchor = OfflineOffer.offerPoint(
            current: env.location.currentCoordinate,
            home: env.settings.homePlace?.coordinate,
            learnedHome: env.learnedPlaces.first { $0.kind == .home }?.coordinate)
        return anchor.flatMap { catalog.region(containing: $0) }
    }

    private func sorted(_ regions: [RegionCatalog.Region]) -> [RegionCatalog.Region] {
        let language = Self.language(env.settings.appLanguage)
        return regions.sorted { $0.title(language: language) < $1.title(language: language) }
    }

    static func language(_ setting: AppLanguage) -> String { setting.mapCode }

    /// «20,2 МБ» / «20,2 MB» — по языку приложения, как остальные числа.
    /// ByteCountFormatter брал локаль телефона: на узбекском интерфейсе при
    /// русской системе карточка писала «Toshkent · 20,2 МБ» кириллицей
    /// (снимок 14.9 — до того подпись обрезалась и этого не было видно).
    static func size(_ bytes: Int64) -> String {
        bytes.formatted(.byteCount(style: .file).locale(Formatting.numberLocale))
    }
}
