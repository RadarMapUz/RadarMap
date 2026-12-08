//
//  CameraActivityWidget.swift
//  RadarMapWidgets
//
//  Live Activity: ближайшая камера на локскрине и в Dynamic Island,
//  пока приложение свёрнуто. Палитра А в её ночном варианте — как окно
//  тревоги в самом приложении (до 19.10 здесь жил неоновый циан).
//

import WidgetKit
import SwiftUI
import ActivityKit
import AppIntents

/// Плашка всегда тёмная (и Dynamic Island чёрный), поэтому цвета — ночные
/// значения палитры А; числа сверяет WidgetPaletteTests.
private enum WTheme {
    static let accent = SW.fixed(WidgetPalette.accent.dark)
    /// Текст «камера» и полоса приближения.
    static let camera = SW.fixed(WidgetPalette.danger.dark)
    /// Диск под белым значком: камера / «камер рядом нет».
    static let cameraFill = SW.fixed(WidgetPalette.dangerFill.dark)
    static let clearFill = SW.fixed(WidgetPalette.successFill.dark)
    static let clear = SW.fixed(WidgetPalette.success.dark)
    static let background = SW.fixed(WidgetPalette.alertSurface)
    static let primary = SW.fixed(WidgetPalette.primary.dark)
    static let secondary = SW.fixed(WidgetPalette.secondary.dark)
    /// Подпись призрака: позже срока, впритык, заметно дольше обычного.
    static let warning = SW.fixed(WidgetPalette.warning.dark)
    /// «Радар!» — жёлтое главное действие, как на карте.
    static let action = SW.fixed(WidgetPalette.action)
    static let onAction = SW.fixed(WidgetPalette.onAction)

    /// Цвет дистанции и полосы по уровню тревоги (9.1): ближе — горячее.
    /// Цвет не единственный носитель: уровень 3 — это и дистанция, и полоса
    /// почти до конца.
    static func level(_ level: Int?) -> Color {
        switch level ?? 0 {
        case 3...: return camera
        case 2: return warning
        default: return accent
        }
    }
}

/// Знак ограничения дороги (9.1): белый круг с красной каймой, как на дороге
/// и на карточке скорости в приложении.
private struct LimitSign: View {
    let limit: Int
    var size: CGFloat = 30

    var body: some View {
        Text("\(limit)")
            .font(.system(size: size * 0.42, weight: .heavy, design: .rounded))
            .foregroundStyle(.black)
            .minimumScaleFactor(0.6)
            .frame(width: size, height: size)
            .background(Circle().fill(.white))
            .overlay(Circle().stroke(SW.signRed, lineWidth: size * 0.12))
    }
}

/// Единицы — через каталог: плашка живёт на экране блокировки в том же
/// языке, что и приложение, и «м»/«км» строкой в коде на узбекском остались
/// бы русскими.
private func format(_ meters: Double) -> String {
    guard meters >= 1000 else {
        return String(format: String(localized: "%lld м"), Int(meters.rounded()))
    }
    // Число — общим правилом (Shared/NumberFormat): `String(format:)` без
    // локали давал «1.4 км» с точкой и в русском.
    return String(format: String(localized: "%@ км"), NumberFormat.decimal(meters / 1000))
}

