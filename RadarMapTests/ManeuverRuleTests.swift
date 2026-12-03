//
//  ManeuverRuleTests.swift
//  RadarMapTests
//
//  Манёвр по геометрии узла (М2 плана 03.12): очевидный выход молчит,
//  неочевидный объявляется при любом типе шага OSRM.
//

import XCTest
@testable import RadarMap

final class ManeuverRuleTests: XCTestCase {

    private typealias Rule = ManeuverRule
    private typealias OSRM = RouteService.OSRMResponse

    /// Едем на север (курс 0), дорога подъезда в узле — 180.
    private func node(_ after: Double, _ bearings: [Int], out: Int, entry: [Bool]? = nil) -> Rule.Node? {
        Rule.node(bearingBefore: 0, bearingAfter: after, bearings: bearings, entry: entry,
                  inIndex: bearings.firstIndex(of: 180), outIndex: out)
    }

    // MARK: - Правило

    func testForkFifteenAgainstFortyFiveKeepsLeft() {
        XCTAssertEqual(Rule.decide(type: "fork", modifier: "straight", node: node(15, [15, 45, 180], out: 0),
                                   sameName: false),
                       .announce(.keep, .left))
    }

    func testContinueWithRivalTenDegreesAwayIsAnnounced() {
        XCTAssertEqual(Rule.decide(type: "continue", modifier: "straight", node: node(0, [0, 10, 180], out: 0),
                                   sameName: true),
                       .announce(.keep, .left))
    }

    func testStraightThroughFourWayCrossingIsSilent() {
        for type in ["continue", "new name", "turn"] {
            XCTAssertEqual(Rule.decide(type: type, modifier: "straight", node: node(0, [0, 90, 180, 270], out: 0),
                                       sameName: false),
                           .silent, type)
        }
    }

    func testNewNameBendingSeventyDegreesTurns() {
        XCTAssertEqual(Rule.decide(type: "new name", modifier: "right", node: node(70, [0, 70, 180], out: 1),
                                   sameName: false),
                       .announce(.turn, .right))
    }

    func testTurnStraightWithNeighbourTwentyDegreesIsAnnounced() {
        XCTAssertEqual(Rule.decide(type: "turn", modifier: "straight", node: node(0, [0, 20, 180, 270], out: 0),
                                   sameName: false),
                       .announce(.keep, .left))
    }

    func testUturnRoundaboutArrivalStayEngineWords() {
        let bearings = [0, 90, 180, 270]
        XCTAssertEqual(Rule.decide(type: "continue", modifier: "uturn", node: node(180, bearings, out: 2),
                                   sameName: true), .engine)
        XCTAssertEqual(Rule.decide(type: "roundabout", modifier: "straight", node: node(0, bearings, out: 0),
                                   sameName: false), .engine)
        XCTAssertEqual(Rule.decide(type: "arrive", modifier: nil, node: nil, sameName: false), .engine)
        XCTAssertEqual(Rule.decide(type: "turn", modifier: "left", node: node(270, bearings, out: 3),
                                   sameName: false), .engine, "шаг со стороной говорили и раньше")
    }

    func testSlightThirtyWithoutRivalsIsSlight() {
        XCTAssertEqual(Rule.decide(type: "new name", modifier: "slight right", node: node(30, [30, 180], out: 0),
                                   sameName: false),
                       .announce(.slight, .right))
        XCTAssertEqual(Rule.decide(type: "continue", modifier: "slight right", node: node(30, [30, 180], out: 0),
                                   sameName: true),
                       .silent, "та же улица без соперника — изгиб дороги")
    }

    func testSameStreetTurningAwayFromStraightRivalIsAnnounced() {
        XCTAssertEqual(Rule.decide(type: "continue", modifier: "left", node: node(272, [0, 180, 272], out: 2),
                                   sameName: true),
                       .announce(.turn, .left), "Sharq Tongi: улица уходит налево, прямо — другая")
    }

    func testStepOfOwnStreetStaysSilentWhenTheLineIsStraight() {
        XCTAssertEqual(Rule.decide(type: "continue", modifier: "left", node: node(283, [0, 180, 283], out: 2),
                                   sameName: true, lineBend: 4),
                       .silent, "Seul: налево и сразу направо — едем прямо")
    }

    func testGradesAndClosedRivals() {
        XCTAssertEqual(Rule.decide(type: "new name", modifier: "sharp right", node: node(150, [0, 150, 180], out: 1),
                                   sameName: false),
                       .announce(.sharp, .right))
        XCTAssertEqual(Rule.decide(type: "turn", modifier: "straight",
                                   node: node(0, [0, 15, 180], out: 0, entry: [true, false, true]), sameName: false),
                       .silent, "под кирпич не соперник")
        XCTAssertEqual(Rule.grade(24.9), .keep)
        XCTAssertEqual(Rule.grade(25), .slight)
        XCTAssertEqual(Rule.grade(60), .turn)
        XCTAssertEqual(Rule.grade(135), .turn)
        XCTAssertEqual(Rule.grade(136), .sharp)
    }

    func testNodeNeedsInAndOut() {
        XCTAssertNil(Rule.node(bearingBefore: 0, bearingAfter: 0, bearings: [0, 180], entry: nil,
                               inIndex: nil, outIndex: 0))
        XCTAssertNil(Rule.node(bearingBefore: 0, bearingAfter: 0, bearings: [0, 180], entry: nil,
                               inIndex: 1, outIndex: 5))
        XCTAssertEqual(Rule.decide(type: "continue", modifier: "left", node: nil, sameName: false), .engine,
                       "без узла — как раньше (TurnBend)")
    }

    // MARK: - Шаг маршрута

