//
//  MapTopQueueTests.swift
//  RadarMapTests
//
//  Очередь плашек сверху (каркас 26а): одна плашка, порядок от поломки к
//  украшению, в поездке — только сеть, сервер карты, батарея и подсказки.
//

import XCTest
@testable import RadarMap

final class MapTopQueueTests: XCTestCase {
    private typealias Queue = MapTopQueue

    /// Порядок из каркаса 26а.
    func testOrderMatchesTheBoard() {
        XCTAssertEqual(Queue.Item.allCases.sorted(),
                       [.update, .access, .offline, .serverDown, .camerasFailed, .announcement,
                        .notifications, .iceToday, .overheated, .savingBattery, .noLimits, .hint])
    }

    /// Никогда две сразу: из всех желающих — одна, старшая.
    func testShowsOnlyOne() {
        XCTAssertEqual(Queue.pick(Set(Queue.Item.allCases), inTrip: false), .update)
        XCTAssertEqual(Queue.pick([.hint, .noLimits, .announcement], inTrip: false), .announcement)
        XCTAssertNil(Queue.pick([], inTrip: false))
    }

    /// «Нужно обновить» важнее даже доступа: сборка не работает вовсе.
    func testUpdateOutranksAccess() {
        XCTAssertEqual(Queue.pick([.access, .update], inTrip: false), .update)
    }

    /// Причина раньше следствия: без сети сервер недоступен и так.
    func testNetworkBeforeServer() {
        XCTAssertEqual(Queue.pick([.serverDown, .offline], inTrip: false), .offline)
        XCTAssertEqual(Queue.pick([.serverDown, .offline], inTrip: true), .offline)
    }

    /// Ушла старшая причина — встаёт следующая, сама.
    func testNextOneStepsUpWhenTheFirstGoes() {
        var wanted: Set<Queue.Item> = [.access, .iceToday, .hint]
        XCTAssertEqual(Queue.pick(wanted, inTrip: false), .access)
        wanted.remove(.access)
        XCTAssertEqual(Queue.pick(wanted, inTrip: false), .iceToday)
        wanted.remove(.iceToday)
        XCTAssertEqual(Queue.pick(wanted, inTrip: false), .hint)
    }

    /// За рулём объявление, перегрев, лимиты, гололёд и доступ ждут остановки.
    func testWhileDrivingOnlyNetworkServerBatteryAndHints() {
        XCTAssertNil(Queue.pick([.update, .access, .announcement, .overheated, .noLimits, .iceToday,
                                 .notifications, .camerasFailed], inTrip: true))
        XCTAssertEqual(Queue.pick([.announcement, .savingBattery], inTrip: true), .savingBattery)
        XCTAssertEqual(Queue.pick([.offline, .savingBattery], inTrip: true), .offline,
                       "серая карта без объяснения читается как поломка — сеть важнее батареи")
        XCTAssertEqual(Queue.pick([.hint, .overheated], inTrip: true), .hint)
    }

    /// На стоянке перегрев раньше батареи, батарея раньше лимитов (12.3).
    func testParkedHeatBatteryLimits() {
        XCTAssertEqual(Queue.pick([.savingBattery, .overheated], inTrip: false), .overheated)
        XCTAssertEqual(Queue.pick([.noLimits, .savingBattery], inTrip: false), .savingBattery)
    }

    func testDrivingBannerIsOneLine() {
        XCTAssertTrue(Queue.isCompact(inTrip: true))
        XCTAssertFalse(Queue.isCompact(inTrip: false))
    }
}
