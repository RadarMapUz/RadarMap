//
//  CameraZoneTests.swift
//  RadarMapTests
//
//  Зона замера камеры (28.B; с 10.12 — на линии маршрута). Что проверяем:
//    • с маршрутом — зона у КАЖДОЙ камеры линии, меряющей скорость и не
//      доказанно чужой, участок [along − 80, along] самой линии, без
//      ожидания тревоги и без проверок профиля дороги; цель — камера
//      тревоги, иначе первая впереди; наложения соседних зон сливаются, цель
//      поверх;
//    • без маршрута — осевая: 80 м её проезжей части ПЕРЕД камерой по ходу,
//      кончается под значком (и там, куда значок перенесён), на нашей половине;
//    • без доказательства — осевой нет: нет куска дороги, профиль не доверен,
//      неточная координата, пост ДПС, курс неизвестен, поперёк, против
//      односторонней проезжей части, огрызок дороги перед камерой;
//    • источник осевой не переписывается на шевелении значка;
//    • осевая видна с первой тревоги, пока камера — цель;
//    • красный читается на полотне любого класса и на теле линии маршрута в
//      обеих темах и не путается ни с линией, ни с пробкой на ней;
//    • ТОЛЬКО картинка: конвейер оповещений зону не читает.
//

import XCTest
import MapKit
import CoreLocation
@testable import RadarMap

final class CameraZoneTests: XCTestCase {

    private typealias Zone = CameraZone

    private let origin = CLLocationCoordinate2D(latitude: 41.3330, longitude: 69.2190)

    /// Кусок дороги через камеру: точки по азимуту `bearing` от −`before` до
    /// +`after` м (в порядке возрастания), шаг 20 м — дельты 1e-6°, как в базе.
    private func road(at camera: CLLocationCoordinate2D, bearing: Double,
                      before: Double = 100, after: Double = 100) -> [Int] {
        var out: [Int] = []
        for along in stride(from: -before, through: after, by: 20) {
            let p = GeoMath.destination(from: camera, bearing: along < 0 ? bearing + 180 : bearing,
                                        distanceMeters: abs(along))
            out += [Int(((p.latitude - camera.latitude) * 1e6).rounded()),
                    Int(((p.longitude - camera.longitude) * 1e6).rounded())]
        }
        return out
    }

    private func camera(_ id: Int = 1, at coordinate: CLLocationCoordinate2D? = nil,
                        type: String = "Стационар камера", dir: Int? = nil, cls: String? = "primary",
                        lanes: Int? = 3, needsReview: Bool? = nil, road: [Int]?? = nil,
                        roadBearing: Double = 90) -> Camera {
        let at = coordinate ?? origin
        return Camera(id: id, region: "Toshkent shahar", city: "Olmazor tumani", location: "Тест \(id)",
                      lat: at.latitude, lon: at.longitude, type: type, violations: [],
                      needsReview: needsReview, axis: Int(roadBearing.truncatingRemainder(dividingBy: 180)),
                      dir: dir, lanes: lanes, cls: cls,
                      road: road ?? self.road(at: at, bearing: roadBearing),
                      split: dir == nil ? nil : true, twin: nil)
    }

    private func distance(_ a: CameraOnLine.Point, _ b: CLLocationCoordinate2D) -> Double {
        GeoMath.fastDistance(a.latitude, a.longitude, b.latitude, b.longitude)
    }

    private func length(_ points: [CameraOnLine.Point]) -> Double {
        zip(points, points.dropFirst()).reduce(0) {
            $0 + GeoMath.fastDistance($1.0.latitude, $1.0.longitude, $1.1.latitude, $1.1.longitude)
        }
    }

    // MARK: - Цель

    func testRouteTargetIsTheFirstCameraAheadThatIsOurs() {
        let route: [(id: Int, along: Double)] = [(1, 300), (2, 900), (3, 500), (4, 120)]
        let notOurs = CameraOnLine.Spot(point: .init(origin), verdict: .notOurs)
        // Встречный близнец (3) — не цель, проехавшая (4, 80 м позади) — тоже.
        XCTAssertEqual(Zone.target(route: route, spots: [3: notOurs], progress: 200, nearest: 2), 1)
        // Только что проехали (10 м позади, GPS отстаёт от значка) — ещё цель.
        XCTAssertEqual(Zone.target(route: route, spots: [:], progress: 310, nearest: nil), 1)
        // Прошли дальше запаса — следующая.
        XCTAssertEqual(Zone.target(route: route, spots: [3: notOurs], progress: 330, nearest: nil), 2)
        // Всё позади — ничего, ближайшая HUD на маршруте не подменяет линию.
        XCTAssertNil(Zone.target(route: route, spots: [:], progress: 1000, nearest: 2))
    }

