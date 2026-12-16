//
//  ActivityRouteViews.swift
//  RadarMapWidgets
//
//  Плашка навигатора (этап Д плана 16.12): ряд полос → «3 км · улица» со
//  стрелкой манёвра → полоса маршрута → «3,4 км · 13:45 · 7 мин». Камера в
//  радиусе предупреждения накрывает верх плашки (тип, метры, знак), полоса
//  маршрута остаётся — одна плашка вместо двух режимов.
//
//  Полоса маршрута — пробки цветом (нет данных — серое, не зелёное), камеры
//  маршрута красными точками (у Яндекса их нет), «я» — синяя отметка, которая
//  едет сама: системный ProgressView по времени прибытия, без обновлений
//  плашки (аудит энергии 19.10).
//

import SwiftUI
import WidgetKit
import ActivityKit

typealias ActivityGuidanceState = CameraActivityAttributes.Guidance

/// Стрелка манёвра: направление — тем же рисунком, что полосы (полоса с одной
/// стрелкой), кольцо и финиш — символом. Вид неизвестен — пусто.
struct TurnArrow: View {
    let turn: Int?
    let side: CGFloat

    var body: some View {
        Group {
            if let turn, let direction = LaneGlyph.Direction(rawValue: turn) {
                LaneGlyphView(code: LaneGlyph.Code(arrows: [direction], lit: direction),
                              lit: WTheme.primary, dim: WTheme.primary)
                    .frame(width: side, height: side)
            } else if turn == CameraActivityAttributes.Turn.roundabout.rawValue {
                Image(systemName: "arrow.triangle.turn.up.right.circle")
                    .font(.widgetFigure(side * 0.8))
                    .foregroundStyle(WTheme.primary)
            } else if turn == CameraActivityAttributes.Turn.arrive.rawValue {
                Image(systemName: "flag.checkered")
                    .font(.widgetFigure(side * 0.8))
                    .foregroundStyle(WTheme.primary)
            }
        }
        .accessibilityHidden(true)
    }
}

/// Ряд полос: нужная стрелка — белая, прочие ветки и полосы — серые.
struct ActivityLaneRow: View {
    let lanes: [Int]
    let side: CGFloat

    var body: some View {
        HStack(spacing: Theme.Space.tight) {
            ForEach(Array(lanes.enumerated()), id: \.offset) { _, raw in
                LaneGlyphView(code: LaneGlyph.Code(raw: raw), lit: WTheme.primary,
                              dim: WTheme.secondary.opacity(0.45))
                    .frame(width: side, height: side)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("Ряд полос"))
    }
}

/// «3 км · улица Дурмон йули» со стрелкой манёвра слева.
struct ManeuverLine: View {
    let guidance: ActivityGuidanceState
    var arrow: CGFloat = 24
    var size: CGFloat = 19

    private var text: String {
        [guidance.turnMeters.map(activityDistance), guidance.street].compactMap { $0 }.joined(separator: " · ")
    }

