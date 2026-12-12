//
//  JunctionInsetSlot.swift
//  RadarMap
//
//  Врезка сложной развязки — полоса под синей частью карточки поездки, во всю
//  её ширину (JunctionInset). Место выбрано так, чтобы врезка ничего не
//  закрывала тайком: она часть верхней стопки, стопку меряет экран, и камера
//  поездки держит «я», поворот и камеру впереди в оставшейся части карты
//  (DriveCamera.Clear) — а не под картинкой. Предупреждение о камере врезку
//  убирает: оно важнее.
//
//  Пер-тиковые дистанция и скорость читаются только в листе-наблюдателе
//  (ARCHITECTURE.md, правило 13); сама полоса пересобирается лишь на смене
//  фазы и на приходе снимка.
//

import os
import SwiftUI
import UIKit

struct JunctionInsetSlot: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.displayScale) private var displayScale
    @State private var images = JunctionInsetImages()
    @State private var phase: JunctionInset.Phase = .idle
    @State private var reason: JunctionInset.Reason?
    @State private var key: JunctionInset.Key?
    @State private var width: CGFloat = 0
    /// Ряд полос показан на схеме — манёвр (`distanceAlong`) или nil: карточка
    /// над схемой тогда свой ряд не повторяет.
    var onLanesShown: (Double?) -> Void = { _ in }

    var body: some View {
        let height = CGFloat(key?.totalHeight ?? Int(JunctionInset.stripHeight(width: Double(width))))
        let shown = shownImage
        ZStack {
            if let shown {
                Image(uiImage: shown)
                    .resizable()
                    .scaledToFill()
                    .frame(maxWidth: .infinity)
                    .frame(height: height)
                    .clipped()
                    .overlay(alignment: .bottom) { Rectangle().fill(Theme.stroke).frame(height: 1) }
                    .transition(.opacity)
                    .accessibilityLabel(Text("Схема развязки"))
            }
        }
        .frame(maxWidth: .infinity)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .background { JunctionInsetWatch(onPhase: apply) }
        .onChange(of: width) { _, _ in refreshKey() }
        .onChange(of: env.interfaceIsDaylight) { _, _ in refreshKey() }
        .motionAnimation(Motion.standard, value: shown != nil)
        .onChange(of: lanesShownFor, initial: true) { _, along in onLanesShown(along) }
    }

    private var lanesShownFor: Double? {
        guard shownImage != nil, let key, !key.lanes.isEmpty else { return nil }
        return phase.along
    }

    /// Снимок на экран — только в фазе показа и когда он уже готов.
    private var shownImage: UIImage? {
        guard case .show = phase, let key else { return nil }
        return images.image(for: key)
    }

    private func apply(_ next: JunctionInset.Phase, _ nextReason: JunctionInset.Reason?) {
        let moved = next.along != phase.along || nextReason != reason
        phase = next
        reason = nextReason
        if moved { refreshKey() }
    }

    /// Ключ снимка для узла фазы; снимок готовится один раз на ключ.
    private func refreshKey() {
        guard let along = phase.along, width > 0 else {
            key = nil
            return
        }
        let height = JunctionInset.stripHeight(width: Double(width))
        #if canImport(MapLibre)
        let schematic = EngineMapSnapshot.hasRoadTiles
        #else
        let schematic = false
        #endif
        let daylight = JunctionSchematic.daylight(interface: env.interfaceIsDaylight, schematic: schematic)
        guard let geometry = env.route.junctionGeometry(along: along, reason: reason) else {
            key = nil
            return
        }
        let fresh = JunctionInset.Key(geometry: geometry, reason: reason, daylight: daylight,
                                      width: Double(width), height: height)
        key = fresh
        let size = CGSize(width: Double(fresh.width), height: Double(fresh.height))
        let scale = displayScale
        let reason = reason
        images.prepare(fresh) {
            #if canImport(MapLibre)
            await JunctionInsetSnapshot.render(geometry, reason: reason, size: size, daylight: daylight, scale: scale)
            #else
            nil
            #endif
        }
    }
}

/// Лист-наблюдатель: дистанция до манёвра, скорость, камера и нагрев — каждый
/// фикс; наружу — только смена фазы.
private struct JunctionInsetWatch: View {
    @Environment(AppEnvironment.self) private var env
    let onPhase: (JunctionInset.Phase, JunctionInset.Reason?) -> Void
    @State private var phase: JunctionInset.Phase = .idle
    @State private var reason: JunctionInset.Reason?

    var body: some View {
        let route = env.route
        let location = env.location
        let step = route.nextStep
        let navigating = MapMode.current(isTripActive: location.isTripActive, hasRoute: route.isActive).showsManeuver
        let input = JunctionInset.Input(stepAlong: step?.distanceAlong, reason: step?.junctionReason,
                                        distance: route.nextStepDistance, speedKmh: location.speedKmh,
                                        onRoute: navigating && !route.isOffRoute && !route.isRerouting,
                                        cool: env.thermal.mode == .full,
                                        alerting: location.isApproachingCamera,
                                        forced: Self.forced)
        Color.clear
            .allowsHitTesting(false)
            .onChange(of: input, initial: true) { _, input in
                let next = JunctionInset.next(phase, input)
                // Уровни дорог приходят позже: крестовина становится развязкой
                // без смены фазы — снимок нужен с её охватом.
                guard next != phase || input.reason != reason else { return }
                phase = next
                reason = input.reason
                onPhase(next, input.reason)
            }
    }

    /// DEBUG `-demoJunction`: врезка ближайшего манёвра без езды — для снимка
    /// экрана на симуляторе. В релизе всегда false.
    static var forced: Bool {
        #if DEBUG
        ProcessInfo.processInfo.arguments.contains("-demoJunction")
        #else
        false
        #endif
    }
}

/// Готовые снимки врезок по узлу: один снимок на ключ, несколько последних в
/// памяти (`junctionInsetCacheSize`) — узел, следующий за ним и запас на
/// перестроение, которое вернёт тот же узел.
@MainActor
@Observable
final class JunctionInsetImages {
    /// Снос без прыжка на актор — тот же обход бага рантайма, что у MapState.
    nonisolated deinit {}

    private(set) var images: [JunctionInset.Key: UIImage] = [:]
    @ObservationIgnored private var order: [JunctionInset.Key] = []
    @ObservationIgnored private var inFlight: Set<JunctionInset.Key> = []

    func image(for key: JunctionInset.Key) -> UIImage? { images[key] }

    func prepare(_ key: JunctionInset.Key, render: @escaping @MainActor () async -> UIImage?) {
        guard images[key] == nil, !inFlight.contains(key) else { return }
        inFlight.insert(key)
        Task { [weak self] in
            let image = await render()
            guard let self else { return }
            self.inFlight.remove(key)
            guard let image else {
                // Офлайн или нет выпуска тайлов: врезки нет, карта на месте.
                Log.route.notice("врезка развязки: снимка нет")
                return
            }
            self.images[key] = image
            self.order.append(key)
            while self.order.count > AppConfig.junctionInsetCacheSize {
                self.images[self.order.removeFirst()] = nil
            }
        }
    }
}
