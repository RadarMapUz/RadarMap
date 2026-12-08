//
//  TripHistorySettingsPage.swift
//  RadarMap
//
//  «История поездок» (переделка 08.12): где хранить и подробный трек, копия
//  и перенос (бывшие «Мои данные») с выгрузками, и красное «Удалить всю
//  историю». Выгрузки — без автодневника: это данные человека, а не учёт.
//
//  Копия при восстановлении всегда ОБЪЕДИНЯЕТСЯ (TripBackupMerge) — ничего
//  не стирает, поэтому подтверждения перед ней нет. Удаление — лист
//  EraseHistorySheet, тот же, что в «Итогах».
//
//  Выгрузка — во временной папке: она живёт до закрытия окна «Поделиться».
//

import SwiftUI
import UniformTypeIdentifiers
import os

struct TripHistorySettingsPage: View {
    @Environment(AppEnvironment.self) private var env

    @State private var exporting = false
    @State private var share: ShareFilePayload?
    /// Папка выгрузки — удаляется, когда окно «Поделиться» закрыто.
    @State private var exportFolder: URL?
    @State private var confirmsErase = false
    @State private var erased = false
    @State private var backupDocument: BackupDocument?
    @State private var savingBackup = false
    @State private var importing = false
    /// Итог последнего действия с копией или выгрузкой — строкой под ними.
    @State private var report: String?
    @State private var failure: String?

