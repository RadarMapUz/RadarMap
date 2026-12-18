//
//  EnergyJournalPage.swift
//  RadarMap
//
//  «Машина» → «Журнал заправок» (21.6): «Записать заправку» сверху, расход
//  по факту, записи по месяцам. Суммы записей и месяцев — только со
//  стоимостью поездок. Тап по записи — правка, удаление — в листе записи.
//  Всё считает EnergyJournal; страница только показывает.
//

import SwiftUI

struct EnergyJournalPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var request: JournalEntryRequest?

    var body: some View {
        let entries = env.energyJournal.entries
        let months = EnergyJournal.months(entries, calendar: .current)
        let money = env.showsCarLog(.expenses)
        Form {
            if entries.isEmpty {
                Section {
                    EmptyState(symbol: "list.bullet.rectangle", title: String(localized: "Записей пока нет"),
                               message: String(localized: "Две заправки «до полного» с пробегом — и появится расход по факту."),
                               card: false)
                        .listRowBackground(Color.clear)
                }
                .listRowBackground(Theme.surface)
            }
            Section {
                JournalActionRows { request = $0 }
            }
            .listRowBackground(Theme.surface)
            measuredSection(entries)
            ForEach(months) { month in
                Section {
                    ForEach(month.entries) { entry in
                        Button { request = .edit(entry) } label: { JournalRow(entry: entry, showsMoney: money) }
                            .tint(Theme.textPrimary)
                    }
                } header: {
                    // Сумма месяца не ломается: не влезает рядом — уходит
                    // под месяц (крупный шрифт: «811 100 / soʻm»).
                    if money {
                        ViewThatFits(in: .horizontal) {
                            HStack(alignment: .firstTextBaseline) {
                                Text(verbatim: JournalText.month(month.start))
                                Spacer(minLength: Theme.Space.gap)
                                Text(verbatim: Formatting.money(month.amount)).fixedSize()
                            }
                            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                                Text(verbatim: JournalText.month(month.start))
                                Text(verbatim: Formatting.money(month.amount))
                            }
                        }
                    } else {
                        FormHeader(verbatim: JournalText.month(month.start))
                    }
                }
                .listRowBackground(Theme.surface)
            }
        }
        .settingsPage("Журнал заправок")
        .sheet(item: $request) { request in
            JournalEntrySheet(request: request,
                              kinds: request.mode == .charge ? env.journalChargeKinds : env.journalFillKinds)
        }
        .onAppear {
            env.energyJournal.reloadIfNeeded()
            env.usage.noteScreen("energyJournal")
            #if DEBUG
            if let demo = JournalDemo.request(ProcessInfo.processInfo.arguments, env: env) {
                Task {
                    await Task.pause(seconds: 0.9)
                    request = demo
                }
            }
            #endif
        }
    }

    /// «По факту: 5,8 л/100 км · последние 620 км» — по последнему отрезку
    /// «бак к баку» каждого топлива; нет отрезка — нет строки.
    @ViewBuilder
    private func measuredSection(_ entries: [JournalEntry]) -> some View {
        let latest = Fuel.allCases.compactMap { EnergyJournal.latest(entries, fuel: $0) }
        if !latest.isEmpty {
            Section {
                ForEach(latest, id: \.fuel) { measured in
                    // Бензин машины с батареей — на весь пробег вместе с
                    // электрическими км, не расход двигателя (ревью 21.6).
                    let mixed = measured.fuel == .petrol && env.settings.vehicleEnergy.plugs
                    LabeledContent {
                        Text(mixed ? JournalText.perTrip100(measured.per100)
                                   : EnergyText.per100Short(measured.per100, measured.fuel))
                            .foregroundStyle(Theme.textPrimary)
                    } label: {
                        VStack(alignment: .leading, spacing: Theme.Space.tight) {
                            Text(measured.fuel.title)
                            Text(String(format: String(localized: "последние %@"), EnergyText.km(measured.km)))
                                .font(.ui(12))
                                .foregroundStyle(Theme.textSecondary)
                            if mixed {
                                Text(JournalText.wholeTripNote)
                                    .font(.ui(12))
                                    .foregroundStyle(Theme.textSecondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                }
            } header: {
                FormHeader("Расход по факту")
            } footer: {
                FormFooter("Между заправками «до полного» с пробегом с панели.")
            }
            .listRowBackground(Theme.surface)
        }
    }
}

/// «Заправился» / «Зарядился» строками формы — то, что есть у этой машины.
struct JournalActionRows: View {
    @Environment(AppEnvironment.self) private var env
    let open: (JournalEntryRequest) -> Void

    var body: some View {
        ForEach(env.journalModes, id: \.self) { mode in
            Button { open(JournalEntryRequest(mode: mode)) } label: {
                Label(JournalText.action(mode), systemImage: JournalText.actionSymbol(mode))
                    .font(.ui(15, .semibold))
            }
        }
    }
}

/// Строка записи: вид, когда, сколько и по чём, сумма.
struct JournalRow: View {
    let entry: JournalEntry
    /// Суммы скрыты вместе со стоимостью поездок (`AppConfig.tripExpensesShown`).
    var showsMoney = AppConfig.tripExpensesShown

    var body: some View {
        let title = Text(JournalText.title(entry.kind))
            .font(.ui(15, .semibold))
            .foregroundStyle(Theme.textPrimary)
        let amount = showsMoney ? Formatting.money(entry.amount)
                                : EnergyText.amount(entry.quantity, entry.kind.fuel)
        let money = Text(amount)
            .font(.ui(15, .semibold))
            .foregroundStyle(Theme.textPrimary)
        HStack(alignment: .top, spacing: Theme.Space.inset) {
            IconBadge(symbol: JournalText.symbol(entry.kind),
                      size: RowMetrics.badge)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                // Сумма не ломается по буквам: не влезает рядом — уходит под вид.
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline, spacing: Theme.Space.gap) {
                        title
                        Spacer(minLength: Theme.Space.gap)
                        money.fixedSize()
                    }
                    VStack(alignment: .leading, spacing: Theme.Space.tight) {
                        title
                        money
                    }
                }
                Text(JournalText.date(entry.date))
                    .font(.ui(12))
                    .foregroundStyle(Theme.textSecondary)
                let detail = showsMoney ? JournalText.detail(entry) : JournalText.detailWithoutMoney(entry)
                if !detail.isEmpty {
                    Text(detail)
                        .font(.ui(12))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .padding(.vertical, Theme.Space.tight)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: [JournalText.title(entry.kind), amount, JournalText.date(entry.date),
                                            showsMoney ? JournalText.detail(entry) : JournalText.detailWithoutMoney(entry)]
            .filter { !$0.isEmpty }.joined(separator: ", ")))
        .accessibilityHint(Text("Изменить запись"))
    }
}


/// «+» рядом со строкой расходов в «Итогах»: одна запись у машины — одно
/// касание до листа; заправка и зарядка — меню из двух строк.
struct JournalAddButton: View {
    @Environment(AppEnvironment.self) private var env
    let open: (JournalEntryRequest) -> Void

    var body: some View {
        let modes = env.journalModes
        Group {
            if modes.count == 1, let only = modes.first {
                Button { open(JournalEntryRequest(mode: only)) } label: { face }
                    .accessibilityLabel(Text(JournalText.action(only)))
            } else {
                Menu {
                    ForEach(modes, id: \.self) { mode in
                        Button { open(JournalEntryRequest(mode: mode)) } label: {
                            Label(JournalText.action(mode), systemImage: JournalText.actionSymbol(mode))
                        }
                    }
                } label: { face }
                    .accessibilityLabel(Text("Записать заправку или зарядку"))
            }
        }
        .buttonStyle(PressableStyle())
    }

    private var face: some View {
        Image(systemName: "plus")
            .font(.ui(19, .bold))
            .foregroundStyle(Theme.accent)
            .frame(width: 30)
            .frame(maxHeight: .infinity)
            .statCard(padding: 12)
            .contentShape(Rectangle())
    }
}
