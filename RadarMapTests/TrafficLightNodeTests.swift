//
//  TrafficLightNodeTests.swift
//  RadarMapTests
//
//  Значок светофора на узле (поездка 10.12: «на некоторых местах
//  светофоров нет»): с 15,5 на телефоне, как в машине, и сбоку от центра
//  перекрёстка — машина у перекрёстка его не закрывает. Значки подходов —
//  как были (место ждёт пересборки тайлов).
//

import XCTest
@testable import RadarMap

final class TrafficLightNodeTests: XCTestCase {

    private func layer(_ id: String, minzoom: Double) -> [String: Any] {
        ["id": id, "minzoom": minzoom,
         "layout": ["icon-image": "traffic-light", "icon-allow-overlap": false, "icon-ignore-placement": true]]
    }

    func testNodeStartsEarlierAndStandsBesideTheJunction() {
        let node = EngineModernStyle.ownTrafficLight(layer(EngineModernStyle.signalNodeLayer, minzoom: 16))
        XCTAssertEqual(node["minzoom"] as? Double, AppConfig.signalNodeMinZoom)
        let layout = node["layout"] as? [String: Any]
        XCTAssertEqual(layout?["icon-anchor"] as? String, "bottom-left")
        let offset = layout?["icon-offset"] as? [Double]
        XCTAssertEqual(offset, [AppConfig.signalNodeOffsetPoints.dx, AppConfig.signalNodeOffsetPoints.dy])
        // Левый край значка правее половины самого широкого значка «я»: машина
        // в центре перекрёстка его не накрывает.
        XCTAssertGreaterThanOrEqual(AppConfig.signalNodeOffsetPoints.dx, Double(CursorStyle.allCases
            .map(\.frameSize.width).max() ?? 0) / 2)
        XCTAssertEqual(layout?["icon-image"] as? String, EngineModernStyle.trafficLightImage)
    }

    func testApproachLightsStayWhereTheyWere() {
        let approach = EngineModernStyle.ownTrafficLight(layer("radar-signal-icon", minzoom: 16.5))
        XCTAssertEqual(approach["minzoom"] as? Double, 16.5)
        let layout = approach["layout"] as? [String: Any]
        XCTAssertNil(layout?["icon-offset"])
        XCTAssertNil(layout?["icon-anchor"])
    }
}