    func testWithoutRouteTheTargetIsTheHUDCamera() {
        XCTAssertEqual(Zone.target(route: [(1, 300)], spots: [:], progress: nil, nearest: 7), 7)
        XCTAssertNil(Zone.target(route: [], spots: [:], progress: nil, nearest: nil))
    }

    // MARK: - Лента

    func testOneWayZoneLiesBeforeTheCameraAlongTheTraffic() throws {
        // Односторонняя проезжая часть на восток, едем на восток.
        let cam = camera(dir: 90, lanes: 3)
        let band = try XCTUnwrap(Zone.band(camera: cam, heading: 92))
        XCTAssertEqual(band.cameraID, 1)
        // Последняя точка — камера, первая — 80 м западнее (позади по ходу).
        XCTAssertLessThan(distance(band.points.last!, origin), 0.5)
        XCTAssertEqual(length(band.points), AppConfig.cameraZoneMeters, accuracy: 1)
        let start = band.points.first!.coordinate
        XCTAssertLessThan(start.longitude, origin.longitude)
        XCTAssertEqual(GeoMath.bearing(from: start, to: origin), 90, accuracy: 2)
        // Односторонняя — осевая по середине проезжей части, без сдвига.
        XCTAssertEqual(band.offsetMeters, 0)
    }

    func testOrderOfRoadPointsDoesNotMatter() throws {
        // Кусок записан с востока на запад — зона всё равно перед камерой по ходу.
        let reversed = camera(dir: 90, roadBearing: 270)
        let band = try XCTUnwrap(Zone.band(camera: reversed, heading: 90))
        XCTAssertLessThan(band.points.first!.longitude, origin.longitude)
        XCTAssertLessThan(distance(band.points.last!, origin), 0.5)
    }

    func testOppositeOneWayCarriagewayGetsNoZone() {
        // Камера на встречной проезжей части разделённой улицы: её полоса — не наша.
        XCTAssertNil(Zone.band(camera: camera(dir: 270), heading: 90))
    }

    func testTwoWayRoadZoneIsOnOurHalfFromOurSide() throws {
        let cam = camera(dir: nil, lanes: 4)
        let east = try XCTUnwrap(Zone.band(camera: cam, heading: 90))
        let west = try XCTUnwrap(Zone.band(camera: cam, heading: 270))
        // Подъезд с запада — зона западнее камеры, с востока — восточнее.
        XCTAssertLessThan(east.points.first!.longitude, origin.longitude)
        XCTAssertGreaterThan(west.points.first!.longitude, origin.longitude)
        XCTAssertLessThan(distance(west.points.last!, origin), 0.5)
        // Наша половина: осевая — на середине половины, на четверть дороги вправо.
        let carriageway = 4 * AppConfig.laneWidthMeters
        XCTAssertEqual(east.offsetMeters, carriageway / 4, accuracy: 0.01)
        XCTAssertEqual(west.offsetMeters, carriageway / 4, accuracy: 0.01)
    }

    func testZoneEndsUnderTheMovedMarker() throws {
        // Значок перенесён на линию маршрута в 12 м к югу: лента — туда же.
        let anchor = GeoMath.destination(from: origin, bearing: 180, distanceMeters: 12)
        let band = try XCTUnwrap(Zone.band(camera: camera(dir: 90), heading: 90, anchor: anchor))
        XCTAssertLessThan(distance(band.points.last!, anchor), 0.5)
        XCTAssertEqual(length(band.points), AppConfig.cameraZoneMeters, accuracy: 1)
    }

    func testShortRoadBeforeTheCameraIsClampedOrDropped() throws {
        // 40 м куска перед камерой — лента 40 м, не выдуманные 80.
        let shortish = camera(dir: 90, road: .some(road(at: origin, bearing: 90, before: 40)))
        let band = try XCTUnwrap(Zone.band(camera: shortish, heading: 90))
        XCTAssertEqual(length(band.points), 40, accuracy: 1)
        // Огрызок в 20 м (перекрёсток режет дорогу) — ничего.
        let stub = camera(dir: 90, road: .some(road(at: origin, bearing: 90, before: 20)))
        XCTAssertNil(Zone.band(camera: stub, heading: 90))
    }

