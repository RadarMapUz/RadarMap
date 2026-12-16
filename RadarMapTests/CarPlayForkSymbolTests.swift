//
//  CarPlayForkSymbolTests.swift
//  RadarMapTests
//
//  Развилка в машине (план 16.12, 7.1): значок манёвра — тот же рисунок, что
//  на телефоне (ForkGlyphShape), растр одного цвета под фон карточки; левая и
//  правая — зеркальны, обычный поворот — по-прежнему стрелка.
//

import CarPlay
import XCTest
@testable import RadarMap

final class CarPlayForkSymbolTests: XCTestCase {

    private func fork(_ kind: ManeuverKind) -> RouteStep {
        RouteStep(distanceAlong: 500, text: "держитесь правее на улицу Беруни", icon: "arrow.up.right",
                  kind: kind, shortText: "держитесь правее",
                  junction: JunctionInset.Facts(type: "fork", node: nil, roads: 4))
    }

    func testForkCardCarriesTheForkGlyph() throws {
        let card = CarPlayGuidance.card(for: fork(.slightRight), carDark: true, metadata: false)
        let image = try XCTUnwrap(card.maneuver.symbolImage)
        let expected = CarPlayGuidance.forkSymbol(side: .right, pointSize: 34, onDark: CarPlayGuidance.whiteArrow(
            on: CarPlayGuidance.cardColor, dark: true))
        // CPManeuver отдаёт картинку в масштабе экрана (Catalyst @2x), а не @3x отрисовки — сравниваем пиксели.
        XCTAssertEqual(Self.pixelSize(image), Self.pixelSize(expected), "квадрат развилки, а не стрелка «↗»")
        XCTAssertEqual(try XCTUnwrap(Self.alpha(image)), try XCTUnwrap(Self.alpha(expected)))
        XCTAssertNotNil(card.maneuver.dashboardSymbolImage)
        XCTAssertNotNil(card.maneuver.notificationSymbolImage)
    }

    func testOrdinaryTurnKeepsTheArrow() throws {
        let turn = RouteStep(distanceAlong: 500, text: "поверните направо", icon: "arrow.turn.up.right", kind: .right)
        let image = try XCTUnwrap(CarPlayGuidance.maneuverSymbol(turn, pointSize: 34, onDark: true))
        let arrow = try XCTUnwrap(CarPlayGuidance.symbol("arrow.turn.up.right", pointSize: 34, onDark: true))
        XCTAssertEqual(image.size, arrow.size)
        // Развилка без стороны (прямо) — тоже стрелка: ветку не выбрать.
        let straight = try XCTUnwrap(CarPlayGuidance.maneuverSymbol(fork(.straight), pointSize: 34, onDark: true))
        XCTAssertEqual(straight.size, try XCTUnwrap(CarPlayGuidance.symbol("arrow.up.right", pointSize: 34,
                                                                              onDark: true)).size)
    }

    func testLeftAndRightForksAreMirrored() throws {
        let left = try XCTUnwrap(Self.alpha(CarPlayGuidance.forkSymbol(side: .left, pointSize: 34, onDark: true)))
        let right = try XCTUnwrap(Self.alpha(CarPlayGuidance.forkSymbol(side: .right, pointSize: 34, onDark: true)))
        XCTAssertEqual(left.width, right.width)
        var worst = 0
        for y in 0..<left.height {
            for x in 0..<left.width {
                let a = Int(left.pixels[y * left.width + x])
                let b = Int(right.pixels[y * right.width + (right.width - 1 - x)])
                worst = max(worst, abs(a - b))
            }
        }
        XCTAssertLessThanOrEqual(worst, 8, "развилки зеркальны")
        XCTAssertNotEqual(left.pixels, right.pixels, "наша ветка — с нужной стороны")
    }

    func testForkColourFollowsTheBackground() {
        for onDark in [false, true] {
            let image = CarPlayGuidance.forkSymbol(side: .left, pointSize: 34, onDark: onDark)
            let ink = Self.inkBrightness(image) ?? -1
            if onDark {
                XCTAssertGreaterThan(ink, 0.8, "на тёмной карточке — светлая развилка")
            } else {
                XCTAssertLessThan(ink, 0.2, "на светлой карточке — тёмная развилка")
            }
        }
    }

    // MARK: - Пиксели

    private struct Alpha: Equatable {
        let width: Int
        let height: Int
        let pixels: [UInt8]
    }

    private static func pixelSize(_ image: UIImage) -> CGSize {
        CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
    }

    private static func rgba(_ image: UIImage?) -> (width: Int, height: Int, pixels: [UInt8])? {
        guard let cg = image?.cgImage else { return nil }
        let width = cg.width, height = cg.height
        var pixels = [UInt8](repeating: 0, count: width * height * 4)
        guard let context = CGContext(data: &pixels, width: width, height: height, bitsPerComponent: 8,
                                      bytesPerRow: width * 4, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        context.draw(cg, in: CGRect(x: 0, y: 0, width: width, height: height))
        return (width, height, pixels)
    }

    private static func alpha(_ image: UIImage?) -> Alpha? {
        guard let raw = rgba(image) else { return nil }
        let alphas = stride(from: 3, to: raw.pixels.count, by: 4).map { raw.pixels[$0] }
        return Alpha(width: raw.width, height: raw.height, pixels: alphas)
    }

    /// Средняя яркость непрозрачных пикселей (0 — чёрный, 1 — белый).
    private static func inkBrightness(_ image: UIImage?) -> Double? {
        guard let raw = rgba(image) else { return nil }
        var sum = 0.0, count = 0.0
        for i in stride(from: 0, to: raw.pixels.count, by: 4) where raw.pixels[i + 3] > 200 {
            let alpha = Double(raw.pixels[i + 3])
            sum += (Double(raw.pixels[i]) + Double(raw.pixels[i + 1]) + Double(raw.pixels[i + 2])) / 3 / alpha
            count += 1
        }
        return count > 0 ? sum / count : nil
    }
}
