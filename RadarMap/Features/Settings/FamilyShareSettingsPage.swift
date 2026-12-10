//
//  FamilyShareSettingsPage.swift
//  RadarMap
//
//  Настройки → «Близкие видят прибытие» (12б.6, 22.1): список
//  близких со статусом и режимом, «Добавить близкого», имя водителя для них,
//  «Пауза до завтра». Ссылку отправляет сам водитель — со страницы человека
//  (FamilyRecipientPage).
//

import SwiftUI

struct FamilyShareSettingsPage: View {
    @Environment(AppEnvironment.self) private var env
    @State private var adding = false
    @State private var newName = ""
    /// Только что добавленный — сразу на его страницу: там «Отправить ссылку».
    @State private var opened: UUID?
    /// «Убрать» смахиванием спрашивает — как на странице близкого.
    @State private var removing: FamilyRecipient?

    var body: some View {
        let family = env.family
        let circle = family.circle
        let paused = circle.isPaused(now: Date())
        Form {
            if !env.config.current.isEtaShareEnabled {
                Section { ServerPausedNote() }
            }
            if circle.recipients.isEmpty {
                Section {
                    EmptyState(symbol: "person.2.fill", title: String(localized: "Близких пока нет"),
                               message: String(localized: "По ссылке видно, когда вы будете дома."),
                               actionTitle: "Добавить близкого", action: startAdding, card: false)
                        .listRowBackground(Color.clear)
                }
            } else {
            Section {
                ForEach(circle.recipients) { recipient in
                    NavigationLink {
                        FamilyRecipientPage(id: recipient.id)
                    } label: {
                        FamilyRecipientRow(recipient: recipient, isLive: family.liveIDs.contains(recipient.id),
                                           isPaused: paused)
                    }
                    .swipeActions {
                        Button("Убрать", role: .destructive) { removing = recipient }
                    }
                    // Свайп VoiceOver не делает — то же действием ротора.
                    .accessibilityAction(named: Text("Убрать")) { removing = recipient }
                }
                if circle.canAdd {
                    Button("Добавить близкого", action: startAdding)
                }
            } header: {
                FormHeader("Кто видит")
            } footer: {
                if circle.recipients.contains(where: { $0.linkLost == true }) {
                    FormFooter("После переноса на новый iPhone ссылку нужно отправить снова.")
                } else if !circle.canAdd {
                    FormFooter("Уже пятеро — больше нельзя.")
                }
            }
            }

            Section {
                LabeledContent {
                    TextField("Водитель", text: Binding(get: { circle.driverName },
                                                        set: { family.setDriverName($0) }))
                        .textInputAutocapitalization(.words)
                        .multilineTextAlignment(.trailing)
                        .accessibilityLabel(Text("Ваше имя для близких"))
                } label: {
                    Text("Ваше имя")
                }
                if !circle.recipients.isEmpty {
                    if paused {
                        Button("Снять паузу") { family.resumeSharing() }
                    } else {
                        Button("Пауза до завтра") { family.pauseUntilTomorrow() }
                    }
                }
            } header: {
                FormHeader("Для всех близких")
            } footer: {
                FormFooter(paused ? "До завтра поездок не видит никто." : "Пусто — «Водитель».")
            }

            Section {
                SettingsExplainer([
                    "«Когда еду домой» — поездку домой приложение узнаёт по цели маршрута, по вашему распорядку (как подсказку «Домой») или по кнопке «Еду домой» в поездке. В смене таксиста — по цели и кнопке.",
                    "Близкий видит только время и «в пути / задерживается / дома» — ни карты, ни точки, ни маршрута, ни скорости.",
                    "На сервер уходят время, статус и ваше имя для близких. Хранятся в памяти сервера, пока идёт поездка, и гаснут сами.",
                    "Ссылка постоянная. Ушла не тому — «Сменить ссылку» у этого человека: остальные не заметят.",
                    "В начале поездки домой — строка «Мама увидит, что вы едете домой» (раз в день), пауза — пункт «Пауза для близких» в меню «…». «Я пассажир» — не видит никто.",
                ])
            }
        }
        .settingsPage("Близкие видят прибытие")
        .navigationDestination(item: $opened) { FamilyRecipientPage(id: $0) }
        .confirmationDialog(Text(String(format: String(localized: "Убрать «%@»?"), removing?.name ?? "")),
                            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                            titleVisibility: .visible, presenting: removing) { recipient in
            Button("Убрать", role: .destructive) { family.remove(recipient.id) }
            Button("Отмена", role: .cancel) {}
        } message: { _ in
            Text("Ссылка перестанет работать.")
        }
        .alert("Кто ждёт вас дома?", isPresented: $adding) {
            TextField("Например, «Мама»", text: $newName)
            Button("Добавить") { opened = family.add(name: newName) }
            Button("Отмена", role: .cancel) {}
        } message: {
            Text("Имя видно только вам.")
        }
        #if DEBUG
        .onAppear {
            family.showDemoLive()
            // Скриншот-хук `-familyOpenFirst N`: сразу страница N-го близкого.
            let args = ProcessInfo.processInfo.arguments
            if let i = args.firstIndex(of: "-familyOpenFirst"), opened == nil {
                let n = i + 1 < args.count ? Int(args[i + 1]) ?? 0 : 0
                opened = circle.recipients.indices.contains(n) ? circle.recipients[n].id : nil
            }
        }
        #endif
    }

