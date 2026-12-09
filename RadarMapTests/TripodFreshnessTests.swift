//
//  TripodFreshnessTests.swift
//  RadarMapTests
//
//  Пункт 82: свежесть отметки водителей — «Сообщили 5 мин назад»,
//  «Подтвердили 3 мин назад», «Не подтверждали 50 мин», голос называет
//  свежесть, только когда она меняет доверие, старый сервер — прежние строки.
//

import XCTest
@testable import RadarMap

final class TripodFreshnessTests: XCTestCase {

    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    private func info(created minutesAgo: Double? = nil, confirmed confirmedAgo: Double? = nil,
                      trust: Int? = 0, doubted: Int = 0) -> TripodFreshness.Info {
        TripodFreshness.Info(created: minutesAgo.map { now.addingTimeInterval(-$0 * 60) },
                             lastConfirmed: confirmedAgo.map { now.addingTimeInterval(-$0 * 60) },
                             trust: trust, doubted: doubted, confirmed: confirmedAgo != nil)
    }

    func testReportedSaysWhenReported() {
        XCTAssertEqual(TripodFreshness.card(info(created: 5.3), now: now), "Сообщили 5 мин назад")
        XCTAssertEqual(TripodFreshness.card(info(created: 0.2), now: now), "Сообщили только что")
    }

    func testConfirmedSaysWhenConfirmedNotWhenReported() {
        XCTAssertEqual(TripodFreshness.card(info(created: 70, confirmed: 3, trust: 1), now: now),
                       "Подтвердили 3 мин назад")
    }

    func testLongWithoutConfirmationSaysSo() {
        let stale = Double(AppConfig.tripodStaleMinutes)
        XCTAssertEqual(TripodFreshness.card(info(created: stale + 10), now: now),
                       "Не подтверждали \(AppConfig.tripodStaleMinutes + 10) мин")
        XCTAssertEqual(TripodFreshness.card(info(created: 200, confirmed: 75, trust: 1), now: now),
                       "Не подтверждали больше часа")
    }

    func testOldServerKeepsReportAgeLines() {
        let old = info(created: 12.2, trust: nil)
        XCTAssertEqual(TripodFreshness.card(old, now: now),
                       ReportAge.card(created: old.created, confirmed: false, now: now))
        XCTAssertNil(TripodFreshness.state(old, now: now))
        XCTAssertEqual(TripodFreshness.voiceTail(old, now: now), .none, "без полей свежести голос прежний")
    }

    func testVoiceTailOnlyWhenTrustChanges() {
        XCTAssertEqual(TripodFreshness.voiceTail(info(created: 30, confirmed: 2, trust: 1), now: now),
                       .justConfirmed)
        XCTAssertEqual(TripodFreshness.voiceTail(info(created: 30, confirmed: 20, trust: 1), now: now), .none,
                       "подтверждена недавно, но не только что — хвост ничего не добавляет")
        XCTAssertEqual(TripodFreshness.voiceTail(info(created: 47), now: now), .unconfirmed(minutes: 40))
        XCTAssertEqual(TripodFreshness.voiceTail(info(created: 95), now: now), .unconfirmed(minutes: 60))
        XCTAssertEqual(TripodFreshness.voiceTail(info(created: 5), now: now), .none)
        XCTAssertEqual(TripodFreshness.voiceTail(nil, now: now), .none)
    }

    func testDoubtSilencesJustConfirmed() {
        let doubted = info(created: 30, confirmed: 2, trust: 0, doubted: 1)
        XCTAssertEqual(TripodFreshness.voiceTail(doubted, now: now), .none,
                       "«подтвердили только что» после «Уже нет» — неправда")
        XCTAssertEqual(TripodFreshness.doubt(doubted), "Водитель сообщил, что уже нет")
        XCTAssertFalse(TripodFreshness.isActive(doubted, now: now), "«Уже нет» гасит отметку")
    }

    // MARK: - Облик: свежесть и доверие (владелец 09.12)

