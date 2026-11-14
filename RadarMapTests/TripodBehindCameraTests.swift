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
//  Групповая фраза «Камеры впереди» треногу не называла, а её собственную
//  фразу потом глотал voicedInGroup.
//
//  Исправление (94, вариант 2 владельца) — только добавка: вторая цель
//  (UpcomingAlert) говорит «Затем отметка водителей: тренога, N метров после
//  камеры», как только тренога вошла в радиус; внезапные точки не ложатся в
//  voicedInGroup. Ведущая камера, её уровни и фраза — прежние.
//
//  Стенд повторяет склейку сервиса (recomputeNearest → runAlertEngine →
//  speak → announceUpcomingIfNeeded) на настоящих чистых движках:
//  LocationFilter, LocationGates, AlertEngine, VoiceDirector, UpcomingAlert.
//  `upcoming: false` — склейка до 94: по ней проверяется, что о камере
//  говорится ровно то же, что раньше.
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
        /// Своя фраза о точке (не проглоченная группой): расстояние и сколько
        /// камер назвала групповая фраза — вход announcement(...).
        var ownPhrase: [Int: Double] = [:]
        var ownGroupCount: [Int: Int] = [:]
        /// Точка попала в групповую фразу ведущей камеры: id → её id.
        var groupedInto: [Int: Int] = [:]
        /// «Затем отметка водителей…»: расстояние до точки и её разрыв с ведущей.
        var upcoming: [Int: (distance: Double, gap: Double)] = [:]
        var upcomingCount = 0
    }

    /// Склейка LocationService на каждом фиксе: окно → кандидаты
    /// (candidateDistance, маршрута нет) → первая «наша» (nearestOursIndex) →
    /// группа (voiceGroupMeters) → AlertEngine по ведущей → голос → вторая
    /// цель (UpcomingAlert). `along` — путь от поперечной линии камеры.
    private func drive(cameras: [Camera], phase: Double, upcoming: Bool = true,
                       path: [Double]? = nil) -> Heard {
        var filter = LocationFilter()
        var engine = AlertEngine()
        var second = UpcomingAlert()
        var voicedInGroup: Set<Int> = []
        var heard = Heard()
        let origin = CLLocationCoordinate2D(latitude: camera2768.lat, longitude: lineLon)
        let speedKmh = speed * 3.6
        let radius = AlertEngine.effectiveRadius(speedKmh: speedKmh, baseRadius: AppConfig.alertRadius,
                                                 context: .city)
        var t = start
        // С 900 м до камеры по 400 м за ней, фаза — где лягут фиксы.
        let route = path ?? Array(stride(from: -900 + phase, through: 400, by: speed))
        var previous: Double?
        for along in route {
            // Курс — по ходу пути: путь может идти и назад (разворот).
            let course: Double = (previous.map { along < $0 } ?? false) ? 180 : 0
            previous = along
            let p = GeoMath.destination(from: origin, bearing: 0, distanceMeters: along)
            let fix = LocationFilter.Fix(lat: p.latitude, lon: p.longitude, horizontalAccuracy: 5,
                                         speed: speed, speedAccuracy: 1, course: course, courseAccuracy: 5,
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
            let moving = LocationGates.isFilteringActive(situation)
            guard let index = LocationGates.nearestOursIndex(candidates, in: situation) else {
                if upcoming { _ = second.update(leader: nil, behind: [], radius: radius, moving: moving) }
                continue
            }
            let found = candidates[index]
            let group = candidates[(index + 1)...]
                .prefix { $0.distance <= found.distance + AppConfig.voiceGroupMeters }
                .filter { LocationGates.isOnOurRoad($0.camera, in: situation, isOnRoute: $0.onRoute) }
                .map(\.camera)
            let behind = UpcomingAlert.behindLeader(candidates, leaderIndex: index, radius: radius,
                                                    situation: situation,
                                                    announced: { engine.isAnnounced($0) })
            if let decision = engine.evaluate(cameraID: found.camera.id, distance: found.distance,
                                              radius: radius, moving: moving),
               decision.isFirst {
                heard.firstAlert[found.camera.id] = found.distance
                let plan = VoiceDirector.decide(VoiceDirector.Situation(
                    context: .city, isSudden: found.camera.kind.isSudden,
                    isCrawling: speedKmh < AppConfig.voiceMinSpeedKmh))
                // LocationService.speak: сказанное группой второй раз молчит.
                if plan.voice != .none, voicedInGroup.remove(found.camera.id) == nil {
                    heard.ownPhrase[found.camera.id] = found.distance
                    heard.ownGroupCount[found.camera.id] = group.count
                    for member in group {
                        heard.groupedInto[member.id] = found.camera.id
                        // До 94 группа «говорила» и за внезапные точки.
                        if !upcoming || !member.kind.isSudden { voicedInGroup.insert(member.id) }
                    }
                }
            }
            // LocationService.announceUpcomingIfNeeded — после ведущей.
            guard upcoming else { continue }
            if let fire = second.update(leader: (found.camera.id, found.distance,
                                                 engine.isAnnounced(found.camera.id)),
                                        behind: behind, radius: radius, moving: moving) {
                heard.upcoming[fire.id] = (fire.distance, fire.gap)
                heard.upcomingCount += 1
            }
        }
        return heard
    }

    private var phases: [Double] { stride(from: 0, to: speed, by: 2).map { $0 } }

    /// Первое, что водитель узнал о точке: «затем…» или её собственное оповещение.
    private func firstWord(_ heard: Heard, _ id: Int) -> Double {
        max(heard.upcoming[id]?.distance ?? 0, heard.firstAlert[id] ?? 0)
    }

    // MARK: - Одиночная — как была

    /// Одиночная тренога: первое решение и срочная фраза — на входе в радиус
    /// (400 м на 43 км/ч в городе), не позже одного шага фиксов; второй цели нет.
    func testLoneTripodWarnsAtTheRadius() {
        for phase in phases {
            let heard = drive(cameras: [tripod], phase: phase)
            let first = heard.firstAlert[tripod.id] ?? 0
            XCTAssertGreaterThan(first, 400 - speed - 1, "фаза \(phase)")
            XCTAssertLessThanOrEqual(first, 400, "фаза \(phase)")
            XCTAssertEqual(heard.ownPhrase[tripod.id], first, "фаза \(phase)")
            XCTAssertEqual(heard.upcomingCount, 0, "фаза \(phase)")
        }
    }

    // MARK: - Тренога за камерой (94)

    /// О треноге за камерой — не позже, чем о ней же одиночной: «затем…» на
    /// входе треноги в радиус, с разрывом ~81 м от камеры.
    func testTripodBehindCameraWarnsInTime() {
        let lone = drive(cameras: [tripod], phase: 0).firstAlert[tripod.id] ?? 400
        for phase in phases {
            let heard = drive(cameras: [camera2768, tripod], phase: phase)
            XCTAssertGreaterThanOrEqual(firstWord(heard, tripod.id), lone - speed - 1, "фаза \(phase)")
            let said = heard.upcoming[tripod.id]
            XCTAssertNotNil(said, "фаза \(phase): «затем…» о треноге")
            XCTAssertEqual(said?.gap ?? 0, 81, accuracy: 20, "фаза \(phase): разрыв с камерой")
            XCTAssertEqual(heard.upcomingCount, 1, "фаза \(phase): «затем…» один раз за подъезд")
        }
    }

    /// До 94 своя фраза треноги глоталась группой, теперь — нет: когда тренога
    /// станет ведущей, AlertEngine скажет о ней как раньше (с сиреной у точки).
    func testTripodOwnPhraseIsNoLongerSwallowed() {
        for phase in phases {
            let before = drive(cameras: [camera2768, tripod], phase: phase, upcoming: false)
            XCTAssertNil(before.ownPhrase[tripod.id], "фаза \(phase): до 94 фраза проглочена")
            let now = drive(cameras: [camera2768, tripod], phase: phase)
            XCTAssertNotNil(now.ownPhrase[tripod.id], "фаза \(phase)")
            XCTAssertEqual(now.firstAlert[tripod.id], before.firstAlert[tripod.id],
                           "фаза \(phase): своё оповещение AlertEngine — в той же точке")
        }
    }

    /// Камеру не трогаем: её первое оповещение, своя фраза и групповой счёт —
    /// ровно те же, что без второй цели (фраза ведущей не меняется).
    func testCameraPhraseIsUnchanged() {
        for phase in phases {
            let before = drive(cameras: [camera2768, tripod], phase: phase, upcoming: false)
            let now = drive(cameras: [camera2768, tripod], phase: phase)
            XCTAssertGreaterThan(now.firstAlert[camera2768.id] ?? 0, 400 - speed - 1, "фаза \(phase)")
            XCTAssertEqual(now.firstAlert[camera2768.id], before.firstAlert[camera2768.id], "фаза \(phase)")
            XCTAssertEqual(now.ownPhrase[camera2768.id], before.ownPhrase[camera2768.id], "фаза \(phase)")
            XCTAssertEqual(now.ownGroupCount[camera2768.id], before.ownGroupCount[camera2768.id],
                           "фаза \(phase): «Камеры впереди» — как раньше")
            XCTAssertEqual(now.groupedInto[tripod.id], before.groupedInto[tripod.id], "фаза \(phase)")
        }
    }

    /// Повторный подъезд после забытой серии: проехали обе точки, развернулись
    /// далеко за радиусом, вернулись тем же путём на север — «затем…» звучит снова.
    func testRepeatApproachAfterForgottenSeriesSpeaksAgain() {
        let first = Array(stride(from: -900.0, through: 400, by: speed))
        let away = Array(stride(from: 400.0, through: 1100, by: speed))
        let back = Array(stride(from: 1100.0, through: -900, by: -speed))
        let again = Array(stride(from: -900.0, through: 400, by: speed))
        let heard = drive(cameras: [camera2768, tripod], phase: 0, path: first + away + back + again)
        XCTAssertEqual(heard.upcomingCount, 2, "«затем…» на каждом из двух подъездов")
    }

    /// Фраза: тип в середине предложения, расстояние до десятков.
    func testPhrase() {
        let text = UpcomingAlert.phrase(kindName: CameraType.tripod.spokenShortName, gap: 83)
        XCTAssertEqual(text, String(format: String(localized: "Затем отметка водителей: %@, %lld метров после камеры"),
                                    UpcomingAlert.midSentence(CameraType.tripod.spokenShortName), 80))
    }
}
