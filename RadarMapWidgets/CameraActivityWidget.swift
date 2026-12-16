//
//  CameraActivityWidget.swift
//  RadarMapWidgets
//
//  Live Activity: ближайшая камера на локскрине и в Dynamic Island,
//  пока приложение свёрнуто. Палитра А в её ночном варианте — как окно
//  тревоги в самом приложении (до 19.10 здесь жил неоновый циан).
//
//  Цифра, полоса и значок — одним цветом уровня (AlertLadder): далеко —
//  белый, ближе — янтарь, у камеры — красный. «Радар!» — без жёлтого: рядом
//  с янтарём уровня жёлтая кнопка путалась с тревогой (каркас D10).
//

import WidgetKit
import SwiftUI
import ActivityKit
import AppIntents

/// Плашка всегда тёмная (и Dynamic Island чёрный), поэтому цвета — ночные
/// значения палитры А; числа сверяет WidgetPaletteTests.
enum WTheme {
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
    /// Белый значок на заливке.
    static let onFill = SW.fixed(0xFFFFFF)
    /// Подложка тихой кнопки.
    static let quiet = primary.opacity(0.16)
    /// Полоса маршрута (этап Д): пробки цветом, «нет данных» — серым,
    /// пройденное — тише серого, «я» — синий интерфейса, как на полосе хода
    /// в приложении.
    static let trafficFree = SW.fixed(WidgetPalette.trafficFree)
    static let trafficSlow = SW.fixed(WidgetPalette.trafficSlow)
    static let trafficJam = SW.fixed(WidgetPalette.trafficJam)
    static let trafficUnknown = SW.fixed(WidgetPalette.trafficUnknown)
    static let traveled = primary.opacity(0.18)
    static let me = SW.fixed(WidgetPalette.accent.dark)

    /// Цвет дистанции, полосы и значка по уровню тревоги — одно правило
    /// со всеми поверхностями вне телефона (AlertLadder).
    static func level(_ level: Int?) -> Color {
        SW.fixed(AlertLadder.darkHex(AlertLadder.tone(level: level)))
    }
}

/// Знак ограничения дороги (9.1): белый круг с красной каймой, как на дороге
/// и на карточке скорости в приложении.
struct LimitSign: View {
    let limit: Int
    var size: CGFloat = 30

    var body: some View {
        Text("\(limit)")
            .font(.widgetFigure(size * 0.42, .bold, rounded: true))
            .foregroundStyle(SW.signInk)
            .minimumScaleFactor(0.6)
            .frame(width: size, height: size)
            .background(Circle().fill(SW.signFill))
            .overlay(Circle().stroke(SW.signRed, lineWidth: size * 0.12))
    }
}

/// Единицы — через каталог: плашка живёт на экране блокировки в том же
/// языке, что и приложение, и «м»/«км» строкой в коде на узбекском остались
/// бы русскими.
func activityDistance(_ meters: Double) -> String {
    guard meters >= 1000 else {
        return String(format: String(localized: "%lld м"), Int(meters.rounded()))
    }
    // Число — общим правилом (Shared/NumberFormat): `String(format:)` без
    // локали давал «1.4 км» с точкой и в русском.
    return String(format: String(localized: "%@ км"), NumberFormat.decimal(meters / 1000))
}

/// Что показывает плашка — одно из трёх, и у каждого свой значок.
private enum ActivityMode {
    case camera(title: String, distance: Double)
    case clear
    case noSignal