struct CameraActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: CameraActivityAttributes.self) { context in
            ActivityContent(state: context.state, isStale: context.isStale)
                // Высота плашки — не больше 160 pt: на самом крупном шрифте
                // строка с дистанцией, прибытием и полосой выталкивала кнопки
                // за край (ревью 20.10).
                .dynamicTypeSize(...DynamicTypeSize.xLarge)
                .activityBackgroundTint(WTheme.background.opacity(0.92))
                .activitySystemActionForegroundColor(WTheme.accent)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    typeIcon(context.state, isStale: context.isStale)
                        .padding(.leading, 4)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    // Без сигнала расстояние уже неправда — его нет вовсе,
                    // как и на локскрине (ревью 19.10: остров держал «300 м»).
                    HStack(spacing: 6) {
                        if !context.isStale, let distance = context.state.distanceMeters {
                            Text(format(distance))
                                .font(.system(.title3, design: .rounded).bold())
                                .foregroundStyle(WTheme.level(context.state.alertLevel))
                        }
                        if !context.isStale, let limit = context.state.limitKmh {
                            LimitSign(limit: limit, size: 30)
                        }
                    }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 4) {
                        if !context.isStale { ApproachBar(state: context.state) }
                        // `?? "…"` дал бы String — мимо каталога, на узбекском
                        // осталось бы по-русски.
                        Group {
                            if context.isStale {
                                Text("Нет сигнала GPS")
                            } else if let title = context.state.nearestTitle {
                                Text(title)
                            } else {
                                Text("Камер рядом нет")
                            }
                        }
                            .font(.system(.footnote))
                            .foregroundStyle(WTheme.secondary)
                            .lineLimit(context.isStale ? 2 : 1)
                        if !context.isStale {
                            GhostLine(state: context.state)
                            ActivityButtons(state: context.state, height: 34)
                                .padding(.top, 2)
                        }
                    }
                    // Развёрнутый остров тоже не выше 160 pt (ревью 20.10).
                    .dynamicTypeSize(...DynamicTypeSize.xLarge)
                }
            } compactLeading: {
                typeIcon(context.state, isStale: context.isStale)
            } compactTrailing: {
                if !context.isStale, let distance = context.state.distanceMeters {
                    Text(format(distance))
                        .font(.system(.caption2).bold())
                        .foregroundStyle(WTheme.level(context.state.alertLevel))
                }
            } minimal: {
                typeIcon(context.state, isStale: context.isStale)
            }
            .keylineTint(WTheme.accent)
        }
        // Smart Stack часов (9.2) и машины на iOS 26 берут малое лицо: без
        // него система собирала бы его из краёв острова (compact leading +
        // trailing) — значок и цифра без знака и адреса.
        .supplementalActivityFamilies([.small])
    }

    @ViewBuilder
    private func typeIcon(_ state: CameraActivityAttributes.ContentState, isStale: Bool) -> some View {
        // Камера — её глиф (29.C, тот же, что на карте) цветом по правилам C
        // (93): красный — только в оповещении, тренога и радар — янтарь,
        // остальное — светлый графит (тёмный на чёрном острове не виден).
        if !isStale, state.nearestTitle != nil, let glyph = CameraGlyph(symbol: state.nearestSymbol) {
            CameraGlyphView(glyph: glyph, ink: SW.fixed(CameraEmblem.bareInk(glyph, alert: state.isAlerting)),
                            side: 17)
        } else {
            Image(systemName: isStale ? "location.slash.fill"
                  : state.nearestTitle == nil ? "checkmark.shield.fill" : state.nearestSymbol)
                .font(.system(size: 14, weight: .bold))
                .foregroundStyle(isStale ? WTheme.secondary
                                 : state.nearestTitle == nil ? WTheme.clear : WTheme.camera)
        }
    }
}

/// Значок состояния в круге: камера — значок «Монета» её типа (29.C, как на
/// карте и в HUD телефона; у треноги и радара — ромб), иначе — символ
/// состояния (нет GPS, камер нет).
private struct ActivityStatusIcon: View {
    let state: CameraActivityAttributes.ContentState
    let isStale: Bool
    let side: CGFloat
    let symbolSize: CGFloat

    var body: some View {
        if !isStale, state.nearestTitle != nil, let glyph = CameraGlyph(symbol: state.nearestSymbol) {
            // Правила C (93) на тёмной подложке: графит камеры, янтарный ромб
            // треноги и радара, красный — только в оповещении.
            let alert = state.isAlerting
            CameraCoinView(glyph: glyph, fill: SW.fixed(CameraEmblem.fill(glyph, alert: alert, dark: true)),
                           ink: SW.fixed(CameraEmblem.ink(glyph, alert: alert)), rim: .white, side: side)
        } else {
            Image(systemName: isStale ? "location.slash.fill"
                  : state.nearestTitle == nil ? "checkmark.shield.fill" : state.nearestSymbol)
                .font(.system(size: symbolSize, weight: .bold))
                .foregroundStyle(.white)
                .frame(width: side, height: side)
                .background(isStale ? WTheme.primary.opacity(0.16)
                            : state.nearestTitle == nil ? WTheme.clearFill : WTheme.cameraFill,
                            in: Circle())
        }
    }
}

/// Лицо по месту показа: малое (Smart Stack часов, машина) или экран
/// блокировки.
private struct ActivityContent: View {
    @Environment(\.activityFamily) private var family
    let state: CameraActivityAttributes.ContentState
    let isStale: Bool

    var body: some View {
        if let finish = state.finish {
            TripFinishView(finish: finish, compact: family == .small)
                .widgetURL(URL(string: "radarmap://trip/\(finish.tripID)"))
                .environment(\.colorScheme, .dark)
        } else {
            switch family {
            case .small: SmallActivityView(state: state, isStale: isStale)
            default: LockScreenView(state: state, isStale: isStale)
            }
        }
    }
}

/// Финальный кадр: чем кончилась поездка. Держится десять минут.
private struct TripFinishView: View {
    let finish: CameraActivityAttributes.TripFinish
    let compact: Bool

    private var duration: String { String(format: String(localized: "%lld мин"), finish.minutes) }

