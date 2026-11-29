// Каталог хранит только метаданные. Изображение загружается для выбранного кадра.
#if DEBUG && canImport(MapLibre)
import Foundation
import Observation
import os

@MainActor @Observable final class RoadPilotCatalog {
    enum Status { case loading, missing, failed, ready }

    let directory: URL
    private(set) var frames: [RoadPilotFrame] = []
    private(set) var matches: [RoadPilotFrame] = []
    private(set) var status = Status.loading
    var selected: RoadPilotFrame?

    init(directory: URL = RoadPilotSource.current) {
        self.directory = directory
    }

    func load() async {
        status = .loading
        do {
            let loaded = try await RoadPilotFrame.load(from: directory)
            try Task.checkCancellation()
            frames = loaded
            matches = loaded
            selected = loaded.first
            status = .ready
        } catch is CancellationError {
            // Закрытый экран не обновляем результатом отменённой загрузки.
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile {
            Log.network.info("Пилот дорог: каталога нет в \(self.directory.path, privacy: .public)")
            status = .missing
        } catch {
            Log.network.error("Каталог дорог: \(error.localizedDescription, privacy: .public)")
            status = .failed
        }
    }

    func search(_ query: String) {
        matches = RoadPilotFrame.matching(frames, query: query)
    }

    func imageExists(_ frame: RoadPilotFrame) -> Bool {
        FileManager.default.fileExists(atPath: RoadPilotSource.imageURL(frame, in: directory).path)
    }
}
#endif
