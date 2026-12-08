//
//  FinesScreen.swift
//  RadarMap
//
//  «Штрафы» — один экран на оба смысла слова (34b, вариант Ш-A владельца).
//  До 34 их было два: «Возможные штрафы» (оценка по проездам периода) и
//  «Штрафы» (пришедшие постановления) — почти одно имя, четыре входа,
//  перекрёстная ссылка из одного в другой и три разные суммы «возможных
//  штрафов» без подписанного окна. Водитель думает «мои штрафы», а не
//  «оценка» и «постановления».
//
//  Шапка — две денежные правды рядом: «К оплате» (факт, постановления) и
//  «Могут прийти» (оценка по ступеням за окно, окно подписано). Ниже — две
//  вкладки: «Могут прийти» (проезды со ступенью штрафа, «Пришёл / Не пришёл»)
//  и «Пришли» (постановления, сроки, «Оплатить»). Справка «как считаем» —
//  внизу свёрнута.
//
//  Окно оценки — `FinesWindow`: из «Итогов» — период экрана (то же число,
//  что в карточке-ответе), отовсюду ещё — последние `fineExpiresDays` дней:
//  после них штраф обычно уже не приходит.
//
//  Все цифры «Пришли» — один FineLedger (правило 14). Сроки — ориентир
//  (👤 правила не подтверждены), поэтому слова нейтральные. Штрафы и номер
//  машины с телефона не уходят.
//

import SwiftUI
import UniformTypeIdentifiers

/// Что открыть в форме штрафа.
struct FineEntryRequest: Identifiable {
    let id = UUID()
    /// Правка внесённого.
    var editing: ReceivedFine?
    /// «Пришёл» на проезде — форма сразу сверена с ним.
    var pass: PassedCamera?
    var tripID: Double?
    /// Снимки экрана: текст, уже вставленный в поле (DEBUG).
    var pastedText: String?
}

/// Вкладка экрана «Штрафы».
enum FinesTab: Hashable {
    case possible, received
}

/// Окно оценки «Могут прийти».
enum FinesWindow: Equatable {
    /// Период «Итогов» — то же окно, что у суммы в карточке-ответе.
    case period(StatsPeriod, Date)
    /// Последние `AppConfig.fineExpiresDays` дней.
    case recent
}

/// Как открыть экран: окно и вкладка (nil — «Пришли», если там что-то есть).
struct FinesRequest: Identifiable {
    let id = UUID()
    var window: FinesWindow = .recent
    var tab: FinesTab? = nil
    /// Сумма периода с карточки «Итогов» — по дневным сводкам; если строк
    /// меньше, шапка говорит об этом, а не показывает другое число молча.
    var periodRisk: Double? = nil
}