    /// На малом лице камеры не помещаются, а цифры важнее.
    private var numbers: String {
        compact ? "\(format(finish.distanceMeters)) · \(duration)"
                : String(format: String(localized: "%1$@ · %2$@ · камер %3$lld"),
                         format(finish.distanceMeters), duration, finish.cameras)
    }

    var body: some View {
        HStack(spacing: compact ? 8 : 13) {
            if let score = finish.score {
                WidgetRings(score: score, road: nil, side: compact ? 32 : 58)
            }
            VStack(alignment: .leading, spacing: compact ? 1 : 3) {
                Text("Поездка сохранена")
                    .font(compact ? .caption.weight(.semibold) : .headline)
                    .foregroundStyle(WTheme.primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                Text(verbatim: numbers)
                    .font(compact ? .caption2 : .caption)
                    .foregroundStyle(WTheme.secondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                if !compact {
                    Group {
                        if finish.fineRisk > 0 {
                            Text(verbatim: SW.moneyText(finish.fineRisk))
                                .foregroundStyle(WTheme.camera)
                        } else {
                            Text("Без штрафов")
                                .foregroundStyle(WTheme.clear)
                        }
                    }
                    .font(.caption.weight(.semibold))
                    .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
            if let score = finish.score, !compact {
                Text(verbatim: "\(score)")
                    .font(.system(size: 34, weight: .heavy, design: .rounded))
                    .foregroundStyle(SW.score(score))
            }
        }
        .padding(compact ? 10 : 14)
    }
}

/// Малое лицо (9.2): на запястье важны дистанция и знак — взгляд на часы
/// длится секунду. Без кнопок (отметку ставят с телефона или голосом),
/// без адреса длиннее строки и без прибытия.
private struct SmallActivityView: View {
    let state: CameraActivityAttributes.ContentState
    let isStale: Bool

    var body: some View {
        HStack(spacing: 8) {
            ActivityStatusIcon(state: state, isStale: isStale, side: 28, symbolSize: 13)
            VStack(alignment: .leading, spacing: 1) {
                if isStale {
                    Text("Нет сигнала GPS")
                        .font(.system(.footnote).weight(.semibold))
                        .foregroundStyle(WTheme.primary)
                } else if let title = state.nearestTitle, let distance = state.distanceMeters {
                    Text(format(distance))
                        .font(.system(.title3, design: .rounded).weight(.bold))
                        .foregroundStyle(WTheme.level(state.alertLevel))
                        .minimumScaleFactor(0.7)
                    Text(title)
                        .font(.system(.caption2))
                        .foregroundStyle(WTheme.secondary)
                        .lineLimit(1)
                } else {
                    Text("Камер рядом нет")
                        .font(.system(.footnote).weight(.semibold))
                        .foregroundStyle(WTheme.primary)
                        .lineLimit(2)
                }
            }
            Spacer(minLength: 0)
            if !isStale, let limit = state.limitKmh {
                LimitSign(limit: limit, size: 28)
            }
        }
        .padding(10)
    }
}

/// Полоса приближения к камере. Её двигает система по времени прибытия
/// (`arrivesAt`) — плашку не будят на каждые 25 м ради живой картинки.
private struct ApproachBar: View {
    let state: CameraActivityAttributes.ContentState

    var body: some View {
        if state.nearestTitle != nil, let since = state.since, let arrives = state.arrivesAt, arrives > since {
            ProgressView(timerInterval: since...arrives, countsDown: false) { EmptyView() } currentValueLabel: { EmptyView() }
                .progressViewStyle(.linear)
                .tint((state.alertLevel ?? 0) >= 2 ? WTheme.level(state.alertLevel) : WTheme.camera)
        }
    }
}

private struct LockScreenView: View {
    let state: CameraActivityAttributes.ContentState
    /// Обновлений давно не было (staleDate): GPS замолчал или приложение
    /// выгружено — «300 м» больше не правда, и сказать это честнее, чем молча
    /// держать цифру.
    var isStale = false

    var body: some View {
        VStack(spacing: 10) {
            row
            // Без сигнала кнопок нет: где мы — неизвестно, и «Радар!» встал
            // бы не там (а отказ «нет позиции» — лишний звук).
            if !isStale { ActivityButtons(state: state) }
        }
        .padding(14)
    }

    private var row: some View {
        HStack(spacing: 14) {
            // Без сигнала — не красная камера: цифры под ней уже неправда,
            // и значок говорит о GPS, а не о камере впереди.
            ActivityStatusIcon(state: state, isStale: isStale, side: 42, symbolSize: 18)

            VStack(alignment: .leading, spacing: 3) {
                if isStale {
                    Text("Нет сигнала GPS")
                        .font(.system(.headline))
                        .foregroundStyle(WTheme.primary)
                    Text("Откройте RadarMap, если поездка идёт")
                        .font(.system(.caption))
                        .foregroundStyle(WTheme.secondary)
                } else if let title = state.nearestTitle, let distance = state.distanceMeters {
                    Text(format(distance))
                        .font(.system(.title3, design: .rounded).bold())
                        .foregroundStyle(WTheme.level(state.alertLevel))
                    Text(title)
                        .font(.system(.caption))
                        .foregroundStyle(WTheme.secondary)
                        .lineLimit(1)
                    ApproachBar(state: state)
                } else {
                    Text("Камер рядом нет")
                        .font(.system(.headline))
                        .foregroundStyle(WTheme.primary)
                }
                if !isStale { GhostLine(state: state) }
            }
            Spacer(minLength: 0)
            // Ограничение дороги (9.1) — сравнить «еду / можно» без приложения.
            if !isStale, let limit = state.limitKmh {
                LimitSign(limit: limit, size: 36)
            }
        }
    }
}

/// Кнопки плашки (9.1б): «Радар!» — широкая жёлтая, по ней бьют не глядя
/// (тренога по умолчанию, 02.11); после отметки 8 с на её месте «Отменить»;
/// «Звук» — узкая, со значком нынешнего состояния. Намерения выполняет
/// приложение (Shared/ActivityIntents), ответ приходит следующим состоянием:
/// ✓ «Отмечено» или ✕ «Не отправлено» (причину говорит голос).
private struct ActivityButtons: View {
    let state: CameraActivityAttributes.ContentState
    var height: CGFloat = 38

    private var muted: Bool { state.muted == true }

    var body: some View {
        HStack(spacing: 8) {
            // Отметка ушла и её ещё можно отменить (8 с) — на месте
            // «Радар!» встаёт «Отменить»: та же широкая кнопка под пальцем.
            if state.reportUndo == true {
                Button(intent: ActivityCancelReportIntent()) {
                    HStack(spacing: 6) {
                        Image(systemName: "arrow.uturn.backward")
                            .font(.system(size: 15, weight: .bold))
                            .accessibilityHidden(true)
                        Text("Отменить")
                            .font(.system(size: 15, weight: .heavy))
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                    }
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity, minHeight: height)
                    .background(WTheme.primary.opacity(0.22), in: Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("Отменить мою отметку"))
            } else {
                reportButton
            }

            Button(intent: ActivitySoundIntent()) {
                Image(systemName: muted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(muted ? WTheme.warning : WTheme.primary)
                    .frame(width: 56, height: height)
                    .background(WTheme.primary.opacity(0.14), in: Capsule())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(muted ? Text("Включить звук") : Text("Выключить звук"))
        }
    }

    private var reportButton: some View {
        Button(intent: ActivityReportIntent()) {
            HStack(spacing: 6) {
                Image(systemName: reportSymbol)
                    .font(.system(size: 15, weight: .bold))
                    .accessibilityHidden(true)
                reportTitle
                    .font(.system(size: 15, weight: .heavy))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .foregroundStyle(state.reportFlash == nil ? WTheme.onAction : .white)
            .frame(maxWidth: .infinity, minHeight: height)
            .background(reportFill, in: Capsule())
        }
        .buttonStyle(.plain)
    }

    private var reportSymbol: String {
        switch state.reportFlash {
        case true?: return "checkmark"
        case false?: return "xmark"
        case nil: return "exclamationmark.triangle.fill"
        }
    }

    @ViewBuilder
    private var reportTitle: some View {
        switch state.reportFlash {
        case true?: Text("Отмечено")
        case false?: Text("Не отправлено")
        case nil: Text("Радар!")
        }
    }

    private var reportFill: Color {
        switch state.reportFlash {
        case true?: return WTheme.clearFill
        case false?: return WTheme.primary.opacity(0.22)
        case nil: return WTheme.action
        }
    }
}

/// Прибытие: по маршруту — «9:12 · Работа · 4,2 км» (9.1), без маршрута —
/// призрак дороги на работу (8.8.3б): «9:12 · Работа · +4 мин к обычному».
/// Подпись готовит приложение на своём языке; время рисует система.
private struct GhostLine: View {
    let state: CameraActivityAttributes.ContentState

    var body: some View {
        if let clock = state.etaClock, let caption = state.etaCaption {
            HStack(spacing: 4) {
                Text(clock, style: .time)
                    .monospacedDigit()
                    .foregroundStyle(WTheme.primary)
                Text(verbatim: "· \(caption)")
                    .foregroundStyle(state.etaAlert == true ? WTheme.warning : WTheme.secondary)
                    .lineLimit(1)
            }
            .font(.system(.caption).weight(.semibold))
        }
    }
}

private extension CameraActivityAttributes.ContentState {
    /// Идёт оповещение о ближайшей камере (уровень 1–3).
    var isAlerting: Bool { (alertLevel ?? 0) >= 1 }
}
