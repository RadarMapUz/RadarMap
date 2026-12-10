//
//  FinesScreen+Rows.swift
//  RadarMap
//
//  Строки вкладки «Пришли» экрана «Штрафы»: пришедший штраф (срок, сверка,
//  «Оплатить») и проезд, отмеченный «пришёл» без постановления — строками
//  одной группы (`ActionRowGroup`), а не карточкой на строку. Строки
//  «Могут прийти» — в FinesScreen+Possible.swift.
//  Кнопки — РЯДОМ с кнопкой строки, не внутри: вложенные кнопки в SwiftUI
//  ненадёжны (как в «Возможных штрафах»).
//

import SwiftUI

extension FinesScreen {

    // MARK: - Пришедший штраф

    /// Строка группы «Пришли»: шапка (тап — правка), срок, связь с поездкой
    /// и «Оплатить / Оплачен» — кнопкой, а не свайпом: это главное действие
    /// после оплаты.
    func receivedRow(_ item: FineLedger.Received) -> some View {
        let fine = item.fine
        return VStack(alignment: .leading, spacing: 0) {
            Button {
                entry = FineEntryRequest(editing: fine)
            } label: {
                ReceivedFineHeader(fine: fine).rowHead()
            }
            .buttonStyle(PressableStyle(.row))
            .accessibilityHint(Text("Открыть штраф"))

            RowFooter {
                statusLine(item)
                linkLine(item.link)
                if !fine.isPaid {
                    HStack(spacing: Theme.Space.gap) {
                        PillButton(title: String(localized: "Оплатить"), systemImage: "creditcard",
                                   fill: true) { pay(fine) }
                        PillButton(title: String(localized: "Оплачен"), systemImage: "checkmark.circle",
                                   style: .quiet, fill: true) {
                            env.setReceivedFinePaid(fine.id, paid: true)
                        }
                    }
                    if copiedFor == fine.id {
                        Text("Номер постановления скопирован — вставьте его на портале.")
                            .font(.ui(12))
                            .foregroundStyle(Theme.textSecondary)
                    }
                } else {
                    PillButton(title: String(localized: "Не оплачен"), systemImage: "arrow.uturn.backward.circle",
                               style: .quiet) {
                        env.setReceivedFinePaid(fine.id, paid: false)
                    }
                }
            }
        }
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
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            StatusTag(title: text, level: level)
            if let reminder {
                Text(String(format: String(localized: "Напомним %@"), FineFormat.day(reminder)))
                    .font(.ui(12))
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
                .font(.ui(12))
                .foregroundStyle(Theme.textSecondary)
        case .passGone:
            Label(String(localized: "Сверен с поездкой — её запись уже не хранится"), systemImage: "link")
                .font(.ui(12))
                .foregroundStyle(Theme.textSecondary)
        case .day(let day):
            Label(String(format: String(localized: "По сводке дня %@: превышение было, запись поездки не хранится"),
                         FineFormat.day(day)), systemImage: "calendar")
                .font(.ui(12))
                .foregroundStyle(Theme.textSecondary)
        case .none:
            Label(String(localized: "Без поездки в истории"), systemImage: "minus.circle")
                .font(.ui(12))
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
        VStack(alignment: .leading, spacing: 0) {
            passHeader(item.pass).rowHead()
            RowFooter {
                PillButton(title: String(localized: "Внести постановление"), systemImage: "square.and.pencil") {
                    entry = FineEntryRequest(pass: item.pass, tripID: item.tripID)
                }
            }
        }
    }

    private func passHeader(_ pass: PassedCamera) -> some View {
        HStack(spacing: RowMetrics.gap) {
            CameraIcon(kind: pass.kind, side: RowMetrics.badge)
            RowContent(title: pass.location.isEmpty ? pass.kind.displayName : pass.location,
                       caption: Self.rowCaption(pass))
        }
        .accessibilityElement(children: .combine)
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

    /// К оплате — «требует внимания», просрочен — красный, оплачен — нейтральный.
    static func tone(_ fine: ReceivedFine, now: Date = Date()) -> IconTone? {
        switch FineDeadline.status(for: fine, now: now) {
        case .paid: return nil
        case .overdue: return .red
        default: return Theme.attentionTone
        }
    }

    var body: some View {
        // Штраф — тем же значком, что везде в «Итогах» (Icon.fines).
        RowContent(symbol: fine.isPaid ? "checkmark.seal.fill" : Icon.fines,
                   tone: Self.tone(fine),
                   title: fine.place ?? String(localized: "Место не указано"),
                   caption: caption,
                   value: fine.amount.map { FineFormat.money($0) } ?? String(localized: "сумма не указана"),
                   // Без суммы — слова, а не число: уступают адресу место.
                   valueKind: fine.amount == nil ? .choice : .fact,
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
    return VStack(spacing: Theme.Space.inset) {
        ReceivedFineHeader(fine: fine).rowPadding().statCard(padding: 0)
        ReceivedFineHeader(fine: bare).rowPadding().statCard(padding: 0)
    }
    .padding(Theme.Space.edge)
    .frame(width: 375)
    .background(Theme.background)
}
#endif
