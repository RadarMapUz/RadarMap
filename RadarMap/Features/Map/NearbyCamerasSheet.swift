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
        NavigationStack {
            Group {
                if cameras.isEmpty {
                    emptyState
                } else {
                    List(cameras) { camera in
                        Button { onSelect(camera); dismiss() } label: { row(camera) }
                            .buttonStyle(PressableStyle(.row))
                            .listRowBackground(Theme.surface)
                            .listRowSeparatorTint(Theme.stroke)
                    }
                    .listStyle(.plain)
                    .scrollContentBackground(.hidden)
                }
            }
            .background(Theme.background)
            .onAppear { env.usage.noteScreen("nearby") }
            .navigationTitle("Ближайшие камеры")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Готово") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    /// Пусто — по причине. «Двигайтесь» без доступа к геопозиции или до первой
    /// точки было советом, которому нечего исполнить (аудит 07.12).
    @ViewBuilder private var emptyState: some View {
        if !env.location.isAuthorized {
            EmptyState(symbol: "location.slash", title: String(localized: "Нет доступа к геопозиции"),
                       message: String(localized: "Без него приложение не знает, какие камеры рядом."),
                       actionTitle: "Разрешить") { env.location.takeAccessStep() }
                .padding(16)
        } else if env.location.currentCoordinate == nil {
            EmptyState(symbol: "location", title: String(localized: "Ищем ваше положение"),
                       message: String(localized: "Камеры появятся, как только телефон увидит спутники."),
                       card: false)
                .padding(16)
        } else {
            EmptyState(symbol: Icon.noCameras, title: String(localized: "Рядом камер нет"),
                       message: String(localized: "Вокруг вас камер не нашлось. Двигайтесь — список обновится сам."),
                       card: false)
                .padding(16)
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

    private func row(_ camera: Camera) -> some View {
        HStack(spacing: RowMetrics.gap) {
            CameraIcon(kind: camera.kind, side: 30)
            RowContent(title: camera.displayTitle, caption: camera.subtitle,
                       value: env.location.currentCoordinate.map { Formatting.distance(camera.distance(from: $0)) },
                       chevron: true)
        }
        .frame(minHeight: Theme.controlSize)
        .contentShape(Rectangle())
    }
}