    func testNoProofNoZone() {
        // Нет куска дороги (старая база, отметка водителей).
        XCTAssertNil(Zone.band(camera: camera(dir: 90, road: .some(nil)), heading: 90))
        // Снап сел на тротуар / переход.
        XCTAssertNil(Zone.band(camera: camera(dir: 90, cls: "footway"), heading: 90))
        // Снап на проезд — чаще промах сопоставления.
        XCTAssertNil(Zone.band(camera: camera(dir: 90, cls: "service"), heading: 90))
        // Координата восстановлена приблизительно.
        XCTAssertNil(Zone.band(camera: camera(dir: 90, needsReview: true), heading: 90))
        // Пост ДПС скорость не меряет.
        XCTAssertNil(Zone.band(camera: camera(type: "Пост ДПС", dir: 90), heading: 90))
        // Курс неизвестен (стоим).
        XCTAssertNil(Zone.band(camera: camera(dir: 90), heading: -1))
        // Поперёк дороги камеры: мост, поперечная улица развязки.
        XCTAssertNil(Zone.band(camera: camera(dir: nil), heading: 0))
        XCTAssertNil(Zone.band(camera: camera(dir: nil), heading: 90 + AppConfig.cameraZoneMaxAxisDegrees + 5))
    }

    // MARK: - Зоны на линии маршрута (10.12)

    private func input(_ id: Int, _ along: Double, records: Bool = true,
                       oncoming: Bool = false) -> Zone.RouteCameraInput {
        Zone.RouteCameraInput(id: id, along: along, recordsPasses: records, oncoming: oncoming)
    }

    func testEveryRouteCameraThatMeasuresGetsAZoneOnTheLine() {
        let notOurs = CameraOnLine.Spot(point: .init(origin), verdict: .notOurs)
        let beside = CameraOnLine.Spot(point: .init(origin), verdict: .beside)
        let zones = Zone.routeZones([input(3, 900), input(1, 300), input(2, 500, records: false),
                                     input(4, 1200, oncoming: true), input(5, 1500), input(6, 50), input(7, 2000)],
                                    spots: [5: notOurs, 7: beside])
        // Пост ДПС (2), доказанно встречная (4) и чужая по линии (5) — без зоны;
        // «рядом с линией» (7) — наша, зона есть. По месту на линии.
        XCTAssertEqual(zones.map(\.cameraID), [6, 1, 3, 7])
        XCTAssertEqual(zones[1], Zone.RouteZone(cameraID: 1, from: 300 - AppConfig.cameraZoneMeters, to: 300))
        // У самого старта — не раньше начала линии.
        XCTAssertEqual(zones[0].from, 0)
        XCTAssertEqual(zones[0].to, 50)
    }

    /// Профиль дороги и курс зону на маршруте не решают: доказательство «наша» —
    /// сам маршрут (у сотен камер без снапа зоны не было никогда).
    func testRouteZoneNeedsNoRoadProfile() {
        let zones = Zone.routeZones([input(1, 400)], spots: [:])
        XCTAssertEqual(zones.count, 1)
        XCTAssertNil(Zone.band(camera: camera(dir: 90, road: .some(nil)), heading: 90),
                     "без маршрута та же камера осевой не получает")
    }

    func testRouteTargetIsTheAlertCameraElseTheFirstAhead() {
        let zones = Zone.routeZones([input(1, 300), input(2, 700), input(3, 1100)], spots: [:])
        XCTAssertEqual(Zone.routeTarget(zones, progress: 100, alert: nil), 1)
        // Тревога по второй (первая её не дала) — цель вторая.
        XCTAssertEqual(Zone.routeTarget(zones, progress: 100, alert: 2), 2)
        // Тревога по камере не с линии — не цель.
        XCTAssertEqual(Zone.routeTarget(zones, progress: 100, alert: 42), 1)
        // Только что проехали первую (GPS отстаёт) — ещё цель; дальше запаса — следующая.
        XCTAssertEqual(Zone.routeTarget(zones, progress: 300 + AppConfig.cameraZonePassedMeters - 1, alert: nil), 1)
        XCTAssertEqual(Zone.routeTarget(zones, progress: 300 + AppConfig.cameraZonePassedMeters + 1, alert: nil), 2)
        // Тревога по уже пройденной — следующая впереди.
        XCTAssertEqual(Zone.routeTarget(zones, progress: 400, alert: 1), 2)
        XCTAssertNil(Zone.routeTarget(zones, progress: 2000, alert: nil))
        XCTAssertNil(Zone.routeTarget([], progress: 0, alert: 1))
    }

