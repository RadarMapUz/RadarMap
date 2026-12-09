//
//  NearbyCamerasSheet.swift
//  RadarMap
//
//  Нижний лист со списком ближайших камер (тап → центрирование на карте).
//

import SwiftUI

struct NearbyCamerasSheet: View {
    @Environment(AppEnvironment.self) private var env
    @Environment(\.dismiss) private var dismiss
    let onSelect: (Camera) -> Void

    var body: some View {
        // Один раз за тело: список читался дважды, и каждый раз — полная
        // сортировка с геодезикой на каждое сравнение (аудит 11.10).
        let cameras = sortedCameras
        SheetPage(title: Text("Ближайшие камеры")) {
            if cameras.isEmpty {
                emptyState
            } else {
                VStack(spacing: 0) {
                    ForEach(Array(cameras.enumerated()), id: \.element.id) { index, camera in
                        if index > 0 {
                            Divider().overlay(Theme.stroke)
                                .padding(.leading, RowMetrics.dividerLeading)
                        }
                        row(camera)
                    }
                }
                .statCard(padding: 0, radius: Theme.cornerMedium)
            }
        }
        .onAppear { env.usage.noteScreen("nearby") }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    /// Повторное касание ведёт в Настройки, а не к окну iOS — кнопка так и называется.
    private var opensSettings: Bool {
        env.location.accessStep == .openSettings || env.location.accessStep == .deviceLimited
    }

    /// Пусто — по причине. «Двигайтесь» без доступа к геопозиции или до первой
    /// точки было советом, которому нечего исполнить (аудит 07.12).
    @ViewBuilder private var emptyState: some View {
        if !env.location.isAuthorized {
            EmptyState(symbol: "location.slash", title: String(localized: "Нет доступа к геопозиции"),
                       message: String(localized: "Без него приложение не знает, какие камеры рядом."),
                       actionTitle: opensSettings ? "Настройки" : "Разрешить") {
                env.location.takeAccessStep()
            }
        } else if env.location.currentCoordinate == nil {
            EmptyState(symbol: "location", title: String(localized: "Ищем ваше положение"),
                       message: String(localized: "Камеры появятся, как только телефон увидит спутники."),
                       card: false)
        } else {
            EmptyState(symbol: Icon.noCameras, title: String(localized: "Рядом камер нет"),
                       message: String(localized: "Вокруг вас камер не нашлось. Двигайтесь — список обновится сам."),
                       card: false)
        }
    }

    /// Расстояние считается один раз на камеру, плоским приближением: для
    /// порядка двадцати точек вокруг этого достаточно.
    private var sortedCameras: [Camera] {
        guard let c = env.location.currentCoordinate else { return env.location.nearbyCameras }
        return env.location.nearbyCameras
            .map { ($0, GeoMath.fastDistance(c.latitude, c.longitude, $0.lat, $0.lon)) }
            .sorted { $0.1 < $1.1 }
            .map(\.0)
    }

    /// Касание показывает камеру на карте и закрывает лист — шеврона нет.
    private func row(_ camera: Camera) -> some View {
        let caption = [camera.kind.displayName, camera.city].filter { !$0.isEmpty }.joined(separator: " · ")
        return Button {
            onSelect(camera)
            dismiss()
        } label: {
            HStack(spacing: RowMetrics.gap) {
                CameraIcon(kind: camera.kind, side: RowMetrics.badge, active: camera.isActiveLiveMark(now: Date()))
                RowContent(title: camera.displayTitle, caption: caption,
                           value: env.location.currentCoordinate.map { Formatting.distance(camera.distance(from: $0)) })
            }
            .padding(.horizontal, RowMetrics.horizontal)
            .padding(.vertical, RowMetrics.vertical)
            .frame(minHeight: Theme.controlSize)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle(.row))
        .accessibilityElement(children: .combine)
    }
}