    init(_ state: CameraActivityAttributes.ContentState, isStale: Bool) {
        if isStale {
            self = .noSignal
        } else if let title = state.nearestTitle, let distance = state.distanceMeters {
            self = .camera(title: title, distance: distance)
        } else {
            self = .clear
        }
    }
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
                .activitySystemActionForegroundColor(WTheme.primary)
        } dynamicIsland: { context in
            let mode = ActivityMode(context.state, isStale: context.isStale)
            // Ведение по маршруту (этап Д): без сигнала его нет — метры и
            // прибытие уже неправда, остров говорит о GPS, как и раньше.
            let route = context.isStale ? nil : context.state.guidance
            let cameraCovers = RouteLockScreenView.cameraCovers(context.state)
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    if let route, !cameraCovers {
                        TurnArrow(turn: route.turn, side: 30)
                            .padding(.leading, Theme.Space.tight)
                    } else {
                        ActivityStatusIcon(state: context.state, isStale: context.isStale, side: 36, symbolSize: 15)
                            .padding(.leading, Theme.Space.tight)
                    }
                }
                DynamicIslandExpandedRegion(.trailing) {
                    // Без сигнала расстояние уже неправда — его нет вовсе,
                    // как и на локскрине (ревью 19.10: остров держал «300 м»).
                    HStack(spacing: Theme.Space.tight) {
                        if let route, !cameraCovers {
                            if let eta = route.eta {
                                Text(eta, style: .time)
                                    .font(.widgetNumeral(19))
                                    .monospacedDigit()
                                    .foregroundStyle(WTheme.primary)
                                    .lineLimit(1)
                            }
                        } else if case .camera(_, let distance) = mode {
                            Text(activityDistance(distance))
                                .font(.widgetNumeral(24))
                                .foregroundStyle(WTheme.level(context.state.alertLevel))
                                .lineLimit(1)
                                .minimumScaleFactor(0.7)
                        }
                        if !context.isStale, let limit = context.state.limitKmh {
                            LimitSign(limit: limit, size: 30)
                        }
                    }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    if let route {
                        RouteIslandBottom(state: context.state, guidance: route, showsArrow: cameraCovers)
                    } else {
                        // Одна строка и кнопки 44 pt (каркас D11): призрак — только
                        // на экране блокировки. Развёрнутый остров открывается
                        // долгим нажатием, на ходу «Радар!» — Пункт управления,
                        // кнопка действия или Siri.
                        VStack(alignment: .leading, spacing: Theme.Space.tight) {
                            ModeLine(mode: mode)
                                .font(.widget(15, .semibold))
                                .foregroundStyle(WTheme.secondary)
                                .lineLimit(1)
                            if !context.isStale {
                                ActivityButtons(state: context.state)
                            }
                        }
                        .dynamicTypeSize(...DynamicTypeSize.xLarge)
                    }
                }
            } compactLeading: {
                if let route {
                    RouteIslandLeading(guidance: route)
                } else {
                    IslandIcon(state: context.state, isStale: context.isStale)
                }
            } compactTrailing: {
                if let route {
                    RouteIslandTrailing(state: context.state, guidance: route)
                } else if case .camera(_, let distance) = mode {
                    Text(activityDistance(distance))
                        .font(.widgetNumeral(15, .bold))
                        .foregroundStyle(WTheme.level(context.state.alertLevel))
                }
            } minimal: {
                // Рядом с чужим навигатором (каркас D11b) — только значок:
                // при маршруте — стрелка манёвра, камера рядом её накрывает;
                // без маршрута — камера цветом уровня, щит — камер нет,
                // стрелка — нет сигнала.
                if let route, !cameraCovers, route.turn != nil {
                    TurnArrow(turn: route.turn, side: 17)
                } else {
                    IslandIcon(state: context.state, isStale: context.isStale)
                }
            }
            .keylineTint(WTheme.level(context.state.alertLevel))
        }
        // Smart Stack часов (9.2) и машины на iOS 26 берут малое лицо: без
        // него система собирала бы его из краёв острова (compact leading +
        // trailing) — значок и цифра без знака и адреса.
        .supplementalActivityFamilies([.small])
    }
}

/// Строка под цифрой: имя камеры или состояние.
private struct ModeLine: View {
    let mode: ActivityMode

    var body: some View {
        // `?? "…"` дал бы String — мимо каталога, на узбекском осталось бы по-русски.
        switch mode {
        case .camera(let title, _): Text(verbatim: title)
        case .clear: Text("Камер рядом нет")
        case .noSignal: Text("Нет сигнала GPS")
        }
    }
}

/// Значок острова без основы: глиф камеры цветом уровня; без камер — щит,
/// без сигнала — перечёркнутая стрелка геопозиции.
struct IslandIcon: View {
    let state: CameraActivityAttributes.ContentState
    let isStale: Bool

