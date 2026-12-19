//
//  EngineMapSnapshot.swift
//  RadarMap
//
//  Снимок НАШЕЙ карты для картинок в прокрутке и карточек «Поделиться».
//
//  До 13.10 превью поездки в «Итогах» и карточки «Поделиться» рисовались на
//  снимке карты Apple (MKMapSnapshotter): единственное место в приложении,
//  где была чужая подложка — другие цвета, другие шрифты, и на карточке в
//  соцсети наша поездка выглядела как чужая (план прода, 2.1). Теперь
//  снимок делает движок (MLNMapSnapshotter) по тому же стилю и тем же
//  подписанным тайлам, что и живая карта: сторож тайлов (EngineTileGuard)
//  стоит на уровне URLProtocol и проверяет и эти запросы.
//
//  Стиль снимку нужен файлом (URL), а не строкой — пишем JSON во временный
//  файл раз на тему и выпуск. Нет выпуска тайлов или снимок не вышел
//  (офлайн) — вызывающий рисует на снимке Apple или на пустом фоне, как и
//  раньше: картинка обязана быть всегда.
//

#if canImport(MapLibre)
import CoreLocation
import MapKit
import MapLibre
import os
import UIKit

enum EngineMapSnapshot {

    struct Result {
        let image: UIImage
        let project: @Sendable (CLLocationCoordinate2D) -> CGPoint
    }

    /// Снимок области `rect` размером `size` точек. nil — не вышло.
    @MainActor
    static func render(rect: MKMapRect, size: CGSize, daylight: Bool, scale: CGFloat) async -> Result? {
        guard let styleURL = styleFile(daylight: daylight) else { return nil }
        EngineTileGuard.install()
        let sw = MKMapPoint(x: rect.minX, y: rect.maxY).coordinate
        let ne = MKMapPoint(x: rect.maxX, y: rect.minY).coordinate
        let camera = MLNMapCamera(lookingAtCenter: MKMapPoint(x: rect.midX, y: rect.midY).coordinate,
                                  altitude: 1_000, pitch: 0, heading: 0)
        let options = MLNMapSnapshotOptions(styleURL: styleURL, camera: camera, size: size)
        options.coordinateBounds = MLNCoordinateBounds(sw: sw, ne: ne)
        return await snapshot(options, daylight: daylight, scale: scale)
    }

    /// Снимок вокруг `center` в масштабе `zoom`, повёрнутый так, что курс
    /// `heading` смотрит вверх (врезка развязки). nil — не вышло.
    @MainActor
    static func render(center: CLLocationCoordinate2D, zoom: Double, heading: CLLocationDirection,
                       size: CGSize, daylight: Bool, scale: CGFloat,
                       pitch: Double = 0, schematic: Bool = false) async -> Result? {
        guard let styleURL = styleFile(daylight: daylight) else { return nil }
        EngineTileGuard.install()
        let camera = MLNMapCamera(lookingAtCenter: center, altitude: 1_000, pitch: pitch, heading: heading)
        let options = MLNMapSnapshotOptions(styleURL: styleURL, camera: camera, size: size)
        // Масштаб задан — высота камеры не в счёт (MLNMapSnapshotOptions.zoomLevel).
        options.zoomLevel = zoom
        return await snapshot(options, daylight: daylight, scale: scale, driving: true, schematic: schematic)
    }

    @MainActor
    private static func snapshot(_ options: MLNMapSnapshotOptions, daylight: Bool, scale: CGFloat,
                                 driving: Bool = false, schematic: Bool = false) async -> Result? {
        options.scale = scale
        options.showsLogo = false
        // Подпись «© OpenStreetMap» карточка ставит сама (ShareCardShell).
        options.showsAttribution = false
        // Снимальщик изредка не отвечает вовсе (врезка развязки тогда не
        // появлялась до конца поездки): не дождались — отменяем и пробуем снова.
        var snapshot: MLNMapSnapshot?
        for _ in 0..<AppConfig.engineSnapshotAttempts where snapshot == nil {
            snapshot = await attempt(options, daylight: daylight, driving: driving, schematic: schematic)
        }
        guard let snapshot else { return nil }
        return Result(image: snapshot.image, project: { snapshot.point(for: $0) })
    }

    @MainActor
    private static func attempt(_ options: MLNMapSnapshotOptions, daylight: Bool,
                                driving: Bool, schematic: Bool) async -> MLNMapSnapshot? {
        let snapshotter = MLNMapSnapshotter(options: options)
        // Значки набора (АЗС, вокзалы, точки мест) рисует приложение — снимку
        // их тоже нужно положить в стиль, иначе на месте значка пусто.
        let images = StyleImages(daylight: daylight, driving: driving, schematic: schematic)
        snapshotter.delegate = images
        let once = Once()
        let snapshot: MLNMapSnapshot? = await withCheckedContinuation { continuation in
            once.continuation = continuation
            snapshotter.start { snapshot, error in
                if let error {
                    Log.app.notice("снимок карты движка не получен: \(error.localizedDescription, privacy: .public)")
                }
                once.resume(snapshot)
            }
            Task { @MainActor in
                try? await Task.sleep(for: .seconds(AppConfig.engineSnapshotTimeout))
                guard once.pending else { return }
                Log.app.notice("снимок карты движка не ответил — отменён")
                snapshotter.cancel()
                once.resume(nil)
            }
        }
        // Снимальщик держим до ответа: отпущенный раньше, он отменяет снимок.
        withExtendedLifetime(snapshotter) {}
        withExtendedLifetime(images) {}
        return snapshot
    }