    func testSpansMarkTheTargetAndNeverOverlap() {
        let zones = Zone.routeZones([input(1, 300), input(2, 700), input(3, 1100)], spots: [:])
        XCTAssertEqual(Zone.spans(zones, target: 2), [
            Zone.RouteSpan(from: 220, to: 300, target: false),
            Zone.RouteSpan(from: 620, to: 700, target: true),
            Zone.RouteSpan(from: 1020, to: 1100, target: false),
        ])
        XCTAssertTrue(Zone.spans(zones, target: nil).allSatisfy { !$0.target })
        XCTAssertEqual(Zone.spans([], target: 1), [])
    }

    /// Камеры ближе 80 м друг к другу: одна сплошная жила, а не двойная
    /// полупрозрачность на стыке; участок цели — поверх соседней.
    func testCloseCamerasMergeAndTheTargetWins() {
        let zones = Zone.routeZones([input(1, 300), input(2, 340), input(3, 360)], spots: [:])
        XCTAssertEqual(Zone.spans(zones, target: nil), [Zone.RouteSpan(from: 220, to: 360, target: false)])
        XCTAssertEqual(Zone.spans(zones, target: 2), [
            Zone.RouteSpan(from: 220, to: 260, target: false),
            Zone.RouteSpan(from: 260, to: 340, target: true),
            Zone.RouteSpan(from: 340, to: 360, target: false),
        ])
        let spans = Zone.spans(zones, target: 2)
        for (a, b) in zip(spans, spans.dropFirst()) { XCTAssertLessThanOrEqual(a.to, b.from) }
    }

    // MARK: - Запись источника

    func testSourceIsNotRewrittenOnMarkerJitter() throws {
        let cam = camera(dir: 90)
        let a = try XCTUnwrap(Zone.band(camera: cam, heading: 90))
        let jitter = GeoMath.destination(from: origin, bearing: 180, distanceMeters: 1)
        let b = try XCTUnwrap(Zone.band(camera: cam, heading: 95, anchor: jitter))
        XCTAssertFalse(Zone.needsRewrite(a, b), "доля метра значка — не повод будить движок")
        let moved = GeoMath.destination(from: origin, bearing: 180, distanceMeters: 8)
        let c = try XCTUnwrap(Zone.band(camera: cam, heading: 90, anchor: moved))
        XCTAssertTrue(Zone.needsRewrite(a, c))
        let other = try XCTUnwrap(Zone.band(camera: camera(2, dir: 90), heading: 90))
        XCTAssertTrue(Zone.needsRewrite(a, other))
        XCTAssertTrue(Zone.needsRewrite(nil, a))
        XCTAssertTrue(Zone.needsRewrite(a, nil))
        XCTAssertFalse(Zone.needsRewrite(nil, nil))
    }

    // MARK: - Осевая без маршрута — только при тревоге

    func testZoneWaitsForTheFirstAlert() throws {
        let band = try XCTUnwrap(Zone.band(camera: camera(7, dir: 90), heading: 90))
        var latch = Zone.Latch()
        XCTAssertNil(latch.update(Zone.Shot(target: 7, band: band), alertCameraID: nil), "до тревоги — ничего")
        XCTAssertNil(latch.update(Zone.Shot(target: 7, band: band), alertCameraID: 8),
                     "тревога по другой камере — не эта зона")
        XCTAssertEqual(latch.update(Zone.Shot(target: 7, band: band), alertCameraID: 7), band)
    }

    /// В пробке тревога гаснет (ниже скорости направленных гейтов), а курс
    /// стоя неизвестен — зона не мигает, пока камера остаётся целью.
    func testZoneHoldsWhileTheCameraStaysTheTarget() throws {
        let band = try XCTUnwrap(Zone.band(camera: camera(7, dir: 90), heading: 90))
        var latch = Zone.Latch()
        _ = latch.update(Zone.Shot(target: 7, band: band), alertCameraID: 7)
        XCTAssertEqual(latch.update(Zone.Shot(target: 7, band: band), alertCameraID: nil), band, "тревога погасла")
        XCTAssertEqual(latch.update(Zone.Shot(target: 7, band: nil), alertCameraID: nil), band, "курс пропал на тике")
        let moved = try XCTUnwrap(Zone.band(camera: camera(7, dir: 90), heading: 90,
                                            anchor: GeoMath.destination(from: origin, bearing: 180, distanceMeters: 8)))
        XCTAssertEqual(latch.update(Zone.Shot(target: 7, band: moved), alertCameraID: nil), moved, "свежая лента берётся")
    }