    var body: some View {
        switch ActivityMode(state, isStale: isStale) {
        case .camera:
            if let glyph = CameraGlyph(symbol: state.nearestSymbol) {
                CameraGlyphView(glyph: glyph, ink: ink(glyph), side: 17)
            } else {
                Image(systemName: state.nearestSymbol)
                    .font(.widgetFigure(14))
                    .foregroundStyle(WTheme.level(state.alertLevel))
            }
        case .clear:
            Image(systemName: "checkmark.shield.fill")
                .font(.widgetFigure(14))
                .foregroundStyle(WTheme.clear)
        case .noSignal:
            Image(systemName: "location.slash.fill")
                .font(.widgetFigure(14))
                .foregroundStyle(WTheme.secondary)
        }
    }

    /// Цвет здесь — уровень: далеко — нейтральный светлый тон (у поста и
    /// «прочего» — цвет типа, у треноги — светлый графит), ближе — янтарь, у
    /// камеры — красный (CameraEmblem.islandInk).
    private func ink(_ glyph: CameraGlyph) -> Color {
        switch AlertLadder.tone(level: state.alertLevel) {
        case .neutral: return SW.fixed(CameraEmblem.islandInk(glyph))
        case .near, .atCamera: return WTheme.level(state.alertLevel)
        }
    }
}

/// Значок состояния в круге: камера — значок «Монета» её типа (29.C, как на
/// карте и в HUD телефона; у треноги и радара — ромб), иначе — символ
/// состояния (нет GPS, камер нет).
struct ActivityStatusIcon: View {
    let state: CameraActivityAttributes.ContentState
    let isStale: Bool
    let side: CGFloat
    let symbolSize: CGFloat

    var body: some View {
        switch ActivityMode(state, isStale: isStale) {
        case .camera:
            if let glyph = CameraGlyph(symbol: state.nearestSymbol) {
                // Камера из базы — цвет типа, тренога и радар — янтарный ромб
                // свежей отметки или графитовый погасшей, у самой камеры —
                // красный тревоги (CameraEmblem).
                let alert = AlertLadder.tone(level: state.alertLevel) == .atCamera
                let active = state.liveActive == true
                CameraCoinView(glyph: glyph, fill: SW.fixed(CameraEmblem.fill(glyph, alert: alert, active: active)),
                               ink: SW.fixed(CameraEmblem.ink(glyph, alert: alert, active: active)),
                               rim: alert || !active ? WTheme.onFill
                                   : SW.fixed(CameraEmblem.rim(glyph, alert: alert, active: active)),
                               side: side)
            } else {
                disc(state.nearestSymbol, fill: WTheme.cameraFill)
            }
        case .clear:
            disc("checkmark.shield.fill", fill: WTheme.clearFill)
        case .noSignal:
            disc("location.slash.fill", fill: WTheme.quiet)
        }
    }

    private func disc(_ symbol: String, fill: Color) -> some View {
        Image(systemName: symbol)
            .font(.widgetFigure(symbolSize))
            .foregroundStyle(WTheme.onFill)
            .frame(width: side, height: side)
            .background(fill, in: Circle())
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
            default:
                // Маршрут — плашка навигатора (этап Д); без маршрута или без
                // сигнала — прежняя: камера, «Радар!», звук.
                if !isStale, let guidance = state.guidance {
                    RouteLockScreenView(state: state, guidance: guidance)
                } else {
                    LockScreenView(state: state, isStale: isStale)
                }
            }
        }
    }
}

/// Финальный кадр: чем кончилась поездка. Держится десять минут. По смыслу
/// это «Поездка сохранена» приложения: километры, время за рулём и вердикт у
/// камер словом — тем же, что в «Итогах» и виджете. Денег и балла здесь нет:
/// сумма — только в «Итогах», балл — в карточке поездки.
private struct TripFinishView: View {
    let finish: CameraActivityAttributes.TripFinish
    let compact: Bool

    /// В малом месте (Smart Stack часов, машина) — без «за рулём»: там и так
    /// тесно, а узбекская строка длиннее.
    private var numbers: String {
        let head = "\(activityDistance(finish.distanceMeters)) · \(String(format: String(localized: "%lld мин"), finish.minutes))"
        return compact ? head : head + " " + String(localized: "за рулём")
    }

