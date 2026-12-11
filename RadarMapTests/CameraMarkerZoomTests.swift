//
//  CameraMarkerZoomTests.swift
//  RadarMapTests
//
//  Камера при приближении (план 09.12): на шве «точка → значок» ничего не
//  уменьшается, с шва камера из базы — диск с глифом (телефон и машина), с
//  z17 все значки телефона растут одним множителем, и тревога остаётся
//  крупнее всех.
//

import XCTest
@testable import RadarMap

final class CameraMarkerZoomTests: XCTestCase {

    private typealias Zoom = CameraMarkerZoom
    private typealias Look = CameraMarkerLook

    private let screens: [(name: String, markers: Double)] = [
        ("телефон", 1), ("экран машины", AppConfig.carPlayMarkerScale),
        ("плитка", AppConfig.carPlayDashboardMarkerScale),
    ]
    private let figures: [Look.Figure] = [.pin, .diamond, .triangle]
    private let tiers: [Look.Tier] = [.calm, .path, .alert]

    /// Стопы роста по возрастанию: шов < начало роста < конец.
    func testGrowthStopsAreOrdered() {
        XCTAssertLessThan(Zoom.seamZoom, Zoom.growFrom)
        XCTAssertLessThan(Zoom.growFrom, Zoom.growTo)
        XCTAssertGreaterThan(Zoom.growScale, 1)
    }

    /// Шов z14,5: обзорная точка камеры дорастает ровно до диска-растра с его
    /// кантом; точка яркая и на виде района — непрозрачная и с кантом (09.12).
    func testSeamMatchesTheDiscRaster() {
        let seam = Zoom.dot(calm: true, alert: false, atSeam: true)
        XCTAssertEqual(2 * (seam.radius + seam.stroke), Look.discSide, accuracy: 1e-9)
        XCTAssertEqual(seam.stroke, Look.discRimPoints)
        XCTAssertEqual(seam.opacity, 1)
        let overview = Zoom.dot(calm: true, alert: false, atSeam: false)
        XCTAssertEqual(overview.opacity, 1, "камера из базы не полупрозрачная и на виде района")
        XCTAssertGreaterThan(overview.stroke, 0, "кант держит точку на тёмном асфальте")
        let path = Zoom.dot(calm: false, alert: false, atSeam: false)
        XCTAssertGreaterThan(path.radius + path.stroke, overview.radius + overview.stroke, "на пути крупнее")
        XCTAssertEqual(Zoom.dotStrokeColor, "#FFFFFF")
    }

    /// При приближении ни один облик ни на одном экране не уменьшается.
    func testNothingShrinksWhileZoomingIn() {
        for screen in screens {
            for figure in figures {
                for tier in tiers {
                    var previous = 0.0
                    for step in 1_100...2_000 {
                        let zoom = Double(step) / 100
                        let side = Zoom.shownSide(figure, tier: tier, markers: screen.markers, zoom: zoom)
                        XCTAssertGreaterThanOrEqual(side, previous - 1e-9,
                                                    "\(screen.name) \(figure) \(tier) уменьшился на z\(zoom)")
                        previous = side
                    }
                }
            }
        }
    }

    /// Камера вне пути — диск с глифом с самого шва на каждом экране: камера в
    /// центре перекрёстка больше не точка (09.12).
    func testCalmIsADiscFromTheSeam() {
        for screen in screens {
            for zoom in [Zoom.seamZoom, 15, 15.99, 16] {
                XCTAssertEqual(Zoom.shownSide(.pin, tier: .calm, markers: screen.markers, zoom: zoom),
                               Look.shownSide(.pin, tier: .calm, markers: screen.markers), accuracy: 1e-9,
                               "\(screen.name) z\(zoom)")
            }
        }
        XCTAssertEqual(Zoom.shownSide(.pin, tier: .path, markers: 1, zoom: 16), Look.pinSide, accuracy: 1e-9,
                       "булавка на пути не меняется")
    }

    /// Ниже шва точки ярусов не меняются местами: на пути и в тревоге — не
    /// мельче спокойной на любом экране и зуме.
    func testOverviewDotsKeepTheTierOrder() {
        for screen in screens {
            for step in 1_100..<1_450 {
                let zoom = Double(step) / 100
                let calm = Zoom.shownSide(.pin, tier: .calm, markers: screen.markers, zoom: zoom)
                let path = Zoom.shownSide(.pin, tier: .path, markers: screen.markers, zoom: zoom)
                let alert = Zoom.shownSide(.pin, tier: .alert, markers: screen.markers, zoom: zoom)
                XCTAssertGreaterThan(path, calm, "\(screen.name) z\(zoom)")
                XCTAssertGreaterThan(alert, path, "\(screen.name) z\(zoom)")
            }
        }
    }

