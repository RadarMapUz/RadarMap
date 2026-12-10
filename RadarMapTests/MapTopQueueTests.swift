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
                       [.update, .access, .camerasFailed, .passenger, .family, .jamAhead, .whereTo, .offline,
                        .serverDown, .accessAlways, .announcement, .notifications, .iceToday, .overheated,
                        .savingBattery, .noLimits, .hint])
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

    /// За рулём объявление, перегрев, лимиты, гололёд и просьба «Всегда» ждут остановки.
    func testWhileDrivingOnlyWhatBreaksWarningsNetworkBatteryAndHints() {
        XCTAssertNil(Queue.pick([.update, .accessAlways, .announcement, .overheated, .noLimits, .iceToday,
                                 .notifications], inTrip: true))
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

    /// Поездка стартует сама: запрет геопозиции и непрочитанная база видны и
    /// в ней — оповещений нет вовсе. Выше сети.
    func testDrivingShowsAccessAndCameraFailureAboveNetwork() {
        XCTAssertEqual(Queue.pick([.offline, .access], inTrip: true), .access)
        XCTAssertEqual(Queue.pick([.offline, .camerasFailed, .savingBattery], inTrip: true), .camerasFailed)
    }

    /// Мягкая просьба «Всегда» не держит место навсегда: сеть, сервер и
    /// ошибка камер — выше неё, а сама она закрывается крестиком (тогда
    /// встают объявление и остальные).
    func testSoftAlwaysRequestYieldsToNetworkAndCameras() {
        XCTAssertEqual(Queue.pick([.accessAlways, .offline], inTrip: false), .offline)
        XCTAssertEqual(Queue.pick([.accessAlways, .serverDown], inTrip: false), .serverDown)
        XCTAssertEqual(Queue.pick([.accessAlways, .camerasFailed], inTrip: false), .camerasFailed)
        XCTAssertEqual(Queue.pick([.accessAlways, .announcement, .overheated], inTrip: false), .accessAlways)
        XCTAssertEqual(Queue.pick([.announcement, .overheated], inTrip: false), .announcement,
                       "закрытая просьба (её нет среди желающих) — встаёт следующая")
    }

    /// Объявления поездки — в той же очереди, одной строкой (дубль 18):
    /// пассажир и семья старше всего, кроме доступа и базы; пробка старше
    /// поиска (в пробке её иначе не увидеть); «Куда едем?» старше сети —
    /// адреса ищутся и офлайн, а другого поиска в поездке нет.
    func testTripNoticesShareTheQueue() {
        XCTAssertEqual(Queue.pick([.offline, .passenger, .whereTo], inTrip: true), .passenger)
        XCTAssertEqual(Queue.pick([.offline, .family, .jamAhead], inTrip: true), .family)
        XCTAssertEqual(Queue.pick([.offline, .serverDown, .whereTo], inTrip: true), .whereTo)
        XCTAssertEqual(Queue.pick([.savingBattery, .jamAhead, .whereTo, .hint], inTrip: true), .jamAhead)
        XCTAssertEqual(Queue.pick([.savingBattery, .whereTo], inTrip: true), .whereTo)
        XCTAssertEqual(Queue.pick([.access, .passenger], inTrip: true), .access,
                       "без доступа к геопозиции оповещений нет и у водителя")
    }

    /// Срок строки пробки идёт только на экране: вытесненная не сгорает.
    func testJamLineCountsOnlyWhileShown() {
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        var clock = JamLineClock(id: 7)
        XCTAssertEqual(clock.remaining(total: 30, now: t0.addingTimeInterval(100)), 30, "не показана — срок стоит")
        clock.start(now: t0)
        XCTAssertEqual(clock.remaining(total: 30, now: t0.addingTimeInterval(10)), 20)
        clock.stop(now: t0.addingTimeInterval(10))
        XCTAssertEqual(clock.remaining(total: 30, now: t0.addingTimeInterval(500)), 20, "вытеснена — срок стоит")
        clock.start(now: t0.addingTimeInterval(500))
        XCTAssertFalse(clock.isExpired(total: 30, now: t0.addingTimeInterval(519)))
        XCTAssertTrue(clock.isExpired(total: 30, now: t0.addingTimeInterval(520)))
        clock.start(now: t0.addingTimeInterval(510))
        XCTAssertTrue(clock.isExpired(total: 30, now: t0.addingTimeInterval(520)), "повторный старт не сбрасывает")
    }
}
