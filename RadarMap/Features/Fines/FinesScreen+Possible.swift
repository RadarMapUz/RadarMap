//
//  FinesScreen+Possible.swift
//  RadarMap
//
//  Вкладка «Могут прийти» экрана «Штрафы» (бывший лист «Возможные штрафы»):
//  каждый проезд окна со штрафной ступенью — строкой с суммой и «Пришёл /
//  Не пришёл». Пометка убирает сумму из всех сводок (запись + дневной
//  агрегат, TripStats.setFineOutcome) и отменяется той же кнопкой — деньги
//  списываются только рукой владельца. «Пришёл» открывает форму
//  постановления, сверенную с этим проездом.
//
//  В список идут только проезды с ДОСТОВЕРНЫМ лимитом — как в fineRisk:
//  сумма в сумах по догадке о классе дороги была бы ложью про деньги.
//  Рейтинг от пометки не меняется: он про езду, а не про почту МВД.
//

import SwiftUI

/// Строка вкладки: проезд + его запись (трек нужен карте проезда).
struct FineItem: Identifiable {
    let pass: PassedCamera
    let record: TripRecord
    let fine: Double
    var id: UUID { pass.id }
}

extension FinesScreen {

    /// Проезды окна со штрафной ступенью и достоверным лимитом, новые сверху.
    /// Отменённые остаются (бледными) — иначе «Вернуть» негде.
    static func possibleItems(_ history: [TripRecord], window: FinesWindow, now: Date) -> [FineItem] {
        let records: [TripRecord]
        switch window {
        case .period(let period, let anchor):
            records = TripHistory.records(history, period: period, anchor: anchor)
        case .recent:
            let since = now.addingTimeInterval(-Double(AppConfig.fineExpiresDays) * 86_400)
            records = history.filter { $0.startedAt >= since }
        }
        return records
            .flatMap { record in
                record.passed.compactMap { pass -> FineItem? in
                    guard pass.limitIsCertain, let limit = pass.limitKmh else { return nil }
                    let fine = FineSchedule.fine(overKmh: pass.speedKmh - Double(limit))
                    guard fine > 0 else { return nil }
                    return FineItem(pass: pass, record: record, fine: fine)
                }
            }
            .sorted { $0.pass.date > $1.pass.date }
    }

    /// Штрафные баллы закона, оценка. Отдельной карточкой и своим именем: слово
    /// «баллы» в приложении занято рейтингом, а эти начисляет ГАИ.
    func lawPointsCard(_ estimate: LawPoints.Estimate) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            Text("Штрафные баллы ГАИ")
                .font(.ui(12, .semibold))
                .foregroundStyle(Theme.textSecondary)
            Text(String(format: String(localized: "≈ %1$@ из %2$lld"),
                        Formatting.lawPoints(estimate.points), Int(FineSchedule.lawPointsLimit)))
                .font(.ui(19, .bold).monospacedDigit())
                .foregroundStyle(estimate.overLimit ? Theme.danger
                                 : estimate.nearLimit ? Theme.warning : Theme.textPrimary)
            ForEach(lawPointsLines(estimate), id: \.self) { line in
                Text(line)
                    .font(.ui(12))
                    .foregroundStyle(Theme.textTertiary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statCard()
    }

    private func lawPointsLines(_ estimate: LawPoints.Estimate) -> [String] {
        var lines: [String] = []
        if let start = estimate.periodStart {
            lines.append(String(format: String(localized: "за год с %@ · оценка, настоящий счёт — в E-jarimaball"),
                                start.formatted(.dateTime.day().month(.wide).locale(Formatting.numberLocale))))
        } else {
            lines.append(String(localized: "оценка, настоящий счёт — в E-jarimaball"))
        }
        if estimate.relief > 0 {
            lines.append(String(format: String(localized: "снято %@ за полгода без нарушений"),
                                Formatting.lawPoints(estimate.relief)))
        }
        if estimate.unknown > 0 {
            lines.append(String(format: String(localized: "Без данных о скорости, не считаем: %lld"), estimate.unknown))
        }
        if estimate.overLimit {
            lines.append(String(format: String(localized: "Больше %lld за год — материалы уходят в суд, лишение прав от полугода."),
                                Int(FineSchedule.lawPointsLimit)))
        } else if estimate.nearLimit {
            lines.append(String(format: String(localized: "С %lld баллов ГАИ предупреждает по СМС."),
                                Int(FineSchedule.lawPointsWarning)))
        }
        return lines
    }

    @ViewBuilder func possibleTab(_ items: [FineItem], sum: Double) -> some View {
        if items.isEmpty {
            emptyPossible
        } else {
            if let periodRisk = request.periodRisk, periodRisk > sum + 1000 {
                Label(String(format: String(localized: "В «Итогах» за период — %@: часть поездок старше сохранённых, их строк здесь нет"),
                             Formatting.money(periodRisk)),
                      systemImage: "internaldrive")
                    .font(.ui(12))
                    .foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, Theme.Space.tight)
            }
            ActionRowGroup(data: items) { possibleRow($0) }
        }
        // Справка — следующим уровнем стека, а не тремя карточками внутри списка.
        RowGroup(items: [ListRowItem(
            id: "explainer",
            symbol: "info.circle.fill",
            title: String(localized: "Как считаем и ступени штрафа"),
            action: { explainerOpen = true })])
    }

