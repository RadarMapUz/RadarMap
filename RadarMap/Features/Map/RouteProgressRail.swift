//
//  RouteProgressRail.swift
//  RadarMap
//
//  Полоса пути у правого края в поездке с маршрутом (как у Amap, 12.12):
//  весь остаток пути одной вертикальной полоской — пробки цветом, камеры
//  маршрута красными точками, «я» — синей отметкой. Камеры на ней — наше:
//  ни у кого такой нет. Раскладка — RouteProgressBar (чистая, тестирована),
//  считается раз на маршрут и на новые пробки вне главного потока; на тике
//  двигается только отметка «я», шагами по 2 pt.
//

import MapKit
import SwiftUI

@MainActor
@Observable
final class RouteRailState {
    nonisolated deinit {}

    private(set) var layout: RouteProgressBar.Layout = .empty
    @ObservationIgnored private var generation = 0

    func refresh(route: [MKMapPoint], snapshot: TrafficSnapshot?,
                 cameras: [RouteProgressBar.CameraInput]) async {
        generation += 1
        let token = generation
        let fresh = await Self.build(route: route, snapshot: snapshot, cameras: cameras)
        guard token == generation, fresh != layout else { return }
        layout = fresh
    }

    func clear() {
        generation += 1
        if layout != .empty { layout = .empty }
    }

    @concurrent
    private static func build(route: [MKMapPoint], snapshot: TrafficSnapshot?,
                              cameras: [RouteProgressBar.CameraInput]) async -> RouteProgressBar.Layout {
        RouteProgressBar.build(route: route.map(\.coordinate), cumulative: RouteService.cumulative(of: route),
                               snapshot: snapshot, cameras: cameras, minGap: 0)
    }
}

struct RouteProgressRailGate: View {
    @Environment(AppEnvironment.self) private var env
    let frame: MapFrameState
    @State private var state = RouteRailState()

    private struct Key: Equatable {
        var route: ObjectIdentifier?
        var traffic: Int
        var cameras: Int
    }

    var body: some View {
        let shown = RouteProgressRail.isShown(env: env, frame: frame)
        let key = Key(route: shown ? env.route.polyline.map(ObjectIdentifier.init) : nil,
                      traffic: env.traffic.revision * 2 + (env.traffic.isShown ? 1 : 0),
                      cameras: env.route.camerasOnRoute.count)
        ZStack {
            if shown, let rail = frame.rail, state.layout.length > 0 {
                let height = Double(rail.upperBound - rail.lowerBound)
                let progress = RouteProgressBar.fraction(progress: env.route.progressAlong,
                                                         length: state.layout.length)
                GeometryReader { geo in
                    RouteProgressRail(layout: state.layout,
                                      progress: RouteProgressBar.step(progress, height: height,
                                                                      points: AppConfig.routeRailStepPoints),
                                      height: height)
                        .equatable()
                        .position(x: geo.size.width - AppConfig.routeRailCenterInset,
                                  y: (rail.lowerBound + rail.upperBound) / 2)
                }
                .ignoresSafeArea()
                .transition(.opacity)
            }
        }
        .allowsHitTesting(false)
        .task(id: key) {
            guard key.route != nil, let variant = env.route.selected else {
                state.clear()
                return
            }
            let cameras = variant.cameras.filter(\.countsAsOurs).map {
                RouteProgressBar.CameraInput(id: $0.camera.id, along: $0.distanceAlong, kind: $0.camera.kind)
            }
            await state.refresh(route: variant.points,
                                snapshot: env.traffic.isShown ? env.traffic.snapshot : nil,
                                cameras: cameras)
        }
    }
}

/// Сама полоса: снизу старт, сверху финиш. Путь — цветом линии маршрута,
/// пробки — своими цветами, пройденное — серым; камеры — красными точками,
/// «я» — синей отметкой со стрелкой, финиш — флажком.
struct RouteProgressRail: View, Equatable {
    let layout: RouteProgressBar.Layout
    let progress: Double
    let height: Double

    private var track: CGFloat { AppConfig.routeRailTrackWidth }

    /// Полоса на экране: поездка с маршрутом и просвет между панелями.
    static func isShown(env: AppEnvironment, frame: MapFrameState) -> Bool {
        env.location.isTripActive && env.route.isActive && frame.rail != nil
    }

    var body: some View {
        let h = CGFloat(height)
        let camera = AppConfig.routeRailCameraSize
        let me = AppConfig.routeRailMeSize
        let passed = CGFloat(progress) * h
        ZStack(alignment: .bottom) {
            // Кайма: полоса читается и на светлой, и на тёмной карте.
            Capsule()  // lint:allow дорожка полосы пути, не кнопка
                .fill(Theme.surface)
                .frame(width: track + 4, height: h + 4)
                .offset(y: 2)
            ZStack(alignment: .bottom) {
                ForEach(Array(layout.segments.enumerated()), id: \.offset) { _, segment in
                    Rectangle()
                        .fill(Self.colour(segment.tone))
                        .frame(width: track, height: max(0, CGFloat(segment.to - segment.from) * h))
                        .offset(y: -CGFloat(segment.from) * h)
                }
                Rectangle()
                    .fill(Theme.routeTraveled)
                    .frame(width: track, height: passed)
            }
            .frame(width: track, height: h, alignment: .bottom)
            .clipShape(Capsule())  // lint:allow дорожка полосы пути, не кнопка
            ForEach(RouteProgressBar.thinned(layout.cameras, minGap: Double(camera) / max(1, height)), id: \.id) { mark in
                Circle()
                    .fill(Theme.danger)
                    .overlay(Circle().strokeBorder(Theme.surface, lineWidth: 2))
                    .frame(width: camera, height: camera)
                    .opacity(mark.fraction < progress ? 0.35 : 1)
                    .offset(y: -CGFloat(mark.fraction) * h + camera / 2)
            }
            Image(systemName: "flag.checkered")
                .font(.uiFree(9, .bold))
                .foregroundStyle(Theme.textPrimary)
                .frame(width: me, height: me)
                .background(Theme.surface, in: Circle())
                .overlay(Circle().strokeBorder(Theme.edgeOverMap, lineWidth: 1))
                .offset(y: -h + me / 2)
            Image(systemName: "location.north.fill")
                .font(.uiFree(9, .bold))
                .foregroundStyle(Theme.onAccentFill)
                .frame(width: me, height: me)
                .background(Theme.accentFill, in: Circle())
                .overlay(Circle().strokeBorder(Theme.onAccentFill, lineWidth: 2))
                .offset(y: -passed + me / 2)
        }
        .frame(width: me, height: h, alignment: .bottom)
        .accessibilityElement()
        .accessibilityLabel(Text("Ход маршрута"))
        .accessibilityValue(Text(String(format: String(localized: "Пройдено %lld %%"), Int((progress * 100).rounded()))))
    }

    /// Нет данных о пробках — цвет самой линии маршрута, а не зелёный:
    /// зелёный сказал бы «свободно» там, где мы ничего не знаем.
    private static func colour(_ tone: RouteProgressBar.Tone) -> Color {
        switch tone {
        case .unknown: return Theme.route
        case .free:    return Theme.trafficFree
        case .slow:    return Theme.trafficSlow
        case .jam:     return Theme.trafficJam
        }
    }
}
