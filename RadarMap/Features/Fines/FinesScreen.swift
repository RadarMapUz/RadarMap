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
//  Шапка одна на обе вкладки и не меняется при их смене (каркас 28–29,
//  порядок 05.11): крупно — «Могут прийти», оценка за окно, ради которой
//  экран открывают; мелко под чертой — «К оплате» (только если есть) и
//  «Пришли». Окно оценки названо в подписи суммы, с тем, откуда оно:
//  «Пришли» и «К оплате» окном не ограничены. «Оценка» звучит один раз.
//
//  Окно оценки — `FinesWindow`: из «Итогов» — период экрана (то же число,
//  что в карточке-ответе), отовсюду ещё — последние `fineExpiresDays` дней:
//  после них штраф обычно уже не приходит.
//
//  Из «Итогов» и Настроек экран вталкивается в их стек (`pushed`), с карты —
//  листом со своим стеком: листом поверх листа бывает только форма штрафа.
//
//  Все цифры «Пришли» — один FineLedger (правило 14). Сроки — ориентир
//  (👤 правила не подтверждены), поэтому слова нейтральные. Штрафы и номер
//  машины с телефона не уходят.
//

import SwiftUI
import UniformTypeIdentifiers

/// Что открыть в форме штрафа. Hashable по `id` — форма бывает и уровнем стека.
struct FineEntryRequest: Identifiable, Hashable {
    let id = UUID()
    /// Правка внесённого.
    var editing: ReceivedFine?
    /// «Пришёл» на проезде — форма сразу сверена с ним.
    var pass: PassedCamera?
    var tripID: Double?
    /// Снимки экрана: текст, уже вставленный в поле (DEBUG).
    var pastedText: String?

