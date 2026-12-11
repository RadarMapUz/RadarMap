//
//  JournalEntrySheet.swift
//  RadarMap
//
//  «Заправился» / «Зарядился» (21.6): количество и сумма — и всё, курсор
//  сразу в количестве, время — сейчас. Цена за единицу видна, пока человек
//  печатает. Пробег с панели и «до полного» — по желанию: из них считается
//  реальный расход.
//
//  Сомнение («меньше прошлой записи») — строкой под полями, без алерта.
//  Сумма и цена — только со стоимостью поездок (`AppConfig.tripExpensesShown`);
//  без неё запись хранит прежнюю сумму, а вопрос о цене в расчёте не звучит.
//

import SwiftUI

struct JournalEntrySheet: View {
    let request: JournalEntryRequest
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss

    @State private var form: JournalForm
    @State private var stableID = UUID()
    /// «Обновить цену в расчёте?» — запись и предложение.
    @State private var priceAsk: PriceAsk?
    @State private var confirmsDelete = false
    @FocusState private var focus: Field?

    private enum Field { case quantity, amount, odometer }
    /// Подсказка в пустом поле — цифра, переводить нечего.
    private static let zero = "0"

    private struct PriceAsk: Identifiable {
        let entry: JournalEntry
        let update: EnergyJournal.PriceUpdate
        var id: UUID { entry.id }
    }

    init(request: JournalEntryRequest, kinds: [JournalKind]) {
        self.request = request
        if let entry = request.editing {
            _form = State(initialValue: JournalForm(entry: entry))
        } else {
            var form = JournalForm(kind: kinds.first ?? (request.mode == .charge ? .homeCharge : .petrol),
                                   now: Date())
            #if DEBUG
            if let demo = request.demo { form = demo }
            #endif
            _form = State(initialValue: form)
        }
    }

    private var kinds: [JournalKind] {
        let offered = request.mode == .charge ? env.journalChargeKinds : env.journalFillKinds
        // Правка записи другого вида (машину сменили) — её вид тоже в списке.
        return offered.contains(form.kind) ? offered : offered + [form.kind]
    }

    private var entryID: UUID { request.editing?.id ?? stableID }

