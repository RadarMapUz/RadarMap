//
//  EnergySettingsPage.swift
//  RadarMap
//
//  Настройки → «Машина» (переделка 08.12): тип машины и обслуживание,
//  госномер и штрафы, автодневник с журналом заправок. Стоимость поездок
//  скрыта (`AppConfig.tripExpensesShown`): мастер, «Сколько стоит дорога»,
//  цены, «Как посчитано» и «Сверить с машиной» вернутся вместе с ней, а
//  введённые числа не стираются. Считает EnergySplit; страница показывает.
//

import SwiftUI

/// Что правится листом из строки сводки.
enum EnergyPart: Hashable, Identifiable {
    case type, range, schedule, place, electricity, gasShare, check
    case number(EnergyNumber)

    var id: String {
        switch self {
        case .number(let number): return number.id
        default: return String(describing: self)
        }
    }
}

struct EnergySettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var editing: EnergyPart?
    /// «Пройти по шагам» — мастер расходов; живёт вместе со стоимостью поездок.
    @State private var wizard = false
    /// «Заправился» / «Зарядился» — лист записи журнала (21.6).
    @State private var journalRequest: JournalEntryRequest?
    @State private var choosesType = false

    var body: some View {
        let settings = env.settings
        let expenses = env.showsCarLog(.expenses)
        Group {
            if expenses, wizard || (settings.fuelProfile.setupDone != true && settings.fuelProfile.isBlank) {
                EnergyWizard {
                    var profile = settings.fuelProfile
                    profile.setupDone = true
                    settings.fuelProfile = profile
                    withMotion(Motion.standard) { wizard = false }
                }
            } else {
                summary
            }
        }
        .settingsPage("Машина")
        .onChange(of: settings.carLog) { _, _ in env.carLogChanged() }
        .sheet(item: $editing) { part in
            EnergyEditSheet(part: part)
        }
        .sheet(isPresented: $choosesType) { VehicleTypeSheet() }
        .sheet(item: $journalRequest) { request in
            JournalEntrySheet(request: request,
                              kinds: request.mode == .charge ? env.journalChargeKinds : env.journalFillKinds)
        }
        .onAppear {
            env.usage.noteScreen("energy")
            #if DEBUG
            let args = ProcessInfo.processInfo.arguments
            if args.contains("-energyWizard") { wizard = true }
            if let demo = JournalDemo.request(args, env: env) {
                Task {
                    await Task.pause(seconds: 0.9)
                    journalRequest = demo
                }
            }
            if let i = args.firstIndex(of: "-energyEdit"), i + 1 < args.count {
                Task {
                    await Task.pause(seconds: 0.8)
                    if args[i + 1] == "type" { choosesType = true } else { editing = Self.debugPart(args[i + 1]) }
                }
            }
            #endif
        }
    }

    #if DEBUG
    private static func debugPart(_ name: String) -> EnergyPart? {
        switch name {
        case "range": return .range
        case "schedule": return .schedule
        case "place": return .place
        case "electricity": return .electricity
        case "check": return .check
        case "petrol": return .number(.per100(.petrol))
        default: return nil
        }
    }
    #endif

    // MARK: - Сводка

    /// Тип и обслуживание — сверху и без дневника; госномер и штрафы — своей
    /// группой; под дневником только журнал. Расходы, цены, «Как посчитано»
    /// и «Сверить с машиной» — под флагом стоимости поездок, данные не
    /// стираются.
    private var summary: some View {
        @Bindable var settings = env.settings
        let energy = settings.vehicleEnergy
        let profile = settings.fuelProfile
        let expenses = env.showsCarLog(.expenses)
        return ScrollViewReader { proxy in
        Form {
            Section {
                Button { choosesType = true } label: {
                    RowContent(symbol: EnergyText.symbol(energy), tone: energy.tone, title: String(localized: "Тип машины"),
                               titleWeight: .regular,
                               value: settings.needsHybridQuestion ? String(localized: "уточните") : energy.title,
                               valueKind: .choice,
                               valueTint: settings.needsHybridQuestion ? Theme.warning : nil, chevron: true)
                        .contentShape(Rectangle())
                }
                .tint(Theme.textPrimary)
                .accessibilityHint(Text("Изменить тип машины"))
                // Ссылки — с назначением, не маршрутом: страницу открывают и
                // из стека «Итогов», где строковых маршрутов нет.
                NavigationLink { MaintenancePage() } label: {
                    RowContent(title: String(localized: "Обслуживание"), titleWeight: .regular,
                               caption: MaintenanceText.summary(env.maintenance.states(),
                                                                hasOdometer: env.maintenance.odometerKm != nil))
                }
            }
            .listRowBackground(Theme.surface)

            FineCheckSection()

            Section {
                SettingsToggle("Вести автодневник", caption: "журнал заправок и расход по факту",
                               isOn: $settings.carLog)
                if settings.carLog {
                    let count = env.energyJournal.entries.count
                    NavigationLink { EnergyJournalPage() } label: {
                        RowContent(title: String(localized: "Журнал заправок"), titleWeight: .regular,
                                   value: count > 0 ? String(format: String(localized: "%lld записей"), count) : nil,
                                   valueKind: .choice)
                    }
                }
            } header: {
                FormHeader("Автодневник")
            }
            .listRowBackground(Theme.surface)

            if expenses {
                Section {
                    EnergyExamples(compact: false)
                } header: {
                    FormHeader("Сколько стоит дорога")
                }
                .listRowBackground(Theme.surface)
                journalSection
                Section {
                    machineRows(energy: energy, profile: profile)
                } header: {
                    FormHeader("Машина")
                }
                .listRowBackground(Theme.surface)
                .id("machine")
                Section {
                    ForEach(EnergyNumber.prices(for: energy, profile: profile)) { number in
                        valueRow(EnergyText.title(number, energy: energy), value: priceValue(number, profile)) {
                            editing = .number(number)
                        }
                    }
                    if FuelCost.needsPriceUpdate(profile: profile, now: Date()) {
                        Label("Цены не обновлялись больше двух месяцев — проверьте, не изменились ли.",
                              systemImage: "exclamationmark.circle")
                            .foregroundStyle(Theme.warning)
                    }
                } header: {
                    FormHeader("Цены")
                } footer: {
                    FormFooter(verbatim: priceFooter(profile))
                }
                .listRowBackground(Theme.surface)
                .id("prices")
                Section {
                    SettingsExplainer(verbatim: EnergyText.explanation(profile: profile, energy: energy,
                                                                       model: env.energyLedger.model),
                                      title: "Как посчитано", symbol: "function")
                    if energy != .fuel {
                        Button { editing = .check } label: {
                            Label("Сверить с машиной", systemImage: "gauge.with.dots.needle.33percent")
                        }
                    }
                    Button { withMotion(Motion.standard) { wizard = true } } label: {
                        Label("Пройти настройку по шагам", systemImage: "list.bullet.clipboard")
                    }
                }
                .listRowBackground(Theme.surface)
                .id("formula")
            }
        }
        #if DEBUG
        .onAppear {
            // Снимки без касаний: `-energyScroll machine|prices|formula`.
            let args = ProcessInfo.processInfo.arguments
            if let i = args.firstIndex(of: "-energyScroll"), i + 1 < args.count {
                Task {
                    await Task.pause(seconds: 1)
                    proxy.scrollTo(args[i + 1], anchor: .top)
                }
            }
        }
        #endif
        }
    }

    /// Журнал заправок и зарядок (21.6): записать в одно касание и открыть список.
    private var journalSection: some View {
        let count = env.energyJournal.entries.count
        return Section {
            JournalActionRows { journalRequest = $0 }
            NavigationLink {
                EnergyJournalPage()
            } label: {
                LabeledContent {
                    if count > 0 { Text(String(localized: "\(count) записей")) }
                } label: {
                    Label("Журнал заправок", systemImage: "list.bullet.rectangle")
                }
            }
        } header: {
            FormHeader("Заправки и зарядки")
        }
        .id("journal")
    }

    @ViewBuilder
    private func machineRows(energy: VehicleEnergy, profile: FuelProfile) -> some View {
        if energy.plugs {
            valueRow(String(localized: "Запас на электричестве"),
                     value: profile.realRangeKm.map { "≈\u{00A0}" + EnergyText.km($0) }
                        ?? String(localized: "не указан")) { editing = .range }
            let kWh = profile.kWhPer100
            valueRow(String(localized: "Расход электричества"),
                     value: kWh.isEstimate
                        ? String(format: String(localized: "%@ · оценка"), EnergyText.per100Short(kWh.value, .electricity))
                        : EnergyText.per100Short(kWh.value, .electricity)) { editing = .electricity }
        }
        if energy == .hybrid {
            valueRow(String(localized: "Как заряжаете"),
                     value: EnergyText.schedule(profile.chargeSchedule ?? .nightly)) { editing = .schedule }
        }
        if energy.plugs {
            valueRow(String(localized: "Где заряжаете"),
                     value: EnergyText.place(profile.chargePlace ?? .home)) { editing = .place }
        }
        ForEach(EnergyNumber.consumption(for: energy, profile: profile)) { number in
            valueRow(EnergyText.title(number, energy: energy),
                     value: profile.rate(Self.fuel(of: number)).per100Km > 0
                        ? EnergyText.per100Short(number.value(in: profile), Self.fuel(of: number))
                        : String(localized: "не указан")) { editing = .number(number) }
            if case .per100(let fuel) = number, fuel != .petrol {
                valueRow(String(localized: "Пути на бензине"), value: EnergyText.percent(profile.secondShare)) {
                    editing = .gasShare
                }
            }
        }
    }

    private static func fuel(of number: EnergyNumber) -> Fuel {
        if case .per100(let fuel) = number { return fuel }
        return .petrol
    }

    private func priceValue(_ number: EnergyNumber, _ profile: FuelProfile) -> String {
        let value = number.value(in: profile)
        guard value > 0 else { return String(localized: "не указана") }
        return String(format: String(localized: "%1$@ за %2$@"), Formatting.money(value), EnergyText.priceUnit(number))
    }

    private func priceFooter(_ profile: FuelProfile) -> String {
        guard let updated = profile.pricesUpdatedAt else {
            return String(localized: "Цен по умолчанию нет: они меняются, своя цена честнее.")
        }
        return String(format: String(localized: "Обновлены %@. Через два месяца приложение напомнит проверить."),
                      updated.formatted(.dateTime.day().month(.wide).locale(Formatting.numberLocale)))
    }

    /// Строка «подпись — значение ›»: тап открывает лист одного числа.
    /// Значение не ломается по буквам: не влезает рядом — уходит под подпись
    /// (снимок 21.10: «5,5 / л/100 / км» столбиком).
    private func valueRow(_ title: String, value: String, action: @escaping () -> Void) -> some View {
        let label = Text(title)
            .foregroundStyle(Theme.textPrimary)
            .fixedSize(horizontal: false, vertical: true)
        let shown = Text(value)
            .foregroundStyle(Theme.textSecondary)
        return Button(action: action) {
            HStack(spacing: Theme.Space.inset) {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: Theme.Space.inset) {
                        label
                        Spacer(minLength: Theme.Space.gap)
                        shown.fixedSize()
                    }
                    VStack(alignment: .leading, spacing: Theme.Space.tight) {
                        label
                        shown.fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                Image(systemName: "chevron.right")
                    .font(.ui(12, .semibold))
                    .foregroundStyle(Theme.textTertiary)
                    .accessibilityHidden(true)
            }
            .contentShape(Rectangle())
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: "\(title), \(value)"))
        .accessibilityAddTraits(.isButton)
    }
}