    private func step(_ type: String, _ modifier: String?, name: String, after: Double,
                      bearings: [Int], out: Int, current: String? = nil) -> RouteStep? {
        RouteService.maneuverStep(
            OSRM.Step(distance: 100, name: name,
                      maneuver: OSRM.Maneuver(type: type, modifier: modifier, exit: nil,
                                              bearingBefore: 0, bearingAfter: after),
                      intersections: [OSRM.Intersection(lanes: nil, bearings: bearings,
                                                        inIndex: bearings.firstIndex(of: 180), outIndex: out)]),
            at: 500, language: "ru", currentName: current)
    }

    func testHiddenTurnSpeaksWithExistingPhrases() throws {
        let keep = try XCTUnwrap(step("turn", "straight", name: "", after: 0, bearings: [0, 20, 180], out: 0))
        XCTAssertEqual(keep.text, String(localized: "держитесь левее"))
        XCTAssertEqual(keep.voiceAction, .keepLeft)
        XCTAssertEqual(keep.kind, .slightLeft)

        let turn = try XCTUnwrap(step("new name", "right", name: "Navoiy ko'chasi", after: 70,
                                      bearings: [0, 70, 180], out: 1, current: "Beruniy ko'chasi"))
        XCTAssertTrue(turn.text.hasPrefix(String(localized: "поверните направо")))
        XCTAssertEqual(turn.edge, .right)
        XCTAssertEqual(turn.kind, .right)

        let own = try XCTUnwrap(step("continue", "straight", name: "Seul ko'chasi", after: 0,
                                     bearings: [0, 10, 180], out: 0, current: "Seul ko‘chasi"))
        XCTAssertEqual(own.text, String(localized: "держитесь левее"), "своя улица — без названия")

        XCTAssertNil(step("continue", "straight", name: "", after: 0, bearings: [0, 90, 180, 270], out: 0))
    }

    /// Настоящий ответ стенда MLD (server/fixtures/osrm_match_left_turn.json):
    /// левый на Yangishahar и через 14 м «turn straight» по ней же.
    func testRealOSRMLeftTurnIsAnnounced() throws {
        let left = """
        {"intersections": [{"lanes": [{"valid": true, "indications": ["left"]}, {"valid": true, "indications": ["left"]},
          {"valid": false, "indications": ["straight"]}, {"valid": false, "indications": ["straight"]},
          {"valid": false, "indications": ["straight"]}, {"valid": false, "indications": ["straight"]}],
          "out": 3, "in": 2, "entry": [true, false, false, true], "bearings": [30, 120, 210, 315],
          "location": [69.292218, 41.366539]}], "driving_side": "right",
         "maneuver": {"bearing_after": 307, "bearing_before": 36, "location": [69.292218, 41.366539],
          "modifier": "left", "type": "turn"},
         "name": "Yangishahar ko'chasi", "mode": "driving", "weight": 1, "duration": 1, "distance": 14}
        """
        let straight = """
        {"intersections": [{"out": 4, "in": 2, "entry": [false, false, false, true, true],
          "bearings": [30, 105, 135, 210, 285], "location": [69.292038, 41.366645]}], "driving_side": "right",
         "maneuver": {"bearing_after": 279, "bearing_before": 307, "location": [69.292038, 41.366645],
          "modifier": "straight", "type": "turn"},
         "name": "Yangishahar ko‘chasi", "mode": "driving", "weight": 3.3, "duration": 3.3, "distance": 44.6}
        """
        let first = try JSONDecoder().decode(OSRM.Step.self, from: Data(left.utf8))
        let second = try JSONDecoder().decode(OSRM.Step.self, from: Data(straight.utf8))
        XCTAssertEqual(first.maneuver.bearingBefore, 36)
        XCTAssertEqual(first.intersections?.first?.inIndex, 2)
        XCTAssertEqual(first.intersections?.first?.outIndex, 3)

        let turn = try XCTUnwrap(RouteService.maneuverStep(first, at: 600, language: "ru",
                                                           currentName: "Ahmad Donish ko'chasi"))
        XCTAssertEqual(turn.kind, .left)
        XCTAssertTrue(turn.text.hasPrefix(String(localized: "поверните налево")))
        XCTAssertEqual(turn.lanes.count, 6, "полосы узла дошли до манёвра")

        XCTAssertNil(RouteService.maneuverStep(second, at: 614, language: "ru", currentName: first.name),
                     "28° по той же улице, соперник в 97° — очевидно")
        XCTAssertNotNil(RouteService.maneuverStep(second, at: 614, language: "ru", currentName: "Boshqa ko'chasi"),
                        "другая улица под 28° — объявляем")
    }

    func testJournalLineHasNoCoordinates() throws {
        let raw = """
        {"intersections": [{"out": 0, "in": 2, "entry": [true, true, true], "bearings": [0, 10, 180],
          "location": [69.292038, 41.366645]}],
         "maneuver": {"bearing_after": 0, "bearing_before": 0, "location": [69.292038, 41.366645],
          "modifier": "straight", "type": "continue"},
         "name": "Abdulla Qodiriy ko'chasi", "distance": 612.4}
        """
        let decoded = try JSONDecoder().decode(OSRM.Step.self, from: Data(raw.utf8))
        let built = RouteService.maneuverStep(decoded, at: 0, language: "ru")
        let line = RouteService.stepLogLine(3, decoded, built: built)
        XCTAssertTrue(line.hasPrefix("шаг 3: continue straight «Abdulla Qodiriy ko'chasi» 612 м"), line)
        XCTAssertTrue(line.contains("курс 0→0, дорог 3, въезд 3"), line)
        XCTAssertFalse(line.contains("69.29") || line.contains("41.36"), "координат в журнале нет")
        XCTAssertTrue(RouteService.stepLogLine(1, decoded, built: nil).hasSuffix("молчим"))
    }
}