    var body: some View {
        let money = env.showsCarLog(.expenses)
        let draft = form.entry(id: entryID, needsAmount: money)
        // Сомнение в цене — о деньгах; без стоимости поездок его не показываем.
        let doubts = (draft.map { EnergyJournal.doubts($0, among: env.energyJournal.entries) } ?? []).filter {
            if case .price = $0 { return money }
            return true
        }
        NavigationStack {
            Form {
                whatSection
                amountSection(doubts: doubts, money: money)
                odometerSection
                if request.editing != nil {
                    Section {
                        SettingsDangerRow(title: "Удалить запись") { confirmsDelete = true }
                    }
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .scrollContentBackground(.hidden)
            .navigationPageChrome()
            .navigationTitle(JournalText.sheetTitle(request.mode))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Отмена") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Сохранить") { save(draft) }
                        .disabled(draft == nil)
                }
            }
            .alert(priceTitle, isPresented: Binding(get: { priceAsk != nil },
                                                    set: { if !$0 { priceAsk = nil } }),
                   presenting: priceAsk) { ask in
                Button(ask.update.old > 0 ? String(localized: "Обновить цену") : String(localized: "Поставить")) {
                    finish(ask.entry, price: ask.update)
                }
                Button(ask.update.old > 0 ? String(localized: "Оставить прежнюю") : String(localized: "Не ставить"),
                       role: .cancel) {
                    finish(ask.entry, price: nil)
                }
            } message: { ask in
                Text(priceMessage(ask))
            }
            .confirmationDialog("Удалить запись?", isPresented: $confirmsDelete, titleVisibility: .visible) {
                Button("Удалить", role: .destructive) {
                    if let id = request.editing?.id { env.deleteJournalEntry(id) }
                    dismiss()
                }
                Button("Отмена", role: .cancel) {}
            }
        }
        .presentationDetents([.large])
        .sheetChrome()
        .onAppear {
            // Новая запись — сразу печатать количество: одно касание до ввода.
            if request.editing == nil, form.quantity.isEmpty { focus = .quantity }
        }
    }

    // MARK: - Разделы

    /// Вид — своей строкой без фона над карточкой: в одной секции с датой
    /// переключатель рвал карточку (снимок 21.10 — кромка и линия поверх).
    @ViewBuilder
    private var whatSection: some View {
        if kinds.count > 1 {
            Section {
                Picker(selection: $form.kind) {
                    ForEach(kinds, id: \.self) { kind in
                        Text(JournalText.choice(kind)).tag(kind)
                    }
                } label: {
                    Text(JournalText.sheetTitle(request.mode))
                }
                .pickerStyle(.segmented)
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets())
            }
        }
        Section {
            DatePicker(selection: $form.date, in: ...Date()) {
                Text("Когда")
            }
        }
    }

    private func amountSection(doubts: [EnergyJournal.Doubt], money: Bool) -> some View {
        let fuel = form.kind.fuel
        return Section {
            FieldRow(String(format: String(localized: "Количество, %@"), fuel.unit)) {
                TextField(Self.zero, text: $form.quantity)
                    .keyboardType(.decimalPad)
                    .multilineTextAlignment(.trailing)
                    .focused($focus, equals: .quantity)
                    .frame(minWidth: 80)
                    .accessibilityLabel(Text(verbatim: String(format: String(localized: "Количество, %@"), fuel.unit)))
            }
            if money {
                FieldRow(String(localized: "Сумма, сум")) {
                    TextField(Self.zero, text: Binding(get: { form.amount }, set: {
                        form.amount = FineForm.groupedDigits($0)
                    }))
                        .keyboardType(.numberPad)
                        .multilineTextAlignment(.trailing)
                        .focused($focus, equals: .amount)
                        .frame(minWidth: 80)
                        .accessibilityLabel(Text("Сумма, сум"))
                }
                if let price = form.unitPrice {
                    LabeledContent {
                        Text(JournalText.unitPrice(price, fuel))
                            .foregroundStyle(doubts.isEmpty ? Theme.textSecondary : Theme.warning)
                    } label: {
                        Text("Цена")
                    }
                }
            }
            ForEach(Array(doubts.enumerated()), id: \.offset) { _, doubt in
                Label(JournalText.doubt(doubt, kind: form.kind), systemImage: "exclamationmark.circle")
                    .font(.ui(12, .semibold))
                    .foregroundStyle(Theme.warning)
                    .fixedSize(horizontal: false, vertical: true)
            }
        } header: {
            FormHeader("Сколько")
        }
    }

    private var odometerSection: some View {
        Section {
            FieldRow(String(localized: "Пробег с панели, км")) {
                TextField(String(localized: "по желанию"), text: Binding(get: { form.odometer }, set: {
                    form.odometer = FineForm.groupedDigits($0)
                }))
                    .keyboardType(.numberPad)
                    .multilineTextAlignment(.trailing)
                    .focused($focus, equals: .odometer)
                    .frame(minWidth: 80)
                    .accessibilityLabel(Text("Пробег с панели, км"))
            }
            Toggle(isOn: $form.full) {
                Text(JournalText.fullTitle(request.mode))
                    .fixedSize(horizontal: false, vertical: true)
            }
        } footer: {
            FormFooter("Пробег и «до полного» — для расхода по факту.")
        }
    }

    // MARK: - Сохранение

    /// Сомнения уже стоят строкой под полями — второй раз алертом не спрашиваем.
    private func save(_ draft: JournalEntry?) {
        guard let draft else { return }
        askPrice(draft)
    }

    /// Цена профиля — только по ответу. Правка, где цена не менялась, не спрашивает.
    private func askPrice(_ entry: JournalEntry) {
        let unchanged = request.editing.map { $0.unitPrice == entry.unitPrice && $0.kind == entry.kind } ?? false
        if !unchanged, env.showsCarLog(.expenses),
           let update = EnergyJournal.priceUpdate(for: entry, profile: env.settings.fuelProfile, now: Date()) {
            priceAsk = PriceAsk(entry: entry, update: update)
        } else {
            finish(entry, price: nil)
        }
    }

    private func finish(_ entry: JournalEntry, price: EnergyJournal.PriceUpdate?) {
        priceAsk = nil
        env.saveJournalEntry(entry, price: price)
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        dismiss()
    }

    private var priceTitle: String {
        guard let ask = priceAsk, ask.update.old <= 0 else { return String(localized: "Обновить цену в расчёте?") }
        return String(localized: "Поставить цену в расчёт?")
    }

    private func priceMessage(_ ask: PriceAsk) -> String {
        let fuel = ask.entry.kind.fuel
        let paid = JournalText.unitPrice(ask.update.new, fuel)
        guard ask.update.old > 0 else {
            return String(format: String(localized: "Вы заплатили %@. По этой цене будут считаться расходы поездок."), paid)
        }
        return String(format: String(localized: "Вы заплатили %1$@, в расчёте — %2$@."),
                      paid, JournalText.unitPrice(ask.update.old, fuel))
    }
}