    func testZoneGoesWhenTheCameraIsPassedOrReplaced() throws {
        let band = try XCTUnwrap(Zone.band(camera: camera(7, dir: 90), heading: 90))
        let next = try XCTUnwrap(Zone.band(camera: camera(8, dir: 90), heading: 90))
        var latch = Zone.Latch()
        _ = latch.update(Zone.Shot(target: 7, band: band), alertCameraID: 7)
        XCTAssertNil(latch.update(Zone.Shot(target: 8, band: next), alertCameraID: nil), "цель сменилась — ждём тревоги по новой")
        XCTAssertNil(latch.update(Zone.Shot(target: 7, band: band), alertCameraID: nil), "назад к прежней — снова без тревоги")
        _ = latch.update(Zone.Shot(target: 7, band: band), alertCameraID: 7)
        XCTAssertNil(latch.update(.none, alertCameraID: nil), "камера пройдена — цели нет")
        XCTAssertTrue(Zone.needsRewrite(band, nil), "источник очищается")
    }

    // MARK: - Согласованность

    @MainActor
    func testZoneLengthIsThePassMeasurementZone() {
        XCTAssertEqual(AppConfig.cameraZoneMeters, AppConfig.passZoneMeters)
    }

    func testWidthTurnsIntoScreenPointsLikeTheEngineDoes() {
        // На экваторе мир движка — 512 точек на масштабе 0.
        XCTAssertEqual(Zone.metersPerPointAtZoomZero(latitude: 0), 78_271.517, accuracy: 0.01)
        // Ташкент, z17: 11 м проезжей части — ~24 точки.
        let perPoint = Zone.metersPerPointAtZoomZero(latitude: 41.3) / pow(2, 17)
        XCTAssertEqual(11 / perPoint, 24.5, accuracy: 0.5)
    }

    // MARK: - Цвет

