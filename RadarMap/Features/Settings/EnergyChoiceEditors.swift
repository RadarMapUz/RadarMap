//
//  EnergyChoiceEditors.swift
//  RadarMap
//
//  Выборы «Машины и расходов» (21.10): тип машины, как и где заряжаете,
//  доли. Карточками, а не пикерами: у каждого варианта — пример словами,
//  по которому человек узнаёт себя («Prius, Camry Hybrid»), а не термин.
//

import SwiftUI

// MARK: - Тип машины

struct EnergyTypePicker: View {
    @Environment(AppEnvironment.self) private var env
    /// Выбрали — мастер идёт дальше сам.
    var onPick: () -> Void = {}

    var body: some View {
        let current = env.settings.vehicleEnergy
        VStack(spacing: Theme.Space.gap) {
            ForEach(VehicleEnergy.allCases) { energy in
                EnergyChoiceCard(symbol: EnergyText.symbol(energy), tone: energy.tone, title: energy.title,
                                 subtitle: EnergyText.subtitle(energy),
                                 selected: energy == current && !env.settings.needsHybridQuestion) {
                    env.settings.chooseVehicle(energy)
                    onPick()
                }
            }
        }
    }
}

// MARK: - Лист «Тип машины»

/// Все шесть типов списком с отметкой: длинные названия на SE и по-узбекски
/// в сегмент не влезают. Подпись — что изменится в «Куда» и CarPlay
/// (`VehicleEnergy.stops`); запас хода — только у машин с розеткой.
struct VehicleTypeSheet: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let settings = env.settings
        let current = settings.vehicleEnergy
        let confirmed = !settings.needsHybridQuestion
        NavigationStack {
            Form {
                Section {
                    ForEach(VehicleEnergy.allCases) { energy in
                        SettingsChoiceRow(title: energy.title, caption: Self.caption(energy),
                                          symbol: EnergyText.symbol(energy),
                                          selected: confirmed && energy == current) {
                            settings.chooseVehicle(energy)
                        }
                    }
                }
                if confirmed, current.plugs {
                    Section {
                        FieldRow(String(localized: "Запас хода по паспорту, км")) {
                            NumberField(placeholder: "0", decimals: EnergyNumber.passport.decimals,
                                        value: EnergyNumber.passport.value(in: settings.fuelProfile)) {
                                settings.update(.passport, to: $0)
                            }
                            .accessibilityLabel(Text("Запас хода по паспорту, км"))
                        }
                    } footer: {
                        FormFooter("У китайских машин паспорт обычно выше реального. Нужен плитке «Зарядка» в CarPlay.")
                    }
                }
            }
            .settingsPage("Тип машины")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Готово") { dismiss() }
                }
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }

    /// «в «Куда» — АГНКС и АЗС».
    static func caption(_ energy: VehicleEnergy) -> String {
        let stops = energy.stops.map { kind -> String in
            switch kind {
            case .cng:      return String(localized: "АГНКС")
            case .lpg:      return String(localized: "пропан")
            case .charging: return String(localized: "зарядки")
            default:        return String(localized: "АЗС")
            }
        }
        return String(format: String(localized: "в «Куда» — %@"),
                      stops.joined(separator: " " + String(localized: "и") + " "))
    }
}

// MARK: - Как заряжаете

