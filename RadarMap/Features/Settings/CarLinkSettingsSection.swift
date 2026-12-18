//
//  CarLinkSettingsSection.swift
//  RadarMap
//
//  «Только в машине» (26.2): выбор устройства машины из подключённых сейчас
//  и одноразовое предложение режима тем, у кого CarPlay уже подключался.
//

import SwiftUI

/// Предложение «Начинать поездку только в машине?» — один раз, не молча.
struct CarOnlyOfferSection: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        // Ревизия — подписка на ответ: сами флаги лежат в Storage.
        let _ = env.carOnlyOfferRevision
        if env.offersCarOnlyMode {
            Section {
                VStack(alignment: .leading, spacing: Theme.Space.inset) {
                    CardHeader(symbol: "car.fill", title: String(localized: "Начинать поездку только в машине?"))
                    Text("Поездка начнётся при подключении к машине и закончится при отключении. Такси и автобус не запишутся, а о камерах вне машины уведомления не придут.")
                        .font(.ui(15))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    PrimaryButton(title: "Включить") { env.answerCarOnlyOffer(accept: true) }
                    SecondaryButton(title: "Не сейчас", touch: .cancel) { env.answerCarOnlyOffer(accept: false) }
                }
                .padding(.vertical, Theme.Space.tight)
            }
            .listRowBackground(Theme.surface)
        }
    }
}

/// «Моя машина»: CarPlay — всегда своя; Bluetooth — выбранный здесь. Строки
/// одной сетки — плитка 30, имя, справа значение или кнопка; пока магнитолы
/// нет — тихая строка, как её добавить, без сноски (она повторяла бы то же).
struct CarLinkDevicesSection: View {
    @Environment(AppEnvironment.self) private var env

    var body: some View {
        @Bindable var settings = env.settings
        let chosen = settings.carDevices
        let connected = CarLink.candidates(env.carLink.ports)
            .filter { port in port.kind == .bluetooth && !CarLink.matches(port, chosen) }
        let empty = chosen.isEmpty && connected.isEmpty
        Section {
            RowContent(symbol: "car.fill", tone: .blue, title: "CarPlay", titleWeight: .regular,
                       value: String(localized: "всегда"), valueKind: .choice)
            ForEach(chosen) { device in
                HStack(spacing: RowMetrics.gap) {
                    RowContent(symbol: "car.side.fill", tone: .blue, title: device.name, titleWeight: .regular)
                    Button(role: .destructive) {
                        settings.carDevices.removeAll { $0.uid == device.uid }
                        env.carLink.chosenChanged()
                    } label: {
                        Image(systemName: "minus.circle.fill")
                            .font(.ui(19))
                    }
                    .buttonStyle(.borderless) // lint:allow строка Form: иначе касание забирает вся строка
                    .tapTarget()
                    .accessibilityLabel(Text("Убрать"))
                }
            }
            ForEach(connected, id: \.uid) { port in
                let headphones = CarLink.looksLikeHeadphones(port.name)
                Button {
                    settings.carDevices.append(CarAudioDevice(uid: port.uid, name: port.name))
                    env.carLink.chosenChanged()
                } label: {
                    HStack(spacing: RowMetrics.gap) {
                        RowContent(symbol: headphones ? "headphones" : "antenna.radiowaves.left.and.right",
                                   tone: .neutral, title: port.name, titleWeight: .regular,
                                   caption: headphones
                                       ? String(localized: "Похоже на наушники — с ними поездка начнётся и в такси")
                                       : nil)
                        Image(systemName: "plus.circle.fill")
                            .font(.ui(19))
                            .foregroundStyle(Theme.accent)
                            .accessibilityHidden(true)
                    }
                    .contentShape(Rectangle())
                }
                .tint(Theme.textPrimary)
                .accessibilityHint(Text("Добавить как свою машину"))
            }
            if empty {
                HStack(spacing: RowMetrics.gap) {
                    IconBadge(symbol: "plus", tint: Theme.textTertiary, size: RowMetrics.badge)
                    Text("Подключите магнитолу по Bluetooth — она появится здесь")
                        .font(.ui(15))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .accessibilityElement(children: .combine)
            }
        } header: {
            FormHeader("Моя машина")
        } footer: {
            if !empty {
                FormFooter("Поездка начинается при подключении к этим устройствам.")
            }
        }
        .listRowBackground(Theme.surface)
        .onAppear { env.carLink.refresh(reason: "настройки") }
    }
}