    /// Телефон: с z17 — рост до ×1,15 к z18,5, всем одним множителем. Машина
    /// не растёт: её ореол — константа, и булавка от него не отъезжает.
    func testEveryTierGrowsByTheSameFactor() {
        for screen in screens {
            let factor = Zoom.grows(markers: screen.markers) ? Zoom.growScale : 1
            XCTAssertEqual(Zoom.grows(markers: screen.markers), screen.markers >= 1, screen.name)
            for figure in figures {
                for tier in tiers {
                    let from = Zoom.shownSide(figure, tier: tier, markers: screen.markers, zoom: Zoom.growFrom)
                    let to = Zoom.shownSide(figure, tier: tier, markers: screen.markers, zoom: Zoom.growTo)
                    let beyond = Zoom.shownSide(figure, tier: tier, markers: screen.markers, zoom: 20)
                    XCTAssertEqual(to / from, factor, accuracy: 1e-9, "\(screen.name) \(figure) \(tier)")
                    XCTAssertEqual(beyond, to, accuracy: 1e-9, "выше z18,5 не растёт")
                }
            }
        }
    }

    /// Шов z14,5 без скачка ни вверх, ни вниз: спокойная точка на 14,49 — та
    /// же сторона, что растр на 14,5, на каждом экране.
    func testSeamIsSeamlessOnEveryScreen() {
        for screen in screens {
            let before = Zoom.shownSide(.pin, tier: .calm, markers: screen.markers, zoom: Zoom.seamZoom - 0.01)
            let at = Zoom.shownSide(.pin, tier: .calm, markers: screen.markers, zoom: Zoom.seamZoom)
            XCTAssertEqual(before, at, accuracy: 0.05, screen.name)
        }
    }

    /// Булавка на пути крупнее диска спокойной камеры хотя бы на
    /// carMarkerTierGapPoints на каждом экране и зуме, где есть диск.
    func testPathPinClearlyOutsizesTheCalmDisc() {
        XCTAssertGreaterThanOrEqual(AppConfig.carMarkerTierGapPoints, 2)
        for screen in screens {
            for step in Int(Zoom.seamZoom * 100)...2_000 {
                let zoom = Double(step) / 100
                let path = Zoom.shownSide(.pin, tier: .path, markers: screen.markers, zoom: zoom)
                let disc = Zoom.shownSide(.pin, tier: .calm, markers: screen.markers, zoom: zoom)
                XCTAssertGreaterThanOrEqual(path - disc, AppConfig.carMarkerTierGapPoints - 1e-9,
                                            "\(screen.name) z\(zoom): \(path) против \(disc)")
            }
        }
    }

    /// Ярусы на любом зуме значка: тревога крупнее «на пути», та не мельче
    /// спокойной, у булавки — строго крупнее диска.
    func testTiersKeepTheirOrderAtEveryZoom() {
        for screen in screens {
            for step in 1_450...2_000 {
                let zoom = Double(step) / 100
                for figure in figures {
                    let alert = Zoom.shownSide(figure, tier: .alert, markers: screen.markers, zoom: zoom)
                    let path = Zoom.shownSide(figure, tier: .path, markers: screen.markers, zoom: zoom)
                    let calm = Zoom.shownSide(figure, tier: .calm, markers: screen.markers, zoom: zoom)
                    XCTAssertGreaterThan(alert, path, "\(screen.name) \(figure) z\(zoom)")
                    XCTAssertGreaterThanOrEqual(path, calm, "\(screen.name) \(figure) z\(zoom)")
                }
                XCTAssertGreaterThan(Zoom.shownSide(.pin, tier: .path, markers: screen.markers, zoom: zoom),
                                     Zoom.shownSide(.pin, tier: .calm, markers: screen.markers, zoom: zoom))
            }
        }
    }

    /// Обзорная точка в машине: непрозрачная, кант машины, предел радиуса.
    func testCarOverviewDotKeepsItsLook() {
        for markers in [AppConfig.carPlayMarkerScale, AppConfig.carPlayDashboardMarkerScale] {
            for atSeam in [false, true] {
                let calm = Zoom.dot(calm: true, alert: false, atSeam: atSeam, markers: markers)
                XCTAssertEqual(calm.opacity, 1)
                XCTAssertEqual(calm.stroke, AppConfig.carCalmDotStrokePoints)
                XCTAssertGreaterThanOrEqual(calm.radius, AppConfig.carMarkerDotRadiusMinPoints)
            }
        }
    }

