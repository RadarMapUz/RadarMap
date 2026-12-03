//
//  WeatherTodayTests.swift
//  RadarMapTests
//
//  Погода главного экрана (план 03.12, этап 3): ближайшая точка не дальше
//  60 км; старый файл — без явлений, совсем старый — ничего; главное явление —
//  по уровню, затем по времени, затем гололёд важнее ветра; тексты есть в ru и
//  uz; декодер не падает на лишнем и чужом.
//

import XCTest
import CoreLocation
@testable import RadarMap

@MainActor
final class WeatherTodayTests: XCTestCase {
    private typealias W = WeatherToday
    private let now = Date(timeIntervalSince1970: 1_796_322_600)
    private let tashkent = CLLocationCoordinate2D(latitude: 41.30, longitude: 69.25)

    private func window(_ hazard: W.Hazard, level: Int = 1, from: TimeInterval = -3600,
                        to: TimeInterval = 3 * 3600, official: Bool = false) -> W.Window {
        W.Window(hazard: hazard, level: level, from: now.addingTimeInterval(from),
                 to: now.addingTimeInterval(to), official: official)
    }

    private func point(_ id: String, lat: Double, lon: Double, windows: [W.Window] = [],
                       temperature: Double? = -2) -> W.Point {
        W.Point(id: id, nameRu: id, nameUz: id, latitude: lat, longitude: lon, code: 3,
                temperature: temperature, tmin: -4, tmax: 1, windows: windows)
    }

    private func snapshot(age: TimeInterval, _ points: [W.Point]) -> W.Snapshot {
        W.Snapshot(generated: now.addingTimeInterval(-age), points: points)
    }

    // MARK: - Выбор точки

    func testNearestPointWins() {
        let points = [point("chilonzor", lat: 41.2756, lon: 69.2034),
                      point("yunusobod", lat: 41.3640, lon: 69.2870),
                      point("samarkand", lat: 39.6542, lon: 66.9597)]
        XCTAssertEqual(W.nearest(points, to: CLLocationCoordinate2D(latitude: 41.36, longitude: 69.29))?.id,
                       "yunusobod")
        XCTAssertEqual(W.nearest(points, to: CLLocationCoordinate2D(latitude: 39.70, longitude: 67.00))?.id,
                       "samarkand")
    }

    func testPointFartherThan60kmIsNoData() {
        let points = [point("samarkand", lat: 39.6542, lon: 66.9597)]
        // Карши — ~110 км от Самарканда.
        XCTAssertNil(W.nearest(points, to: CLLocationCoordinate2D(latitude: 38.86, longitude: 65.79)))
        XCTAssertNil(W.reading(snapshot(age: 0, points), at: CLLocationCoordinate2D(latitude: 38.86, longitude: 65.79),
                               now: now))
    }

    // MARK: - Старый файл

    func testFreshFileShowsHazard() {
        let r = W.reading(snapshot(age: 1800, [point("t", lat: 41.3, lon: 69.25, windows: [window(.ice)])]),
                          at: tashkent, now: now)
        XCTAssertEqual(r?.main?.hazard, .ice)
        XCTAssertEqual(r?.temperature, -2)
    }

    func testOldFileHasNoHazardButTemperature() {
        let r = W.reading(snapshot(age: 2.5 * 3600, [point("t", lat: 41.3, lon: 69.25, windows: [window(.ice)])]),
                          at: tashkent, now: now)
        XCTAssertNotNil(r)
        XCTAssertNil(r?.main, "файл старше двух часов — без «гололёда»")
        XCTAssertEqual(r?.temperature, -2)
    }

    func testVeryOldOrFutureFileIsNothing() {
        let points = [point("t", lat: 41.3, lon: 69.25, windows: [window(.ice)])]
        XCTAssertNil(W.reading(snapshot(age: 3.5 * 3600, points), at: tashkent, now: now))
        XCTAssertNil(W.reading(snapshot(age: -3 * 3600, points), at: tashkent, now: now))
    }

    func testEndedWindowIsNotMain() {
        XCTAssertNil(W.main(of: [window(.fog, from: -5 * 3600, to: -3600)], now: now))
    }

    // MARK: - Главное явление

    func testLevelBeatsEverything() {
        let main = W.main(of: [window(.ice, level: 1), window(.wind, level: 2, from: 2 * 3600)], now: now)
        XCTAssertEqual(main?.hazard, .wind)
    }

    func testFarDangerDoesNotHideRunningIce() {
        let main = W.main(of: [window(.ice, level: 1), window(.fog, level: 2, from: 8 * 3600, to: 10 * 3600)],
                          now: now)
        XCTAssertEqual(main?.hazard, .ice, "туман через 8 часов не прячет идущий гололёд")
        XCTAssertEqual(W.main(of: [window(.fog, level: 2, from: 8 * 3600, to: 10 * 3600)], now: now)?.hazard, .fog)
    }

    func testIceBeatsWindAtSameLevelAndTime() {
        XCTAssertEqual(W.main(of: [window(.wind), window(.ice)], now: now)?.hazard, .ice)
        XCTAssertEqual(W.main(of: [window(.heat), window(.fog)], now: now)?.hazard, .fog)
    }

    func testSoonerBeatsLaterAtSameLevel() {
        let main = W.main(of: [window(.ice, from: 4 * 3600, to: 8 * 3600), window(.fog, from: -600, to: 3600)],
                          now: now)
        XCTAssertEqual(main?.hazard, .fog, "идущий туман важнее гололёда через 4 часа")
    }

    func testAllRunningWindowsCountAsNow() {
        let main = W.main(of: [window(.wind, from: -600), window(.ice, from: -7200)], now: now)
        XCTAssertEqual(main?.hazard, .ice)
    }

