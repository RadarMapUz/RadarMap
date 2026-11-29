// Черновые наложения всей коллекции. Привязка не подтверждает точность полос.
#if DEBUG && canImport(MapLibre)
import Foundation

nonisolated struct RoadPilotFrame: Identifiable, Decodable, Sendable, Equatable {
    let id: Int
    let imageID, imageName: String
    let latitude, longitude, north, south, west, east: Double
    let empty, referenceAligned, duplicate, missingTiles: Bool

    /// Координаты с фиксированными знаками: `"\(Double)"` даёт 41.32699999999999,
    /// и запрос «41.327» такой кадр не находил.
    static func searchText(_ frame: Self) -> String {
        "\(frame.id + 1) \(frame.imageID.lowercased()) "
            + String(format: "%.6f %.6f", frame.latitude, frame.longitude)
    }

    static func matching(_ frames: [Self], query: String) -> [Self] {
        let words = query.lowercased().split(whereSeparator: { $0.isWhitespace || $0 == "," })
        guard !words.isEmpty else { return frames }
        return frames.filter { frame in
            let text = searchText(frame)
            return words.allSatisfy { text.contains($0) }
        }
    }

    static func validate(_ frames: [Self]) throws {
        guard !frames.isEmpty,
              Set(frames.map(\.id)).count == frames.count,
              Set(frames.map(\.imageID)).count == frames.count else {
            throw CocoaError(.fileReadCorruptFile)
        }
        for frame in frames {
            guard frame.imageName.hasPrefix("road-pilot-"),
                  frame.imageName.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-") }),
                  [frame.latitude, frame.longitude, frame.north, frame.south, frame.west, frame.east].allSatisfy(\.isFinite),
                  frame.south < frame.north, frame.west < frame.east,
                  frame.south >= -90, frame.north <= 90,
                  frame.west >= -180, frame.east <= 180,
                  (frame.south...frame.north).contains(frame.latitude),
                  (frame.west...frame.east).contains(frame.longitude) else {
                throw CocoaError(.fileReadCorruptFile)
            }
        }
    }

    /// Нет каталога в папке — `CocoaError(.fileReadNoSuchFile)`: экран говорит, куда его положить.
    @concurrent static func load(from directory: URL) async throws -> [Self] {
        let url = RoadPilotSource.catalogURL(in: directory)
        guard FileManager.default.fileExists(atPath: url.path) else {
            throw CocoaError(.fileReadNoSuchFile)
        }
        let frames = try JSONDecoder().decode([Self].self, from: Data(contentsOf: url))
        try validate(frames)
        return frames
    }
}

/// Снимки лежат только локально на устройстве или симуляторе, не в бандле.
nonisolated enum RoadPilotSource {
    static func directory(arguments: [String], documents: URL) -> URL {
        if let index = arguments.firstIndex(of: AppConfig.roadPilotDirArgument),
           index + 1 < arguments.count, !arguments[index + 1].isEmpty {
            let path = (arguments[index + 1] as NSString).expandingTildeInPath
            return URL(fileURLWithPath: path, isDirectory: true)
        }
        return documents.appendingPathComponent(AppConfig.roadPilotFolder, isDirectory: true)
    }

    static var current: URL {
        directory(arguments: ProcessInfo.processInfo.arguments,
                  documents: FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0])
    }

    static func catalogURL(in directory: URL) -> URL {
        directory.appendingPathComponent(AppConfig.roadPilotCatalogName, isDirectory: false)
    }

    static func imageURL(_ frame: RoadPilotFrame, in directory: URL) -> URL {
        directory.appendingPathComponent(frame.imageName, isDirectory: false).appendingPathExtension("png")
    }
}
#endif
