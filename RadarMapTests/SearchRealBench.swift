import CoreLocation
import Foundation
import XCTest
@testable import RadarMap

/// Замер поиска на настоящих файлах клетки (docs/search_bench): SEARCH_DATA — папка
/// с road2_<клетка>_a/_u/_v.json и road2_search_country.json, SEARCH_QUERIES — JSON
/// [{q}], SEARCH_OUT — куда писать выдачу. Без SEARCH_DATA — пропуск.
final class SearchRealBench: XCTestCase {
    func testDumpAnswers() throws {
        let env = ProcessInfo.processInfo.environment
        guard let dir = env["SEARCH_DATA"], let queriesPath = env["SEARCH_QUERIES"], let out = env["SEARCH_OUT"] else {
            throw XCTSkip("нет SEARCH_DATA")
        }
        let cell = env["SEARCH_CELL"] ?? "262_498"
        func data(_ name: String) throws -> Data { try Data(contentsOf: URL(fileURLWithPath: dir + "/road2_" + name + ".json")) }
        var book = AddressBook.decode(try data(cell + "_a"))
        if let extras = AddressBook.decodeExtras(try data(cell + "_u")) { book = (book ?? AddressBook(addresses: [])).adding(extras) }
        let country = VenueBook.decode(try data("search_country"))
        let venues = VenueBook.decode(try data(cell + "_v"))?.adding(country: country, cell: cell + "_v")
        let started = Date()
        let index = SearchIndex(book: book, venues: venues)
        let built = Date().timeIntervalSince(started)
        let near = CLLocationCoordinate2D(latitude: Double(env["SEARCH_LAT"] ?? "41.3111")!,
                                          longitude: Double(env["SEARCH_LON"] ?? "69.2797")!)
        let queries = try JSONSerialization.jsonObject(with: Data(contentsOf: URL(fileURLWithPath: queriesPath))) as! [[String: Any]]
        var results: [[String: Any]] = []
        var slowest = 0.0
        for item in queries {
            let q = item["q"] as! String
            let t0 = Date()
            let answer = index.search(q, near: near)
            slowest = max(slowest, Date().timeIntervalSince(t0))
            var rows: [[String: Any]] = []
            for row in answer.rows.prefix(8) {
                switch row {
                case .address(let a):
                    rows.append(["title": a.title, "kind": a.isStreet ? "street" : "house", "house": a.house,
                                 "lat": a.point.latitude, "lon": a.point.longitude])
                case .venue(let v):
                    rows.append(["title": v.name, "kind": "venue:\(v.kind.rawValue)", "house": "",
                                 "lat": v.point.latitude, "lon": v.point.longitude])
                }
            }
            results.append(["q": q, "strong": answer.strong, "category": answer.category?.rawValue ?? 0, "rows": rows])
        }
        let payload: [String: Any] = ["build_s": built, "slowest_s": slowest, "results": results]
        try JSONSerialization.data(withJSONObject: payload, options: [.prettyPrinted]).write(to: URL(fileURLWithPath: out))
    }
}
