//
//  SpeedLimitTests.swift
//  RadarMapTests
//
//  Матчинг лимитов скорости: дорога, курс, обе стороны движения, промахи.
//

import XCTest
import CoreLocation
import MapKit
@testable import RadarMap

final class SpeedLimitTests: XCTestCase {

    /// Две дороги: «70» на восток вдоль 41.30 и «50» короткая на 41.40.
    private var index: LimitIndex {
        let json = """
        {"version":1,"segments":[
            [70,[41.3000,69.2000,41.3000,69.3000]],
            [50,[41.4000,69.2000,41.4000,69.2100]]
        ]}
        """
        guard let built = LimitIndex.build(from: Data(json.utf8)) else {
            fatalError("индекс из валидного JSON обязан собраться")
        }
        return built
    }

    func testMatchOnRoadWithAlignedCourse() {
        // Едем на восток по дороге 70.
        let limit = index.match(CLLocationCoordinate2D(latitude: 41.30001, longitude: 69.25),
                                courseDegrees: 90)
        XCTAssertEqual(limit, 70)
    }

    func testMatchAcceptsOppositeDirection() {
        // Обратная сторона той же дороги (на запад) — лимит тот же.
        let limit = index.match(CLLocationCoordinate2D(latitude: 41.30001, longitude: 69.25),
                                courseDegrees: 270)
        XCTAssertEqual(limit, 70)
    }

    func testMatchRejectsPerpendicularCourse() {
        // Пересекаем дорогу поперёк (на север) — её лимит не наш.
        let limit = index.match(CLLocationCoordinate2D(latitude: 41.30001, longitude: 69.25),
                                courseDegrees: 0)
        XCTAssertNil(limit)
    }

    func testMatchRejectsFarPoint() {
        // 500+ м от любой дороги.
        let limit = index.match(CLLocationCoordinate2D(latitude: 41.3050, longitude: 69.25),
                                courseDegrees: 90)
        XCTAssertNil(limit)
    }

    func testMatchPicksNearestRoad() {
        // Рядом с дорогой 50 (в 11 м), курс вдоль неё.
        let limit = index.match(CLLocationCoordinate2D(latitude: 41.4001, longitude: 69.205),
                                courseDegrees: 90)
        XCTAssertEqual(limit, 50)
    }

    func testBuildRejectsGarbage() {
        XCTAssertNil(LimitIndex.build(from: Data("not json".utf8)))
        XCTAssertNil(LimitIndex.build(from: Data("{\"segments\":[]}".utf8)))
    }

    // MARK: - Формат 2: класс дороги (plan_drive_complaints.md, Ж2)

    /// Проспект и дублёр вдоль него: 70 по оси и 20 в пятнадцати метрах севернее.
    private var cityIndex: LimitIndex {
        let json = """
        {"version":1,"format":2,"segments":[
            [70,3,[41.3000,69.2000,41.3000,69.3000]],
            [20,7,[41.30014,69.2000,41.30014,69.3000]]
        ]}
        """
        guard let built = LimitIndex.build(from: Data(json.utf8)) else {
            fatalError("индекс формата 2 обязан собраться")
        }
        return built
    }

    func testFormatTwoIsParsed() {
        XCTAssertEqual(cityIndex.match(CLLocationCoordinate2D(latitude: 41.30001, longitude: 69.25),
                                       courseDegrees: 90), 70)
    }

    /// Ради чего всё: снос GPS в сторону дублёра больше не отдаёт его лимит.
    ///
    /// Точка в 11 метрах от оси проспекта и в 4,5 метрах от дублёра — по одной
    /// близости победил бы дублёр с двадцаткой, и законные 65 стали бы
    /// «превышением на 45».
    func testServiceRoadDoesNotStealTheAvenueLimit() {
        let onDrift = CLLocationCoordinate2D(latitude: 41.30010, longitude: 69.25)
        XCTAssertEqual(cityIndex.match(onDrift, courseDegrees: 90), 70)
    }

    /// Обратная ошибка не менее опасна: если мы правда едем по проезду,
    /// проспект в пятнадцати метрах забирать его лимит не вправе.
    func testAvenueDoesNotStealTheServiceRoadLimit() {
        let onService = CLLocationCoordinate2D(latitude: 41.30014, longitude: 69.25)
        XCTAssertEqual(cityIndex.match(onService, courseDegrees: 90), 20)
    }

    /// Формат 1 читается по-прежнему: он остаётся на сервере для старых сборок.
    func testFormatOneStillWorks() {
        XCTAssertEqual(index.match(CLLocationCoordinate2D(latitude: 41.30001, longitude: 69.25),
                                   courseDegrees: 90), 70)
    }

    /// «5 км/ч» — это парковочный проезд или мусор, но не дорога. В границах
    /// Ташкента таких сегментов 322, и любой из них давал вечное «превышение».
    func testImplausiblyLowLimitsAreRejected() {
        let junk = """
        {"version":1,"segments":[[5,[41.3000,69.2000,41.3000,69.3000]]]}
        """
        XCTAssertNil(LimitIndex.build(from: Data(junk.utf8)),
                     "сегмент отвергнут — индексу собираться не из чего")
        let yard = """
        {"version":1,"segments":[[20,[41.3000,69.2000,41.3000,69.3000]]]}
        """
        XCTAssertNotNil(LimitIndex.build(from: Data(yard.utf8)), "20 во дворе — законно")
    }

    // MARK: - Собственный лимит камеры (`Camera.speedLimit`)