    private func startAdding() {
        newName = ""
        adding = true
    }

    /// Справа в корне настроек: кто видит, «пауза до завтра», «выключено» или «нет».
    static func summary(_ circle: FamilyCircle, now: Date = Date()) -> String {
        guard !circle.recipients.isEmpty else { return String(localized: "нет") }
        if circle.isPaused(now: now) { return String(localized: "пауза до завтра") }
        let names = circle.recipients.filter(\.enabled).map(\.name)
        guard let first = names.first else { return String(localized: "выключено") }
        // Первое имя и сколько ещё: список имён сжимал заголовок строки.
        return names.count > 1 ? first + " +\(names.count - 1)" : first
    }
}

/// Строка близкого: смайлик (или первая буква), имя, режим и что сейчас.
struct FamilyRecipientRow: View {
    let recipient: FamilyRecipient
    let isLive: Bool
    let isPaused: Bool

    var body: some View {
        HStack(spacing: 12) {
            FamilyAvatar(recipient: recipient)
            VStack(alignment: .leading, spacing: 2) {
                Text(recipient.name)
                    .font(.ui(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                Text(statusText)
                    .font(.ui(12))
                    .foregroundStyle(statusTint)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .combine)
    }

    private var statusText: String {
        let mode = recipient.mode.title
        if !recipient.enabled { return String(localized: "Выключено") }
        if recipient.linkLost == true { return String(localized: "Ссылка не перенеслась — отправьте заново") }
        if recipient.linkSentAt == nil { return String(localized: "Ссылка ещё не отправлена") }
        if isPaused { return String(format: String(localized: "%@ · пауза до завтра"), mode) }
        if isLive { return String(format: String(localized: "%@ · видит сейчас"), mode) }
        return mode
    }

    private var statusTint: Color {
        if recipient.enabled, recipient.linkSentAt == nil { return Theme.warning }
        if recipient.enabled, isLive, !isPaused { return Theme.success }
        return Theme.textSecondary
    }
}

/// Кружок со смайликом близкого; без смайлика — первая буква имени.
struct FamilyAvatar: View {
    let recipient: FamilyRecipient
    var size: CGFloat = 40

    var body: some View {
        ZStack {
            Circle().fill(Theme.quietFill)
            if recipient.emoji.isEmpty {
                Text(verbatim: String(recipient.name.prefix(1)).uppercased())
                    .font(.uiFree(size * 0.45, .bold))
                    .foregroundStyle(Theme.accent)
            } else {
                Text(verbatim: recipient.emoji)
                    .font(.uiFree(size * 0.55))
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

extension FamilyRecipient.Mode {
    var title: String {
        switch self {
        case .home: String(localized: "Когда еду домой")
        case .everyTrip: String(localized: "Каждая поездка")
        }
    }
}