struct FinesScreen: View {
    @Environment(AppEnvironment.self) var env
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) var openURL
    var request = FinesRequest()

    @State var entry: FineEntryRequest?
    /// «Номер постановления скопирован» — под строкой, где нажали «Оплатить».
    @State var copiedFor: UUID?
    @State var tab: FinesTab = .received
    @State private var chosenTab = false
    /// Проезд, открытый на карте.
    @State var selectedPass: PassMapPayload?
    @State var explainerOpen = false

    /// Слепок для шита карты: пара (проезд, запись) в момент тапа.
    struct PassMapPayload: Identifiable {
        let pass: PassedCamera
        let record: TripRecord
        var id: UUID { pass.id }
    }

    var body: some View {
        // Пересчёт на каждую правку: штрафы и история — @Observable.
        let ledger = FineLedger.build(fines: env.fines.fines, history: env.trip.history, now: Date())
        let items = Self.possibleItems(env.trip.history, window: request.window, now: Date())
        let possibleSum = items.filter(\.pass.countsTowardFines).reduce(0.0) { $0 + $1.fine }
        let receivedCount = ledger.arrivedCount
        NavigationStack {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 16) {
                    header(ledger, possibleSum: possibleSum,
                           possibleCount: items.filter(\.pass.countsTowardFines).count)
                        .motionAnimation(Motion.standard, value: tab)
                    Picker("", selection: $tab) {
                        Text(String(format: String(localized: "Могут прийти · %lld"),
                                    items.filter(\.pass.countsTowardFines).count))
                            .tag(FinesTab.possible)
                        Text(String(format: String(localized: "Пришли · %lld"), receivedCount))
                            .tag(FinesTab.received)
                    }
                    .pickerStyle(.segmented)
                    .padding(.vertical, 2)
                    switch tab {
                    case .possible:
                        possibleTab(items, sum: possibleSum)
                    case .received:
                        receivedTab(ledger)
                    }
                    footnote
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 16)
            }
            .backport.scrollEdgeEffectStyle(.hard, for: .top)
            .background(Theme.background)
            .navigationTitle("Штрафы")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Готово") { dismiss() } }
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .sheet(item: $entry) { request in FineEntrySheet(request: request) }
        .sheet(item: $selectedPass) { payload in
            PassMapSheet(pass: payload.pass, track: payload.record.trackPoints, record: payload.record)
        }
        .onAppear {
            if !chosenTab {
                chosenTab = true
                tab = request.tab ?? (receivedCount > 0 || items.isEmpty ? .received : .possible)
            }
            env.usage.noteScreen("receivedFines")
            env.refreshFineReminders()
            #if DEBUG
            // Снимок формы со вставленным текстом: `-finePasteDemo`.
            if ProcessInfo.processInfo.arguments.contains("-finePasteDemo") {
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) {
                    entry = FineEntryRequest(pastedText: FineDemo.pastedText(history: env.trip.history))
                }
            }
            #endif
        }
    }

    // MARK: - Шапка

    /// Подпись окна оценки: «за неделю», «за 60 дней».
    var windowCaption: String {
        switch request.window {
        case .period(let period, _): return period.caption
        case .recent: return String(format: String(localized: "за %lld дней"), AppConfig.fineExpiresDays)
        }
    }

    /// Окно крупно: «3–9 ноября», «октябрь 2026», «последние 60 дней». Вход
    /// «Пришли ли старые штрафы?» открывает месяц старейшего проезда — без
    /// крупной подписи он читался как «эта неделя» (аудит 05.11).
    var windowTitle: String {
        switch request.window {
        case .period(let period, let anchor): return period.rangeTitle(containing: anchor)
        case .recent: return String(format: String(localized: "последние %lld дней"), AppConfig.fineExpiresDays)
        }
    }

    /// Шапка следует за вкладкой входа: из «Могут прийти» главное — оценка
    /// за окно, из «Пришли» — к оплате. Раньше «К оплате: ничего» стояло
    /// крупно и над оценкой, ради которой экран открыли.
    @ViewBuilder
    private func header(_ ledger: FineLedger, possibleSum: Double, possibleCount: Int) -> some View {
        if tab == .possible {
            possibleHeader(ledger, possibleSum: possibleSum, possibleCount: possibleCount)
        } else {
            receivedHeader(ledger, possibleSum: possibleSum, possibleCount: possibleCount)
        }
    }

    private func possibleHeader(_ ledger: FineLedger, possibleSum: Double, possibleCount: Int) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            GroupTitle(title: windowTitle)
            possibleCard(ledger, possibleSum: possibleSum, possibleCount: possibleCount)
        }
    }

    private func possibleCard(_ ledger: FineLedger, possibleSum: Double, possibleCount: Int) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Могут прийти")
                    .font(.rounded(12, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                Text(possibleSum > 0 ? "≈ " + Formatting.money(possibleSum) : String(localized: "ничего"))
                    .font(.numeral(30, .heavy))
                    .foregroundStyle(possibleSum > 0 ? Theme.danger : Theme.textPrimary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.55)
                Text(possibleCount > 0
                     ? String(format: String(localized: "оценка по %@ · не постановления"),
                              ItogiWords.passesDative(possibleCount))
                     : String(localized: "оценка по проездам с достоверным лимитом · не постановления"))
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Divider().overlay(Theme.stroke)
            HStack(alignment: .top, spacing: 16) {
                figure(title: String(localized: "К оплате"),
                       value: ledger.toPay > 0 ? FineFormat.money(ledger.toPay) : String(localized: "ничего"),
                       caption: nil)
                figure(title: String(localized: "Пришли"),
                       value: "\(ledger.arrivedCount)",
                       caption: ledger.paidTotal > 0
                           ? String(format: String(localized: "оплачено %@"), FineFormat.money(ledger.paidTotal))
                           : nil)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statCard()
    }

    private func receivedHeader(_ ledger: FineLedger, possibleSum: Double, possibleCount: Int) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("К оплате")
                    .font(.rounded(12, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                Text(ledger.toPay > 0 ? FineFormat.money(ledger.toPay) : String(localized: "ничего"))
                    .font(.numeral(30, .heavy))
                    .foregroundStyle(ledger.toPay > 0 ? Theme.danger : Theme.textPrimary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.55)
                if ledger.unknownAmountCount > 0 {
                    Text(String(format: String(localized: "и без суммы: %lld"), ledger.unknownAmountCount))
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textTertiary)
                }
            }
            Divider().overlay(Theme.stroke)
            HStack(alignment: .top, spacing: 16) {
                figure(title: String(localized: "Могут прийти"),
                       value: possibleSum > 0 ? "≈ " + Formatting.money(possibleSum) : "0",
                       caption: windowCaption + " · " + String(localized: "оценка, не постановления"))
                figure(title: String(localized: "Пришли"),
                       value: "\(ledger.arrivedCount)",
                       caption: ledger.paidTotal > 0
                           ? String(format: String(localized: "оплачено %@"), FineFormat.money(ledger.paidTotal))
                           : nil)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statCard()
    }

    private func figure(title: String, value: String, caption: String?) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.rounded(12))
                .foregroundStyle(Theme.textTertiary)
            Text(value)
                .font(.rounded(15, .bold).monospacedDigit())
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            if let caption {
                Text(caption)
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textTertiary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - «Пришли»

    @ViewBuilder private func receivedTab(_ ledger: FineLedger) -> some View {
        PrimaryButton(title: "Внести штраф", systemImage: "plus") {
            entry = FineEntryRequest()
        }
        if ledger.received.isEmpty && ledger.marked.isEmpty {
            emptyReceived
        }
        ForEach(ledger.received) { receivedRow($0) }
        if !ledger.marked.isEmpty {
            GroupTitle(title: String(localized: "Отмечены «пришёл» без постановления"))
            ForEach(ledger.marked) { markedRow($0) }
        }
    }

    private var emptyReceived: some View {
        EmptyState(symbol: Icon.fines,
                   title: String(localized: "Пришедших штрафов нет"),
                   message: String(localized: "Пришло постановление — вставьте текст СМС или заполните форму: сверим с поездкой и напомним о сроке оплаты."))
    }

    private var footnote: some View {
        VStack(alignment: .leading, spacing: 8) {
            // Где хранится — по iCloud: штрафы уходят в личный iCloud, когда он включён.
            (env.cloud.isEnabled ? Text("Оценка, не постановления. Хранится на телефоне и в вашем iCloud")
                                 : Text("Оценка, не постановления. Хранится только на телефоне"))
                .font(.rounded(12))
                .foregroundStyle(Theme.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 4)
            // Штрафы уходят в личный iCloud, когда он включён (CloudKind.fine);
            // госномер — никогда (deviceOnlySettingKeys).
            SettingsExplainer([
                "Сроки и льготный срок — ориентир по общим правилам; точные даты и суммы — в постановлении.",
                "«Могут прийти» — оценка по ступеням штрафа за проезды с достоверным лимитом. Рейтинг от отметок не меняется.",
                env.cloud.isEnabled
                    ? "Штрафы хранятся на телефоне и в вашем iCloud — у разработчика их нет. Номер машины никуда не отправляется."
                    : "Штрафы хранятся только на телефоне. Номер машины никуда не отправляется.",
            ])
            .statCard()
        }
        .padding(.top, 4)
    }

    // MARK: - Оплатить

    /// «Оплатить»: номер постановления — в буфер (только это устройство и
    /// ненадолго), в адрес ссылки — ничего.
    func pay(_ fine: ReceivedFine) {
        if let resolution = fine.resolution {
            UIPasteboard.general.setItems(
                [[UTType.plainText.identifier: resolution]],
                options: [.localOnly: true,
                          .expirationDate: Date().addingTimeInterval(AppConfig.fineCheckClipboardSeconds)])
            copiedFor = fine.id
        }
        openURL(AppConfig.finePaymentURL)
    }
}
