//
//  ServerHealthTests.swift
//  RadarMapTests
//
//  Общий признак «наш сервер не отвечает» (аудит 08.12.2026): кто считается
//  отказом сервера, а кто — отказом сети телефона.
//

import XCTest
import os
@testable import RadarMap

private final class OSAllocatedUnfairLockBox: @unchecked Sendable {
    private let lock = OSAllocatedUnfairLock(initialState: [Bool]())
    func append(_ value: Bool) { lock.withLock { $0.append(value) } }
    var values: [Bool] { lock.withLock { $0 } }
}

final class ServerHealthTests: XCTestCase {
    override func setUp() {
        super.setUp()
        ServerHealth.setPathOnline(true)
        ServerHealth.resetForProbe()
    }

    override func tearDown() {
        ServerHealth.observe(nil)
        ServerHealth.setPathOnline(true)
        ServerHealth.resetForProbe()
        super.tearDown()
    }

    func testObserverHearsEachChangeOnce() {
        let heard = OSAllocatedUnfairLockBox()
        ServerHealth.observe { down in heard.append(down) }
        for _ in 0..<(AppConfig.tileServerFailureThreshold + 2) { ServerHealth.noteServerFailure() }
        ServerHealth.noteSuccess()
        ServerHealth.noteSuccess()
        XCTAssertEqual(heard.values, [true, false], "смена — одно сообщение, повтор того же — молчание")
    }

    func testTimeoutOnRootDoesNotForceDownButAServerErrorAnswerDoes() {
        ServerHealth.noteFailure(URLError(.timedOut))
        XCTAssertFalse(ServerHealth.isDown, "один таймаут на слабой сети — ещё не «сервер лёг»")
        ServerHealth.forceDown()
        XCTAssertTrue(ServerHealth.isDown)
    }

    func testServerSideErrorsAreTheServersFaultOnlyWithANetwork() {
        XCTAssertTrue(ServerHealth.isServerSide(URLError(.cannotConnectToHost)))
        XCTAssertTrue(ServerHealth.isServerSide(APIClient.Failure.transport(URLError(.secureConnectionFailed))))
        XCTAssertTrue(ServerHealth.isServerSide(APIClient.Failure.badStatus(522)), "Cloudflare не достучался")
        XCTAssertFalse(ServerHealth.isServerSide(APIClient.Failure.badStatus(429)))
        XCTAssertFalse(ServerHealth.isServerSide(URLError(.notConnectedToInternet)))
        XCTAssertFalse(ServerHealth.isServerSide(URLError(.cancelled)))
        ServerHealth.setPathOnline(false)
        XCTAssertFalse(ServerHealth.isServerSide(URLError(.cannotConnectToHost)), "без сети отказ — о сети")
        XCTAssertTrue(ServerHealth.isServerSide(APIClient.Failure.badStatus(502)), "ответ 5xx — сервер, сеть ни при чём")
    }

    /// Ревью 17.12: на слабой сотовой таймауты и обрывы идут сериями, и
    /// прежнее правило объявляло «сервер лежит» — выключало «Поделиться
    /// прибытием» и писало «Маршруты временно недоступны» при живом сервере.
    func testTimeoutsAndDropsOnAWeakNetworkNeverMeanServerDown() {
        XCTAssertFalse(ServerHealth.isServerSide(URLError(.timedOut)))
        XCTAssertFalse(ServerHealth.isServerSide(APIClient.Failure.transport(URLError(.networkConnectionLost))))
        for _ in 0..<(AppConfig.tileServerFailureThreshold * 3) {
            ServerHealth.noteFailure(URLError(.timedOut))
            ServerHealth.noteFailure(APIClient.Failure.transport(URLError(.networkConnectionLost)))
        }
        XCTAssertFalse(ServerHealth.isDown)
    }

    func testBlameSeparatesServerTimeoutDataAndPhone() {
        typealias Blame = ServerHealth.Blame
        XCTAssertEqual(ServerHealth.blame(APIClient.Failure.badStatus(503), pathOnline: false), Blame.server)
        XCTAssertEqual(ServerHealth.blame(APIClient.Failure.badStatus(404), pathOnline: true), Blame.notServer)
        XCTAssertEqual(ServerHealth.blame(URLError(.cannotConnectToHost), pathOnline: true), Blame.server)
        XCTAssertEqual(ServerHealth.blame(APIClient.Failure.transport(URLError(.timedOut)), pathOnline: true),
                       Blame.timeout)
        XCTAssertEqual(ServerHealth.blame(URLError(.timedOut), pathOnline: false), Blame.notServer)
        XCTAssertEqual(ServerHealth.blame(URLError(.networkConnectionLost), pathOnline: true), Blame.notServer)
        XCTAssertEqual(ServerHealth.blame(URLError(.notConnectedToInternet), pathOnline: true), Blame.notServer)
        XCTAssertEqual(ServerHealth.blame(URLError(.cancelled), pathOnline: true), Blame.notServer)
        XCTAssertEqual(ServerHealth.blame(CancellationError(), pathOnline: true), Blame.notServer)
        let broken = DecodingError.dataCorrupted(.init(codingPath: [], debugDescription: "мусор"))
        XCTAssertEqual(ServerHealth.blame(broken, pathOnline: true), Blame.data)
    }

    /// Ревью 17.12: офлайн в дороге — не откат; check_phone_failures
    /// (server/status.py) иначе желтел у каждого навигатора без связи.
    func testFailureTallyCountsOnlyServerAndDataFailures() {
        let tally = FailureTally()
        tally.note(.routeError, after: URLError(.notConnectedToInternet), pathOnline: false)
        tally.note(.routeTimeout, after: URLError(.timedOut), pathOnline: false)
        tally.note(.dbFetch, after: APIClient.Failure.transport(URLError(.networkConnectionLost)), pathOnline: true)
        tally.note(.reportSend, after: APIClient.Failure.badStatus(409), pathOnline: true)
        tally.note(.tileFetch, after: URLError(.cancelled), pathOnline: true)
        XCTAssertEqual(tally.drain(), [:], "без сети, обрыв, отмена и 4xx — не откаты")

        tally.note(.routeTimeout, after: URLError(.timedOut), pathOnline: true)
        tally.note(.dbFetch, after: APIClient.Failure.badStatus(502), pathOnline: false)
        tally.note(.tileFetch, after: URLError(.cannotConnectToHost), pathOnline: true)
        tally.note(.reportSend, after: DecodingError.dataCorrupted(.init(codingPath: [], debugDescription: "")),
                   pathOnline: true)
        XCTAssertEqual(tally.drain(), ["routeTimeout": 1, "dbFetch": 1, "tileFetch": 1, "reportSend": 1])
    }

    func testRepeatedServerErrorsMeanDownAndAnAnswerMeansUp() {
        for _ in 0..<AppConfig.tileServerFailureThreshold { ServerHealth.noteStatus(503) }
        XCTAssertTrue(ServerHealth.isDown)
        ServerHealth.noteStatus(404)
        XCTAssertFalse(ServerHealth.isDown, "ответ 4xx — сервер жив, ответил о запросе")
    }

    func testOfflineFailuresDoNotCount() {
        for _ in 0..<(AppConfig.tileServerFailureThreshold * 2) {
            ServerHealth.noteFailure(URLError(.notConnectedToInternet))
        }
        XCTAssertFalse(ServerHealth.isDown)
    }

    func testForceDownWithoutWaitingForFourFailures() {
        ServerHealth.forceDown()
        XCTAssertTrue(ServerHealth.isDown)
        ServerHealth.noteSuccess()
        XCTAssertFalse(ServerHealth.isDown)
    }
}