    var body: some View {
        HStack(spacing: Theme.Space.gap) {
            if arrow > 0 { TurnArrow(turn: guidance.turn, side: arrow) }
            Text(verbatim: text)
                .font(.widget(size, .bold))
                .foregroundStyle(WTheme.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
    }
}

/// Полоса маршрута: пробки, пройденное, камеры впереди и «я».
struct ActivityRouteBar: View {
    let guidance: ActivityGuidanceState
    var height: CGFloat = 8

    var body: some View {
        GeometryReader { geo in
            let width = geo.size.width
            let done = CGFloat(guidance.done) / 1000
            ZStack(alignment: .leading) {
                ZStack(alignment: .leading) {
                    Rectangle().fill(WTheme.trafficUnknown)
                    ForEach(Array(guidance.jamSpans.enumerated()), id: \.offset) { _, span in
                        Rectangle()
                            .fill(Self.colour(span.level))
                            .frame(width: max(0, CGFloat(span.to - span.from) * width))
                            .offset(x: CGFloat(span.from) * width)
                    }
                    Rectangle()
                        .fill(WTheme.traveled)
                        .frame(width: done * width)
                    // «Я» едет само: системная полоса по времени прибытия на
                    // отрезке до следующего обновления — плашку не будят.
                    if let live = guidance.liveSpan {
                        ProgressView(timerInterval: guidance.since...live.until, countsDown: false) {
                            EmptyView()
                        } currentValueLabel: {
                            EmptyView()
                        }
                        .progressViewStyle(.linear)
                        .tint(WTheme.me)
                        .frame(width: CGFloat(live.to - live.from) * width)
                        .offset(x: CGFloat(live.from) * width)
                    }
                }
                .frame(width: width, height: height)
                .clipShape(RoundedRectangle(cornerRadius: Theme.cornerSmall, style: .continuous))
                ForEach(Array((guidance.cameras ?? []).enumerated()), id: \.offset) { _, permille in
                    Circle()
                        .fill(WTheme.camera)
                        .overlay(Circle().stroke(WTheme.background, lineWidth: 1.5))
                        .frame(width: height, height: height)
                        .offset(x: CGFloat(permille) / 1000 * width - height / 2)
                }
            }
            .frame(height: geo.size.height)
        }
        .frame(height: height)
        .accessibilityElement()
        .accessibilityLabel(Text("Ход маршрута"))
        .accessibilityValue(Text(String(format: String(localized: "Пройдено %lld %%"),
                                        Int((Double(guidance.done) / 10).rounded()))))
    }

    /// Уровень отрезка — цветом; 0 и неизвестный — серым «нет данных».
    private static func colour(_ level: Int) -> Color {
        switch level {
        case 1: return WTheme.trafficFree
        case 2: return WTheme.trafficSlow
        case 3: return WTheme.trafficJam
        default: return WTheme.trafficUnknown
        }
    }
}

/// «3,4 км · 13:45 · 7 мин»: остаток, прибытие (часы рисует система) и минуты.
struct RouteFootLine: View {
    let guidance: ActivityGuidanceState

    private var minutes: String? {
        guard let left = guidance.minutesLeft else { return nil }
        guard left >= 60 else { return String(format: String(localized: "%lld мин"), left) }
        return String(format: String(localized: "%lld ч %lld мин"), left / 60, left % 60)
    }

    var body: some View {
        HStack(spacing: Theme.Space.tight) {
            Text(verbatim: activityDistance(guidance.leftMeters))
            if let eta = guidance.eta {
                Text(verbatim: "·")
                Text(eta, style: .time)
                    .monospacedDigit()
            }
            if let minutes {
                Text(verbatim: "·")
                Text(verbatim: minutes)
            }
        }
        .font(.widget(12, .semibold))
        .foregroundStyle(WTheme.secondary)
        .lineLimit(1)
    }
}

/// Экран блокировки при маршруте. Камера в радиусе предупреждения (уровень
/// тревоги ≥ 1) — верх плашки её: значок, метры, адрес, знак; иначе — полосы
/// и манёвр. Полоса маршрута, итог пути и кнопки — всегда.
struct RouteLockScreenView: View {
    let state: CameraActivityAttributes.ContentState
    let guidance: ActivityGuidanceState

    static func cameraCovers(_ state: CameraActivityAttributes.ContentState) -> Bool {
        state.nearestTitle != nil && state.distanceMeters != nil && (state.alertLevel ?? 0) >= 1
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            if Self.cameraCovers(state) {
                cameraTop
            } else {
                maneuverTop
            }
            ActivityRouteBar(guidance: guidance)
                .padding(.top, Theme.Space.tight)
            RouteFootLine(guidance: guidance)
            ActivityButtons(state: state)
                .padding(.top, Theme.Space.tight)
        }
        .padding(Theme.Space.inset)
    }

    private var maneuverTop: some View {
        HStack(alignment: .bottom, spacing: Theme.Space.gap) {
            VStack(alignment: .leading, spacing: Theme.Space.tight) {
                if let lanes = guidance.lanes, !lanes.isEmpty {
                    ActivityLaneRow(lanes: lanes, side: 19)
                }
                ManeuverLine(guidance: guidance)
            }
            Spacer(minLength: 0)
            if let limit = state.limitKmh {
                LimitSign(limit: limit, size: 30)
            }
        }
    }

    private var cameraTop: some View {
        HStack(spacing: Theme.Space.gap) {
            ActivityStatusIcon(state: state, isStale: false, side: 36, symbolSize: 15)
            VStack(alignment: .leading, spacing: 0) {
                Text(activityDistance(state.distanceMeters ?? 0))
                    .font(.widgetNumeral(24))
                    .foregroundStyle(WTheme.level(state.alertLevel))
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                if let title = state.nearestTitle {
                    Text(verbatim: title)
                        .font(.widget(12))
                        .foregroundStyle(WTheme.secondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
            if let limit = state.limitKmh {
                LimitSign(limit: limit, size: 30)
            }
        }
    }
}

/// Развёрнутый остров при маршруте: полосы, «метры · улица», полоса маршрута.
struct RouteIslandBottom: View {
    let state: CameraActivityAttributes.ContentState
    let guidance: ActivityGuidanceState
    /// Стрелка у строки — только когда слева в острове камера, а не манёвр.
    var showsArrow = true

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.tight) {
            if let lanes = guidance.lanes, !lanes.isEmpty {
                ActivityLaneRow(lanes: lanes, side: 19)
            }
            ManeuverLine(guidance: guidance, arrow: showsArrow ? 19 : 0, size: 15)
            ActivityRouteBar(guidance: guidance, height: 6)
                .padding(.vertical, Theme.Space.tight)
            ActivityButtons(state: state)
        }
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
    }
}

/// Правый край компактного острова при маршруте: камера рядом — её значок и
/// ограничение, иначе — время прибытия.
struct RouteIslandTrailing: View {
    let state: CameraActivityAttributes.ContentState
    let guidance: ActivityGuidanceState

    var body: some View {
        if RouteLockScreenView.cameraCovers(state) {
            HStack(spacing: Theme.Space.tight) {
                IslandIcon(state: state, isStale: false)
                if let limit = state.limitKmh {
                    Text(verbatim: "\(limit)")
                        .font(.widgetNumeral(15, .bold))
                        .foregroundStyle(WTheme.primary)
                }
            }
        } else if let eta = guidance.eta {
            Text(eta, style: .time)
                .font(.widgetNumeral(15, .bold))
                .monospacedDigit()
                .foregroundStyle(WTheme.primary)
        }
    }
}

/// Левый край компактного острова при маршруте: стрелка манёвра и метры.
struct RouteIslandLeading: View {
    let guidance: ActivityGuidanceState

    var body: some View {
        HStack(spacing: Theme.Space.tight) {
            TurnArrow(turn: guidance.turn, side: 17)
            if let meters = guidance.turnMeters {
                Text(verbatim: activityDistance(meters))
                    .font(.widgetNumeral(15, .bold))
                    .foregroundStyle(WTheme.primary)
                    .lineLimit(1)
            }
        }
    }
}
