//
//  ReadinessLine.swift
//  RadarMap
//
//  Спокойная строка готовности над доком (AlertReadiness): что сейчас
//  работает — словами, без зелёной галочки; справа — звук одним касанием.
//  Касание по строке открывает одну фразу пояснения. В поездке строки нет:
//  дорога важнее статуса.
//

import SwiftUI

struct ReadinessLine: View {
    let readiness: AlertReadiness
    let muted: Bool
    let onToggleSound: () -> Void
    @State private var showsInfo = false

    var body: some View {
        HStack(spacing: Theme.Space.gap) {
            Button { showsInfo.toggle() } label: {
                HStack(spacing: Theme.Space.gap) {
                    glyph
                        .frame(width: 22)
                        .accessibilityHidden(true)
                    Text(title)
                        .font(.dense(15, .semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                }
                .frame(minHeight: Theme.controlSize)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityHint(Text("Что это значит"))
            .popover(isPresented: $showsInfo) {
                Text(detail)
                    .font(.ui(15))
                    .foregroundStyle(Theme.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: 300, alignment: .leading)
                    .padding(Theme.Space.edge)
                    .presentationCompactAdaptation(.popover)
            }

            Button(action: onToggleSound) {
                Image(systemName: muted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                    .font(.dense(19, .semibold))
                    .foregroundStyle(muted ? Theme.warning : Theme.textSecondary)
                    .contentTransition(.symbolEffect(.replace))
                    .frame(width: Theme.controlSize, height: Theme.controlSize)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle(.choice))
            .accessibilityLabel(muted ? Text("Включить звук") : Text("Выключить звук"))
        }
        .padding(.leading, Theme.Space.tight)
    }

    @ViewBuilder private var glyph: some View {
        switch readiness {
        case .locating:
            ProgressView().controlSize(.small).tint(Theme.textSecondary)
        case .muted:
            Image(systemName: "speaker.slash.fill").font(.dense(15, .semibold)).foregroundStyle(Theme.warning)
        case .screenOnly:
            Image(systemName: "iphone").font(.dense(15, .semibold)).foregroundStyle(Theme.warning)
        case .tripOnly:
            Image(systemName: "car.fill").font(.dense(15, .semibold)).foregroundStyle(Theme.accent)
        case .ready:
            Image(systemName: "bell.fill").font(.dense(15, .semibold)).foregroundStyle(Theme.accent)
        }
    }

    private var title: LocalizedStringKey {
        switch readiness {
        case .locating:   return "Определяем местоположение"
        case .muted:      return "Звук выключен"
        case .screenOnly: return "Оставьте приложение открытым"
        case .tripOnly:   return "Оповещения — в поездке"
        case .ready:      return "Оповещения включены"
        }
    }

    private var detail: LocalizedStringKey {
        switch readiness {
        case .locating:   return "Ждём сигнал GPS. Под открытым небом это быстрее."
        case .muted:      return "Голос и сигналы о камерах выключены. Нажмите на динамик справа, чтобы включить."
        case .screenOnly: return "Геопозиция доступна только при открытом приложении. Чтобы предупреждения работали и с погашенным экраном, разрешите доступ «Всегда» в настройках iPhone."
        case .tripOnly:   return "В поездке голос предупредит о камерах впереди. Когда поездка не идёт, уведомлений о камерах не будет: они выключены в настройках приложения или iPhone."
        case .ready:      return "В поездке голос предупредит о камерах впереди — и с погашенным экраном."
        }
    }
}
