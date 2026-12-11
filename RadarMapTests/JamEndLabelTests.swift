//
//  JamEndLabelTests.swift
//  RadarMapTests
//
//  Подпись у пробки на линии маршрута: «ещё 650 м» у конца, когда машина в
//  пробке, «пробка 800 м» у начала, когда пробка впереди. Одна пробка из
//  «медленно» и «стоим», короткие без подписи, гистерезис без мигания.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class JamEndLabelTests: XCTestCase {

    private typealias J = JamEndLabel

    private func piece(_ level: Int, _ from: Double, _ to: Double, usual: Bool = false) -> RouteTraffic.Piece {
        RouteTraffic.Piece(level: level,
                           coordinates: [CLLocationCoordinate2D(latitude: 41.3, longitude: 69.2),
                                         CLLocationCoordinate2D(latitude: 41.31, longitude: 69.2)],
                           from: from, to: to, usual: usual)
    }

    private func label(_ pieces: [RouteTraffic.Piece], at along: Double) -> J.Label? {
        var tracker = J.Tracker()
        return tracker.update(pieces: pieces, along: along)
    }

    // MARK: - Пробки

    func testSlowAndJamInARowAreOneJam() {
        let jams = J.jams([piece(3, 320, 700), piece(2, 100, 300)])
        XCTAssertEqual(jams, [J.Jam(from: 100, to: 700, level: 3)],
                       "«медленно» и «стоим» подряд (разрыв 20 м) — одна пробка, цвет тяжелейшего")
    }

    func testWideGapSplitsJams() {
        let jams = J.jams([piece(3, 100, 300), piece(3, 300 + AppConfig.jamLabelGapMeters + 10, 700)])
        XCTAssertEqual(jams.count, 2)
    }

    func testUsualAndFreeAreNotJams() {
        XCTAssertTrue(J.jams([piece(3, 100, 900, usual: true), piece(1, 0, 900)]).isEmpty,
                      "«обычно в этот час» и «свободно» — не живая пробка")
    }

    // MARK: - Внутри и впереди

    func testInsideShowsWhatIsLeftAtTheEnd() {
        let shown = label([piece(3, 100, 800)], at: 150)
        XCTAssertEqual(shown, J.Label(kind: .inside, along: 800, meters: 650, level: 3))
    }

    func testStandingAtTheTailIsInside() {
        // Встали в хвост: до начала цвета 20 м — это уже пробка.
        XCTAssertEqual(label([piece(3, 100, 800)], at: 80)?.kind, .inside)
    }

    func testAheadShowsLengthAtTheStart() {
        let shown = label([piece(2, 1000, 1400), piece(3, 1420, 1800)], at: 0)
        XCTAssertEqual(shown, J.Label(kind: .ahead, along: 1000, meters: 800, level: 3))
    }

    func testFarJamHasNoLabelUntilTheWindow() {
        let far = [piece(3, 3500, 4300)]
        XCTAssertNil(label(far, at: 0))
        XCTAssertEqual(label(far, at: 3500 - AppConfig.jamLabelAheadMeters)?.kind, .ahead)
    }

    func testAheadWindowHasHysteresis() {
        let jam = [piece(3, 3200, 4000)]
        var tracker = J.Tracker()
        XCTAssertNotNil(tracker.update(pieces: jam, along: 200))
        // Фикс отскочил назад на шуме — подпись не гаснет.
        XCTAssertNotNil(tracker.update(pieces: jam, along: 0))
        XCTAssertNil(label(jam, at: 0), "а впервые на 3,2 км — не появляется")
    }

    func testOnlyTheNearestJam() {
        let shown = label([piece(3, 1800, 2600), piece(3, 500, 1300)], at: 0)
        XCTAssertEqual(shown?.along, 500)
    }

    func testShortJamHasNoLabelButTheNextOneDoes() {
        let shown = label([piece(3, 100, 200), piece(3, 500, 1300)], at: 0)
        XCTAssertEqual(shown, J.Label(kind: .ahead, along: 500, meters: 800, level: 3),
                       "пятно в 100 м — без подписи, подпись у следующей длинной")
        XCTAssertNil(label([piece(3, 100, 200)], at: 150), "и внутри короткой — тоже без подписи")
    }

    func testEnteringMovesTheLabelToTheEnd() {
        let jam = [piece(3, 300, 1100)]
        var tracker = J.Tracker()
        XCTAssertEqual(tracker.update(pieces: jam, along: 0), J.Label(kind: .ahead, along: 300, meters: 800, level: 3))
        XCTAssertEqual(tracker.update(pieces: jam, along: 290), J.Label(kind: .inside, along: 1100, meters: 800, level: 3))
        // Шум назад у начала не возвращает «впереди».
        XCTAssertEqual(tracker.update(pieces: jam, along: 260)?.kind, .inside)
    }

    func testLabelLeavesPastTheEnd() {
        let jam = [piece(3, 100, 800)]
        var tracker = J.Tracker()
        XCTAssertEqual(tracker.update(pieces: jam, along: 700)?.meters, 100)
        XCTAssertEqual(tracker.update(pieces: jam, along: 750)?.meters, 50, "конец ещё впереди")
        XCTAssertNil(tracker.update(pieces: jam, along: 800 - AppConfig.jamLabelInsideKeepMeters + 5),
                     "конец у значка — подписи нет")
        XCTAssertNil(tracker.update(pieces: jam, along: 900), "за концом — тем более")
        XCTAssertNil(label(jam, at: 740), "впервые за 60 м до конца — не появляется")
    }

    func testShownJamSurvivesATrimmedRefresh() {
        var tracker = J.Tracker()
        XCTAssertNotNil(tracker.update(pieces: [piece(3, 500, 660)], along: 0))
        // Новый набор отрезал ребро: 130 м — подпись держится.
        XCTAssertEqual(tracker.update(pieces: [piece(3, 500, 630)], along: 0)?.meters, 150)
        XCTAssertNil(label([piece(3, 500, 630)], at: 0), "а новая пробка в 130 м — без подписи")
    }

    func testRefreshMovesTheEnd() {
        var tracker = J.Tracker()
        XCTAssertEqual(tracker.update(pieces: [piece(3, 100, 800)], along: 300)?.meters, 500)
        let longer = tracker.update(pieces: [piece(3, 100, 900)], along: 300)
        XCTAssertEqual(longer, J.Label(kind: .inside, along: 900, meters: 600, level: 3))
    }

    func testNoRouteNoLabel() {
        var tracker = J.Tracker()
        XCTAssertNotNil(tracker.update(pieces: [piece(3, 100, 800)], along: 150))
        XCTAssertNil(tracker.update(pieces: [piece(3, 100, 800)], along: nil))
        XCTAssertNil(tracker.label)
        XCTAssertNil(label([], at: 0))
    }

    // MARK: - Число

    func testRoundingSteps() {
        XCTAssertEqual(J.rounded(612), 600)
        XCTAssertEqual(J.rounded(625), 650)
        XCTAssertEqual(J.rounded(20), 50, "не меньше шага: «ещё 0 м» не бывает")
        XCTAssertEqual(J.rounded(980), 1000)
        XCTAssertEqual(J.rounded(1040), 1000, "дальше километра — шаг 0,1 км")
        XCTAssertEqual(J.rounded(1260), 1300)
    }

    func testNumberDoesNotFlickerAtAStepBoundary() {
        let jam = [piece(3, 0, 1000)]
        var tracker = J.Tracker()
        XCTAssertEqual(tracker.update(pieces: jam, along: 1000 - 627)?.meters, 650)
        XCTAssertEqual(tracker.update(pieces: jam, along: 1000 - 622)?.meters, 650, "шум у границы ступени")
        XCTAssertEqual(tracker.update(pieces: jam, along: 1000 - 627)?.meters, 650)
        XCTAssertEqual(tracker.update(pieces: jam, along: 1000 - 610)?.meters, 600)
        XCTAssertEqual(tracker.update(pieces: jam, along: 1000 - 620)?.meters, 600, "и обратно — так же")
    }

    // MARK: - Облик

    func testFillIsTheRouteTrafficColour() {
        for daylight in [true, false] {
            let line = RouteColors.trafficLine(daylight: daylight)
            XCTAssertEqual(RouteColors.hex(J.Look.fill(level: 3, daylight: daylight)), line[3] as? String)
            XCTAssertEqual(RouteColors.hex(J.Look.fill(level: 2, daylight: daylight)), line[4] as? String)
        }
    }

    func testTextIsReadableOnEveryFill() {
        for daylight in [true, false] {
            for level in [2, 3] {
                let fill = J.Look.fill(level: level, daylight: daylight)
                XCTAssertGreaterThanOrEqual(J.Look.contrast(J.Look.ink(on: fill), fill), 4.5,
                                            "уровень \(level), день \(daylight)")
            }
        }
    }

    // MARK: - Слой и машина

    func testLayerNeverPushesCamerasAndStreetLabelsAvoidIt() throws {
        let layer = EngineMapStyle.jamLabelLayer()
        let layout = try XCTUnwrap(layer["layout"] as? [String: Any])
        XCTAssertEqual(layout["text-allow-overlap"] as? Bool, true)
        XCTAssertEqual(layout["icon-allow-overlap"] as? Bool, true)
        XCTAssertEqual(layout["text-ignore-placement"] as? Bool, false, "место в раскладке — подписи улиц обходят")
        XCTAssertEqual(layout["text-font"] as? [String], ["Noto Sans Bold"], "шрифт подписей стиля")
        XCTAssertEqual(layout["icon-text-fit"] as? String, "both")
        XCTAssertTrue(EngineModernStyle.liveSources.contains(EngineMapStyle.jamLabelSource))
    }

    func testLayerLiesUnderCamerasAndOverStreetLabels() throws {
        let json = EngineMapStyle.json(daylight: true, base: try XCTUnwrap(URL(string: "https://example.org/radarmap")))
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
        let ids = try XCTUnwrap(object["layers"] as? [[String: Any]]).compactMap { $0["id"] as? String }
        let jam = try XCTUnwrap(ids.firstIndex(of: EngineMapStyle.jamLabelLayerID))
        for camera in ["camera-halo", "camera-dot", "camera-icons"] {
            XCTAssertLessThan(jam, try XCTUnwrap(ids.firstIndex(of: camera)), "камера \(camera) — поверх подписи")
        }
        XCTAssertGreaterThan(jam, try XCTUnwrap(ids.firstIndex(of: "labels")), "раскладывается раньше подписей улиц")
        let sources = try XCTUnwrap(object["sources"] as? [String: Any])
        XCTAssertNotNil(sources[EngineMapStyle.jamLabelSource])
    }

    func testOnlyTheCarScreenShowsIt() {
        XCTAssertTrue(CarMapStyle.showsJamLabel(on: .car))
        XCTAssertFalse(CarMapStyle.showsJamLabel(on: .dashboard))
        XCTAssertFalse(CarMapStyle.showsJamLabel(on: .cluster))
    }

    func testTextsAreInTheCatalog() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        let catalog = try JSONSerialization.jsonObject(
            with: Data(contentsOf: root.appendingPathComponent("Shared/Localizable.xcstrings"))) as? [String: Any]
        let strings = try XCTUnwrap(catalog?["strings"] as? [String: Any])
        for key in ["ещё %@", "пробка %@"] {
            let locs = (strings[key] as? [String: Any])?["localizations"] as? [String: Any]
            for lang in ["ru", "uz"] {
                let unit = (locs?[lang] as? [String: Any])?["stringUnit"] as? [String: Any]
                XCTAssertTrue((unit?["value"] as? String ?? "").contains("%@"), "«\(key)» без \(lang)")
            }
        }
    }
}