    // MARK: - Выражения стиля

    private func json(_ value: Any) -> String {
        let data = try? JSONSerialization.data(withJSONObject: ["v": value], options: [.sortedKeys])
        return data.flatMap { String(data: $0, encoding: .utf8) } ?? ""
    }

    /// Стопы interpolate/step по зуму — числа по возрастанию, иначе движок
    /// отвергает свойство и слой камер остаётся без размера.
    private func assertAscendingStops(_ expression: [Any], _ name: String) {
        // [interpolate, кривая, зум, z, v, …] и [step, зум, исходное, z, v, …] — стопы с индекса 3.
        guard ["interpolate", "step"].contains(expression.first as? String ?? "") else { return XCTFail(name) }
        let zooms = stride(from: 3, to: expression.count, by: 2).map { (expression[$0] as? Double) ?? .nan }
        XCTAssertFalse(zooms.contains { $0.isNaN }, "\(name): стоп не число")
        XCTAssertEqual(zooms, zooms.sorted(), name)
        XCTAssertEqual(Set(zooms).count, zooms.count, "\(name): повтор стопа")
    }

    func testExpressionStopsAscend() {
        for screen in screens {
            assertAscendingStops(Zoom.iconSize(grows: Zoom.grows(markers: screen.markers)), "icon-size \(screen.name)")
            assertAscendingStops(Zoom.dotRadius(markers: screen.markers), "radius \(screen.name)")
            assertAscendingStops(Zoom.dotStroke(markers: screen.markers), "stroke \(screen.name)")
            assertAscendingStops(Zoom.dotOpacity(markers: screen.markers), "opacity \(screen.name)")
        }
        assertAscendingStops(Zoom.badgeSize(), "badges")
        assertAscendingStops(Zoom.grownOffset(0, 1.4), "fresh offset")
        assertAscendingStops(Zoom.grown(Look.haloRadius), "halo")
        assertAscendingStops(Zoom.haloTranslate(lift: 20), "halo translate")
    }

    /// Телефонный стиль несёт ту же лестницу: значок с шва, рост, ореол растёт.
    func testPhoneStyleUsesTheLadder() throws {
        let layers = EngineMapStyle.markerLayers(label: "#000000", halo: "#FFFFFF")
        func layer(_ id: String) throws -> [String: Any] {
            try XCTUnwrap(layers.first { $0["id"] as? String == id }, id)
        }
        let icons = try XCTUnwrap(try layer("camera-icons")["layout"] as? [String: Any])
        XCTAssertEqual(json(icons["icon-image"] as Any), json(["get", "icon"]))
        XCTAssertEqual(json(icons["icon-size"] as Any), json(Zoom.iconSize()))
        // Порядок и раскладка — прежние (12.10): камера рисуется всегда и занимает место.
        XCTAssertEqual(icons["icon-allow-overlap"] as? Bool, true)
        XCTAssertEqual(icons["icon-ignore-placement"] as? Bool, false)
        let badges = try XCTUnwrap(try layer("camera-badges")["layout"] as? [String: Any])
        XCTAssertEqual(json(badges["icon-size"] as Any), json(Zoom.badgeSize()))
        let dot = try XCTUnwrap(try layer("camera-dot")["paint"] as? [String: Any])
        XCTAssertEqual(json(dot["circle-radius"] as Any), json(Zoom.dotRadius()))
        XCTAssertEqual(json(dot["circle-opacity"] as Any), json(Zoom.dotOpacity()))
        XCTAssertEqual(json(dot["circle-stroke-width"] as Any), json(Zoom.dotStroke()))
        XCTAssertEqual(dot["circle-stroke-color"] as? String, Zoom.dotStrokeColor)
        XCTAssertEqual(try layer("camera-dot")["maxzoom"] as? Double, Zoom.seamZoom)
        XCTAssertEqual(try layer("camera-icons")["minzoom"] as? Double, Zoom.seamZoom)
        let halo = try XCTUnwrap(try layer("camera-halo-pin")["paint"] as? [String: Any])
        XCTAssertEqual(json(halo["circle-radius"] as Any), json(Zoom.grown(Look.haloRadius)))
        // Подпись свежести растёт вместе со значком и не наезжает на ромб.
        let fresh = try XCTUnwrap(try layer("camera-fresh")["layout"] as? [String: Any])
        XCTAssertEqual(json(fresh["text-offset"] as Any), json(Zoom.grownOffset(0, 1.4)))
    }
}
