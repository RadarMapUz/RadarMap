//
//  ReportButton.swift
//  RadarMap
//
//  Кнопка «Радар!» — то, чем водитель отвечает приложению. Имя и значок
//  (треугольник) одни на телефоне, в машине, на часах, в Live Activity и
//  Пункте управления (решение владельца 08.12); тип уточняет плитка.
//
//  Вариант B (выбор владельца 02.11, docs/team/specs/tripod-report.md):
//  касание ничего не отправляет, а запоминает точку и открывает над панелью
//  три крупные плитки — Тренога (выбрана, кольцо с отсчётом 3 с), Пост ДПС,
//  ДТП — и «✕». Молчание отправляет треногу, второе касание этой же кнопки —
//  тоже треногу сразу, «✕» — ничего. Тренога вслепую — одно касание и три
//  секунды или два касания; ошибочное касание не уходит в общую базу вовсе.
//
//  Веер удержанием (до 02.11) убран. Он был невидим — ни ручки, ни подсказки,
//  строки появлялись только под пальцем, — и брал координату при отпускании,
//  на секунду-полторы позже касания (картограф, A-4). Плитки показывают те же
//  типы крупно и сразу, и второй способ выбрать тип на одной кнопке был бы
//  вторым правилом для одного действия. Действия VoiceOver по типам остались:
//  ему пальцем по плиткам вести незачем.
//
//  Ответ обязан ЗВУЧАТЬ: за рулём на экран не смотрят. Голос называет тип —
//  «Тренога отмечена» — или причину отказа (ReportFlow).
//

import SwiftUI

struct ReportButton: View {
    @Environment(AppEnvironment.self) private var env
    /// Откуда касание: с окна камеры выбор встаёт в самом окне (с 10.12).
    var source: ReportDraft.Source = .phone
    /// Тихий облик (окно камеры на весь экран): не жёлтая — главное там
    /// расстояние, а жёлтая перетягивала взгляд (каркас 6а).
    var quiet = false
    /// Своя подпись и широкая кнопка вместо «Радар!» — окно камеры на весь
    /// экран: там «Радар!» рядом со «Скрыть» читался «подтверждаю камеру», и
    /// тренога вставала на стационарной (10.12).
    var caption: LocalizedStringKey? = nil

    @State private var refusedFlash = false
    /// Волна от кнопки, когда касание принято (выбор открыт или отметка ушла) — радарный круг; на отказ её нет.
    @State private var waves = 0

    /// Кнопки панели поездки — «Стоп» и «Радар!» — одной высоты 52 и r12
    /// (docs/design_language.md, 4.2); ширина — под слово 15 рядом со значком.
    static let height: CGFloat = 52
    static let width: CGFloat = 64

    private var draft: ReportDraft { env.reports.draft }

    var body: some View {
        // Средняя вибрация — сразу, на срабатывании, до точки и сети:
        // касание засчитано. Исход (ушла / отказ) — отдельным сигналом.
        Button(action: tap) {
            label.ripple(trigger: waves, color: quiet ? Theme.textSecondary : Theme.danger, rounded: true)
        }
            .buttonStyle(PressableStyle(.primary))
            .disabled(draft.isInFlight)
            .motionAnimation(Motion.quick, value: draft.choosing != nil)
            .motionAnimation(.easeOut(duration: 0.25), value: refusedFlash)
            .accessibilityLabel(caption.map { Text($0) } ?? Text("Радар!"))
            .accessibilityHint(caption == nil
                ? Text("Открывает выбор: тренога, пост ДПС или ДТП. Без выбора через 3 секунды — тренога")
                : Text("Тренога, пост ДПС или ДТП рядом — не эта камера. Открывает выбор"))
            // VoiceOver пальцем по плиткам не ведёт: для него типы — действия.
            .accessibilityActions {
                ForEach(ReportKind.chosenOnTheGo) { kind in
                    Button { Task { await env.reports.report(kind, from: source) } } label: {
                        Text(kind.reportTitleKey)
                    }
                }
            }
    }

    @ViewBuilder private var label: some View {
        if let caption { capsule(caption) } else { square }
    }

