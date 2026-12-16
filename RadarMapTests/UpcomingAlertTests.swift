//
//  UpcomingAlertTests.swift
//  RadarMapTests
//
//  Вторая цель за камерой (94): «затем…» — один раз за подъезд, только
//  после фразы о ведущей и только на ходу; серия забывается, когда точку
//  проехали, и следующий подъезд звучит снова.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class UpcomingAlertTests: XCTestCase {

    private typealias Candidate = UpcomingAlert.Candidate
    private let radius: CLLocationDistance = 400

    private func tripod(_ distance: Double, announced: Bool = false) -> Candidate {
        Candidate(id: 7, distance: distance, announced: announced)
    }

    private let leader = (id: 1, distance: 330.0, announced: true)

    func testFiresOnceWhenSecondEntersRadius() {
        var engine = UpcomingAlert()
        XCTAssertNil(engine.update(leader: leader, behind: [], radius: radius, moving: true),
                     "за радиусом точки ещё нет среди кандидатов")
        let fire = engine.update(leader: leader, behind: [tripod(398)], radius: radius, moving: true)
        XCTAssertEqual(fire, UpcomingAlert.Fire(id: 7, distance: 398, gap: 68))
        XCTAssertNil(engine.update(leader: (1, 318, true), behind: [tripod(386)], radius: radius, moving: true),
                     "второй раз за подъезд не говорим")
    }

    func testWaitsForLeaderPhraseAndMovement() {
        var engine = UpcomingAlert()
        XCTAssertNil(engine.update(leader: (1, 330, false), behind: [tripod(398)], radius: radius, moving: true),
                     "о ведущей ещё не сказали — «затем» не о чем")
        XCTAssertNil(engine.update(leader: leader, behind: [tripod(398)], radius: radius, moving: false),
                     "стоя гейты молчат — точка за камерой лишь догадка")
        XCTAssertNil(engine.update(leader: nil, behind: [tripod(398)], radius: radius, moving: true))
        XCTAssertNotNil(engine.update(leader: leader, behind: [tripod(398)], radius: radius, moving: true))
    }

    /// О точке, которую AlertEngine уже вёл, второй раз не говорим.
    func testSkipsAlreadyAnnouncedByEngine() {
        var engine = UpcomingAlert()
        XCTAssertNil(engine.update(leader: leader, behind: [tripod(398, announced: true)],
                                   radius: radius, moving: true))
    }

    /// Проехали точку (её нет впереди три тика) — серия забыта, повторный
    /// подъезд говорит снова; один-два пропущенных тика серию не сбрасывают.
    func testRepeatApproachAfterForgottenSeriesSpeaksAgain() {
        var engine = UpcomingAlert()
        XCTAssertNotNil(engine.update(leader: leader, behind: [tripod(398)], radius: radius, moving: true))
        // Кривой курс: точка пропала на два тика и вернулась — молчим.
        _ = engine.update(leader: leader, behind: [], radius: radius, moving: true, forgetAfter: 3)
        _ = engine.update(leader: leader, behind: [], radius: radius, moving: true, forgetAfter: 3)
        XCTAssertNil(engine.update(leader: leader, behind: [tripod(370)], radius: radius, moving: true,
                                   forgetAfter: 3))
        XCTAssertTrue(engine.isHeard(7))
        // Проехали: три тика подряд её нет.
        for _ in 0..<3 { _ = engine.update(leader: nil, behind: [], radius: radius, moving: true, forgetAfter: 3) }
        XCTAssertFalse(engine.isHeard(7))
        XCTAssertNotNil(engine.update(leader: leader, behind: [tripod(398)], radius: radius, moving: true,
                                      forgetAfter: 3), "новый подъезд — снова «затем…»")
    }

    /// Ведущей стала сама точка — серия держится (AlertEngine говорит о ней сам).
    func testPointBecomingLeaderKeepsSeries() {
        var engine = UpcomingAlert()
        _ = engine.update(leader: leader, behind: [tripod(398)], radius: radius, moving: true)
        for _ in 0..<5 {
            XCTAssertNil(engine.update(leader: (7, 40, true), behind: [], radius: radius, moving: true))
        }
        XCTAssertTrue(engine.isHeard(7))
    }

    /// Ушла за радиус с запасом — серия забыта сразу.
    func testBeyondRadiusForgets() {
        var engine = UpcomingAlert()
        _ = engine.update(leader: leader, behind: [tripod(398)], radius: radius, moving: true)
        _ = engine.update(leader: leader, behind: [tripod(490)], radius: radius, moving: true, hysteresis: 80)
        XCTAssertFalse(engine.isHeard(7))
    }

    /// Кандидаты: только внезапные, наши и в радиусе; ведущая не в счёт.
    func testBehindLeaderPicksOnlySuddenOursInRadius() {
        let me = CLLocationCoordinate2D(latitude: 41.30, longitude: 69.28)
        func at(_ metres: Double, type: String, id: Int) -> Camera {
            let p = GeoMath.destination(from: me, bearing: 0, distanceMeters: metres)
            return Camera(id: id, region: "", city: "", location: "", lat: p.latitude, lon: p.longitude,
                          type: type, violations: [], needsReview: nil)
        }
        let candidates: [LocationGates.Candidate] = [
            (at(300, type: "Стационар камера", id: 1), 300, false),
            (at(350, type: "Стационар радар", id: 2), 350, false),
            (at(380, type: "Тренога", id: 3), 380, false),
            (at(390, type: "Пост ДПС", id: 4), 390, false),
            (at(450, type: "Тренога", id: 5), 450, false),
        ]
        let situation = LocationGates.Situation(coordinate: me, course: 0, speedKmh: 43,
                                                horizontalAccuracy: 5, context: .city)
        let behind = UpcomingAlert.behindLeader(candidates, leaderIndex: 0, radius: 400,
                                                situation: situation, announced: { _ in false })
        XCTAssertEqual(behind.map(\.id), [3], "стационарный и пост — не внезапные, 450 м — за радиусом")
        XCTAssertEqual(UpcomingAlert.behindLeader(candidates, leaderIndex: 4, radius: 400,
                                                  situation: situation, announced: { _ in false }), [])
    }

    /// Расстояние — до десятков, дальше 100 м — до полусотен; аббревиатура не ломается.
    func testPhraseRoundingAndCase() {
        func phrase(_ gap: Double) -> String {
            String(format: String(localized: "Затем отметка водителей: %@, %lld метров после камеры"), "xy", Int(gap))
        }
        XCTAssertEqual(UpcomingAlert.phrase(kindName: "Xy", gap: 83), phrase(80))
        XCTAssertEqual(UpcomingAlert.phrase(kindName: "Xy", gap: 3), phrase(10))
        XCTAssertEqual(UpcomingAlert.phrase(kindName: "Xy", gap: 168), phrase(150))
        XCTAssertEqual(UpcomingAlert.midSentence("Тренога"), "тренога")
        XCTAssertEqual(UpcomingAlert.midSentence("ДТП"), "ДТП")
        XCTAssertEqual(UpcomingAlert.midSentence("Uch oyoq"), "uch oyoq")
    }
}
