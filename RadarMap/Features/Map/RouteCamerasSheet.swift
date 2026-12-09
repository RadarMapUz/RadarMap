//
//  RouteCamerasSheet.swift
//  RadarMap
//
//  «Камеры на маршруте» — список камер вдоль маршрута по порядку следования:
//  впереди «через N км» от текущей позиции, пройденные — отдельной секцией
//  «Позади».
//

import CoreLocation
import SwiftUI

/// Список камер вдоль маршрута — по порядку следования.
struct RouteCamerasSheet: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    let onSelect: (Camera) -> Void
    /// «Все камеры рядом» — ближайшие камеры вокруг. С маршрутом плитка меню ведёт
    /// сюда, и без этой строки камер вокруг было не увидеть (аудит 07.12).
    var onNearby: (() -> Void)? = nil

    /// Где мы на маршруте. Обновляется раз в `corridorListRefreshSeconds`:
    /// на каждом фиксе перерисовывать сотню строк незачем.
    @State private var progress: CLLocationDistance = 0

    var body: some View {
        let split = split
        SheetPage(title: Text("Камеры на маршруте"),
                  caption: split.ahead.isEmpty ? nil
                      : Text(String(format: String(localized: "впереди %lld"), split.ahead.count))) {
            if split.ahead.isEmpty && split.behind.isEmpty {
                EmptyState(symbol: Icon.noCameras, title: String(localized: "На маршруте камер нет"),
                           message: String(localized: "Камеры вокруг — в строке «Все камеры рядом»."),
                           card: false)
            }
            if !split.ahead.isEmpty {
                group(split.ahead) { item in
                    (String(format: String(localized: "через %@"),
                            Formatting.distance(max(0, item.distanceAlong - progress))), false)
                }
            }
            if !split.behind.isEmpty {
                GroupTitle(title: String(localized: "Позади"))
                group(split.behind) { item in
                    (String(format: String(localized: "%@ назад"),
                            Formatting.distance(max(0, progress - item.distanceAlong))), true)
                }
            }
            if let onNearby { nearbyRow(onNearby) }
        }
        .task {
            progress = env.route.progressAlong
            while !Task.isCancelled {
                await Task.pause(seconds: AppConfig.corridorListRefreshSeconds)
                guard !Task.isCancelled else { return }
                let now = env.route.progressAlong
                if abs(now - progress) >= 1 { progress = now }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    /// Впереди — по ходу, позади — от ближайшей пройденной.
    private var split: (ahead: [RouteService.RouteCamera], behind: [RouteService.RouteCamera]) {
        let all = env.route.camerasOnRoute
        let edge = progress - AppConfig.routeCameraBehindSlackMeters
        return (all.filter { $0.distanceAlong > edge },
                all.filter { $0.distanceAlong <= edge }.reversed())
    }

    private func group(_ items: [RouteService.RouteCamera],
                       value: @escaping (RouteService.RouteCamera) -> (String, Bool)) -> some View {
        LazyVStack(spacing: 0) {
            ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                if index > 0 {
                    Divider().overlay(Theme.stroke)
                        .padding(.leading, RowMetrics.dividerLeading)
                }
                row(item, value: value(item))
            }
        }
        .statCard(padding: 0, radius: Theme.cornerMedium)
    }

    private func row(_ item: RouteService.RouteCamera, value: (String, Bool)) -> some View {
        Button {
            onSelect(item.camera)
            dismiss()
        } label: {
            HStack(spacing: RowMetrics.gap) {
                CameraIcon(kind: item.camera.kind, side: RowMetrics.badge,
                           active: item.camera.isActiveLiveMark(now: Date()))
                RowContent(title: item.camera.displayTitle, caption: item.camera.kind.displayName,
                           value: value.0)
            }
            .opacity(value.1 ? 0.65 : 1)
            .padding(.horizontal, RowMetrics.horizontal)
            .padding(.vertical, RowMetrics.vertical)
            .frame(minHeight: Theme.controlSize)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.row))
        .accessibilityElement(children: .combine)
    }

    private func nearbyRow(_ action: @escaping () -> Void) -> some View {
        Button {
            dismiss()
            action()
        } label: {
            RowContent(title: String(localized: "Все камеры рядом"), chevron: true)
                .padding(.horizontal, RowMetrics.horizontal)
                .padding(.vertical, RowMetrics.vertical)
                .frame(minHeight: Theme.controlSize)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.row))
        .statCard(padding: 0, radius: Theme.cornerMedium)
    }
}
