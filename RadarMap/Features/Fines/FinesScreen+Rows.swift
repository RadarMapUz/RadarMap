//
//  FinesScreen+Rows.swift
//  RadarMap
//
//  Строки вкладки «Пришли» экрана «Штрафы»: пришедший штраф (срок, сверка,
//  «Оплатить») и проезд, отмеченный «пришёл» без постановления. Строки
//  «Могут прийти» — в FinesScreen+Possible.swift.
//  Кнопки — РЯДОМ с кнопкой строки, не внутри: вложенные кнопки в SwiftUI
//  ненадёжны (как в «Возможных штрафах»).
//

import SwiftUI

extension FinesScreen {

    // MARK: - Пришедший штраф

    func receivedRow(_ item: FineLedger.Received) -> some View {
        let fine = item.fine
        return VStack(alignment: .leading, spacing: 12) {
            Button {
                entry = FineEntryRequest(editing: fine)
            } label: {
                ReceivedFineHeader(fine: fine)
            }
            .buttonStyle(PressableStyle(.row))
            .accessibilityHint(Text("Открыть штраф"))

            statusLine(item)
            linkLine(item.link)

            if !fine.isPaid {
                HStack(spacing: 8) {
                    PillButton(title: String(localized: "Оплатить"), systemImage: "creditcard",
                               fill: true) { pay(fine) }
                    PillButton(title: String(localized: "Оплачен"), systemImage: "checkmark.circle",
                               style: .quiet, fill: true) {
                        env.setReceivedFinePaid(fine.id, paid: true)
                    }
                }
                if copiedFor == fine.id {
                    Text("Номер постановления скопирован — вставьте его на портале.")
                        .font(.rounded(12))
                        .foregroundStyle(Theme.textSecondary)
                }
            } else {
                PillButton(title: String(localized: "Не оплачен"), systemImage: "arrow.uturn.backward.circle",
                           style: .quiet, fill: true) {
                    env.setReceivedFinePaid(fine.id, paid: false)
                }
            }
        }
        .statCard()
    }

    /// Срок: льготный, обычный, прошёл, оплачен — и напоминание, если стоит.
    @ViewBuilder
    private func statusLine(_ item: FineLedger.Received) -> some View {
        let reminder = item.fine.reminderAt.flatMap { $0 > Date() ? $0 : nil }
        switch item.status {
        case .discount(let until):
            statusLabel(item.terms?.discounted.map {
                String(format: String(localized: "Льготный срок — до %1$@: ≈ %2$@"),
                       FineFormat.day(until), FineFormat.money($0))
            } ?? String(format: String(localized: "Льготный срок — до %@"), FineFormat.day(until)),
                        level: .neutral, reminder: reminder)
        case .due(let until):
            statusLabel(item.terms?.dueIsOfficial == true
                        ? String(format: String(localized: "Оплатить до %@"), FineFormat.day(until))
                        : String(format: String(localized: "Оплатить до %@ — ориентир"), FineFormat.day(until)),
                        level: .attention, reminder: reminder)
        case .overdue(let since):
            statusLabel(String(format: String(localized: "Срок оплаты прошёл %@"), FineFormat.day(since)),
                        level: .alarm, reminder: nil)
        case .paid:
            statusLabel(item.fine.paidAt.map {
                String(format: String(localized: "Оплачен %@"), FineFormat.day($0))
            } ?? String(localized: "Оплачен"), level: .normal, reminder: nil)
        case .unknown:
            EmptyView()
        }
    }