    /// «Если кто-то указал — активная, цветная; потом становится серой, гаснет».
    func testActiveUntilStaleMinutesWithoutConfirmation() {
        let stale = Double(AppConfig.tripodStaleMinutes)
        XCTAssertTrue(TripodFreshness.isActive(info(created: 1), now: now), "только что сообщили — активная")
        XCTAssertTrue(TripodFreshness.isActive(info(created: stale - 0.5), now: now))
        XCTAssertFalse(TripodFreshness.isActive(info(created: stale), now: now), "через tripodStaleMinutes — погасла")
        XCTAssertFalse(TripodFreshness.isActive(info(created: stale + 30), now: now))
    }

    func testIndependentConfirmationLightsItAgain() {
        let stale = Double(AppConfig.tripodStaleMinutes)
        XCTAssertTrue(TripodFreshness.isActive(info(created: stale + 30, confirmed: 2, trust: 1), now: now),
                      "«Стоит» от другого водителя — снова цветная")
        XCTAssertFalse(TripodFreshness.isActive(info(created: stale + 60, confirmed: stale + 1, trust: 1), now: now),
                       "и опять гаснет через tripodStaleMinutes после последнего «Стоит»")
        XCTAssertFalse(TripodFreshness.isActive(info(created: 30, confirmed: 2, trust: 1, doubted: 1), now: now),
                       "«Уже нет» после «Стоит» — графит")
    }

    /// Доверие и свежесть — разные оси: неподтверждённая бывает свежей.
    func testTrustIsNotFreshness() {
        let fresh = info(created: 3)
        XCTAssertTrue(TripodFreshness.isUnconfirmed(fresh))
        XCTAssertTrue(TripodFreshness.isActive(fresh, now: now), "неподтверждённая свежая — цветная (с пунктиром)")
        let confirmed = info(created: 30, confirmed: 2, trust: 2)
        XCTAssertFalse(TripodFreshness.isUnconfirmed(confirmed))
        // Сервер после «Уже нет» опускает trust на ступень (1 → 0), флаг оставляет.
        let doubted = info(created: 30, confirmed: 2, trust: 0, doubted: 1)
        XCTAssertFalse(TripodFreshness.isUnconfirmed(doubted), "«Уже нет» гасит, но доверие не отнимает")
        XCTAssertFalse(TripodFreshness.isActive(doubted, now: now), "графит без пунктира")
    }

    /// Старый сервер (без времени и доверия) — прежнее правило: активна подтверждённая.
    func testOldServerFollowsConfirmed() {
        XCTAssertFalse(TripodFreshness.isActive(TripodFreshness.Info(trust: nil, confirmed: false), now: now))
        XCTAssertTrue(TripodFreshness.isActive(TripodFreshness.Info(trust: nil, confirmed: true), now: now))
        XCTAssertFalse(TripodFreshness.isActive(info(created: 3, trust: nil), now: now),
                       "старый сервер: не подтверждена — графит при любом возрасте")
        XCTAssertTrue(TripodFreshness.isUnconfirmed(TripodFreshness.Info(trust: nil, confirmed: false)))
        XCTAssertNil(TripodFreshness.fadesAt(TripodFreshness.Info(trust: nil, confirmed: true)), "по времени не гаснет")
        XCTAssertNil(TripodFreshness.fadesAt(TripodFreshness.Info(trust: 1, confirmed: true)), "без времени — тоже")
    }

    /// Таймер перекраски карты — ровно на ближайшее погасание, без постоянного такта.
    func testNextFadeIsTheEarliestUpcoming() {
        let stale = Double(AppConfig.tripodStaleMinutes)
        let soon = info(created: stale - 5)
        let later = info(created: 50, confirmed: 10, trust: 1)
        let gone = info(created: stale + 1)
        let doubted = info(created: 5, confirmed: 1, trust: 1, doubted: 1)
        XCTAssertEqual(TripodFreshness.nextFade([later, soon, gone, doubted], now: now),
                       now.addingTimeInterval(5 * 60))
        XCTAssertNil(TripodFreshness.nextFade([gone, doubted], now: now), "гаснуть нечему — таймера нет")
        XCTAssertNil(TripodFreshness.nextFade([], now: now))
    }

