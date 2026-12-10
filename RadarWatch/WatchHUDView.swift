//
//  WatchHUDView.swift
//  RadarWatch
//
//  HUD на запястье (9.3, каркас E1). Главное — дистанция до камеры и знак
//  ограничения: взгляд на часы длится секунду, и спрашивает он «далеко ли
//  камера и сколько тут можно». Дистанция — цветом уровня, той же лестницей,
//  что Live Activity на тех же часах (AlertLadder). Скорость телефон шлёт
//  только в тревоге или при превышении: в спокойной езде она шла бы ступенью
//  5 км/ч раз в 10 с, то есть была бы старой цифрой на руке. Место под неё
//  держится всегда — строки не прыгают. Внизу — «Радар!» на всю ширину, 44 pt:
//  телефон в держателе, рука на руле, запястье ближе экрана.
//
//  Без связи с телефоном (E1b) расстояние прячется: застывшее «300 м»
//  опаснее пустого экрана.
//

import SwiftUI

struct WatchHUDView: View {
    @Environment(WatchSession.self) private var session

    var body: some View {
        Group {
            if session.isTripActive {
                tripHUD
            } else {
                idleView
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(WatchTheme.background)
    }

    // MARK: - Поездка

    private var tripHUD: some View {
        VStack(spacing: Theme.Space.tight) {
            if session.isLinkLost {
                lostRow
            } else {
                cameraRow
            }
            Spacer(minLength: 0)
            speedRow
            Spacer(minLength: 0)
            reportButton
        }
        .padding(.horizontal, Theme.Space.tight)
        .animation(.easeOut(duration: 0.25), value: session.alertLevel)
    }

    /// Камера: значок типа на диске, дистанция цветом уровня, адрес в строку.
    @ViewBuilder
    private var cameraRow: some View {
        if let distance = session.distanceMeters {
            HStack(spacing: Theme.Space.gap) {
                // Значок «Монета» типа (29.C) — как на карте и в HUD телефона
                // (CameraEmblem): цвет типа, ромб треноги и радара — янтарный
                // свежей отметки или графитовый погасшей, у самой камеры —
                // облик тревоги.
                let glyph = CameraGlyph(symbol: session.cameraSymbol) ?? .camera
                let alert = AlertLadder.tone(level: session.alertLevel) == .atCamera
                let live = session.cameraLive
                CameraCoinView(glyph: glyph, fill: color(CameraEmblem.fill(glyph, alert: alert, active: live)),
                               ink: color(CameraEmblem.ink(glyph, alert: alert, active: live)),
                               rim: color(CameraEmblem.rim(glyph, alert: alert, active: live)), side: 30)
                VStack(alignment: .leading, spacing: 0) {
                    Text(distanceText(distance))
                        .font(.widgetNumeral(38))
                        .monospacedDigit()
                        .foregroundStyle(WatchTheme.level(session.alertLevel))
                        .minimumScaleFactor(0.6)
                        .lineLimit(1)
                    Text(session.cameraTitle ?? String(localized: "до камеры"))
                        .font(.widget(15, .semibold))
                        .foregroundStyle(WatchTheme.secondary)
                        .lineLimit(1)
                }
                Spacer(minLength: 0)
            }
        } else {
            HStack(spacing: Theme.Space.gap) {
                Image(systemName: "checkmark.shield.fill")
                    .font(.widget(15, .bold))
                    .foregroundStyle(WatchTheme.onFill)
                    .frame(width: 30, height: 30)
                    .background(WatchTheme.successFill, in: Circle())
                    .accessibilityHidden(true)
                Text("Камер рядом нет")
                    .font(.widget(15, .semibold))
                    .foregroundStyle(WatchTheme.primary)
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
                Spacer(minLength: 0)
            }
        }
    }

    /// Нет связи с iPhone: время последних данных, расстояния нет.
    private var lostRow: some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            HStack(spacing: Theme.Space.tight) {
                Image(systemName: "iphone.slash")
                    .font(.widget(15, .bold))
                    .foregroundStyle(WatchTheme.warning)
                    .accessibilityHidden(true)
                Text("Нет связи с iPhone")
                    .font(.widget(15, .semibold))
                    .foregroundStyle(WatchTheme.primary)
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
            }
            if let at = session.lastReceivedAt {
                Text(String(format: String(localized: "Последние данные — %@. Расстояние скрыто: оно устарело"),
                            at.formatted(.dateTime.hour().minute().locale(NumberFormat.locale))))
                    .font(.widget(12))
                    .foregroundStyle(WatchTheme.secondary)
                    .lineLimit(3)
                    .minimumScaleFactor(0.8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// Скорость (в тревоге или при превышении) слева, знак ограничения справа.
    /// Высота строки постоянная: знак держит её и без скорости.
    private var speedRow: some View {
        HStack(alignment: .center, spacing: Theme.Space.tight) {
            if let speed = session.speedKmh, !session.isLinkLost {
                HStack(alignment: .lastTextBaseline, spacing: Theme.Space.tight) {
                    Text("\(speed)")
                        .font(.widgetNumeral(30))
                        .monospacedDigit()
                        .foregroundStyle(session.isOverspeeding ? WatchTheme.danger : WatchTheme.primary)
                        .minimumScaleFactor(0.6)
                        .lineLimit(1)
                        .layoutPriority(1)
                    // «km/soat» на 40 мм переносился и ломал базовую линию.
                    Text("км/ч")
                        .font(.widget(12, .semibold))
                        .foregroundStyle(WatchTheme.secondary)
                        .lineLimit(1)
                        .fixedSize()
                }
            }
            Spacer(minLength: 0)
            if let limit = session.limitKmh, !session.isLinkLost {
                WatchLimitSign(limit: limit, size: 46)
            }
        }
        .frame(minHeight: 46)
    }

    private var reportButton: some View {
        Button {
            if session.report == .undoable { session.cancelReport() } else { session.sendReport() }
        } label: {
            HStack(spacing: Theme.Space.tight) {
                Image(systemName: reportSymbol)
                    .font(.widget(15, .bold))
                    .accessibilityHidden(true)
                reportTitle
                    .font(.widget(15, .bold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
            }
            .foregroundStyle(reportForeground)
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(reportFill, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
        }
        .buttonStyle(.plain)
        // Двойное касание пальцами — тоже «Радар!» (watchOS 11): меньше
        // касаний мимо кнопки на 41 мм.
        // Только в покое: в окне отмены или в отправке случайный щипок не должен
        // ни отменять, ни ставить вторую треногу.
        .handGestureShortcut(.primaryAction, isEnabled: session.report == nil && !session.isLinkLost)
        .disabled(session.isLinkLost || session.report == .sending || session.report == .cancelling)
    }

    // MARK: - Ожидание

    private var idleView: some View {
        VStack(spacing: Theme.Space.gap) {
            Image(systemName: "car.fill")
                .font(.widget(30))
                .foregroundStyle(WatchTheme.secondary)
            Text("Поездка не идёт")
                .font(.widget(15, .semibold))
                .foregroundStyle(WatchTheme.primary)
            Text(session.isReachable
                 ? String(localized: "Начните поездку на iPhone — скорость и камеры появятся здесь.")
                 : String(localized: "Откройте RadarMap на iPhone."))
                .font(.widget(12))
                .foregroundStyle(WatchTheme.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(.horizontal, Theme.Space.gap)
    }

    // MARK: - Помощники

    private var reportSymbol: String {
        if session.isLinkLost { return "iphone.slash" }
        switch session.report {
        case .done(ok: true): return "checkmark"
        case .done(ok: false): return "xmark"
        case .pending, .cancelling: return "ellipsis"
        case .undoable: return "arrow.uturn.backward"
        case .sending, nil: return "exclamationmark.triangle.fill"
        }
    }

    @ViewBuilder
    private var reportTitle: some View {
        if session.isLinkLost {
            Text("Радар! — нет связи")
        } else {
            switch session.report {
            // Отметка с часов — всегда тренога (тот же черновик, что у кнопки на карте).
            case .done(ok: true): Text("Тренога отмечена")
            case .done(ok: false): Text("Не отправлено")
            case .pending: Text("Отправляется")
            // Тренога по умолчанию (02.11): одно касание — тренога, 8 с — «Отменить».
            case .undoable: Text("Отменить")
            case .cancelling: Text("Отменяем")
            case .sending, nil: Text("Радар!")
            }
        }
    }

    private var reportForeground: Color {
        if session.isLinkLost { return WatchTheme.secondary }
        switch session.report {
        case .done?, .pending?, .undoable?, .cancelling?: return WatchTheme.onFill
        case .sending?, nil: return WatchTheme.onAction
        }
    }

    private var reportFill: Color {
        if session.isLinkLost { return WatchTheme.primary.opacity(0.12) }
        switch session.report {
        case .done(ok: true): return WatchTheme.successFill
        case .done(ok: false), .pending, .undoable, .cancelling: return WatchTheme.primary.opacity(0.22)
        case .sending: return WatchTheme.action.opacity(0.6)
        case nil: return WatchTheme.action
        }
    }

    private func distanceText(_ meters: Int) -> String {
        if meters >= 1000 {
            // По языку приложения, не по региону часов (Shared/NumberFormat).
            let km = NumberFormat.decimal(Double(meters) / 1000)
            return String(format: String(localized: "%@ км"), km)
        }
        return String(format: String(localized: "%@ м"), String(meters))
    }

    private func color(_ hex: UInt32) -> Color { WidgetPalette.color(hex) }
}

/// Знак ограничения — белый круг с красной каймой, как на дороге, на
/// карточке скорости в приложении и на плашке.
private struct WatchLimitSign: View {
    let limit: Int
    let size: CGFloat

    var body: some View {
        Text("\(limit)")
            .font(.widgetFigure(size * 0.42, .bold, rounded: true))
            .foregroundStyle(WatchTheme.signInk)
            .minimumScaleFactor(0.6)
            .frame(width: size, height: size)
            .background(Circle().fill(WatchTheme.signFill))
            .overlay(Circle().stroke(WatchTheme.signRed, lineWidth: size * 0.12))
            .accessibilityLabel(Text(String(format: String(localized: "Ограничение %lld"), limit)))
    }
}