    private var verdict: CameraVerdict? {
        CameraVerdict.of(judged: finish.judgedPasses ?? 0, over: finish.overPasses ?? 0)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: compact ? 0 : Theme.Space.tight) {
            Text("Поездка сохранена")
                .font(.widget(compact ? 12 : 15, .semibold))
                .foregroundStyle(WTheme.secondary)
                .lineLimit(1)
            Text(verbatim: numbers)
                .font(.widgetNumeral(compact ? 19 : 24, .bold))
                .foregroundStyle(WTheme.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
            if let verdict {
                HStack(spacing: Theme.Space.tight) {
                    Image(systemName: verdict.symbol)
                        .foregroundStyle(verdict.isClean ? WTheme.clear : WTheme.camera)
                    Text(verbatim: verdict.title)
                        .foregroundStyle(WTheme.primary)
                }
                .font(.widget(compact ? 12 : 15, .semibold))
                .lineLimit(1)
                .minimumScaleFactor(0.8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(compact ? Theme.Space.gap : Theme.Space.inset)
    }
}

/// Малое лицо (9.2): на запястье важны дистанция и знак — взгляд на часы
/// длится секунду. Без кнопок (отметку ставят с телефона или голосом),
/// без адреса длиннее строки и без прибытия.
private struct SmallActivityView: View {
    let state: CameraActivityAttributes.ContentState
    let isStale: Bool

    var body: some View {
        let mode = ActivityMode(state, isStale: isStale)
        HStack(spacing: Theme.Space.gap) {
            ActivityStatusIcon(state: state, isStale: isStale, side: 28, symbolSize: 13)
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                if case .camera(let title, let distance) = mode {
                    Text(activityDistance(distance))
                        .font(.widgetNumeral(24))
                        .foregroundStyle(WTheme.level(state.alertLevel))
                        .minimumScaleFactor(0.7)
                    Text(verbatim: title)
                        .font(.widget(12))
                        .foregroundStyle(WTheme.secondary)
                        .lineLimit(1)
                } else {
                    ModeLine(mode: mode)
                        .font(.widget(15, .semibold))
                        .foregroundStyle(WTheme.primary)
                        .lineLimit(2)
                }
            }
            Spacer(minLength: 0)
            if !isStale, let limit = state.limitKmh {
                LimitSign(limit: limit, size: 28)
            }
        }
        .padding(Theme.Space.gap)
    }
}

/// Полоса приближения к камере — цветом уровня, как цифра над ней. Её двигает
/// система по времени прибытия (`arrivesAt`) — плашку не будят на каждые
/// 25 м ради живой картинки.
private struct ApproachBar: View {
    let state: CameraActivityAttributes.ContentState

    var body: some View {
        if state.nearestTitle != nil, let since = state.since, let arrives = state.arrivesAt, arrives > since {
            ProgressView(timerInterval: since...arrives, countsDown: false) { EmptyView() } currentValueLabel: { EmptyView() }
                .progressViewStyle(.linear)
                .tint(WTheme.level(state.alertLevel))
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
        VStack(spacing: Theme.Space.gap) {
            row
            // Без сигнала кнопок нет: где мы — неизвестно, и «Радар!» встал
            // бы не там (а отказ «нет позиции» — лишний звук).
            if !isStale { ActivityButtons(state: state) }
        }
        .padding(Theme.Space.inset)
    }

    /// Полоса видна — строку прибытия не ставим: плашка не выше 160 pt.
    private var showsBar: Bool {
        state.nearestTitle != nil && state.since != nil && (state.arrivesAt ?? .distantPast) > (state.since ?? .distantFuture)
    }

    private var row: some View {
        HStack(spacing: Theme.Space.inset) {
            // Без сигнала — не красная камера: цифры под ней уже неправда,
            // и значок говорит о GPS, а не о камере впереди.
            ActivityStatusIcon(state: state, isStale: isStale, side: 42, symbolSize: 19)

            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                switch ActivityMode(state, isStale: isStale) {
                case .noSignal:
                    Text("Нет сигнала GPS")
                        .font(.widget(19, .bold))
                        .foregroundStyle(WTheme.primary)
                    Text("Откройте RadarMap, если поездка идёт")
                        .font(.widget(12))
                        .foregroundStyle(WTheme.secondary)
                case .camera(let title, let distance):
                    Text(activityDistance(distance))
                        .font(.widgetNumeral(30))
                        .foregroundStyle(WTheme.level(state.alertLevel))
                        .lineLimit(1)
                        .minimumScaleFactor(0.7)
                    Text(verbatim: title)
                        .font(.widget(15))
                        .foregroundStyle(WTheme.secondary)
                        .lineLimit(1)
                    ApproachBar(state: state)
                case .clear:
                    Text("Камер рядом нет")
                        .font(.widget(19, .bold))
                        .foregroundStyle(WTheme.primary)
                }
                if !isStale, !showsBar { GhostLine(state: state) }
            }
            Spacer(minLength: 0)
            // Ограничение дороги (9.1) — сравнить «еду / можно» без приложения.
            if !isStale, let limit = state.limitKmh {
                LimitSign(limit: limit, size: 38)
            }
        }
    }
}

/// Кнопки плашки (9.1б): «Радар!» — широкая, по ней бьют не глядя
/// (тренога по умолчанию, 02.11); после отметки 8 с на её месте «Отменить»;
/// «Звук» — узкая, со значком нынешнего состояния. Намерения выполняет
/// приложение (Shared/ActivityIntents), ответ приходит следующим состоянием:
/// «Тренога отмечена» или «Не отправлено» (причину говорит голос).
/// Высота 44 — касание за рулём (каркас D11).
struct ActivityButtons: View {
    let state: CameraActivityAttributes.ContentState
    private let height: CGFloat = 44

    private var muted: Bool { state.muted == true }

    var body: some View {
        HStack(spacing: Theme.Space.gap) {
            // Отметка ушла и её ещё можно отменить (8 с) — на месте
            // «Радар!» встаёт «Отменить»: та же широкая кнопка под пальцем.
            if state.reportUndo == true {
                Button(intent: ActivityCancelReportIntent()) {
                    label(symbol: "arrow.uturn.backward", fill: WTheme.quiet) {
                        // Удалённая отметка — всегда тренога (тот же черновик,
                        // что у кнопки на карте, ReportDraft.defaultKind).
                        Text("Тренога отмечена · Отменить")
                    }
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("Отменить мою отметку"))
            } else {
                Button(intent: ActivityReportIntent()) {
                    label(symbol: reportSymbol, fill: reportFill) { reportTitle }
                }
                .buttonStyle(.plain)
            }

            Button(intent: ActivitySoundIntent()) {
                Image(systemName: muted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                    .font(.widget(15, .bold))
                    .foregroundStyle(muted ? WTheme.warning : WTheme.primary)
                    .frame(width: 56, height: height)
                    .background(WTheme.quiet, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
            }
            .buttonStyle(.plain)
            .accessibilityLabel(muted ? Text("Включить звук") : Text("Выключить звук"))
        }
    }

    private func label<Title: View>(symbol: String, fill: Color, @ViewBuilder title: () -> Title) -> some View {
        HStack(spacing: Theme.Space.tight) {
            Image(systemName: symbol)
                .font(.widget(15, .bold))
                .accessibilityHidden(true)
            title()
                .font(.widget(15, .bold))
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .foregroundStyle(WTheme.primary)
        .frame(maxWidth: .infinity, minHeight: height)
        .background(fill, in: RoundedRectangle(cornerRadius: Theme.cornerInner, style: .continuous))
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
        case true?: Text("Тренога отмечена")
        case false?: Text("Не отправлено")
        case nil: Text("Радар!")
        }
    }

    private var reportFill: Color {
        state.reportFlash == true ? WTheme.clearFill : WTheme.quiet
    }
}

/// Прибытие: по маршруту — «9:12 · Работа · 4,2 км» (9.1), без маршрута —
/// призрак дороги на работу (8.8.3б): «9:12 · Работа · +4 мин к обычному».
/// Подпись готовит приложение на своём языке; время рисует система.
private struct GhostLine: View {
    let state: CameraActivityAttributes.ContentState

    var body: some View {
        if let clock = state.etaClock, let caption = state.etaCaption {
            HStack(spacing: Theme.Space.tight) {
                Text(clock, style: .time)
                    .monospacedDigit()
                    .foregroundStyle(WTheme.primary)
                Text(verbatim: "· \(caption)")
                    .foregroundStyle(state.etaAlert == true ? WTheme.warning : WTheme.secondary)
                    .lineLimit(1)
            }
            .font(.widget(12, .semibold))
        }
    }
}
