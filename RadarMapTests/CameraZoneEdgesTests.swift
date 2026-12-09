//
//  CameraZoneEdgesTests.swift
//  RadarMapTests
//
//  Выражение смещения кромок зоны камеры (09.12) — вычисляется тем же
//  JSON, что уходит в движок: две стороны дают кромки по разные стороны оси,
//  и ни одна не ложится внутрь каймы и свечения линии маршрута — ни при
//  середине участка на оси (односторонняя дорога), ни при сдвиге на нашу
//  половину (двусторонняя).
//

import XCTest
@testable import RadarMap

final class CameraZoneEdgesTests: XCTestCase {

    /// Мини-вычислитель для операций выражения смещения.
    private func evaluate(_ node: Any, _ properties: [String: Double]) throws -> Double {
        if let number = node as? Double { return number }
        if let number = node as? Int { return Double(number) }
        let list = try XCTUnwrap(node as? [Any])
        let op = try XCTUnwrap(list.first as? String)
        let args = Array(list.dropFirst())
        switch op {
        case "get": return try XCTUnwrap(properties[try XCTUnwrap(args.first as? String)])
        case "*": return try args.reduce(1) { try $0 * evaluate($1, properties) }
        case "+": return try args.reduce(0) { try $0 + evaluate($1, properties) }
        case "-": return try evaluate(args[0], properties) - evaluate(args[1], properties)
        case "min": return try args.map { try evaluate($0, properties) }.min() ?? .nan
        case "max": return try args.map { try evaluate($0, properties) }.max() ?? .nan
        case "case":
            let condition = try XCTUnwrap(args[0] as? [Any])
            XCTAssertEqual(condition.first as? String, "<")
            let holds = try evaluate(condition[1], properties) < evaluate(condition[2], properties)
            return try evaluate(holds ? args[1] : args[2], properties)
        default:
            XCTFail("неизвестная операция \(op)")
            return .nan
        }
    }

    /// Значение ступени `zoom` выражения interpolate.
    private func offset(zoom: Double, side: Double, o: Double, w: Double, routeScale: Double = 1) throws -> Double {
        let expression = CameraZoneEdges.offsetExpression(routeScale: routeScale)
        XCTAssertEqual(expression.first as? String, "interpolate")
        let rest = Array(expression.dropFirst(3))
        let index = try XCTUnwrap(stride(from: 0, to: rest.count, by: 2).first { rest[$0] as? Double == zoom })
        return try evaluate(rest[index + 1], ["o": o, "w": w, "s": side])
    }

    /// Полуширина свечения линии маршрута на масштабе (оно шире каймы).
    private func glowHalf(zoom: Double, routeScale: Double = 1) -> Double {
        (EngineMapStyle.routeBodyWidth(zoom: zoom) + EngineMapStyle.routeGlowExtra) * routeScale / 2
    }

    func testEdgesAreOnOppositeSidesAndClearOfTheLine() throws {
        // Ташкент: точки на масштабе 0 для 1 м.
        let perMeter = 1 / CameraZone.metersPerPointAtZoomZero(latitude: 41.3)
        // Односторонняя 3 полосы: середина на оси; двусторонняя: наша половина
        // правее оси на четверть проезжей части; узкая — ширина меньше линии.
        let cases: [(o: Double, w: Double)] = [(0, 7.9 * perMeter), (2.6 * perMeter, 3.9 * perMeter),
                                               (0, 1.5 * perMeter), (3 * perMeter, 1 * perMeter)]
        for routeScale in [1.0, AppConfig.carPlayRouteWidthScale] {
            for zoom in CameraZoneEdges.zooms {
                for (o, w) in cases {
                    let left = try offset(zoom: zoom, side: -1, o: o, w: w, routeScale: routeScale)
                    let right = try offset(zoom: zoom, side: 1, o: o, w: w, routeScale: routeScale)
                    XCTAssertLessThan(left, 0, "z\(zoom) o=\(o): левая кромка слева от оси")
                    XCTAssertGreaterThan(right, 0, "z\(zoom) o=\(o): правая кромка справа от оси")
                    // Внутренний край кромки — за свечением.
                    let clear = glowHalf(zoom: zoom, routeScale: routeScale)
                        + CameraZoneEdges.edgeWidth(zoom: zoom, routeScale: routeScale) / 2
                    XCTAssertGreaterThan(-left, clear, "z\(zoom) o=\(o) ×\(routeScale): левая кромка в свечении")
                    XCTAssertGreaterThan(right, clear, "z\(zoom) o=\(o) ×\(routeScale): правая кромка в свечении")
                }
            }
        }
    }

    /// Широкий участок — кромки по его краям, а не у линии.
    func testWideZoneEdgesFollowItsSides() throws {
        let zoom = 19.0
        let scale = pow(2, zoom)
        let o = 3 / scale, w = 60 / scale
        XCTAssertEqual(try offset(zoom: zoom, side: -1, o: o, w: w), 3 - 30, accuracy: 1e-9)
        XCTAssertEqual(try offset(zoom: zoom, side: 1, o: o, w: w), 3 + 30, accuracy: 1e-9)
    }

    func testEdgeWidthMatchesTheStyleStops() {
        let points = AppConfig.cameraZoneEdgePoints
        XCTAssertEqual(CameraZoneEdges.edgeWidth(zoom: 15, routeScale: 1), points.z15)
        XCTAssertEqual(CameraZoneEdges.edgeWidth(zoom: 17, routeScale: 2), points.z17 * 2)
        XCTAssertEqual(CameraZoneEdges.edgeWidth(zoom: 22, routeScale: 1), points.z20)
        let width = CameraZoneEdges.widthExpression(routeScale: 1)
        XCTAssertEqual(width[4] as? Double, points.z15)
    }
}
