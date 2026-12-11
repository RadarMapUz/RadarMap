//
//  CloudSyncSection.swift
//  RadarMap
//
//  «На iPhone / В iCloud» (27.F) — первой строкой «Истории поездок»: это
//  решение о тех же данных, что копия и удаление. И одноразовое предложение
//  в «Итогах»: включать молча нельзя — куда класть историю, решает человек.
//

import SwiftUI

/// «На iPhone / В iCloud» сегментом. Переход на iPhone спрашивает, что
/// делать с копией в iCloud.
struct CloudModePicker: View {
    @Environment(AppEnvironment.self) private var env
    @State private var confirmsOff = false

    var body: some View {
        let cloud = env.cloud
        Picker(selection: Binding(get: { cloud.mode ?? .local }, set: choose)) {
            Text("На iPhone").tag(CloudSyncMode.local)
            Text("В iCloud").tag(CloudSyncMode.iCloud)
        } label: {
            Text("Хранить поездки")
        }
        .pickerStyle(.segmented)
        .labelsHidden()
        .confirmationDialog("Перестать хранить в iCloud?", isPresented: $confirmsOff, titleVisibility: .visible) {
            Button("Оставить копию в iCloud") { cloud.setMode(.local) }
            Button("Удалить копию из iCloud", role: .destructive) { cloud.turnOffAndDeleteCloudCopy() }
            Button("Отмена", role: .cancel) {}
        } message: {
            Text("На iPhone всё останется как есть.")
        }
    }

    private func choose(_ mode: CloudSyncMode) {
        if mode == .local, env.cloud.isEnabled {
            confirmsOff = true
        } else {
            env.cloud.setMode(mode)
        }
    }
}

/// Строка состояния — одной строкой: ошибка оранжевым, ожидание серым.
struct CloudStatusRow: View {
    let status: CloudStatus
    var remoteWiped = false

    var body: some View {
        let line = remoteWiped && status == .off ? CloudStatus.remoteWiped.line : status.line
        RowContent(symbol: line.symbol, tint: line.tint, tone: line.tone, title: line.text, titleWeight: .regular)
            .accessibilityElement(children: .combine)
    }
}

extension CloudStatus {
    struct Line {
        let symbol: String
        let text: String
        let tint: Color
        /// Исправить может только человек — в Настройках iPhone.
        var needsSettings = false
        /// Плитка «требует внимания» у ошибок; прочее — нейтральная.
        var tone: IconTone? = nil
    }

    var line: Line {
        switch self {
        case .off:
            return Line(symbol: "iphone", text: String(localized: "Поездки хранятся только на этом iPhone"),
                        tint: Theme.textTertiary)
        case .checking:
            return Line(symbol: "icloud", text: String(localized: "Проверяем iCloud…"), tint: Theme.accent)
        case .noAccount:
            return Line(symbol: "icloud.slash", text: String(localized: "iCloud выключен — поездки пока на iPhone."),
                        tint: Theme.warning, needsSettings: true, tone: Theme.attentionTone)
        case .restricted:
            return Line(symbol: "icloud.slash",
                        text: String(localized: "iCloud ограничен на этом iPhone — поездки пока на iPhone."),
                        tint: Theme.warning, needsSettings: true, tone: Theme.attentionTone)
        case .temporarilyUnavailable:
            return Line(symbol: "icloud.slash", text: String(localized: "iCloud временно недоступен — повторим позже."),
                        tint: Theme.textTertiary)
        case .notProvisioned:
            return Line(symbol: "icloud.slash", text: String(localized: "В этой версии iCloud ещё не подключён."),
                        tint: Theme.textTertiary)
        case .waitingForTrip:
            return Line(symbol: "car.fill", text: String(localized: "Идёт поездка — сохраним после остановки."),
                        tint: Theme.textTertiary)
        case .syncing(let sent):
            let text = sent > 0
                ? String(localized: "Сохраняем в iCloud… отправлено: \(sent)")
                : String(localized: "Сохраняем в iCloud…")
            return Line(symbol: "arrow.triangle.2.circlepath.icloud", text: text, tint: Theme.accent)
        case .synced(let trips, let at):
            var text = String(localized: "В iCloud:") + " " + String(localized: "\(trips) поездок")
            if let at { text += " · " + at.formatted(date: .abbreviated, time: .shortened) }
            return Line(symbol: "checkmark.icloud.fill", text: text, tint: Theme.success)
        case .offline(let pending):
            let text = pending > 0
                ? String(localized: "Нет сети. Ждут отправки: \(pending)")
                : String(localized: "Нет сети — сохраним, когда появится.")
            return Line(symbol: "icloud.slash", text: text, tint: Theme.textTertiary)
        case .quota:
            return Line(symbol: "exclamationmark.icloud.fill",
                        text: String(localized: "В iCloud закончилось место — поездки пока на iPhone."),
                        tint: Theme.warning, needsSettings: true, tone: Theme.attentionTone)
        case .remoteWiped:
            return Line(symbol: "exclamationmark.icloud.fill",
                        text: String(localized: "Копию в iCloud удалили на другом устройстве — хранение выключено."),
                        tint: Theme.warning, tone: Theme.attentionTone)
        case .failed:
            return Line(symbol: "exclamationmark.icloud.fill",
                        text: String(localized: "Не удалось сохранить в iCloud — повторим позже."),
                        tint: Theme.warning, tone: Theme.attentionTone)
        }
    }
}

/// Одноразовое предложение в «Итогах»: «Сохранять поездки в iCloud?».
struct CloudOfferCard: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.inset) {
            CardHeader(symbol: "icloud.fill", title: String(localized: "Сохранять поездки в iCloud?"))
            Text("Чтобы не потерять историю при смене телефона. Поездки шифруются ключом вашего Apple ID — нам они не видны.")
                .font(.ui(15))
                .foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            PrimaryButton(title: "Сохранять в iCloud") { env.cloud.answerOffer(accept: true) }
            SecondaryButton(title: "Только на iPhone") { env.cloud.answerOffer(accept: false) }
        }
        .statCard()
    }
}
