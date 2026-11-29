// Проверки каталога: некорректная геометрия не попадает в экран сверки.
#if DEBUG && canImport(MapLibre)
import Foundation
import XCTest
@testable import RadarMap

final class RoadPilotFrameTests: XCTestCase {
    private func frame(id: Int = 0, latitude: Double = 41.3, north: Double = 41.4,
                       imageName: String = "road-pilot-abc") -> RoadPilotFrame {
        RoadPilotFrame(id: id, imageID: "abc\(id)", imageName: imageName,
                       latitude: latitude, longitude: 69.2, north: north, south: 41.2,
                       west: 69.1, east: 69.3, empty: false, referenceAligned: false,
                       duplicate: false, missingTiles: false)
    }

    func testSearchCoordinatesAndIdentifier() {
        let source = [frame()]
        XCTAssertEqual(RoadPilotFrame.matching(source, query: "41.3, 69.2").count, 1)
        XCTAssertEqual(RoadPilotFrame.matching(source, query: "ABC0").count, 1)
        XCTAssertTrue(RoadPilotFrame.matching(source, query: "missing").isEmpty)
        XCTAssertEqual(RoadPilotFrame.matching(source, query: "   ").count, 1)
    }

    func testSearchFindsBinaryNoiseCoordinates() {
        // В каталоге широта лежит как 41.32699999999999 — запрос «41.327» обязан её найти.
        let source = [frame(latitude: 41.32699999999999)]
        XCTAssertEqual(RoadPilotFrame.matching(source, query: "41.327").count, 1)
        XCTAssertEqual(RoadPilotFrame.matching(source, query: "41.327000, 69.200000").count, 1)
        XCTAssertTrue(RoadPilotFrame.matching(source, query: "41.32699999").isEmpty)
    }

    func testInvalidCoordinatesRejected() {
        XCTAssertThrowsError(try RoadPilotFrame.validate([frame(north: .nan)]))
        XCTAssertThrowsError(try RoadPilotFrame.validate([frame(north: 41.1)]))
        XCTAssertThrowsError(try RoadPilotFrame.validate([frame(north: 95)]))
        XCTAssertNoThrow(try RoadPilotFrame.validate([frame()]))
    }

    func testDuplicateIDsAndUnsafeResourceRejected() {
        XCTAssertThrowsError(try RoadPilotFrame.validate([frame(), frame()]))
        XCTAssertThrowsError(try RoadPilotFrame.validate([frame(imageName: "road-pilot-../other")]))
        XCTAssertThrowsError(try RoadPilotFrame.validate([]))
    }

    func testSourceDirectoryDefaultsToDocumentsAndHonorsArgument() {
        let documents = URL(fileURLWithPath: "/tmp/docs", isDirectory: true)
        XCTAssertEqual(RoadPilotSource.directory(arguments: [], documents: documents).path, "/tmp/docs/RoadPilot")
        XCTAssertEqual(RoadPilotSource.directory(arguments: ["-roadPilotDir", "/data/pilot"], documents: documents).path,
                       "/data/pilot")
        XCTAssertEqual(RoadPilotSource.directory(arguments: ["-roadPilotDir"], documents: documents).path,
                       "/tmp/docs/RoadPilot")
        let dir = URL(fileURLWithPath: "/data/pilot", isDirectory: true)
        XCTAssertEqual(RoadPilotSource.imageURL(frame(), in: dir).path, "/data/pilot/road-pilot-abc.png")
        XCTAssertEqual(RoadPilotSource.catalogURL(in: dir).lastPathComponent, "road-pilot-catalog.json")
    }

    func testMissingCatalogIsReportedAsNoSuchFile() async {
        let empty = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        do {
            _ = try await RoadPilotFrame.load(from: empty)
            XCTFail("каталога нет — загрузка должна упасть")
        } catch let error as CocoaError {
            XCTAssertEqual(error.code, .fileReadNoSuchFile)
        } catch {
            XCTFail("неожиданная ошибка \(error)")
        }
    }
}
#endif