    private var emptyPossible: some View {
        EmptyState(symbol: "checkmark.shield.fill",
                   title: String(localized: "Проездов с риском штрафа нет"),
                   message: String(localized: "Отмечать «не пришёл» можно только по сохранённым поездкам — у самых старых остались лишь итоги дня."))
    }

    // MARK: - Строка проезда

    /// «Чт, 3 дек, 08:47 · 88 км/ч при 60» — когда и с какой скоростью.
    static func rowCaption(_ pass: PassedCamera) -> String {
        let moment = Formatting.dateAndClock(pass.date, .dateTime.weekday(.abbreviated).day().month(.abbreviated))
        let speed = Int(pass.speedKmh.rounded())
        if let limit = pass.limitKmh {
            return String(format: String(localized: "%1$@ · %2$lld км/ч при %3$lld"), moment, speed, limit)
        }
        return String(format: String(localized: "%1$@ · %2$lld км/ч"), moment, speed)
    }

    /// Строка группы: проезд (тап — его страница), сумма отдельной строкой —
    /// справа от адреса «≈ 2 200 000 сум» на SE не влезала, — и судьба штрафа.
    private func possibleRow(_ item: FineItem) -> some View {
        let outcome = item.pass.fineOutcome
        let expired = outcome == .pending && Date().timeIntervalSince(item.pass.date)
            > Double(AppConfig.fineExpiresDays) * 86400
        return VStack(alignment: .leading, spacing: 0) {
            Button {
                selectedPass = PassMapPayload(pass: item.pass, record: item.record)
            } label: {
                HStack(spacing: RowMetrics.gap) {
                    CameraIcon(kind: item.pass.kind, side: RowMetrics.badge)
                    RowContent(title: item.pass.location.isEmpty ? item.pass.kind.displayName
                                                                 : item.pass.location,
                               caption: Self.rowCaption(item.pass),
                               chevron: true)
                }
                .rowHead()
            }
            .buttonStyle(PressableStyle(.row))
            .accessibilityHint(Text("Открыть проезд"))

            // Кнопки — РЯДОМ с кнопкой проезда, не внутри: вложенные кнопки в
            // SwiftUI ненадёжны.
            RowFooter {
                Text(amountText(item))
                    .font(.ui(15, .bold).monospacedDigit())
                    .strikethrough(outcome == .dismissed)
                    .foregroundStyle(outcome == .pending ? Theme.danger
                                     : outcome == .paid ? Theme.textPrimary
                                     : Theme.textTertiary)
                if expired {
                    Text(String(format: String(localized: "Прошло больше %lld дней — обычно уже не приходит"),
                                AppConfig.fineExpiresDays))
                        .font(.ui(12))
                        .foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                actions(item, outcome: outcome)
            }
        }
        .opacity(outcome == .dismissed ? 0.6 : 1)
    }

    /// Ожидается — оценка «≈»; пришёл — сумма постановления, если внесена.
    private func amountText(_ item: FineItem) -> String {
        if item.pass.fineOutcome == .paid, let amount = item.pass.fineAmount {
            return FineFormat.money(amount)
        }
        // Оценка — форматом «Итогов» (Formatting.money), факт — точной суммой.
        return "≈\u{00A0}" + Formatting.money(item.fine)
    }

    @ViewBuilder
    private func actions(_ item: FineItem, outcome: PassedCamera.FineOutcome) -> some View {
        if item.pass.fineReceiptID != nil {
            // Сверен с внесённым постановлением: судьбу правит вкладка
            // «Пришли», иначе штраф и проезд разошлись бы.
            Label("Постановление внесено — во вкладке «Пришли»", systemImage: Icon.fines)
                .font(.ui(12))
                .foregroundStyle(Theme.textSecondary)
        } else {
            switch outcome {
            case .pending:
                // Две равные кнопки: ни одна не выглядит уже выбранной.
                HStack(spacing: Theme.Space.gap) {
                    PillButton(title: String(localized: "Пришёл"), fill: true) {
                        entry = FineEntryRequest(pass: item.pass, tripID: item.record.id)
                    }
                    .accessibilityLabel(Text("Штраф пришёл: внести постановление"))
                    outcomeButton(item, set: .dismissed, title: String(localized: "Не пришёл"),
                                  hint: String(localized: "Отметить: штраф не пришёл"))
                }
            case .paid:
                Text("Пришёл — постановление не внесено")
                    .font(.ui(12))
                    .foregroundStyle(Theme.textSecondary)
                outcomeButton(item, set: .pending, title: String(localized: "Вернуть"),
                              hint: String(localized: "Вернуть штраф в сумму"))
            case .dismissed:
                outcomeButton(item, set: .pending, title: String(localized: "Вернуть"),
                              hint: String(localized: "Вернуть штраф в сумму"))
            }
        }
    }

    /// Кнопка судьбы штрафа: «Не пришёл» и «Вернуть» — тихий облик.
    private func outcomeButton(_ item: FineItem, set outcome: PassedCamera.FineOutcome,
                               title: String, hint: String) -> some View {
        PillButton(title: title, style: .quiet, fill: outcome == .dismissed) {
            withMotion(Motion.standard) {
                env.trip.setFineOutcome(outcome, passID: item.pass.id, tripID: item.record.id)
            }
        }
        .accessibilityLabel(Text(hint))
    }
}