    func testEffectiveLimitUsesStricterOfRoadAndCamera() {
        XCTAssertNil(SpeedLimitService.effectiveLimit(roadLimit: nil, cameraLimit: nil))
        XCTAssertEqual(SpeedLimitService.effectiveLimit(roadLimit: 60, cameraLimit: nil), 60)
        // В OSM нет тега — закрываем дыру собственным лимитом камеры.
        XCTAssertEqual(SpeedLimitService.effectiveLimit(roadLimit: nil, cameraLimit: 70), 70)
        // Трасса 100 в OSM, но камера стоит в селе на 70 — побеждает камера.
        XCTAssertEqual(SpeedLimitService.effectiveLimit(roadLimit: 100, cameraLimit: 70), 70)
        // Старый тег 70 в облцентре vs 60 на камере — побеждает 60.
        XCTAssertEqual(SpeedLimitService.effectiveLimit(roadLimit: 70, cameraLimit: 60), 60)
        // Школьная зона 50 или 30 в OSM vs 60 на камере — побеждает более строгий OSM.
        XCTAssertEqual(SpeedLimitService.effectiveLimit(roadLimit: 50, cameraLimit: 60), 50)
        XCTAssertEqual(SpeedLimitService.effectiveLimit(roadLimit: 30, cameraLimit: 60), 30)
    }

    func testCameraDecodesOptionalAndPlausibleSpeedLimit() throws {
        let withLimit = """
        {"id":1,"region":"Toshkent shahar","city":"Yunusobod","location":"А. Темур",
         "lat":41.31,"lon":69.28,"type":"Стационар радар","speedLimit":60}
        """
        let decoded = try JSONDecoder().decode(Camera.self, from: Data(withLimit.utf8))
        XCTAssertEqual(decoded.speedLimit, 60)

        // Старая база без поля speedLimit должна читаться без ошибок.
        let legacy = """
        {"id":2,"region":"Toshkent shahar","city":"Yunusobod","location":"А. Темур",
         "lat":41.31,"lon":69.28,"type":"Стационар радар"}
        """
        let decodedLegacy = try JSONDecoder().decode(Camera.self, from: Data(legacy.utf8))
        XCTAssertNil(decodedLegacy.speedLimit)

        // Битые лимиты вне правдоподобного диапазона отбрасываются в nil.
        for bad in [5, 0, -10, 300] {
            let json = """
            {"id":3,"region":"T","city":"C","location":"L","lat":41.31,"lon":69.28,
             "type":"Стационар радар","speedLimit":\(bad)}
            """
            let cam = try JSONDecoder().decode(Camera.self, from: Data(json.utf8))
            XCTAssertNil(cam.speedLimit, "лимит \(bad) обязан быть отвергнут")
        }
    }

    func testCameraHelpersPreserveSpeedLimitExceptMove() {
        let cam = Camera(id: 10, region: "R", city: "C", location: "L",
                         lat: 41.31, lon: 69.28, type: "Стационар радар",
                         violations: Camera.radarViolations, needsReview: nil,
                         axis: 90, dir: 90, lanes: 2, cls: "primary",
                         split: true, twin: true, speedLimit: 70)
        XCTAssertEqual(cam.withID(99).speedLimit, 70)
        XCTAssertEqual(cam.withLabels(region: "R2", location: "L2").speedLimit, 70)
        XCTAssertEqual(cam.withoutTwin().speedLimit, 70)
        XCTAssertEqual(cam.retyped(to: "Стационар камера").speedLimit, 70)
        // Перенос на новую точку сбрасывает весь профиль старой дороги, включая speedLimit.
        XCTAssertNil(cam.moved(lat: 41.32, lon: 69.29).speedLimit)
    }

    func testCameraMapContentIncludesCameraSpeedLimitWithoutOsmIndex() async {
        let cam = Camera(id: 42, region: "R", city: "C", location: "L",
                         lat: 41.31, lon: 69.28, type: "Стационар радар",
                         violations: Camera.radarViolations, needsReview: nil,
                         speedLimit: 70)
        let region = MKCoordinateRegion(
            center: CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28),
            span: MKCoordinateSpan(latitudeDelta: 0.05, longitudeDelta: 0.05))
        let layer = await CameraMapContent.layer(cameras: [cam], region: region,
                                                 filter: .all, budget: 100, limitIndex: nil)
        XCTAssertEqual(layer.limits[42], 70)
    }

    func testUpdateUsesCameraLimitOfflineAndClearsAfterPassing() {
        let settings = AppSettings()
        settings.speedLimitsEnabled = true
        let service = SpeedLimitService(settings: settings)
        let point = CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28)

        // Без загруженного индекса OSM: впереди камера с лимитом 60 — лимит сразу известен.
        service.update(coordinate: point, course: 90, speedKmh: 72,
                       fallbackClass: .primary, inSettlement: true,
                       cameraAhead: true, cameraLimit: 60)
        XCTAssertEqual(service.currentLimit, 60)
        XCTAssertFalse(service.isCurrentLimitAssumed)
        XCTAssertEqual(service.certainLimit, 60)
        XCTAssertTrue(service.isOverspeeding)

        // Проехали камеру (`cameraAhead = false`), индекса OSM нет — лимит честно сбрасывается.
        service.update(coordinate: point, course: 90, speedKmh: 72,
                       fallbackClass: .primary, inSettlement: true,
                       cameraAhead: false, cameraLimit: 60)
        XCTAssertNil(service.currentLimit)
        XCTAssertFalse(service.isOverspeeding)
    }
}