    private func linear(_ c: Double) -> Double { c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4) }

    private func rgb(_ hex: UInt32) -> (Double, Double, Double) {
        (Double((hex >> 16) & 0xFF) / 255, Double((hex >> 8) & 0xFF) / 255, Double(hex & 0xFF) / 255)
    }

    private func lab(_ c: (Double, Double, Double)) -> (Double, Double, Double) {
        let r = linear(c.0), g = linear(c.1), b = linear(c.2)
        let x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047
        let y = 0.2126 * r + 0.7152 * g + 0.0722 * b
        let z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883
        func f(_ t: Double) -> Double { t > 0.008856 ? pow(t, 1.0 / 3) : 7.787 * t + 16.0 / 116 }
        return (116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z)))
    }

    private func deltaE(_ a: (Double, Double, Double), _ b: (Double, Double, Double)) -> Double {
        let (l1, a1, b1) = lab(a), (l2, a2, b2) = lab(b)
        return ((l1 - l2) * (l1 - l2) + (a1 - a2) * (a1 - a2) + (b1 - b2) * (b1 - b2)).squareRoot()
    }

    /// Лента поверх полотна — как смешивает движок (sRGB, альфа).
    private func over(_ zone: (hex: UInt32, alpha: Double), _ road: UInt32) -> (Double, Double, Double) {
        let z = rgb(zone.hex), r = rgb(road)
        return (r.0 + (z.0 - r.0) * zone.alpha, r.1 + (z.1 - r.1) * zone.alpha, r.2 + (z.2 - r.2) * zone.alpha)
    }

    /// Полотно дорог по темам: палитра 27.C (make_style.py PALETTES, как в
    /// PaletteTests.asphalt) и палитра «Чистый» 28.A (план 23.10) — лента
    /// обязана читаться на обеих.
    private let asphaltDay: [UInt32] = [0xFFE7A3, 0xFFCF9A, 0xFFFFFF, 0xEFECE5,   // 27.C
                                        0xFFFFFF, 0xF2F3F5, 0xFFD27A, 0xF5B86A]   // 28.A
    private let asphaltNight: [UInt32] = [0x5F6B86, 0x647090, 0x46526B, 0x36435F, 0x0F1420,   // 27.C
                                          0x30343C, 0x5A606C, 0x16181C]                       // 28.A

    /// Асфальт машины, стиль A (днём тёмный) — осевая читается и там.
    private let asphaltCar: [UInt32] = [0x3F4859, 0x434C5E, 0x504B43, 0x2C3139, 0x3D424C]

    func testZoneIsVisibleOnEveryAsphaltInBothThemes() {
        for (zone, roads, theme) in [(Zone.Colors.day, asphaltDay, "днём"),
                                     (Zone.Colors.night, asphaltNight + asphaltCar, "ночью")] {
            for road in roads {
                XCTAssertGreaterThanOrEqual(deltaE(over(zone, road), rgb(road)), 30,
                                            "осевая на полотне #\(String(road, radix: 16)) \(theme)")
            }
            // Осевая тонкая — почти непрозрачная, иначе её не видно.
            XCTAssertGreaterThanOrEqual(zone.alpha, 0.8)
        }
    }

    private func contrast(_ a: (Double, Double, Double), _ b: (Double, Double, Double)) -> Double {
        func luminance(_ c: (Double, Double, Double)) -> Double {
            0.2126 * linear(c.0) + 0.7152 * linear(c.1) + 0.0722 * linear(c.2)
        }
        let la = luminance(a), lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /// Осевая без маршрута красится темой асфальта, на котором лежат, — той же, что линия
    /// маршрута (DriveAsphalt.routeDaylight): днём на тёмном асфальте машины A
    /// и поездки телефона — ночной красный (дневной давал там 1,6–1,9:1).
    /// Нарисованный цвет на своём асфальте не хуже другого по контрасту и
    /// отличается от полотна (ΔE ≥ 30).
    func testZoneColourFollowsTheAsphaltItLiesOn() {
        let phoneDriveDay: [UInt32] = [0x4B4F5A, 0x3F4859, 0x434C5E]   // PaletteTests: асфальт поездки
        let drive3DDay: [UInt32] = [0x7E8895, 0x848E9B]                  // PaletteTests: лента «Вождения 3D»
        func theme(daylight: Bool, active: Bool, drive3D: Bool = false, car: CarMapStyle?) -> Bool {
            DriveAsphalt.routeDaylight(daylight: daylight, active: active, drive3D: drive3D, car: car)
        }
        XCTAssertFalse(theme(daylight: true, active: true, car: .a), "машина A днём — ночной красный")
        XCTAssertFalse(theme(daylight: true, active: true, car: nil), "поездка телефона днём — ночной красный")
        let surfaces: [(String, Bool, [UInt32])] = [
            ("машина A днём", theme(daylight: true, active: true, car: .a), asphaltCar),
            ("поездка телефона днём, z17",
             DriveAsphalt.surfaceTheme(daylight: true, active: true, drive3D: false, car: nil).daylight(atZoom: 17),
             phoneDriveDay),
            ("«Вождение 3D» днём", theme(daylight: true, active: true, drive3D: true, car: nil), drive3DDay),
            ("обзор днём", theme(daylight: true, active: false, car: nil), asphaltDay),
            ("машина ночью", theme(daylight: false, active: true, car: .a), asphaltCar),
            ("поездка телефона ночью", theme(daylight: false, active: true, car: nil), asphaltNight + phoneDriveDay),
        ]
        for (name, routeDaylight, roads) in surfaces {
            let drawn = Zone.Colors.pick(daylight: routeDaylight), other = Zone.Colors.pick(daylight: !routeDaylight)
            for road in roads {
                let ground = rgb(road)
                XCTAssertGreaterThanOrEqual(contrast(over(drawn, road), ground), contrast(over(other, road), ground),
                                            "\(name): на #\(String(road, radix: 16)) другой красный виднее")
                XCTAssertGreaterThanOrEqual(deltaE(over(drawn, road), ground), 30,
                                            "\(name): осевая на #\(String(road, radix: 16))")
            }
        }
    }

    /// Поездка телефона днём: асфальт темнеет по масштабу (z15→16), и осевая
    /// — ступенью: на z15 под ней ещё светлое полотно, и ночной красный дал
    /// бы там 2–2,8:1. Машина A днём — тёмный асфальт с z15, цвет постоянный.
    func testPhoneTripByDayFollowsTheAsphaltAcrossItsZoomTransition() throws {
        let surface = DriveAsphalt.surfaceTheme(daylight: true, active: true, drive3D: false, car: nil)
        XCTAssertEqual(surface, .darkFrom(zoom: AppConfig.driveAsphaltDarkFromZoom))
        XCTAssertGreaterThan(AppConfig.driveAsphaltDarkFromZoom, 15)
        XCTAssertLessThan(AppConfig.driveAsphaltDarkFromZoom, 16)
        // z15 — светлое полотно поездки (map_drive_light: магистраль #ffe2a8, улицы #ffffff).
        let z15 = Zone.Colors.pick(daylight: surface.daylight(atZoom: 15))
        let other = Zone.Colors.pick(daylight: !surface.daylight(atZoom: 15))
        for road: UInt32 in [0xFFE2A8, 0xFFFFFF] {
            XCTAssertGreaterThanOrEqual(contrast(over(z15, road), rgb(road)), 3, "z15 на #\(String(road, radix: 16))")
            XCTAssertGreaterThan(contrast(over(z15, road), rgb(road)), contrast(over(other, road), rgb(road)))
        }
        // z16 — тёмное полотно: ночной красный.
        XCTAssertFalse(surface.daylight(atZoom: 16))
        let json = try XCTUnwrap(Zone.Colors.colorJSON(surface) as? [Any])
        XCTAssertEqual(json.first as? String, "step")
        XCTAssertEqual(json[2] as? String, String(format: "#%06x", Zone.Colors.day.hex))
        XCTAssertEqual(json[3] as? Double, AppConfig.driveAsphaltDarkFromZoom)
        XCTAssertEqual(json[4] as? String, String(format: "#%06x", Zone.Colors.night.hex))
        XCTAssertEqual(DriveAsphalt.surfaceTheme(daylight: true, active: true, drive3D: false, car: .a),
                       .fixed(daylight: false), "машина — как была")
        XCTAssertEqual(DriveAsphalt.surfaceTheme(daylight: false, active: true, drive3D: false, car: nil),
                       .fixed(daylight: false))
        XCTAssertEqual(DriveAsphalt.surfaceTheme(daylight: true, active: false, drive3D: false, car: nil),
                       .fixed(daylight: true))
    }

    // MARK: - Зона треноги на асфальте (TripodZoneTests без MapLibre не собирается)

    private func tripodLuminance(_ c: (Double, Double, Double)) -> Double {
        func linear(_ v: Double) -> Double { v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        return 0.2126 * linear(c.0) + 0.7152 * linear(c.1) + 0.0722 * linear(c.2)
    }

    /// Контраст красного слоя силы `alpha` поверх полотна к самому полотну.
    private func tripodContrast(red alpha: Double, on road: UInt32) -> Double {
        let z = rgb(CameraGlyph.camera.fillRGB), r = rgb(road)   // EngineTripodZone.red
        let mixed = (r.0 + (z.0 - r.0) * alpha, r.1 + (z.1 - r.1) * alpha, r.2 + (z.2 - r.2) * alpha)
        let a = tripodLuminance(mixed), b = tripodLuminance(r)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    /// Зона треноги красится темой асфальта, как осевая камеры и линия
    /// (DriveAsphalt.routeDaylight): днём на тёмном асфальте машины A и
    /// поездки телефона — сила тёмной темы, и штрих с заливкой там виднее
    /// дневных (дневная сила рассчитана на светлое полотно).
    func testTripodZoneStrengthFollowsTheAsphaltItLiesOn() {
        let darkByDay: [UInt32] = [0x4B4F5A, 0x3F4859, 0x434C5E, 0x504B43, 0x2C3139, 0x3D424C]
        for (name, car) in [("машина A", CarMapStyle.a as CarMapStyle?), ("поездка телефона", nil)] {
            let theme = DriveAsphalt.routeDaylight(daylight: true, active: true, drive3D: false, car: car)
            XCTAssertFalse(theme, "\(name) днём — тёмная тема зоны")
            let drawn = TripodZone.Strength.pick(daylight: theme), day = TripodZone.Strength.light
            for road in darkByDay {
                XCTAssertGreaterThan(tripodContrast(red: drawn.hatch.confirmed, on: road),
                                     tripodContrast(red: day.hatch.confirmed, on: road), "\(name): штрих на #\(String(road, radix: 16))")
                XCTAssertGreaterThan(tripodContrast(red: drawn.flat.confirmed, on: road),
                                     tripodContrast(red: day.flat.confirmed, on: road), "\(name): заливка на #\(String(road, radix: 16))")
            }
        }
        XCTAssertEqual(TripodZone.Strength.pick(daylight: DriveAsphalt.routeDaylight(daylight: true, active: false,
                                                                                    drive3D: false, car: nil)),
                       .light, "обзор днём — светлое полотно, дневная сила")
        // Поездка телефона днём — ступенью: на z15 полотно ещё светлое, сила дневная.
        let phone = DriveAsphalt.surfaceTheme(daylight: true, active: true, drive3D: false, car: nil)
        XCTAssertEqual(TripodZone.Strength.pick(daylight: phone.daylight(atZoom: 15)), .light)
        XCTAssertEqual(TripodZone.Strength.pick(daylight: phone.daylight(atZoom: 17)), .dark)
        let json = TripodZone.Strength.json(phone) { $0.calm } as? [Any]
        XCTAssertEqual(json?.first as? String, "step")
        XCTAssertEqual(json?[2] as? Double, TripodZone.Strength.light.calm)
        XCTAssertEqual(json?[4] as? Double, TripodZone.Strength.dark.calm)
    }

    func testZoneIsNotTheRouteNorItsTraffic() {
        for (zone, daylight, theme) in [(Zone.Colors.day, true, "днём"), (Zone.Colors.night, false, "ночью")] {
            func pick(_ pair: RouteColors.Pair) -> (Double, Double, Double) { rgb(daylight ? pair.day : pair.night) }
            XCTAssertGreaterThanOrEqual(deltaE(rgb(zone.hex), pick(RouteColors.body)), 40, "зона ≠ маршрут \(theme)")
            XCTAssertGreaterThanOrEqual(deltaE(rgb(zone.hex), pick(RouteColors.jam)), 25, "зона ≠ «стоим» \(theme)")
        }
    }

    /// Жила на линии маршрута лежит на её теле (и на пробке на нём) — цвета
    /// темы линии (RouteCut.Colours): цель и остальные отличимы от тела, от
    /// «медленно» и «стоим» под ними, и при дейтеранопии красный на синем
    /// остаётся другим цветом.
    func testRouteZoneReadsOnTheRouteBodyAndItsTraffic() {
        for daylight in [true, false] {
            let theme = daylight ? "днём" : "ночью"
            let colours = RouteCut.Colours(daylight: daylight)
            func hex(_ c: RouteCut.Colour) -> UInt32 { UInt32(c.r) << 16 | UInt32(c.g) << 8 | UInt32(c.b) }
            let red = CameraZone.Colors.pick(daylight: daylight).hex
            XCTAssertEqual(hex(colours.zoneTarget), red)
            XCTAssertEqual(colours.zoneTarget.a, AppConfig.cameraZoneRouteOpacity.target)
            XCTAssertEqual(colours.zoneOther.a, AppConfig.cameraZoneRouteOpacity.other)
            for (name, pair) in [("тело", RouteColors.body), ("медленно", RouteColors.slow), ("стоим", RouteColors.jam)] {
                let under = daylight ? pair.day : pair.night
                XCTAssertGreaterThanOrEqual(deltaE(over((red, colours.zoneTarget.a), under), rgb(under)), 40,
                                            "цель на «\(name)» \(theme)")
                XCTAssertGreaterThanOrEqual(deltaE(over((red, colours.zoneOther.a), under), rgb(under)), 25,
                                            "остальные на «\(name)» \(theme)")
            }
        }
    }

    /// Цель заметнее остальных: шире и плотнее; обе — уже тела, синие края
    /// линии видны (жила — часть маршрута, а не пробка во всю ширину).
    func testTargetZoneIsBolderButNarrowerThanTheBody() {
        let width = AppConfig.cameraZoneRouteWidthShare, opacity = AppConfig.cameraZoneRouteOpacity
        XCTAssertGreaterThan(width.target, width.other)
        XCTAssertGreaterThan(opacity.target, opacity.other)
        XCTAssertLessThan(width.target, 1)
        XCTAssertGreaterThanOrEqual(width.other, 0.3, "тоньше — не видно на z15")
        XCTAssertEqual(opacity.target, 1)
        XCTAssertGreaterThanOrEqual(opacity.other, 0.5)
    }

    func testAxisIsThinAndDashed() {
        let axis = AppConfig.cameraZoneAxisPoints
        XCTAssertLessThanOrEqual(axis.z15, axis.z17)
        XCTAssertLessThanOrEqual(axis.z17, axis.z20)
        // Тоньше тела линии маршрута (11 точек на z17) — отметка места, не полоса.
        XCTAssertLessThan(axis.z17, EngineMapStyle.routeBodyWidth(zoom: 17) / 2)
        XCTAssertGreaterThan(AppConfig.cameraZoneAxisDash.dash, AppConfig.cameraZoneAxisDash.gap)
    }

    // MARK: - Только картинка

    func testAlertPipelineNeverReadsTheZone() throws {
        // Зона — для карты. Гейты, проезды, голос и прогресс маршрута её не
        // читают: в Services/ слова CameraZone нет вовсе.
        let services = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("RadarMap/Services")
        let files = FileManager.default.enumerator(at: services, includingPropertiesForKeys: nil)?
            .compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" } ?? []
        XCTAssertFalse(files.isEmpty)
        for file in files {
            let text = try String(contentsOf: file, encoding: .utf8)
            XCTAssertFalse(text.contains("CameraZone") || text.contains("cameraZone"),
                           "\(file.lastPathComponent): зона камеры в конвейере")
        }
    }
}
