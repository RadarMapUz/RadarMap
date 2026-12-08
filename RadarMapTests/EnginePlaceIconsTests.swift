//
//  EnginePlaceIconsTests.swift
//  RadarMapTests
//
//  АЗС и парковка на карте — значками приложения (план 4.7): слои стиля
//  берут свои имена, буква «P» на ореоле уходит.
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
        XCTAssertEqual(ownFuel["icon-image"] as? String, EnginePlaceIcons.fuel)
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
    func testIconsAreDrawn() {
        for place in EnginePlaceIcons.all {
            XCTAssertEqual(place.image.size, CGSize(width: EnginePlaceIcons.side, height: EnginePlaceIcons.side),
                           place.name)
        }
        // Свои значки мест вместо значков спрайта по классу — каждый нарисован.
        XCTAssertEqual(Set(EnginePlaceIcons.classGlyphs.map(\.name)), Set(PoiClassIcons.own.values))
        for place in EnginePlaceIcons.classGlyphs {
            XCTAssertEqual(place.image.size, CGSize(width: EnginePlaceIcons.glyphSide, height: EnginePlaceIcons.glyphSide),
                           place.name)
        }
    }

    /// Светофор (владелец, 09.12): капсула 14×26 pt, красный огонь сверху,
    /// зелёный снизу, между ними корпус — по пикселям, в обе темы.
    @MainActor
    func testTrafficLightLampsAreInPlace() throws {
        typealias Coordinator = EngineMapView.Coordinator
        for daylight in [true, false] {
            let image = Coordinator.trafficLightIcon(daylight: daylight)
            XCTAssertEqual(image.size, Coordinator.trafficLightSize)
            let look = MapIconColors.signal(daylight: daylight)
            let middle = CGPoint(x: Coordinator.trafficLightSize.width / 2,
                                 y: (Coordinator.trafficLightStopCenter.y + Coordinator.trafficLightGoCenter.y) / 2)
            for (point, rgb, name) in [(Coordinator.trafficLightStopCenter, look.stop, "красный"),
                                       (Coordinator.trafficLightGoCenter, look.go, "зелёный"),
                                       (middle, look.body, "корпус")] {
                let pixel = try XCTUnwrap(Self.pixel(image, at: point))
                XCTAssertEqual(pixel.a, 255, "\(name): прозрачно")
                for (got, want) in [(pixel.r, rgb >> 16 & 0xFF), (pixel.g, rgb >> 8 & 0xFF), (pixel.b, rgb & 0xFF)] {
                    XCTAssertLessThanOrEqual(abs(Int(got) - Int(want)), 6, "\(name) день=\(daylight)")
                }
            }
            XCTAssertEqual(try XCTUnwrap(Self.pixel(image, at: CGPoint(x: 0.3, y: 0.3))).a, 0, "угол капсулы пуст")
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