    private func statusLabel(_ text: String, level: Theme.Level, reminder: Date?) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            StatusTag(title: text, level: level)
            if let reminder {
                Text(String(format: String(localized: "Напомним %@"), FineFormat.day(reminder)))
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textTertiary)
            }
        }
    }

    /// С чем сверен: проезд, сводка дня или «без поездки».
    @ViewBuilder
    private func linkLine(_ link: FineLedger.LinkState) -> some View {
        switch link {
        case .pass(let pass, _):
            Label(passCaption(pass), systemImage: "link")
                .font(.rounded(12))
                .foregroundStyle(Theme.textSecondary)
        case .passGone:
            Label(String(localized: "Сверен с поездкой — её запись уже не хранится"), systemImage: "link")
                .font(.rounded(12))
                .foregroundStyle(Theme.textSecondary)
        case .day(let day):
            Label(String(format: String(localized: "По сводке дня %@: превышение было, запись поездки не хранится"),
                         FineFormat.day(day)), systemImage: "calendar")
                .font(.rounded(12))
                .foregroundStyle(Theme.textSecondary)
        case .none:
            Label(String(localized: "Без поездки в истории"), systemImage: "minus.circle")
                .font(.rounded(12))
                .foregroundStyle(Theme.textSecondary)
        }
    }

    /// «Проезд 12 окт., 18:47 · 88 км/ч при 60» — наш замер рядом с постановлением.
    func passCaption(_ pass: PassedCamera) -> String {
        let moment = FineFormat.moment(pass.date, withTime: true)
        let speed = Int(pass.speedKmh.rounded())
        if let limit = pass.limitKmh {
            return String(format: String(localized: "Проезд %1$@ · %2$lld км/ч при %3$lld"), moment, speed, limit)
        }
        return String(format: String(localized: "Проезд %1$@ · %2$lld км/ч"), moment, speed)
    }

    // MARK: - Проезды

    /// «Пришёл» отмечен кнопкой, постановление не внесено: предложить внести —
    /// тогда появятся сумма, срок и напоминание.
    func markedRow(_ item: FineLedger.Expected) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            passHeader(item.pass)
            PillButton(title: String(localized: "Внести постановление"), systemImage: "square.and.pencil",
                       fill: true) {
                entry = FineEntryRequest(pass: item.pass, tripID: item.tripID)
            }
        }
        .statCard()
    }

    private func passHeader(_ pass: PassedCamera) -> some View {
        HStack(spacing: RowMetrics.gap) {
            CameraIcon(kind: pass.kind, side: RowMetrics.badge)
            VStack(alignment: .leading, spacing: 2) {
                Text(pass.location.isEmpty ? pass.kind.displayName : pass.location)
                    .font(.rounded(15, .semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(2)
                Text(FineFormat.moment(pass.date, withTime: true))
                    .font(.rounded(12))
                    .foregroundStyle(Theme.textTertiary)
            }
            Spacer(minLength: 8)
            if let limit = pass.limitKmh { SpeedLimitSign(limit: limit, diameter: 26) }
            Text("\(Int(pass.speedKmh.rounded())) км/ч")
                .font(.rounded(15, .bold).monospacedDigit())
                .foregroundStyle(PassStyle.color(speed: pass.speedKmh, limit: pass.limitKmh))
        }
    }
}

/// Шапка пришедшего штрафа: адрес, когда, номер постановления, сумма.
///
/// Адрес — во всю ширину строки, до трёх строк, а сумма — справа на строке
/// даты (38C): рядом с суммой адресу на SE оставалось ~140 pt, и
/// «Toshkent sh., Chilonzor tumani, …» всё равно резалось до района, хотя
/// по адресу постановление и узнают.
struct ReceivedFineHeader: View {
    let fine: ReceivedFine

    var body: some View {
        // Штраф — тем же значком, что везде в «Итогах» (Icon.fines);
        // оплаченный — зелёной печатью, неоплаченный — красным.
        RowContent(symbol: fine.isPaid ? "checkmark.seal.fill" : Icon.fines,
                   tint: fine.isPaid ? Theme.success : Theme.danger,
                   title: fine.place ?? String(localized: "Место не указано"),
                   caption: caption,
                   value: fine.amount.map { FineFormat.money($0) } ?? String(localized: "сумма не указана"),
                   valueTint: fine.amount == nil ? Theme.textTertiary
                              : (fine.isPaid ? Theme.textPrimary : Theme.danger),
                   chevron: true)
            .contentShape(Rectangle())
    }

    /// Дата и номер постановления: номер сверяют с квитанцией, он остаётся целым.
    private var caption: String? {
        var parts: [String] = []
        if let at = fine.violationAt {
            parts.append(FineFormat.moment(at, withTime: fine.timeKnown == true))
        }
        if let resolution = fine.resolution {
            parts.append(String(format: String(localized: "№ %@"), resolution))
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}

#if DEBUG
#Preview("Пришедший штраф · SE") {
    var fine = ReceivedFine(addedAt: Date())
    fine.place = "Toshkent sh., Chilonzor tumani, Bunyodkor shoh ko‘chasi, 12-uy oldi"
    fine.violationAt = Date().addingTimeInterval(-12 * 86_400)
    fine.timeKnown = true
    fine.amount = 2_200_000
    fine.resolution = "QR 7741203"
    var bare = ReceivedFine(addedAt: Date())
    bare.place = "г. Ташкент, ул. Мукими"
    return VStack(spacing: 12) {
        ReceivedFineHeader(fine: fine).statCard()
        ReceivedFineHeader(fine: bare).statCard()
    }
    .padding(16)
    .frame(width: 375)
    .background(Theme.background)
}
#endif
