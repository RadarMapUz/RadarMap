//
//  TripodBehindCameraTests.swift
//  RadarMapTests
//
//  Тренога в 81 м за стационарной камерой (живая проверка: камера 2768,
//  ул. у школы 50, едем на север по 69.2832 на 43 км/ч). Голос и HUD вели
//  камеру, о треноге сказали только за 42 м — одиночную слышно за 400.
//
//  Причина — одна цель на тик: AlertEngine зовут только для ближайшей «нашей»
//  (LocationService+Announcer.runAlertEngine), а камера остаётся ближайшей
//  «нашей», пока не уйдёт за спину дальше corridorBehindToleranceMeters.
//  Групповая фраза «Камеры впереди» на входе камеры треногу не называет, а
//  её собственную фразу потом глотает voicedInGroup.
//
//  Стенд повторяет склейку сервиса (recomputeNearest → runAlertEngine →
//  speak) на настоящих чистых движках: LocationFilter, LocationGates,
//  AlertEngine, VoiceDirector. Исправление в сервисе стенд не увидит сам —
//  его склейку надо поменять вместе с сервисом (или вынести в чистый движок).
//

import CoreLocation
import XCTest
@testable import RadarMap

final class TripodBehindCameraTests: XCTestCase {

    // MARK: - Данные живой проверки

    /// Камера 2768 из Resources/cameras.json как есть.
    private let camera2768 = Camera(
        id: 2768, region: "Toshkent shahar", city: "Mirzo Ulug‘bek tumani",
        location: "50-UMUMIY O‘rta Ta’lim maktabi oldi",
        lat: 41.314268, lon: 69.283389, type: "Стационар камера", violations: [],
        needsReview: true, axis: 137, dir: nil, lanes: nil, cls: "service",
        road: [299, -534, -521, 485], split: nil, twin: nil)

    /// Неподтверждённая тренога другого водителя (как строит MobileCameraService).
    private let tripod = Camera(
        id: 900_001, region: "Тренога", city: "", location: "Тренога",
        lat: 41.3150, lon: 69.2832, type: "Тренога", violations: [],
        needsReview: nil, mobileConfirmed: false)

    /// 43 км/ч в м/с — шаг между фиксами раз в секунду.
    private let speed = 43 / 3.6
    private let lineLon = 69.2832
    private let start = Date(timeIntervalSince1970: 1_770_000_000)

    // MARK: - Стенд

    /// Что услышал водитель по каждой точке.
    private struct Heard {
        /// Первое решение AlertEngine (isFirst): тук, баннер, сирена у срочной.
        var firstAlert: [Int: Double] = [:]
        /// Своя фраза о точке (не проглоченная группой).
        var ownPhrase: [Int: Double] = [:]
        /// Точка попала в групповую фразу ведущей камеры: id → её id.
        var groupedInto: [Int: Int] = [:]
    }

    /// Склейка LocationService на каждом фиксе: окно → кандидаты
    /// (candidateDistance, маршрута нет) → первая «наша» (nearestOursIndex) →
    /// группа (voiceGroupMeters) → AlertEngine по ОДНОЙ камере → голос.
    private func drive(cameras: [Camera], phase: Double) -> Heard {
        var filter = LocationFilter()
        var engine = AlertEngine()
        var voicedInGroup: Set<Int> = []
        var heard = Heard()
        let origin = CLLocationCoordinate2D(latitude: camera2768.lat, longitude: lineLon)
        let speedKmh = speed * 3.6
        let radius = AlertEngine.effectiveRadius(speedKmh: speedKmh, baseRadius: AppConfig.alertRadius,
                                                 context: .city)
        var t = start
        // С 900 м до камеры по 300 м за треногой, фаза — где лягут фиксы.
        for along in stride(from: -900 + phase, through: 400, by: speed) {
            let p = GeoMath.destination(from: origin, bearing: 0, distanceMeters: along)
            let fix = LocationFilter.Fix(lat: p.latitude, lon: p.longitude, horizontalAccuracy: 5,
                                         speed: speed, speedAccuracy: 1, course: 0, courseAccuracy: 5,
                                         timestamp: t)
            t = t.addingTimeInterval(1)
            guard case .accepted(let good) = filter.accept(fix, now: fix.timestamp) else { continue }
            let here = CLLocationCoordinate2D(latitude: good.lat, longitude: good.lon)
            let situation = LocationGates.Situation(coordinate: here, course: good.course,
                                                    speedKmh: speedKmh,
                                                    horizontalAccuracy: good.accuracy, context: .city)
            var candidates: [LocationGates.Candidate] = []
            for camera in cameras {
                let straight = GeoMath.fastDistance(here.latitude, here.longitude, camera.lat, camera.lon)
                if engine.isAnnounced(camera.id) {
                    let atTraverse = straight <= LocationGates.alertTraverseLimit(
                        for: camera, accuracy: situation.horizontalAccuracy)
                    if atTraverse {
                        engine.noteApproach(camera.id, distance: straight, at: here, course: situation.course,
                                            accuracy: situation.horizontalAccuracy)
                    }
                    engine.noteGeometry(camera.id, atTraverse: atTraverse,
                                        behind: LocationGates.isClearlyBehind(camera, in: situation),
                                        ahead: engine.isPassed(camera.id)
                                            && LocationGates.isReapproach(camera, in: situation,
                                                                          passLine: engine.passLine(camera.id)))
                }
                guard let candidate = LocationGates.candidateDistance(
                    straight: straight, routeRemaining: nil,
                    announced: engine.isAnnounced(camera.id), in: situation) else { continue }
                candidates.append((camera, candidate.distance, candidate.onRoute))
            }
            candidates.sort { $0.distance < $1.distance }
            guard let index = LocationGates.nearestOursIndex(candidates, in: situation) else { continue }
            let found = candidates[index]
            let group = candidates[(index + 1)...]
                .prefix { $0.distance <= found.distance + AppConfig.voiceGroupMeters }
                .filter { LocationGates.isOnOurRoad($0.camera, in: situation, isOnRoute: $0.onRoute) }
                .map(\.camera)
            guard let decision = engine.evaluate(cameraID: found.camera.id, distance: found.distance,
                                                 radius: radius,
                                                 moving: LocationGates.isFilteringActive(situation)),
                  decision.isFirst else { continue }
            heard.firstAlert[found.camera.id] = found.distance
            let plan = VoiceDirector.decide(VoiceDirector.Situation(
                context: .city, isSudden: found.camera.kind.isSudden,
                isCrawling: speedKmh < AppConfig.voiceMinSpeedKmh))
            guard plan.voice != .none else { continue }
            // LocationService.speak: сказанное группой второй раз молчит.
            if voicedInGroup.remove(found.camera.id) != nil { continue }
            heard.ownPhrase[found.camera.id] = found.distance
            for member in group {
                voicedInGroup.insert(member.id)
                heard.groupedInto[member.id] = found.camera.id
            }
        }
        return heard
    }

