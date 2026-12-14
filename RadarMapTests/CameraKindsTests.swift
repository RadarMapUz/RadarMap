//
//  CameraKindsTests.swift
//  RadarMapTests
//
//  Виды камер (этап 3 плана панели, 14.12): поля `covers`, `checks`, `zone`,
//  `hours`. Главное, что здесь стережётся: старая запись читается как раньше,
//  кривое новое поле не роняет базу, камера без скорости не кричит про
//  скорость и не пишет проезд, а предупреждение о камере не отключается ничем.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class CameraKindsTests: XCTestCase {

    private func decode(_ extra: String) throws -> Camera {
        try JSONDecoder().decode(Camera.self, from: Data("""
        {"id":1,"region":"Т","city":"","location":"м","lat":41.3,"lon":69.2,
         "type":"Стационар камера"\(extra)}
        """.utf8))
    }

    private func camera(checks: [CameraCheck]? = nil, covers: CameraCovers? = nil,
                        hours: CameraHours? = nil, zone: [[Double]]? = nil,
                        dir: Int? = 90, twin: Bool? = nil, split: Bool? = nil,
                        type: String = "Стационар камера") -> Camera {
        Camera(id: 1, region: "Т", city: "", location: "м", lat: 41.3, lon: 69.2, type: type,
               violations: Camera.defaultViolations(forType: type), needsReview: nil,
               axis: 90, dir: dir, lanes: 2, cls: "primary", road: [0, 0, 100, 100],
               split: split, twin: twin, covers: covers, checks: checks, zone: zone, hours: hours)
    }

    // MARK: - Декодер

    func testOldRecordReadsAsBefore() throws {
        let old = try decode("")
        XCTAssertNil(old.covers)
        XCTAssertNil(old.checks)
        XCTAssertNil(old.zone)
        XCTAssertNil(old.hours)
        XCTAssertTrue(old.measuresSpeed, "без checks — по типу, то есть скорость")
        XCTAssertTrue(old.recordsPasses)
        XCTAssertNil(old.checkPhrase)
    }

    func testNewFieldsAreRead() throws {
        let c = try decode(#","covers":"both","checks":["bus","stop"],"#
            + #""zone":[[41.3,69.2],[41.3005,69.2005]],"#
            + #""hours":{"from":"07:00","to":"20:00","days":[1,2,3,4,5]}"#)
        XCTAssertEqual(c.covers, .both)
        XCTAssertEqual(c.checks, [.bus, .stop])
        XCTAssertEqual(c.zone?.count, 2)
        XCTAssertEqual(c.hours?.days, [1, 2, 3, 4, 5])
        XCTAssertTrue(c.hasCurbZone)
    }

    func testUnknownCheckIsSkippedNotFatal() throws {
        let c = try decode(#","checks":["red","laser","speed"]"#)
        XCTAssertEqual(c.checks, [.speed, .red], "порядок — по важности, незнакомое пропущено")
        let onlyUnknown = try decode(#","checks":["laser"]"#)
        XCTAssertNil(onlyUnknown.checks, "ни одного знакомого — как будто поля нет")
    }

    func testBadTypedFieldDoesNotFailTheWholeArray() throws {
        let json = """
        [{"id":1,"region":"Т","city":"","location":"м","lat":41.3,"lon":69.2,"type":"Стационар радар",
          "covers":5,"checks":"speed","zone":"нет","hours":[1,2]},
         {"id":2,"region":"Т","city":"","location":"м","lat":41.3,"lon":69.2,"type":"Стационар радар",
          "covers":"own","checks":["speed"]}]
        """
        let list = try JSONDecoder().decode([Camera].self, from: Data(json.utf8))
        XCTAssertEqual(list.map(\.id), [1, 2], "кривые новые поля не роняют базу")
        XCTAssertNil(list[0].covers)
        XCTAssertNil(list[0].checks)
        XCTAssertNil(list[0].zone)
        XCTAssertNil(list[0].hours)
        XCTAssertEqual(list[1].covers, .own)
    }

    func testBrokenZoneAndHoursAreDropped() throws {
        XCTAssertNil(try decode(#","zone":[[41.3,69.2]]"#).zone, "одна точка — не зона")
        XCTAssertNil(try decode(#","zone":[[41.3],[41.3,69.2]]"#).zone)
        XCTAssertNil(try decode(#","zone":[[99,69.2],[41.3,69.2]]"#).zone, "широта вне мира")
        let many = (0..<21).map { "[41.3,\(69.2 + Double($0) * 0.0001)]" }.joined(separator: ",")
        XCTAssertNil(try decode(",\"zone\":[\(many)]").zone, "больше 20 точек")
        XCTAssertNil(try decode(#","hours":{"from":"25:00","to":"20:00"}"#).hours)
    }

    func testRoundTripKeepsNewFields() throws {
        let original = camera(checks: [.stop], covers: .own,
                              hours: CameraHours(from: "08:00", to: "18:00", days: [1, 2]),
                              zone: [[41.3, 69.2], [41.301, 69.201]])
        let data = try JSONEncoder().encode(original)
        let back = try JSONDecoder().decode(Camera.self, from: data)
        XCTAssertEqual(back.checks, [.stop])
        XCTAssertEqual(back.covers, .own)
        XCTAssertEqual(back.hours, original.hours)
        XCTAssertEqual(back.zone?.count, 2)
    }

    func testCopiesKeepTheKind() {
        let c = camera(checks: [.red], covers: .own, hours: CameraHours(from: "08:00", to: "18:00", days: nil),
                       zone: [[41.3, 69.2], [41.301, 69.201]])
        XCTAssertEqual(c.withID(7).checks, [.red])
        XCTAssertEqual(c.withLabels(region: "a", location: "b").covers, .own)
        XCTAssertEqual(c.withoutTwin().hours, c.hours)
        XCTAssertNotNil(c.moved(lat: 41.31, lon: 69.21).checks)
        XCTAssertNil(c.moved(lat: 41.31, lon: 69.21).zone, "зона привязана к старой точке")
        XCTAssertEqual(c.retyped(to: "Стационар радар").checks, [.red], "внутри стационарного семейства вид по панели остаётся")
        XCTAssertNil(c.retyped(to: "Тренога").checks, "смена на треногу сбрасывает вид по панели")
    }

    // MARK: - Кого снимает

    func testCoversOwnProvesTheSide() {
        let c = camera(covers: .own, dir: 90, twin: nil, split: nil)
        XCTAssertTrue(c.sidesAreProven)
        XCTAssertTrue(c.allowsDirectionGate, "own даёт гейт направления как доказанная сторона")
        XCTAssertEqual(c.markerDirection, 90)
    }

    func testCoversBothNeverMutes() {
        // Даже при паре рядом и неразделённой дороге: панель сказала «обе».
        let c = camera(covers: .both, dir: 90, twin: true, split: false)
        XCTAssertFalse(c.sidesAreProven)
        XCTAssertFalse(c.allowsDirectionGate)
        XCTAssertNil(c.markerDirection)
    }

    func testNoCoversKeepsTwinSplitRule() {
        XCTAssertTrue(camera(dir: 90, twin: true).allowsDirectionGate)
        XCTAssertTrue(camera(dir: 90, split: false).allowsDirectionGate)
        XCTAssertFalse(camera(dir: 90).allowsDirectionGate, "нет доказательства — предупреждаем")
        XCTAssertFalse(camera(covers: .own, dir: nil).allowsDirectionGate, "без направления гейта нет")
    }

    func testCoversOwnDoesNotTrustAnUntrustedProfile() {
        let minor = Camera(id: 1, region: "Т", city: "", location: "м", lat: 41.3, lon: 69.2,
                           type: "Стационар камера", violations: [], needsReview: nil,
                           axis: 90, dir: 90, lanes: 1, cls: "footway", road: [0, 0, 100, 100],
                           covers: .own)
        XCTAssertFalse(minor.allowsDirectionGate, "камера на тротуаре — профилю дороги верить нельзя")
    }

    // MARK: - Что фиксирует

    func testCheckWithoutSpeedIsNotASpeedCamera() {
        for check in [CameraCheck.red, .bus, .stop, .oncoming, .belt] {
            let c = camera(checks: [check])
            XCTAssertFalse(c.measuresSpeed, "\(check)")
            XCTAssertFalse(c.recordsPasses, "проезд камеры без скорости не пишется: \(check)")
            XCTAssertNotNil(c.checkPhrase)
        }
        XCTAssertTrue(camera(checks: [.speed, .red]).measuresSpeed)
        XCTAssertTrue(camera(checks: [.speed, .red]).recordsPasses)
        XCTAssertNil(camera(checks: [.speed, .red]).checkPhrase, "радар + красный — обычная фраза со скоростью")
        XCTAssertEqual(camera(checks: [.red, .belt]).primaryCheck, .red)
    }

    func testPostAndAccidentStillDoNotRecordPasses() {
        XCTAssertFalse(camera(checks: [.speed], type: "Пост ДПС").recordsPasses)
        XCTAssertFalse(camera(type: "ДТП").recordsPasses)
    }

    func testNoSpeedCameraHasNoLimit() {
        let store = SpeedLimitService(settings: AppSettings())
        XCTAssertNil(store.knownLimit(for: camera(checks: [.stop])))
        XCTAssertNil(store.limit(for: camera(checks: [.red])))
    }

    func testFiltersCountByChecks() {
        let red = camera(checks: [.red])
        let radar = camera(checks: [.speed])
        let both = camera(checks: [.speed, .stop])
        XCTAssertTrue(CameraFilter.cameras.matches(red))
        XCTAssertFalse(CameraFilter.radars.matches(red))
        XCTAssertTrue(CameraFilter.radars.matches(radar))
        XCTAssertFalse(CameraFilter.cameras.matches(radar))
        XCTAssertTrue(CameraFilter.cameras.matches(both) && CameraFilter.radars.matches(both))
        // Без checks — по типу, как раньше.
        XCTAssertTrue(CameraFilter.cameras.matches(camera()))
        XCTAssertFalse(CameraFilter.radars.matches(camera()))
        XCTAssertFalse(BackgroundAlertMode.radarsOnly.allows(red))
        XCTAssertTrue(BackgroundAlertMode.radarsOnly.allows(radar))
        XCTAssertTrue(BackgroundAlertMode.all.allows(red))
        XCTAssertFalse(BackgroundAlertMode.radarsOnly.allows(camera()), "без checks — по типу")
    }

    // MARK: - Голос

    func testSpeedlessCameraGetsOneShortPhraseNoSiren() {
        // Превышение, лимит, «срочно» — всё это к красному не относится.
        let plan = VoiceDirector.decide(.init(mode: .smart, context: .city, isSudden: false,
                                              isFamiliar: false, overKmh: 30, limitKmh: nil,
                                              isCrawling: false, measuresSpeed: false))
        XCTAssertEqual(plan.voice, .brief)
        XCTAssertFalse(plan.beeps)
        XCTAssertFalse(plan.escalates)
        XCTAssertFalse(plan.speaksLimit)
        XCTAssertEqual(VoiceDirector.decide(.init(mode: .off, measuresSpeed: false)), .silent)
        XCTAssertEqual(VoiceDirector.decide(.init(isCrawling: true, measuresSpeed: false)).postpone, true,
                       "пробка откладывает фразу, а не отменяет")
    }

    func testSpeedCameraStillUrgentOnOverspeed() {
        let plan = VoiceDirector.decide(.init(overKmh: 30, limitKmh: 60))
        XCTAssertEqual(plan.voice, .urgent)
    }

    func testPhrasesAreTheContractOnes() {
        XCTAssertEqual(VoiceText.text(.cameraRed), String(localized: "Камера на светофоре"))
        XCTAssertEqual(VoiceText.text(.cameraBus), String(localized: "Камера на автобусной полосе"))
        XCTAssertEqual(VoiceText.text(.cameraStop), String(localized: "Здесь не останавливаться: камера"))
        XCTAssertEqual(VoiceText.text(.cameraOncoming), String(localized: "Камера: разметка"))
        XCTAssertEqual(VoiceText.text(.cameraBelt), String(localized: "Камера: ремень и телефон"))
        XCTAssertEqual(CameraCheck.red.phrase, .cameraRed)
        XCTAssertNil(CameraCheck.speed.phrase)
    }

    func testRecordedVoiceHasNoSegmentsForTheNewPhrases() {
        // Записанных отрывков нет: говорит синтезатор, а не обрывок записи.
        for phrase in [VoiceEvent.Phrase.cameraRed, .cameraBus, .cameraStop, .cameraOncoming, .cameraBelt] {
            XCTAssertNil(VoiceComposer.segments(for: .phrase(phrase), in: .ru))
            XCTAssertNil(VoiceComposer.segments(for: .phrase(phrase), in: .uz))
        }
    }

    func testNewPhrasesStayOutOfTheDictatorScript() {
        for phrase in [VoiceEvent.Phrase.cameraRed, .cameraBus, .cameraStop, .cameraOncoming, .cameraBelt] {
            XCTAssertFalse(phrase.isRecorded)
            XCTAssertFalse(VoiceScript.eventSpace.contains(.phrase(phrase)),
                           "записи нет — фразы нет и в сценарии диктора")
        }
        XCTAssertTrue(VoiceEvent.Phrase.thanks.isRecorded)
    }

    func testCardViolationsFollowChecksWhenPresent() {
        XCTAssertEqual(camera(checks: [.speed, .red]).localizedViolations,
                       [String(localized: "Превышение скорости"), String(localized: "Проезд на красный")])
        XCTAssertEqual(camera().localizedViolations, camera().violations.map(Camera.localizedViolation),
                       "без checks — по типу, как раньше")
    }

    // MARK: - Часы

    private func date(_ iso: String) -> Date {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f.date(from: iso)!
    }

    /// 2026-12-14 — понедельник. Ташкент UTC+5.
    func testHoursWindowByWeekdayInTashkent() {
        let hours = CameraHours(from: "07:00", to: "20:00", days: [1, 2, 3, 4, 5])
        XCTAssertTrue(hours.isActive(at: date("2026-12-14T09:00:00+05:00")), "пн, 9:00")
        XCTAssertFalse(hours.isActive(at: date("2026-12-14T21:00:00+05:00")), "пн, 21:00")
        XCTAssertFalse(hours.isActive(at: date("2026-12-14T06:59:00+05:00")))
        XCTAssertFalse(hours.isActive(at: date("2026-12-13T12:00:00+05:00")), "воскресенье")
        XCTAssertTrue(hours.isActive(at: date("2026-12-14T08:00:00+00:00")), "08:00 UTC = 13:00 в Ташкенте")
    }

    func testHoursOvernightWindow() {
        let night = CameraHours(from: "22:00", to: "06:00", days: [5])   // с пятницы на субботу
        XCTAssertTrue(night.isActive(at: date("2026-12-18T23:00:00+05:00")), "пт вечером")
        XCTAssertTrue(night.isActive(at: date("2026-12-19T05:00:00+05:00")), "сб утром — ещё пятничное окно")
        XCTAssertFalse(night.isActive(at: date("2026-12-19T23:00:00+05:00")), "сб вечером")
    }

    func testPhraseSilentOutsideHoursButOnlyForBusAndStop() {
        let hours = CameraHours(from: "07:00", to: "20:00", days: nil)
        let night = date("2026-12-14T23:00:00+05:00")
        let noon = date("2026-12-14T12:00:00+05:00")
        let bus = camera(checks: [.bus], hours: hours)
        XCTAssertTrue(bus.phraseSilencedByHours(at: night))
        XCTAssertFalse(bus.phraseSilencedByHours(at: noon))
        XCTAssertTrue(camera(checks: [.stop], hours: hours).phraseSilencedByHours(at: night))
        XCTAssertFalse(camera(checks: [.red], hours: hours).phraseSilencedByHours(at: night),
                       "красный горит круглые сутки")
        XCTAssertFalse(camera(checks: [.bus, .speed], hours: hours).phraseSilencedByHours(at: night))
        XCTAssertFalse(camera(checks: [.bus]).phraseSilencedByHours(at: night), "часов нет — всегда")
        // Вне часов арбитр молчит, но предупреждение (тук, баннер) остаётся за движком.
        XCTAssertEqual(VoiceDirector.decide(.init(measuresSpeed: false, silencedByHours: true)), .silent)
    }

    // MARK: - Зона у бордюра

    private let zone = [[41.3000, 69.2000], [41.3000, 69.2010]]   // ~84 м вдоль широты

    func testZoneDistance() {
        let near = CLLocationCoordinate2D(latitude: 41.30003, longitude: 69.2005)
        XCTAssertLessThan(CurbZones.distance(from: near, to: zone) ?? 999, 5)
        let far = CLLocationCoordinate2D(latitude: 41.3010, longitude: 69.2005)
        XCTAssertGreaterThan(CurbZones.distance(from: far, to: zone) ?? 0, 100)
        XCTAssertNil(CurbZones.distance(from: near, to: [[41.3, 69.2]]))
    }

    func testStandingInStopZoneForAMinuteSaysOnce() {
        let c = camera(checks: [.stop], zone: zone)
        let zones = CurbZones.zones([c])
        XCTAssertEqual(zones.count, 1)
        var watch = CurbZones.StandWatch()
        let here = CLLocationCoordinate2D(latitude: 41.30002, longitude: 69.2005)
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        XCTAssertNil(watch.update(coordinate: here, speedKmh: 0, tripActive: true, zones: zones, now: t0))
        XCTAssertNil(watch.update(coordinate: here, speedKmh: 0, tripActive: true, zones: zones,
                                  now: t0.addingTimeInterval(59)))
        XCTAssertEqual(watch.update(coordinate: here, speedKmh: 0, tripActive: true, zones: zones,
                                    now: t0.addingTimeInterval(61)), 1)
    }

    func testMovingOrOutsideOrNoTripResetsTheStand() {
        let zones = CurbZones.zones([camera(checks: [.stop], zone: zone)])
        var watch = CurbZones.StandWatch()
        let here = CLLocationCoordinate2D(latitude: 41.30002, longitude: 69.2005)
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        _ = watch.update(coordinate: here, speedKmh: 0, tripActive: true, zones: zones, now: t0)
        // Тронулись — отсчёт с нуля.
        _ = watch.update(coordinate: here, speedKmh: 20, tripActive: true, zones: zones, now: t0.addingTimeInterval(40))
        XCTAssertNil(watch.update(coordinate: here, speedKmh: 0, tripActive: true, zones: zones,
                                  now: t0.addingTimeInterval(70)))
        // Вне поездки — молчим.
        var other = CurbZones.StandWatch()
        _ = other.update(coordinate: here, speedKmh: 0, tripActive: false, zones: zones, now: t0)
        XCTAssertNil(other.update(coordinate: here, speedKmh: 0, tripActive: false, zones: zones,
                                  now: t0.addingTimeInterval(120)))
        // Далеко от зоны.
        var away = CurbZones.StandWatch()
        let far = CLLocationCoordinate2D(latitude: 41.3010, longitude: 69.2005)
        _ = away.update(coordinate: far, speedKmh: 0, tripActive: true, zones: zones, now: t0)
        XCTAssertNil(away.update(coordinate: far, speedKmh: 0, tripActive: true, zones: zones,
                                 now: t0.addingTimeInterval(120)))
    }

    func testBusZoneAndOutOfHoursDoNotNagTheParkedDriver() {
        let bus = CurbZones.zones([camera(checks: [.bus], zone: zone)])
        var watch = CurbZones.StandWatch()
        let here = CLLocationCoordinate2D(latitude: 41.30002, longitude: 69.2005)
        let t0 = date("2026-12-14T12:00:00+05:00")
        _ = watch.update(coordinate: here, speedKmh: 0, tripActive: true, zones: bus, now: t0)
        XCTAssertNil(watch.update(coordinate: here, speedKmh: 0, tripActive: true, zones: bus,
                                  now: t0.addingTimeInterval(120)), "подсказка — про остановку, не про полосу")
        let hours = CameraHours(from: "07:00", to: "20:00", days: nil)
        let stop = CurbZones.zones([camera(checks: [.stop], hours: hours, zone: zone)])
        let night = date("2026-12-14T23:00:00+05:00")
        var late = CurbZones.StandWatch()
        _ = late.update(coordinate: here, speedKmh: 0, tripActive: true, zones: stop, now: night)
        XCTAssertNil(late.update(coordinate: here, speedKmh: 0, tripActive: true, zones: stop,
                                 now: night.addingTimeInterval(120)), "вне часов остановка разрешена")
    }

    func testRouteEndingInZone() {
        let zones = CurbZones.zones([camera(checks: [.stop], zone: zone)])
        let at = Date()
        XCTAssertEqual(CurbZones.zoneAtDestination(.init(latitude: 41.30003, longitude: 69.2005),
                                                   zones: zones, now: at), 1)
        XCTAssertNil(CurbZones.zoneAtDestination(.init(latitude: 41.3010, longitude: 69.2005),
                                                 zones: zones, now: at))
        XCTAssertNil(CurbZones.zoneAtDestination(
            .init(latitude: 41.30003, longitude: 69.2005),
            zones: CurbZones.zones([camera(checks: [.bus], zone: zone)]), now: at), "автобусная полоса — не «остановка»")
    }

    func testZonesBuiltOnlyWhereTheCameraHasOne() {
        XCTAssertTrue(CurbZones.zones([camera(), camera(checks: [.red], zone: zone),
                                       camera(checks: [.stop])]).isEmpty)
        let busAndStop = CurbZones.zones([camera(checks: [.bus, .stop], zone: zone)])
        XCTAssertEqual(busAndStop.first?.isBus, false, "остановка важнее автобусной полосы")
    }
}