    func testCameraLookFollowsItsMark() {
        func mark(_ fresh: TripodFreshness.Info?, type: String = CameraType.tripod.sourceString, confirmed: Bool? = true) -> Camera {
            Camera(id: 7, region: "", city: "", location: "", lat: 41.3, lon: 69.2, type: type, violations: [],
                   needsReview: nil, mobileConfirmed: confirmed, mobileFresh: fresh)
        }
        let stale = Double(AppConfig.tripodStaleMinutes)
        XCTAssertTrue(mark(info(created: 2)).isActiveLiveMark(now: now))
        XCTAssertFalse(mark(info(created: stale + 1)).isActiveLiveMark(now: now))
        XCTAssertTrue(mark(info(created: 2)).isUnconfirmedLiveMark)
        XCTAssertTrue(mark(nil).isActiveLiveMark(now: now), "снимок с диска без свежести — по подтверждению")
        XCTAssertFalse(mark(nil, confirmed: false).isActiveLiveMark(now: now))
        XCTAssertFalse(mark(nil, confirmed: nil).isActiveLiveMark(now: now), "своя точка-тренога — не отметка")
        XCTAssertFalse(mark(info(created: 2), type: CameraType.stationaryCamera.sourceString).isActiveLiveMark(now: now),
                       "камера из базы янтарной не бывает")
    }

    func testMapLabelIsAClockThatDoesNotGoStale() {
        let confirmed = info(created: 30, confirmed: 4, trust: 1)
        XCTAssertEqual(TripodFreshness.mapLabel(confirmed), "✓ " + NumberFormat.clock(confirmed.lastConfirmed!))
        let reported = info(created: 9)
        XCTAssertEqual(TripodFreshness.mapLabel(reported), NumberFormat.clock(reported.created!) + "?")
        XCTAssertEqual(TripodFreshness.mapLabel(TripodFreshness.Info(trust: 0, confirmed: false)), "")
    }

    func testBannerGoesFromLongToShort() {
        let banner = TripodFreshness.banner(info(created: 30, confirmed: 3, trust: 1), now: now)
        XCTAssertEqual(banner, ["Подтвердили 3 мин назад", "3 мин назад"])
        let doubted = TripodFreshness.banner(info(created: 30, confirmed: 3, trust: 0, doubted: 2), now: now)
        XCTAssertEqual(doubted?.first, "Подтвердили 3 мин назад · Водители сообщили, что уже нет")
        XCTAssertEqual(doubted?.count, 3)
    }

    func testVoiceTextRendersTheTail() {
        let call = VoiceEvent.CameraCall(kind: .tripod, form: .full(.ahead), meters: 300,
                                         fromDrivers: true, freshness: .unconfirmed(minutes: 40))
        XCTAssertTrue(VoiceText.camera(call).hasSuffix(", 40 минут без подтверждения"))
        XCTAssertNil(VoiceComposer.segments(for: .camera(call), in: .uz),
                     "отрывков хвоста нет — фраза целиком синтезатором, а не обрезанной записью")
        var plain = call
        plain.freshness = .none
        XCTAssertNotNil(VoiceComposer.segments(for: .camera(plain), in: .uz))
    }

    func testServerFieldsBecomeInfo() {
        let fresh = MobileCameraService.freshness(1_000, 1_600, trust: 2, doubted: nil, confirmed: true, skew: 10)
        XCTAssertEqual(fresh.created, Date(timeIntervalSince1970: 1_010))
        XCTAssertEqual(fresh.lastConfirmed, Date(timeIntervalSince1970: 1_610))
        XCTAssertEqual(fresh.trust, 2)
        XCTAssertEqual(fresh.doubted, 0)
        XCTAssertNil(MobileCameraService.freshness(1_000, nil, trust: 0, doubted: 0, confirmed: false,
                                                   skew: 0).lastConfirmed)
    }
}
