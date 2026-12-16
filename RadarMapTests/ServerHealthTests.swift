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
        XCTAssertTrue(ServerHealth.isServerSide(URLError(.timedOut)))
        XCTAssertTrue(ServerHealth.isServerSide(APIClient.Failure.transport(URLError(.secureConnectionFailed))))
        XCTAssertTrue(ServerHealth.isServerSide(APIClient.Failure.badStatus(522)), "Cloudflare не достучался")
        XCTAssertFalse(ServerHealth.isServerSide(APIClient.Failure.badStatus(429)))
        XCTAssertFalse(ServerHealth.isServerSide(URLError(.notConnectedToInternet)))
        XCTAssertFalse(ServerHealth.isServerSide(URLError(.cancelled)))
        ServerHealth.setPathOnline(false)
        XCTAssertFalse(ServerHealth.isServerSide(URLError(.timedOut)), "без сети таймаут — о сети, не о сервере")
        XCTAssertTrue(ServerHealth.isServerSide(APIClient.Failure.badStatus(502)), "ответ 5xx — сервер, сеть ни при чём")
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
