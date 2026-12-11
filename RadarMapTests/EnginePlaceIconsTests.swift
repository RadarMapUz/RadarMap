//
//  EnginePlaceIconsTests.swift
//  RadarMapTests
//
//  Значки мест и дороги на карте — один набор стилем Б (этап 5 плана 09.12):
//  АЗС и парковка берут свои имена (буква «P» на ореоле ушла), STOP, флаг,
//  ремонт и перекрытие — из того же набора под прежними именами.
//

#if canImport(MapLibre)
import XCTest
@testable import RadarMap

final class EnginePlaceIconsTests: XCTestCase {
    func testFuelAndParkingLayersUseOwnIcons() throws {
        let fuel: [String: Any] = ["id": "radar-poi-fuel", "layout": ["icon-image": "fuel_11", "text-field": "x"]]
        let parking: [String: Any] = ["id": "radar-poi-parking",
                                      "layout": ["text-field": "P", "text-font": ["Noto Sans Bold"]],
                                      "paint": ["text-halo-color": "#2563D9"]]
        let other: [String: Any] = ["id": "poi-level-1", "layout": ["icon-image": "cafe_11"]]
        let ownFuel = try XCTUnwrap(EngineModernStyle.ownPlaceIcons(fuel)["layout"] as? [String: Any])
        let fuelExpr = try XCTUnwrap(ownFuel["icon-image"] as? [Any])
        XCTAssertEqual(fuelExpr.first as? String, "case")
        XCTAssertEqual(fuelExpr.last as? String, EnginePlaceIcons.fuel)
        let fuelJson = try String(data: JSONSerialization.data(withJSONObject: fuelExpr), encoding: .utf8) ?? ""
        for icon in [EnginePlaceIcons.cng, EnginePlaceIcons.lpg, EnginePlaceIcons.charging] {
            XCTAssertTrue(fuelJson.contains(icon), "слой заправок должен различать \(icon)")
        }
        XCTAssertEqual(ownFuel["text-field"] as? String, "x", "подпись АЗС остаётся")
        let ownParking = EngineModernStyle.ownPlaceIcons(parking)
        let layout = try XCTUnwrap(ownParking["layout"] as? [String: Any])
        XCTAssertEqual(layout["icon-image"] as? String, EnginePlaceIcons.parking)
        XCTAssertNil(layout["text-field"], "буквы «P» больше нет")
        XCTAssertEqual((ownParking["paint"] as? [String: Any])?.isEmpty, true)
        XCTAssertEqual((EngineModernStyle.ownPlaceIcons(other)["layout"] as? [String: Any])?["icon-image"] as? String,
                       "cafe_11", "прочие места не трогаем")
    }

    @MainActor
    func testSetIsDrawnForOneTheme() {
        for daylight in [true, false] {
            let images = EnginePlaceIcons.images(daylight: daylight)
            XCTAssertEqual(images.map(\.name), EnginePlaceIcons.imageNames, "каждое имя нарисовано, без пропусков")
            XCTAssertEqual(Set(images.map(\.name)).count, images.count, "имена не повторяются")
            for item in images {
                XCTAssertTrue(item.name.hasPrefix("radar-"), item.name)
                XCTAssertGreaterThan(item.image.size.width, 0, item.name)
            }
            // Память: набор одной темы — порядка 0,5 МБ при @3x, не мегабайты.
            let bytes = images.reduce(0) { sum, item in
                sum + Int(item.image.size.width * item.image.scale * item.image.size.height * item.image.scale) * 4
            }
            XCTAssertLessThan(bytes, 2_000_000, "набор одной темы \(bytes) байт")
        }
        XCTAssertTrue(EnginePlaceIcons.imageNames.contains(EnginePlaceIcons.fuel))
        XCTAssertTrue(EnginePlaceIcons.imageNames.contains(EnginePlaceIcons.parking))
        for kind in Venue.Kind.allCases {
            XCTAssertNotNil(IconPaths.icons[EnginePlaceIcons.setIcon(kind)], "\(kind)")
        }
    }

    /// Светофор (владелец, 09.12, «корпус без стойки»): 14×30 pt, сверху вниз
    /// красный, жёлтый и зелёный огни, над каждым козырёк, вокруг корпус — по
    /// пикселям, в обе темы.
    @MainActor
    func testTrafficLightLampsAreInPlace() throws {
        typealias Coordinator = EngineMapView.Coordinator
        XCTAssertEqual(Coordinator.trafficLightSize, CGSize(width: 14, height: 30))
        for daylight in [true, false] {
            let image = Coordinator.trafficLightIcon(daylight: daylight)
            XCTAssertEqual(image.size, Coordinator.trafficLightSize)
            let look = MapIconColors.signal(daylight: daylight)
            let stop = Coordinator.trafficLightStopCenter
            let visor = CGPoint(x: stop.x, y: stop.y - Coordinator.trafficLightLamp / 2 - Coordinator.trafficLightVisorGap)
            let body = CGPoint(x: Coordinator.trafficLightHousing.minX + 1.5, y: Coordinator.trafficLightCautionCenter.y)
            for (point, rgb, name) in [(stop, look.stop, "красный"),
                                       (Coordinator.trafficLightCautionCenter, look.caution, "жёлтый"),
                                       (Coordinator.trafficLightGoCenter, look.go, "зелёный"),
                                       (visor, look.visor, "козырёк"),
                                       (body, look.body, "корпус")] {
                let pixel = try XCTUnwrap(Self.pixel(image, at: point))
                XCTAssertEqual(pixel.a, 255, "\(name): прозрачно")
                for (got, want) in [(pixel.r, rgb >> 16 & 0xFF), (pixel.g, rgb >> 8 & 0xFF), (pixel.b, rgb & 0xFF)] {
                    XCTAssertLessThanOrEqual(abs(Int(got) - Int(want)), 6, "\(name) день=\(daylight)")
                }
            }
            XCTAssertEqual(try XCTUnwrap(Self.pixel(image, at: CGPoint(x: 0.3, y: 0.3))).a, 0, "угол корпуса пуст")
        }
    }

    private static func pixel(_ image: UIImage, at point: CGPoint) -> (r: UInt8, g: UInt8, b: UInt8, a: UInt8)? {
        guard let cg = image.cgImage else { return nil }
        let scale = image.scale, w = cg.width, h = cg.height
        var data = [UInt8](repeating: 0, count: w * h * 4)
        guard let context = CGContext(data: &data, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                      space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        context.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        let x = min(w - 1, Int(point.x * scale)), y = min(h - 1, Int(point.y * scale))
        let i = (y * w + x) * 4
        return (data[i], data[i + 1], data[i + 2], data[i + 3])
    }
}
#endif