    private var phases: [Double] { stride(from: 0, to: speed, by: 2).map { $0 } }

    // MARK: - Сейчас

    /// Одиночная тренога: первое решение и срочная фраза — на входе в радиус
    /// (400 м на 43 км/ч в городе), не позже одного шага фиксов.
    func testLoneTripodWarnsAtTheRadius() {
        for phase in phases {
            let heard = drive(cameras: [tripod], phase: phase)
            let first = heard.firstAlert[tripod.id] ?? 0
            XCTAssertGreaterThan(first, 400 - speed - 1, "фаза \(phase)")
            XCTAssertLessThanOrEqual(first, 400, "фаза \(phase)")
            XCTAssertEqual(heard.ownPhrase[tripod.id], first, "фаза \(phase)")
        }
    }

    /// Механизм дефекта как он есть (снять вместе с XCTExpectFailure ниже):
    /// камера ведёт с 400 м, тренога уходит в её групповую фразу, своё первое
    /// решение получает только когда камера позади дальше 30 м, и её фраза
    /// проглочена группой — остаются тук и сирена за ~40–50 м.
    func testTodayTripodWaitsUntilTheCameraIsBehind() {
        for phase in phases {
            let heard = drive(cameras: [camera2768, tripod], phase: phase)
            XCTAssertGreaterThan(heard.firstAlert[camera2768.id] ?? 0, 400 - speed - 1, "фаза \(phase)")
            XCTAssertEqual(heard.groupedInto[tripod.id], camera2768.id, "фаза \(phase)")
            let tripodFirst = heard.firstAlert[tripod.id] ?? 0
            XCTAssertGreaterThan(tripodFirst, 81.5 - AppConfig.corridorBehindToleranceMeters - speed - 1,
                                 "фаза \(phase)")
            XCTAssertLessThan(tripodFirst, 81.5 - AppConfig.corridorBehindToleranceMeters + 1, "фаза \(phase)")
            XCTAssertNil(heard.ownPhrase[tripod.id], "фаза \(phase): своя фраза проглочена группой")
        }
    }

    // MARK: - Как должно быть

    /// О треноге за камерой — не позже, чем о ней же одиночной; камеру при
    /// этом не трогаем: её первое оповещение остаётся на входе в радиус.
    func testTripodBehindCameraWarnsInTime() {
        let lone = drive(cameras: [tripod], phase: 0).firstAlert[tripod.id] ?? 400
        for phase in phases {
            let heard = drive(cameras: [camera2768, tripod], phase: phase)
            XCTAssertGreaterThan(heard.firstAlert[camera2768.id] ?? 0, 400 - speed - 1,
                                 "фаза \(phase): камеру не понижать")
        }
        XCTExpectFailure("одна цель на тик: AlertEngine видит только ближайшую «нашу» камеру, тренога ждёт, пока камера не уйдёт за спину на 30 м (≈42 м до треноги)") {
            for phase in phases {
                let heard = drive(cameras: [camera2768, tripod], phase: phase)
                XCTAssertGreaterThanOrEqual(heard.firstAlert[tripod.id] ?? 0, lone - speed - 1,
                                            "фаза \(phase)")
            }
        }
    }
}