    static func == (lhs: FineEntryRequest, rhs: FineEntryRequest) -> Bool { lhs.id == rhs.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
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

/// Откуда взялось окно оценки — подпись под суммой говорит правду о нём.
enum FinesWindowSource: Equatable {
    /// Период, открытый в «Итогах».
    case itogi
    /// «Пришли ли старые штрафы?» — месяц самого старого неотмеченного проезда.
    case oldestPending
}

/// Как открыть экран: окно и вкладка (nil — «Пришли», если там что-то есть).
/// Hashable — по `id`: «Итоги» вталкивают экран через `navigationDestination(item:)`.
struct FinesRequest: Identifiable, Hashable {
    let id = UUID()
    var window: FinesWindow = .recent
    var tab: FinesTab? = nil
    /// Для `.period` — откуда окно; у `.recent` не читается.
    var source: FinesWindowSource = .itogi
    /// Сумма периода с карточки «Итогов» — по дневным сводкам; если строк
    /// меньше, вкладка говорит об этом, а не показывает другое число молча.
    var periodRisk: Double? = nil

    static func == (lhs: FinesRequest, rhs: FinesRequest) -> Bool { lhs.id == rhs.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

struct FinesScreen: View {
    @Environment(AppEnvironment.self) var env
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) var openURL
    var request = FinesRequest()
    /// Втолкнут в чужой стек: без своей навигации и «Готово».
    var pushed = false

    @State var entry: FineEntryRequest?
    /// «Номер постановления скопирован» — под строкой, где нажали «Оплатить».
    @State var copiedFor: UUID?
    @State var tab: FinesTab = .received
    @State private var chosenTab = false
    /// Проезд, открытый следующим уровнем стека.
    @State var selectedPass: PassMapPayload?
    @State var explainerOpen = false

    /// Слепок для перехода: пара (проезд, запись) в момент тапа. Hashable по
    /// id — для `navigationDestination(item:)`: страница уезжает со своим проездом.
    struct PassMapPayload: Identifiable, Hashable {
        let pass: PassedCamera
        let record: TripRecord
        var id: UUID { pass.id }

        static func == (lhs: PassMapPayload, rhs: PassMapPayload) -> Bool { lhs.id == rhs.id }
        func hash(into hasher: inout Hasher) { hasher.combine(id) }
    }

    var body: some View {
        if pushed {
            content
        } else {
            NavigationStack {
                content
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) { Button("Готово") { dismiss() } }
                    }
            }
            .presentationDetents([.large])
            .presentationDragIndicator(.visible)
        }
    }

    private var content: some View {
        // Пересчёт на каждую правку: штрафы и история — @Observable.
        let ledger = FineLedger.build(fines: env.fines.fines, history: env.trip.history, now: Date())
        let items = Self.possibleItems(env.trip.history, window: request.window, now: Date())
        let counted = items.filter(\.pass.countsTowardFines)
        let possibleSum = counted.reduce(0.0) { $0 + $1.fine }
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: 16) {
                summaryCard(ledger, possibleSum: possibleSum, possibleCount: counted.count)
                Picker("", selection: $tab) {
                    Text("Могут прийти").tag(FinesTab.possible)
                    Text("Пришли").tag(FinesTab.received)
                }
                .pickerStyle(.segmented)
                switch tab {
                case .possible:
                    possibleTab(items, sum: possibleSum)
                case .received:
                    receivedTab(ledger)
                }
                footnote
            }
            .padding(16)
        }
        .backport.scrollEdgeEffectStyle(.hard, for: .top)
        .background(Theme.background)
        .navigationTitle("Штрафы")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            // Добавить — «+» в навбаре (каркас 29): жёлтая кнопка над списком
            // толкала штрафы вниз. Пустой список зовёт внести сам.
            if tab == .received, !(ledger.received.isEmpty && ledger.marked.isEmpty) {
                ToolbarItem(placement: .primaryAction) {
                    Button {
                        entry = FineEntryRequest()
                    } label: {
                        Image(systemName: "plus")
                    }
                    .accessibilityLabel(Text("Внести штраф"))
                }
            }
        }
        .navigationDestination(item: $selectedPass) { passPage($0) }
        .navigationDestination(isPresented: $explainerOpen) {
            ScrollView {
                FinesExplainer(interval: explainerInterval).padding(16)
            }
            .background(Theme.background)
            .navigationTitle("Как считаем")
            .navigationBarTitleDisplayMode(.inline)
        }
        .sheet(item: $entry) { request in FineEntrySheet(request: request) }
        .onAppear {
            // Один раз на показ экрана, а не на каждый возврат из проезда.
            guard !chosenTab else { return }
            chosenTab = true
            tab = request.tab ?? (ledger.arrivedCount > 0 || items.isEmpty ? .received : .possible)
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

    /// Проезд — следующим уровнем стека, с окном оценки для «А если бы».
    @ViewBuilder private func passPage(_ payload: PassMapPayload) -> some View {
        switch request.window {
        case .period(let period, let anchor):
            PassDetailView(pass: payload.pass, track: payload.record.trackPoints, record: payload.record,
                           days: env.trip.days, interval: period.interval(containing: anchor),
                           period: period)
        case .recent:
            PassDetailView(pass: payload.pass, track: payload.record.trackPoints, record: payload.record)
        }
    }

    // MARK: - Шапка

    /// Окно оценки: «3–9 ноября», «октябрь 2026», «последние 60 дней». Вход
    /// «Пришли ли старые штрафы?» открывает месяц старейшего проезда — без
    /// подписи он читался как «эта неделя» (аудит 05.11).
    var windowTitle: String {
        switch request.window {
        case .period(let period, let anchor): return period.rangeTitle(containing: anchor)
        case .recent: return String(format: String(localized: "последние %lld дней"), AppConfig.fineExpiresDays)
        }
    }

    /// Откуда окно: период «Итогов», месяц старого проезда или срок, после
    /// которого штраф обычно не идёт.
    private var windowSource: String {
        switch request.window {
        case .period:
            switch request.source {
            case .itogi:         return String(localized: "окно из «Итогов»")
            case .oldestPending: return String(localized: "месяц самого старого неотмеченного проезда")
            }
        case .recent: return String(localized: "дольше штраф обычно не приходит")
        }
    }

    /// Одна шапка на обе вкладки: оценка крупно, факты постановлений мелко.
    private func summaryCard(_ ledger: FineLedger, possibleSum: Double, possibleCount: Int) -> some View {
        let owes = ledger.toPay > 0 || ledger.unknownAmountCount > 0
        return VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Могут прийти")
                    .font(.rounded(12, .semibold))
                    .foregroundStyle(Theme.textSecondary)
                // Оценка — тем же форматом, что в «Итогах» (Formatting.money):
                // одно число не пишется на двух экранах по-разному.
                Text(possibleSum > 0 ? "≈\u{00A0}" + Formatting.money(possibleSum) : String(localized: "ничего"))
                    .font(.numeral(30, .heavy))
                    .foregroundStyle(possibleSum > 0 ? Theme.danger : Theme.textPrimary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.55)
                // Окно — здесь, у суммы: «Пришли» и «К оплате» им не ограничены.
                Text((possibleCount > 0
                      ? String(format: String(localized: "оценка по %@"), ItogiWords.passesDative(possibleCount))
                      : String(localized: "оценка по проездам с достоверным лимитом"))
                     + " · " + windowTitle)
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                Text(windowSource)
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textTertiary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if owes || ledger.arrivedCount > 0 {
                Divider().overlay(Theme.stroke)
                HStack(alignment: .top, spacing: 16) {
                    if owes {
                        figure(title: String(localized: "К оплате"),
                               value: ledger.toPay > 0 ? FineFormat.money(ledger.toPay)
                                                       : String(localized: "сумма не указана"),
                               caption: duesCaption(ledger))
                    }
                    figure(title: String(localized: "Пришли"),
                           value: "\(ledger.arrivedCount)",
                           caption: ledger.paidTotal > 0
                               ? String(format: String(localized: "оплачено %@"), FineFormat.money(ledger.paidTotal))
                               : nil)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statCard()
    }

    /// Ближайший срок среди неоплаченных (список уже упорядочен по нему) и
    /// «и без суммы: N» — дописано к сроку, а не вместо него.
    private func duesCaption(_ ledger: FineLedger) -> String? {
        var parts: [String] = []
        switch ledger.received.first(where: { !$0.fine.isPaid })?.status {
        case .discount(let until)?:
            parts.append(String(format: String(localized: "льготный — до %@"), FineFormat.day(until)))
        case .due(let until)?:
            parts.append(String(format: String(localized: "Оплатить до %@"), FineFormat.day(until)))
        case .overdue(let since)?:
            parts.append(String(format: String(localized: "Срок оплаты прошёл %@"), FineFormat.day(since)))
        default:
            break
        }
        if ledger.unknownAmountCount > 0, ledger.toPay > 0 {
            parts.append(String(format: String(localized: "и без суммы: %lld"), ledger.unknownAmountCount))
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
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
        if ledger.received.isEmpty && ledger.marked.isEmpty {
            EmptyState(symbol: Icon.fines,
                       title: String(localized: "Пришедших штрафов нет"),
                       message: String(localized: "Пришло постановление — вставьте текст СМС или заполните форму: сверим с поездкой и напомним о сроке оплаты."),
                       actionTitle: "Внести штраф",
                       action: { entry = FineEntryRequest() })
        }
        if !ledger.received.isEmpty {
            ActionRowGroup(data: ledger.received) { receivedRow($0) }
        }
        if !ledger.marked.isEmpty {
            GroupTitle(title: String(localized: "Отмечены «пришёл» без постановления"))
            ActionRowGroup(data: ledger.marked) { markedRow($0) }
        }
    }

    private var footnote: some View {
        VStack(alignment: .leading, spacing: 8) {
            // Где хранится — по iCloud: штрафы уходят в личный iCloud, когда он включён.
            (env.cloud.isEnabled ? Text("Хранится на телефоне и в вашем iCloud")
                                 : Text("Хранится только на телефоне"))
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