    // MARK: - Декодер

    func testDecoderSkipsExtraFieldsAndUnknownKinds() throws {
        let json = """
        {"v":1,"gen":1796322600,"extra":{"x":1},"points":[
         {"id":"tash-chilonzor","name_ru":"Чиланзар","name_uz":"Chilonzor","lat":41.2756,"lon":69.2034,
          "now":{"code":71,"t":-1.6,"feels":-5},"today":{"tmin":-3.5,"tmax":1.5},"device":"x",
          "hazards":[{"k":"ice","lvl":2,"from":1796320000,"to":1796340000,"src":"uzhydromet","note":"?"},
                     {"k":"tsunami","lvl":1,"from":1796320000,"to":1796340000},
                     {"k":"fog","lvl":1,"from":1796340000,"to":1796320000},
                     {"k":"wind","lvl":7,"from":1796320000,"to":1796340000,"gust":21}]},
         {"id":"","name_ru":"","name_uz":"","lat":41,"lon":69},
         {"id":"broken","name_ru":"А","name_uz":"A","lat":"41","lon":69}]}
        """
        let snapshot = try XCTUnwrap(W.decode(Data(json.utf8)))
        XCTAssertEqual(snapshot.points.map(\.id), ["tash-chilonzor"])
        let point = snapshot.points[0]
        XCTAssertEqual(point.code, 71)
        XCTAssertEqual(point.temperature, -1.6)
        XCTAssertEqual(point.windows.map(\.hazard), [.ice, .wind], "чужой вид и окно наоборот — мимо")
        XCTAssertTrue(point.windows[0].official)
        XCTAssertEqual(point.windows[1].level, 2, "уровень зажат в 1…2")
        XCTAssertEqual(point.windows[1].gust, 21)
    }

    func testForeignVersionOrGarbageIsNoData() {
        XCTAssertNil(W.decode(Data(#"{"v":2,"gen":1,"points":[]}"#.utf8)))
        XCTAssertNil(W.decode(Data("<html>".utf8)))
        XCTAssertNil(W.decode(Data(#"{"v":1,"points":[]}"#.utf8)))
    }

    // MARK: - Тексты

    func testEveryHazardHasTitleDetailAndSymbol() {
        for hazard in W.Hazard.allCases {
            var w = window(hazard)
            w.visibility = 150
            w.gust = 20
            w.temperature = hazard == .heat ? 42 : -15
            XCTAssertFalse(w.title(now: now).isEmpty, "\(hazard)")
            XCTAssertFalse(w.detail(now: now, generated: now).isEmpty, "\(hazard)")
            XCTAssertFalse(W.symbol(hazard).isEmpty)
        }
    }

    /// Строка виджета (3.7): имя явления и время, у края прогноза — одно имя.
    func testWidgetLine() {
        let until = Formatting.clock(now.addingTimeInterval(3 * 3600))
        XCTAssertEqual(window(.ice).widgetLine(now: now, generated: now),
                       String(localized: "Гололёд") + " " + String(format: String(localized: "до %@"), until))
        XCTAssertEqual(window(.ice, to: 23.5 * 3600).widgetLine(now: now, generated: now), String(localized: "Гололёд"))
        for hazard in W.Hazard.allCases { XCTAssertFalse(window(hazard).name.isEmpty, "\(hazard)") }
    }

    func testOfficialIsSignedBySource() {
        let detail = window(.fog, official: true).detail(now: now, generated: now)
        XCTAssertTrue(detail.hasPrefix(String(localized: "Узгидромет")))
    }

    func testOpenEndedWindowHasNoUntil() {
        let open = window(.ice, from: -3600, to: 23.5 * 3600)
        let parts = open.details(now: now, generated: now)
        XCTAssertEqual(parts, [String(localized: "тормозной путь длиннее")])
    }

    func testDegreesUseRealMinus() {
        XCTAssertEqual(W.degrees(-2.4), "\u{2212}2°")
        XCTAssertEqual(W.degrees(3.6), "4°")
        XCTAssertEqual(W.degrees(41.6, signed: true), "+42°")
        XCTAssertEqual(W.degrees(-0.2), "0°")
    }

    func testColdToneIsNeverWarning() {
        XCTAssertEqual(W.tone(.ice), .cold)
        XCTAssertEqual(W.tone(.wind), .warning)
    }

    /// Каждая строка модели — в каталоге с ru и uz (каталог читается из исходников).
    func testEveryTextHasRussianAndUzbek() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        let source = try String(contentsOf: root.appendingPathComponent("RadarMap/Models/WeatherToday.swift"),
                                encoding: .utf8)
        let catalog = try JSONSerialization.jsonObject(
            with: Data(contentsOf: root.appendingPathComponent("Shared/Localizable.xcstrings"))) as? [String: Any]
        let strings = try XCTUnwrap(catalog?["strings"] as? [String: Any])
        let regex = try NSRegularExpression(pattern: #"String\(localized: "((?:[^"\\]|\\.)*)"\)"#)
        let keys = regex.matches(in: source, range: NSRange(source.startIndex..., in: source)).compactMap {
            Range($0.range(at: 1), in: source).map { String(source[$0]) }
        }
        XCTAssertGreaterThan(keys.count, 20)
        for key in Set(keys) {
            let entry = strings[key] as? [String: Any]
            let locs = entry?["localizations"] as? [String: Any]
            for lang in ["ru", "uz"] {
                let unit = (locs?[lang] as? [String: Any])?["stringUnit"] as? [String: Any]
                XCTAssertFalse((unit?["value"] as? String ?? "").isEmpty, "«\(key)» без \(lang)")
            }
        }
    }
}
