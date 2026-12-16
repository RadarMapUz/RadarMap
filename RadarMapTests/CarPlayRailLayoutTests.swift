//
//  CarPlayRailLayoutTests.swift
//  RadarMapTests
//
//  Полоса пути на экране машины (этап Б плана 16.12, CarPlaySurface.carRail):
//  на любом окне от 382 до 1920 pt она не ложится ни на кнопки карты, ни на
//  док, не выходит за безопасную зону — а на обычных экранах машины она есть.
//

import XCTest
@testable import RadarMap

final class CarPlayRailLayoutTests: XCTestCase {

    private let hudInset = 12.0
    private let buttonGap = 8.0

    private func rail(width: Double, height: Double, safeTop: Double = 0, safeBottom: Double = 0,
                      safeTrailing: Double = 0, buttons: Double = 68) -> CarPlaySurface.CarRail? {
        CarPlaySurface.carRail(windowWidth: width, windowHeight: height, safeTop: safeTop, safeBottom: safeBottom,
                               safeTrailing: safeTrailing, buttonsTrailing: buttons, hudInset: hudInset,
                               buttonGap: buttonGap)
    }

    func testRailNeverTouchesButtonsDockOrSafeArea() {
        var checked = 0
        for width in Array(stride(from: 382.0, to: 1920, by: 10)) + [1920] {
            for height in [300.0, 382, 480, 720, 1080] {
                for buttons in [0.0, 60, 68, 76, 120] {
                    for (safeTop, safeBottom, safeTrailing) in [(0.0, 0.0, 0.0), (44, 0, 0), (0, 20, 40), (60, 24, 76)] {
                        let name = "\(Int(width))×\(Int(height)), кнопки \(Int(buttons)), зона \(safeTop)/\(safeBottom)/\(safeTrailing)"
                        guard let r = rail(width: width, height: height, safeTop: safeTop, safeBottom: safeBottom,
                                           safeTrailing: safeTrailing, buttons: buttons) else { continue }
                        checked += 1
                        // Колонка кнопок карты — на всю высоту правого края.
                        XCTAssertLessThanOrEqual(r.maxX, width - buttons - buttonGap + 1e-9, "кнопки: \(name)")
                        XCTAssertLessThanOrEqual(r.maxX, width - safeTrailing - hudInset + 1e-9, "зона справа: \(name)")
                        XCTAssertGreaterThanOrEqual(r.minX, 0, name)
                        XCTAssertGreaterThanOrEqual(r.minY, safeTop + hudInset - 1e-9, "бар: \(name)")
                        // Док — по всей своей высоте у правого края, над полем HUD.
                        let dockTop = height - safeBottom - hudInset - Double(AppConfig.carPlayDockHeight)
                        XCTAssertLessThanOrEqual(r.maxY, dockTop - buttonGap + 1e-9, "док: \(name)")
                        XCTAssertGreaterThanOrEqual(r.height, AppConfig.carPlayRailMinHeight, name)
                    }
                }
            }
        }
        XCTAssertGreaterThan(checked, 1000, "раскладка вообще ставила полосу")
    }

    func testRailSharesTheDockEdge() throws {
        // Правой кромкой полоса стоит над кромкой дока: та же колонка, что у
        // круга скорости (CarPlayOverlay.dockTrailingPadding).
        let r = try XCTUnwrap(rail(width: 800, height: 480, buttons: 68))
        XCTAssertEqual(r.maxX, 800 - 68 - buttonGap, accuracy: 1e-9)
        let wide = try XCTUnwrap(rail(width: 1920, height: 720, safeTrailing: 70, buttons: 0))
        XCTAssertEqual(wide.maxX, 1920 - 70 - hudInset, accuracy: 1e-9, "без кнопок — от безопасной зоны")
    }

    func testCommonCarScreensHaveTheRail() {
        for (width, height) in [(800.0, 480.0), (940, 471), (1000, 382), (1280, 720), (1920, 720), (382, 480)] {
            XCTAssertNotNil(rail(width: width, height: height, safeTop: 0, safeBottom: 0), "\(width)×\(height)")
        }
    }

    func testTooShortWindowHasNoRail() {
        // На такой высоте между баром и доком не различить ни пробку, ни камеру.
        XCTAssertNil(rail(width: 800, height: 240))
        XCTAssertNil(rail(width: 800, height: 382, safeTop: 120, safeBottom: 40))
    }
}