    var body: some View {
        @Bindable var settings = env.settings
        let trip = env.trip
        // Пока история не прочитана (сразу после разблокировки), копия вышла
        // бы пустой, а удаление — мимо диска (ревью S9).
        let ready = trip.isLoaded && trip.isLifetimeTrusted
        let hasData = trip.storedTripCount > 0 || !env.energyJournal.entries.isEmpty
        Form {
            Section {
                if env.cloud.buildSupportsCloud || env.cloud.isEnabled {
                    CloudModePicker()
                    let line = env.cloud.remoteWiped && env.cloud.status == .off
                        ? CloudStatus.remoteWiped.line : env.cloud.status.line
                    CloudStatusRow(status: env.cloud.status, remoteWiped: env.cloud.remoteWiped)
                    if line.needsSettings {
                        Button("Открыть настройки iPhone") { SettingsLinks.openSystemSettings() }
                    } else if env.cloud.isEnabled {
                        Button("Сохранить сейчас") { env.cloud.syncNow() }
                    }
                }
                SettingsToggle("Подробный трек", caption: "точка в секунду — для видео регистратора, занимает место",
                               isOn: $settings.recordTimedTrack)
                    .onChange(of: settings.recordTimedTrack) { _, on in
                        env.trip.recordsTimedTrack = on
                    }
                SettingsExplainer([
                    "В iCloud поездки, места, журнал и штрафы шифруются ключом вашего Apple ID: ни мы, ни наш сервер их не видим. Новый iPhone с тем же Apple ID получит историю сам.",
                    "В поездке iCloud молчит: связь нужна предупреждениям о камерах. Сохранение — после остановки.",
                    "Подробный трек хранится только на телефоне 30 дней.",
                ])
            } header: {
                FormHeader("Запись и хранение")
            }

            Section {
                Button("Сохранить копию в файл") { saveBackup() }
                    .disabled(!ready)
                Button {
                    importing = true
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Восстановить из файла")
                        Text("добавит недостающие, ничего не сотрёт")
                            .font(.rounded(12))
                            .foregroundStyle(Theme.textTertiary)
                    }
                }
                .disabled(!ready)
                Button {
                    exportArchive()
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Таблица поездок")
                            Text("архив ZIP для Excel, с треками")
                                .font(.rounded(12))
                                .foregroundStyle(Theme.textTertiary)
                        }
                        Spacer()
                        if exporting { ProgressView() }
                    }
                }
                .disabled(!ready || exporting || !hasData)
                Button("Треки для других карт (GPX)") {
                    if let url = TimedTrackStore.gpxFile(forAll: env.trip.history) {
                        share = ShareFilePayload(url: url)
                    }
                }
                .disabled(env.trip.history.isEmpty)
                if let report {
                    FormNote(verbatim: report, symbol: "checkmark.circle.fill", tint: Theme.success)
                }
                if let failure {
                    FormNote(verbatim: failure, symbol: "exclamationmark.triangle.fill", tint: Theme.warning)
                }
            } header: {
                FormHeader("Копия и перенос")
            } footer: {
                FormFooter("Копия — способ перенести историю без iCloud.")
            }

            Section {
                SettingsDangerRow(title: "Удалить всю историю") { confirmsErase = true }
                    .disabled(!ready)
            } footer: {
                if erased {
                    Label("История удалена", systemImage: "checkmark.circle.fill")
                        .foregroundStyle(Theme.success)
                }
            }
        }
        .settingsPage("История поездок")
        .sheet(item: $share, onDismiss: removeExport) { payload in
            ActivityFileSheet(url: payload.url)
                .presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $confirmsErase) {
            EraseHistorySheet { erased = true }
        }
        .fileExporter(isPresented: $savingBackup, document: backupDocument,
                      contentType: .json, defaultFilename: Self.backupFilename) { result in
            switch result {
            case .success:
                report = String(localized: "Копия сохранена")
                failure = nil
            case .failure(let error):
                // Отмена в системном окне приходит сюда же ошибкой — не пугаем.
                Log.app.error("копия не сохранилась: \(error.localizedDescription, privacy: .public)")
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json]) { result in
            switch result {
            case .success(let url): restore(from: url)
            case .failure(let error):
                Log.app.error("файл не выбран: \(error.localizedDescription, privacy: .public)")
            }
        }
        #if DEBUG
        // Снимки без касаний: `-settingsPage history -confirmErase` —
        // подтверждение, `-exportHistory` — выгрузка до окна «Поделиться».
        .task {
            let args = ProcessInfo.processInfo.arguments
            guard args.contains("-confirmErase") || args.contains("-exportHistory") else { return }
            await Task.pause(seconds: 1)
            if args.contains("-confirmErase") { confirmsErase = true } else { exportArchive() }
        }
        #endif
    }

    // MARK: - Копия

    /// Имя с датой: в «Файлах» рядом лежат копии за разные дни.
    private static var backupFilename: String {
        "RadarMap " + Date().formatted(.iso8601.year().month().day().dateSeparator(.dash))
    }

    private func saveBackup() {
        report = nil
        failure = nil
        Task {
            // Месяцы, не прочитанные на старте, — в копию тоже: она обещает всё.
            await env.trip.loadAllMonths()
            backupDocument = BackupDocument(backup: env.makeBackup())
            savingBackup = true
        }
    }

    private func restore(from url: URL) {
        report = nil
        failure = nil
        // Файл из чужого контейнера («Файлы», iCloud) — доступ берётся на время.
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        do {
            let backup = try JSONDecoder().decode(TripBackup.self, from: Data(contentsOf: url))
            guard backup.isReadable else {
                failure = String(localized: "Это не копия RadarMap или она из более новой версии")
                return
            }
            guard !backup.isEmpty else {
                failure = String(localized: "В копии нет данных")
                return
            }
            Task {
                // Слияние по всей истории: месяц, не прочитанный на старте,
                // иначе считался бы «добавленным» из копии.
                await env.trip.loadAllMonths()
                let added = env.restore(from: backup)
                report = added.trips > 0 || added.days > 0
                    ? String(format: String(localized: "Добавлено поездок: %1$lld, дней: %2$lld"),
                             added.trips, added.days)
                    : String(localized: "Всё из копии уже есть на телефоне")
            }
        } catch {
            Log.app.error("копия не прочиталась: \(error.localizedDescription, privacy: .public)")
            failure = String(localized: "Файл не читается")
        }
    }

    // MARK: - Выгрузка

    private func exportArchive() {
        exporting = true
        report = nil
        failure = nil
        erased = false
        Task {
            defer { exporting = false }
            await env.trip.loadAllMonths()
            do {
                let archive = try await TripExport.makeArchive(env.trip.history,
                                                               forecasts: env.commuteProfiles.accuracy,
                                                               journal: env.energyJournal.entries,
                                                               now: Date(), timeZone: .current)
                exportFolder = archive.folder
                share = ShareFilePayload(url: archive.file)
            } catch {
                // Причина — в журнале (TripExport); человеку — что делать.
                failure = String(localized: "Архив не собрался — попробуйте ещё раз")
            }
        }
    }

    private func removeExport() {
        guard let folder = exportFolder else { return }
        exportFolder = nil
        Task.detached(priority: .utility) { TripExport.remove(folder) }
    }
}

/// Обёртка для системного окна сохранения копии.
struct BackupDocument: FileDocument {
    static let readableContentTypes = [UTType.json]

    let backup: TripBackup

    init(backup: TripBackup) { self.backup = backup }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else {
            throw CocoaError(.fileReadCorruptFile)
        }
        backup = try JSONDecoder().decode(TripBackup.self, from: data)
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        let encoder = JSONEncoder()
        // Читаемый отступ: копию открывают в «Файлах» и заглядывают внутрь.
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return FileWrapper(regularFileWithContents: try encoder.encode(backup))
    }
}