    /// Кнопка окна камеры: значок и подпись в строку, высота кнопки карты, r12.
    private func capsule(_ caption: LocalizedStringKey) -> some View {
        HStack(spacing: Theme.Space.gap) {
            if draft.isInFlight || env.reports.awaitingFix {
                ProgressView().controlSize(.small).tint(ink)
            } else {
                Image(systemName: refusedFlash ? "xmark" : Icon.reportRadar)
                    .font(.dense(15, .bold))
                    .tapMotion(.wiggle)
            }
            Text(caption)
                .font(.dense(15, .semibold))
                .lineLimit(1)
                .fixedSize()
        }
        .foregroundStyle(refusedFlash ? Self.refusedInk : ink)
        .padding(.horizontal, Theme.Space.edge)
        .frame(minHeight: Theme.controlSize)
        .background(refusedFlash ? Self.refusedFill : Theme.quietFill,
                    in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        .contentShape(RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
    }

    private var square: some View {
        ZStack {
            RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous)
                .fill(refusedFlash ? Self.refusedFill : (quiet ? Theme.quietFill : Theme.action))
            if draft.isInFlight {
                ProgressView().controlSize(.small).tint(ink)
            } else if env.reports.awaitingFix {
                // Точка ещё не годна (до 3 с): касание принято, ждём GPS.
                VStack(spacing: 0) {
                    ProgressView().controlSize(.mini).tint(ink)
                    Text(verbatim: "GPS")
                        .font(.dense(15, .semibold))
                }
                .foregroundStyle(ink)
                .accessibilityLabel(Text("Ищу GPS"))
            } else {
                VStack(spacing: 0) {
                    content
                }
                .foregroundStyle(refusedFlash ? Self.refusedInk : ink)
            }
        }
        .frame(width: Self.width, height: Self.height)
    }

    private var ink: Color { quiet ? Theme.textPrimary : Theme.onAction }

    /// Отказ — обращённая нейтральная пара (графит с белым днём, светлое с
    /// графитом ночью), ≥ 12:1 в обеих темах. Прежний `textTertiary` с белым
    /// крестиком ночью читался 2:1; признак отказа — ещё и крестик.
    private static let refusedFill = Theme.textPrimary
    private static let refusedInk = Theme.surface

    @ViewBuilder private var content: some View {
        if refusedFlash {
            // Отказ — событие: крестик вздрагивает один раз.
            Image(systemName: "xmark").font(.dense(19, .bold))
                .symbolEffect(.wiggle, options: .nonRepeating, isActive: !Motion.isReduced)
        } else {
            // Подпись не меняется и на время выбора (7б): две «Тренога» рядом —
            // плитка и сменившая слово жёлтая — спрашивали, какая настоящая.
            // Второе касание — тренога сразу; это сказано строкой под плитками.
            Image(systemName: Icon.reportRadar)
                .font(.dense(19, .semibold))
                .tapMotion(.wiggle)
            Text("Радар!")
                .font(.dense(15, .semibold))
                .lineLimit(1)
                .fixedSize()
        }
    }

    private func tap() {
        Task {
            let answer = await env.reports.begin(from: source)
            switch answer {
            case .done(let outcome) where !outcome.isSuccess:
                UINotificationFeedbackGenerator().notificationOccurred(.warning)
                // Отказ (нет точки, стоим, дубль) — вспышка ✗; ушедшую
                // отметку показывает плашка «Отменить».
                if case .refused = outcome {
                    refusedFlash = true
                    await Task.pause(seconds: AppConfig.reportFlashSeconds)
                    refusedFlash = false
                }
            case .done:
                waves &+= 1
                UINotificationFeedbackGenerator().notificationOccurred(.success)
            case .choosing:
                waves &+= 1
            case .busy, .cancelled:
                break
            }
        }
    }
}

extension ReportKind {
    /// Короткое имя по словарю (ReportWords.title) ключом каталога — чтобы
    /// превью и экран следовали языку окружения.
    var reportTitleKey: LocalizedStringKey {
        switch self {
        case .radar:    return "Радар"
        case .tripod:   return "Тренога"
        case .post:     return "Пост ДПС"
        case .accident: return "ДТП"
        case .closure:  return "Перекрыто"
        case .roadwork: return "Ремонт"
        }
    }

    /// Заливка и знак: у дороги — свои, не красные (красный на этой карте —
    /// камера) и не цвет интерфейса.
    var tint: Color {
        switch self {
        case .closure:  return Theme.Icon.streak
        case .roadwork: return Theme.Icon.work
        default:        return cameraType.tint
        }
    }
    var glyphTint: Color {
        isRoadEvent ? Theme.onAccentFill : cameraType.glyphTint
    }
    /// Глиф камеры (29.C); nil — событие дороги со своим символом.
    var cameraGlyph: CameraGlyph? {
        isRoadEvent ? nil : cameraType.glyph
    }
}
