// Сверка всей коллекции на карте приложения. Навигационные данные не меняются.
#if DEBUG && canImport(MapLibre)
import SwiftUI
import MapLibre
import CoreLocation
import Foundation
import os

struct RoadPilotPreview: View {
    @State private var catalog = RoadPilotCatalog()
    @State private var visible = true
    @State private var opacity = AppConfig.roadPilotOpacity
    @State private var choosing = false
    @State private var query = ""

    var body: some View {
        Group {
            switch catalog.status {
            case .loading:
                ProgressView("Загрузка каталога дорог")
            case .missing:
                ContentUnavailableView {
                    Label("Снимков пилота нет", systemImage: "folder.badge.questionmark")
                } description: {
                    Text("Положите road-pilot-catalog.json и PNG-снимки в папку \(catalog.directory.path). В проект снимки не входят.")
                        .textSelection(.enabled)
                }
            case .failed:
                ContentUnavailableView("Каталог дорог недоступен", systemImage: "exclamationmark.triangle")
            case .ready:
                if let frame = catalog.selected {
                    framePage(frame)
                }
            }
        }
        .navigationTitle("Пилот дорог")
        .navigationBarTitleDisplayMode(.inline)
        .task { await catalog.load() }
        .sheet(isPresented: $choosing) { framePicker }
    }

    private func framePage(_ frame: RoadPilotFrame) -> some View {
        VStack(spacing: 8) {
            Text("Черновик · привязка приблизительная")
                .font(.headline).foregroundStyle(.orange)
            Button { choosing = true } label: {
                Label("Кадр \(frame.id + 1) из \(catalog.frames.count)", systemImage: "list.bullet")
            }.frame(minHeight: 44)
            if !catalog.imageExists(frame) {
                Text("Снимка этого кадра нет в папке")
                    .font(.caption).foregroundStyle(.red)
            }
            if frame.missingTiles {
                Text("Есть признаки незагруженных участков")
                    .font(.caption).foregroundStyle(.red)
            }
            if frame.duplicate {
                Text("Повторный снимок · проверьте привязку")
                    .font(.caption).foregroundStyle(.orange)
            }
            if frame.empty {
                Text("На этом кадре алгоритм пропустил дороги.")
                    .font(.caption).foregroundStyle(.orange)
            }
            EngineMapView(
                coordinate: CLLocationCoordinate2D(latitude: frame.latitude, longitude: frame.longitude),
                courseDegrees: AppConfig.roadPilotNoCourse,
                spanMeters: AppConfig.roadPilotSpanMeters, anchorY: AppConfig.roadPilotAnchorY,
                pitchDegrees: 0, daylight: true, houses: true,
                cameras: [], route: [], recenterToken: frame.id,
                modernStyle: true, northUp: true,
                roadPilot: visible ? frame : nil, roadPilotDirectory: catalog.directory,
                roadPilotOpacity: opacity
            )
            HStack {
                Toggle("Черновой слой", isOn: $visible)
                Slider(value: $opacity, in: 0...1)
                    .accessibilityLabel(Text("Прозрачность слоя"))
            }.padding(.horizontal)
            Text("Источник снимков: Яндекс Карты. Геометрия и типы линий не подтверждены.")
                .font(.caption2).padding(.horizontal)
            Text("Голубой — полотно, розовый — кандидаты разметки. Это алгоритм по цвету, не обученная ML-модель.")
                .font(.caption2).padding(.horizontal)
        }
    }

    private var framePicker: some View {
        NavigationStack {
            List(catalog.matches) { frame in
                Button {
                    catalog.selected = frame
                    choosing = false
                } label: {
                    VStack(alignment: .leading) {
                        Text("Кадр \(frame.id + 1)")
                        Text(frame.imageID).font(.caption).foregroundStyle(.secondary)
                        Text(verbatim: String(format: "%.6f, %.6f", frame.latitude, frame.longitude))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            .navigationTitle("Все снимки карты")
            .searchable(text: $query, prompt: "Номер, ID или координаты")
            .onChange(of: query) { _, value in catalog.search(value) }
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Готово") { choosing = false }
                }
            }
        }
    }
}

enum RoadPilotOverlay {
    private static let sourceID = "road-pilot-preview-source"
    private static let layerID = "road-pilot-preview-layer"

    /// Возвращает, лежит ли слой в стиле: рабочая карта без пилота не платит за поиск слоя.
    @discardableResult
    static func apply(_ frame: RoadPilotFrame?, directory: URL?, opacity: Double, to style: MLNStyle) -> Bool {
        guard let frame, let directory else {
            remove(from: style)
            return false
        }
        let url = RoadPilotSource.imageURL(frame, in: directory)
        guard FileManager.default.fileExists(atPath: url.path) else {
            remove(from: style)
            Log.network.error("Пилот дорог: нет снимка \(url.path, privacy: .public)")
            return false
        }
        let current = style.source(withIdentifier: sourceID) as? MLNImageSource
        // У дубликатов один PNG, но рамка кадра может различаться.
        if current?.url != url
            || current?.coordinates.topLeft.latitude != frame.north
            || current?.coordinates.topLeft.longitude != frame.west
            || current?.coordinates.bottomRight.latitude != frame.south
            || current?.coordinates.bottomRight.longitude != frame.east {
            remove(from: style)
            let quad = MLNCoordinateQuad(
                topLeft: .init(latitude: frame.north, longitude: frame.west),
                bottomLeft: .init(latitude: frame.south, longitude: frame.west),
                bottomRight: .init(latitude: frame.south, longitude: frame.east),
                topRight: .init(latitude: frame.north, longitude: frame.east))
            let source = MLNImageSource(identifier: sourceID, coordinateQuad: quad, url: url)
            style.addSource(source)
            style.addLayer(MLNRasterStyleLayer(identifier: layerID, source: source))
        }
        (style.layer(withIdentifier: layerID) as? MLNRasterStyleLayer)?.rasterOpacity = NSExpression(forConstantValue: opacity)
        return true
    }

    private static func remove(from style: MLNStyle) {
        if let layer = style.layer(withIdentifier: layerID) { style.removeLayer(layer) }
        if let source = style.source(withIdentifier: sourceID) { style.removeSource(source) }
    }
}
#endif