    /// Ответ снимка — ровно один раз: от снимальщика или от таймаута.
    @MainActor private final class Once {
        var continuation: CheckedContinuation<MLNMapSnapshot?, Never>?
        var pending: Bool { continuation != nil }
        func resume(_ snapshot: MLNMapSnapshot?) {
            continuation?.resume(returning: snapshot)
            continuation = nil
        }
    }

    /// Кладёт картинки приложения в стиль снимка, как только он загрузился.
    private final class StyleImages: NSObject, MLNMapSnapshotterDelegate {
        static func type(of layer: MLNStyleLayer) -> String {
            switch layer {
            case is MLNSymbolStyleLayer: "symbol"
            case is MLNFillExtrusionStyleLayer: "fill-extrusion"
            case is MLNFillStyleLayer: "fill"
            case is MLNLineStyleLayer: "line"
            case is MLNBackgroundStyleLayer: "background"
            case is MLNCircleStyleLayer: "circle"
            default: "other"
            }
        }

        let daylight: Bool
        /// Врезка развязки — кадр поездки: без деревьев, теней и значков, как карта на ходу.
        let driving: Bool
        /// Схема узла (JunctionSchematic): только асфальт, разметка, стрелки полос и светофоры.
        let schematic: Bool
        init(daylight: Bool, driving: Bool, schematic: Bool) {
            self.daylight = daylight
            self.driving = driving
            self.schematic = schematic
        }
        func mapSnapshotter(_ snapshotter: MLNMapSnapshotter, didFinishLoading style: MLNStyle) {
            EnginePlaceIcons.install(in: style, daylight: daylight)
            EngineHistoryLayers.hideSettlementNames(in: style)
            guard driving else { return }
            if schematic {
                for layer in style.layers where !JunctionSchematic.keeps(
                    id: layer.identifier, type: Self.type(of: layer),
                    sourceLayer: (layer as? MLNVectorStyleLayer)?.sourceLayerIdentifier) {
                    layer.isVisible = false
                }
                return
            }
            // Кроны деревьев на врезке в 160 pt — рябь, за которой не видно узла.
            for layer in style.layers where EngineModernStyle.hiddenWhileDriving(layer.identifier)
                || layer.identifier == "trees" || layer.identifier.hasPrefix("radar-tree") {
                layer.isVisible = false
            }
        }
    }

    // MARK: - Стиль файлом

    private static let lock = OSAllocatedUnfairLock<[String: URL]>(initialState: [:])

    /// JSON стиля во временном файле — по одному на тему и выпуск тайлов.
    @MainActor
    /// Выпуск наших тайлов на диске: без него снимок — из запасного стиля
    /// без асфальта, разметки и стрелок полос (схема узла тогда не нужна).
    static var hasRoadTiles: Bool { TileReleaseStore.restoredFromDisk() != nil }

    private static func styleFile(daylight: Bool) -> URL? {
        let base = AppConfig.syncBaseURL
        let release = TileReleaseStore.restoredFromDisk()
        let json: String?
        if let release {
            json = EngineModernStyle.json(daylight: daylight, base: base, release: release,
                                          houses: true, places: false, driving: true)
        } else if EngineTileGuard.isReady {
            json = EngineMapStyle.json(daylight: daylight, base: base, houses: true)
        } else {
            json = nil
        }
        guard let json else { return nil }
        let key = "\(daylight)-\(release?.version ?? 0)-\(json.count)"
        if let cached = lock.withLock({ $0[key] }), FileManager.default.fileExists(atPath: cached.path) {
            return cached
        }
        // Имя — из самого ключа, не из `hashValue`: хэш строки случаен на
        // каждый запуск, и каждый запуск оставлял в tmp новый файл по 141 КБ
        // (19.12: шестнадцать штук на телефоне владельца).
        let directory = FileManager.default.temporaryDirectory
        let url = directory.appendingPathComponent("engine-snapshot-\(key).json")
        removeStaleFiles(in: directory, keeping: url.lastPathComponent)
        do {
            try json.write(to: url, atomically: true, encoding: .utf8)
        } catch {
            Log.app.error("стиль для снимка не записан: \(error.localizedDescription, privacy: .public)")
            return nil
        }
        lock.withLock { $0[key] = url }
        return url
    }

    /// Прежние файлы стиля снимка (другая тема, выпуск, старые имена по хэшу).
    private static func removeStaleFiles(in directory: URL, keeping name: String) {
        let manager = FileManager.default
        let names: [String]
        do {
            names = try manager.contentsOfDirectory(atPath: directory.path)
        } catch {
            Log.app.error("tmp снимка не читается: \(error.localizedDescription, privacy: .public)")
            return
        }
        let current = lock.withLock { Set($0.values.map(\.lastPathComponent)) }
        for old in names where old.hasPrefix("engine-snapshot-") && old != name && !current.contains(old) {
            do {
                try manager.removeItem(at: directory.appendingPathComponent(old))
            } catch {
                Log.app.error("старый стиль снимка не удалён: \(error.localizedDescription, privacy: .public)")
            }
        }
    }
}
#endif