struct EnergyScheduleEditor: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let settings = env.settings
        let current = settings.fuelProfile.chargeSchedule ?? .nightly
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            ForEach(ChargeSchedule.allCases, id: \.self) { schedule in
                EnergyChoiceCard(symbol: EnergyText.scheduleSymbol(schedule),
                                 title: EnergyText.schedule(schedule),
                                 subtitle: Self.subtitle(schedule, range: settings.fuelProfile.realRangeKm),
                                 selected: schedule == current) {
                    var profile = settings.fuelProfile
                    profile.chargeSchedule = schedule
                    settings.fuelProfile = profile
                }
            }
            if current == .rarely {
                EnergyShareSlider(title: String(localized: "Пути на электричестве"),
                                  value: settings.fuelProfile.secondShare, range: 0...1) { share in
                    var profile = settings.fuelProfile
                    profile.secondShare = share
                    settings.fuelProfile = profile
                }
                .padding(.top, Theme.Space.tight)
            }
        }
    }

    /// Что значит график — словами, с запасом водителя.
    static func subtitle(_ schedule: ChargeSchedule, range: Double?) -> String {
        let reach = range.map { EnergyText.km($0) } ?? String(localized: "запас")
        switch schedule {
        case .nightly: return String(format: String(localized: "Каждое утро снова %@ на электричестве"), reach)
        case .everyOtherDay: return String(format: String(localized: "%@ на два дня"), reach)
        case .weekly: return String(format: String(localized: "%@ на неделю"), reach)
        case .rarely: return String(localized: "Почти всё на бензине — доля ниже")
        }
    }
}

// MARK: - Где заряжаете

struct EnergyPlaceEditor: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let settings = env.settings
        let current = settings.fuelProfile.chargePlace ?? .home
        VStack(alignment: .leading, spacing: Theme.Space.gap) {
            ForEach(ChargePlace.allCases, id: \.self) { place in
                EnergyChoiceCard(symbol: EnergyText.placeSymbol(place), title: EnergyText.place(place),
                                 subtitle: Self.subtitle(place), selected: place == current) {
                    var profile = settings.fuelProfile
                    profile.chargePlace = place
                    settings.fuelProfile = profile
                }
            }
            if current == .both {
                EnergyShareSlider(title: String(localized: "Доля дома"),
                                  value: settings.fuelProfile.homeChargeShare ?? AppConfig.energyHomeChargeShareDefault,
                                  range: 0.05...0.95) { share in
                    var profile = settings.fuelProfile
                    profile.homeChargeShare = share
                    settings.fuelProfile = profile
                }
                .padding(.top, Theme.Space.tight)
            }
        }
    }

    static func subtitle(_ place: ChargePlace) -> String {
        switch place {
        case .home: return String(localized: "По домашнему тарифу — дешевле всего")
        case .station: return String(localized: "По цене зарядной станции")
        case .both: return String(localized: "Обе цены, доля — ниже")
        }
    }
}

// MARK: - Доли

/// Ползунок доли с шагом 5 % и значением голосом словами.
struct EnergyShareSlider: View {
    let title: String
    let value: Double
    let range: ClosedRange<Double>
    let onChange: (Double) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            HStack {
                Text(title)
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Spacer(minLength: Theme.Space.gap)
                Text(EnergyText.percent(value))
                    .font(.ui(15, .bold).monospacedDigit())
                    .foregroundStyle(Theme.textPrimary)
            }
            .accessibilityHidden(true)
            // Шаг 5 % — тот же, к которому округляет запись: без него
            // VoiceOver шагал на десятую часть шкалы, и число в голосе
            // расходилось с сохранённым (было в «Расход и цены»).
            Slider(value: Binding(get: { value }, set: { onChange(($0 * 20).rounded() / 20) }),
                   in: range, step: 0.05)
                .accessibilityLabel(Text(verbatim: title))
                .accessibilityValue(Text(verbatim: EnergyText.percent(value)))
        }
        .statCard()
    }
}

/// Доля бензина у машины на газу — с подсказкой, откуда она берётся.
struct EnergyGasShareEditor: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        let settings = env.settings
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            EnergyShareSlider(title: String(localized: "Пути на бензине"),
                              value: settings.fuelProfile.secondShare, range: 0...0.9) { share in
                var profile = settings.fuelProfile
                profile.secondShare = share
                settings.fuelProfile = profile
            }
            Text("Обычно 5–10 % — когда АГНКС нет рядом или там очередь.")
                .font(.ui(12))
                .foregroundStyle(Theme.textTertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}
