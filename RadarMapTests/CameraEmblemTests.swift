//
//  CameraEmblemTests.swift
//  RadarMapTests
//
//  Значок камеры вне карты — то же правило, что на карте (владелец 09.12,
//  «Да, везде»): HUD, экран оповещения, баннер CarPlay, полоса хода
//  маршрута, Live Activity, виджеты и часы. Камеры из базы — в цвете своего
//  типа, тренога и передвижной радар — янтарный ромб свежей отметки и
//  графитовый погасшей, тревога — красный;
//  глиф читается на каждой заливке, значок виден на каждой подложке, а ромб
//  отличается от круга силуэтом, а не оттенком.
//

import XCTest
import SwiftUI
import UIKit
@testable import RadarMap

final class CameraEmblemTests: XCTestCase {

    private let kinds: [CameraType] = [.stationaryCamera, .stationaryRadar, .intelligentRadar,
                                       .mobileRadar, .tripod, .dpsPost, .accident, .other("x")]

    /// Глиф на заливке — ≥ 4,5:1 в каждом состоянии.
    func testGlyphIsReadableOnEveryFill() {
        for kind in kinds {
            for alert in [false, true] {
                for active in [false, true] {
                    let fill = CameraEmblem.fill(kind.glyph, alert: alert, active: active)
                    let ink = CameraEmblem.ink(kind.glyph, alert: alert, active: active)
                    XCTAssertGreaterThanOrEqual(contrast(ink, fill), 4.5,
                                                "\(kind.symbolName) тревога \(alert) свежая \(active)")
                }
            }
        }
    }

    /// Значок виден на каждой подложке, где он живёт: на светлой (HUD и
    /// баннер CarPlay днём, панели) — заливкой ≥ 3:1 (янтарь свежей отметки —
    /// тёмным кантом), на тёмной (окно тревоги, баннер CarPlay ночью, Live
    /// Activity, часы) — белым кантом или самой заливкой.
    func testCoinStandsOutOnEverySurface() {
        let light: [(String, UInt32)] = [("белая панель", 0xFFFFFF), ("фон дня", WidgetPalette.quiet.light),
                                         ("карточка дня", WidgetPalette.surface.light), ("баннер днём", 0xF2F2F7)]
        let dark: [(String, UInt32)] = [("окно тревоги", WidgetPalette.alertSurface), ("Live Activity", 0x000000),
                                        ("часы", 0x000000), ("баннер ночью", 0x1C1C1E),
                                        ("карточка ночи", WidgetPalette.surface.dark)]
        for kind in kinds {
            for alert in [false, true] {
                for active in [false, true] {
                    let fill = CameraEmblem.fill(kind.glyph, alert: alert, active: active)
                    let rim = CameraEmblem.rim(kind.glyph, alert: alert, active: active)
                    let look = "\(kind.symbolName) тревога \(alert) свежая \(active)"
                    for (name, surface) in light + dark {
                        XCTAssertGreaterThanOrEqual(max(contrast(fill, surface), contrast(rim, surface)), 3,
                                                    "\(look) на «\(name)»")
                    }
                }
                XCTAssertEqual(CameraEmblem.rim(kind.glyph, alert: alert), 0xFFFFFF, "\(kind.symbolName): кант белый")
                XCTAssertEqual(CameraCoin.defaultRim.components?.prefix(3).map { $0 } ?? [], [1, 1, 1],
                               "\(kind.symbolName): кант белый")
            }
        }
    }

    /// Владелец, 09.12: камеры из базы — яркие, в цвете своего типа, и вне
    /// карты; тренога и передвижной радар — графит; тревога — красный.
    func testDatabaseCamerasAreBrightAndLiveMarksGraphite() {
        for kind in kinds {
            let calm = CameraEmblem.fill(kind.glyph, alert: false)
            if kind.glyph.isLiveMark {
                XCTAssertEqual(calm, CameraGlyph.tripod.fillRGB, kind.symbolName)
                XCTAssertEqual(calm, MapIconColors.live)
            } else {
                XCTAssertEqual(calm, kind.glyph.fillRGB, kind.symbolName)
                if CameraMarkerLook.figure(kind.glyph) == .pin {
                    XCTAssertEqual(calm, CameraMarkerLook.pinFill(kind.glyph), "\(kind.symbolName): как на карте")
                }
                XCTAssertGreaterThanOrEqual(distance(calm, CameraGlyph.tripod.fillRGB), 80, "\(kind.symbolName) ≈ графит")
            }
            XCTAssertEqual(CameraEmblem.ink(kind.glyph, alert: false), 0xFFFFFF)
            XCTAssertEqual(CameraEmblem.fill(kind.glyph, alert: true),
                           kind.glyph == .accident ? CameraGlyph.accident.fillRGB : CameraEmblem.alertRGB)
            XCTAssertEqual(CameraEmblem.ink(kind.glyph, alert: true), 0xFFFFFF)
        }
        for kind in [CameraType.stationaryCamera, .stationaryRadar, .intelligentRadar] {
            XCTAssertEqual(CameraEmblem.fill(kind.glyph, alert: false), CameraGlyph.camera.fillRGB, "один облик камер")
        }
    }

    /// Владелец, 09.12: «если кто-то указал — активная, цветная; потом
    /// становится серой, гаснет, но остаётся» — и вне карты. Свежая отметка —
    /// янтарь с тёмным глифом и тёмным кантом, погасшая — графит, тревога —
    /// красная при любой свежести; у камер из базы свежести нет.
    func testFreshLiveMarkIsAmberOutsideTheMap() {
        for kind in kinds {
            let active = CameraEmblem.fill(kind.glyph, alert: false, active: true)
            if kind.glyph.isLiveMark {
                XCTAssertEqual(active, CameraEmblem.liveActiveRGB, kind.symbolName)
                XCTAssertEqual(CameraEmblem.ink(kind.glyph, alert: false, active: true), CameraEmblem.liveActiveInk)
                XCTAssertEqual(CameraEmblem.rim(kind.glyph, alert: false, active: true), CameraEmblem.liveActiveInk)
                XCTAssertEqual(CameraEmblem.fill(kind.glyph, alert: false), MapIconColors.live, "погасшая — графит")
                XCTAssertGreaterThanOrEqual(distance(active, MapIconColors.live), 80, "янтарь ≈ графит")
                XCTAssertEqual(CameraEmblem.bareInk(kind.glyph, alert: false, active: true), CameraEmblem.liveActiveRGB)
            } else {
                XCTAssertEqual(active, CameraEmblem.fill(kind.glyph, alert: false), "\(kind.symbolName): без свежести")
                XCTAssertEqual(CameraEmblem.rim(kind.glyph, alert: false, active: true), 0xFFFFFF)
            }
            XCTAssertEqual(CameraEmblem.fill(kind.glyph, alert: true, active: true), CameraEmblem.fill(kind.glyph, alert: true),
                           "\(kind.symbolName): тревога главнее свежести")
            XCTAssertEqual(CameraEmblem.rim(kind.glyph, alert: true, active: true), 0xFFFFFF)
            XCTAssertEqual(CameraEmblem.bareInk(kind.glyph, alert: true, active: true), WidgetPalette.danger.dark)
        }
        // Остров вдали: цвет там — уровень, и свежая тренога остаётся светлым графитом.
        XCTAssertEqual(CameraEmblem.islandInk(.tripod), CameraEmblem.graphiteBare)
        XCTAssertGreaterThanOrEqual(contrast(CameraEmblem.liveActiveRGB, 0x000000), 3, "янтарь на чёрном острове")
    }

    /// Theme в приложении — те же числа: `tint`, `glyphTint`, `alertTint`.
    func testThemeFollowsTheEmblem() {
        for kind in kinds {
            for style in [UIUserInterfaceStyle.light, .dark] {
                XCTAssertEqual(hex(kind.tint, style), CameraEmblem.fill(kind.glyph, alert: false))
            }
            XCTAssertEqual(hex(kind.glyphTint, .light), CameraEmblem.ink(kind.glyph, alert: false))
            XCTAssertEqual(hex(kind.alertTint, .light), CameraEmblem.fill(kind.glyph, alert: true))
            XCTAssertEqual(hex(kind.alertGlyphTint, .light), CameraEmblem.ink(kind.glyph, alert: true))
        }
        // «Радар здесь» и выбор отметки — облик передвижного радара и треноги.
        XCTAssertEqual(hex(ReportKind.radar.tint, .light), MapIconColors.live)
        XCTAssertEqual(hex(ReportKind.tripod.tint, .light), MapIconColors.live)
        XCTAssertEqual(ReportKind.tripod.cameraGlyph, .tripod)
        XCTAssertEqual(ReportKind.radar.cameraGlyph, .mobileRadar)
    }

    /// Глиф без основы на чёрном острове Dynamic Island виден (≥ 3:1, это
    /// значок, а не текст) и в тревоге красный.
    func testBareGlyphIsVisibleOnTheIsland() {
        for kind in kinds {
            for alert in [false, true] {
                let ink = CameraEmblem.bareInk(kind.glyph, alert: alert)
                XCTAssertGreaterThanOrEqual(contrast(ink, 0x000000), 3, "\(kind.symbolName) тревога \(alert)")
            }
            XCTAssertEqual(CameraEmblem.bareInk(kind.glyph, alert: true), WidgetPalette.danger.dark)
        }
        XCTAssertEqual(CameraEmblem.bareInk(.tripod, alert: false), CameraEmblem.graphiteBare, "тренога — светлый графит")
        XCTAssertEqual(CameraEmblem.bareInk(.camera, alert: false), CameraGlyph.camera.fillRGB, "камера — свой красный")
    }

    /// Ромб отличается от круга силуэтом: угол, который круг заливает, ромб
    /// оставляет пустым, а вершина ромба выходит за круг. Тренога рядом с
    /// камерой — другая фигура, а не другой оттенок (дейтеранопия, боковое
    /// зрение).
    func testTripodIsADiamondAndCameraIsACircle() throws {
        let side: CGFloat = 40
        let camera = try silhouette(.camera, side: side)
        let tripod = try silhouette(.tripod, side: side)
        let radar = try silhouette(.mobileRadar, side: side)
        // Точки — в долях стороны от центра рамки.
        let corner = (0.33, 0.33), tip = (0.0, -0.52)
        XCTAssertTrue(camera.filled(corner), "круг заливает угол")
        XCTAssertFalse(camera.filled(tip), "круг не доходит до вершины")
        for (name, mask) in [("тренога", tripod), ("радар", radar)] {
            XCTAssertFalse(mask.filled(corner), "\(name): ромб не заливает угол")
            XCTAssertTrue(mask.filled(tip), "\(name): у ромба есть вершина")
        }
    }

    /// Ромб не мельче круга той же рамки: при равной ширине его площадь вдвое
    /// меньше, и тренога рядом с камерой читалась бы мелкой точкой.
    func testDiamondIsNotSmallerThanTheCoin() throws {
        let side: CGFloat = 40
        let camera = try silhouette(.camera, side: side)
        let tripod = try silhouette(.tripod, side: side)
        XCTAssertGreaterThanOrEqual(Double(tripod.count) / Double(camera.count), 0.85)
        XCTAssertGreaterThan(CameraCoin.overflow(.tripod, side: side), 0)
        XCTAssertEqual(CameraCoin.overflow(.camera, side: side), 0)
    }

    /// Остров Dynamic Island: вдали цвет — единственный носитель уровня
    /// (ближе — янтарь, у камеры — красный), поэтому камера и ДТП вдали — не
    /// красные, а нейтральный светлый тон; пост и «прочее» — цвет типа,
    /// тренога — светлый графит. Всё ≥ 3:1 на чёрном.
    func testIslandFarInkIsNeutralForRedTypes() {
        for kind in kinds {
            let ink = CameraEmblem.islandInk(kind.glyph)
            XCTAssertGreaterThanOrEqual(contrast(ink, 0x000000), 3, kind.symbolName)
            if kind.glyph == .camera || kind.glyph == .accident {
                for level in [WidgetPalette.danger.dark, WidgetPalette.dangerFill.dark, WidgetPalette.warning.dark,
                              CameraGlyph.camera.fillRGB] {
                    XCTAssertGreaterThanOrEqual(distance(ink, level), 80, "\(kind.symbolName) вдали ≈ цвет уровня")
                }
            } else {
                XCTAssertEqual(ink, CameraEmblem.bareInk(kind.glyph, alert: false), kind.symbolName)
            }
        }
    }

    /// Угловая компликация часов рисует голый глиф на чёрном: ≥ 3:1 у
    /// каждого типа (графит треноги и фиолетовый поста там не видны сами).
    func testWatchCornerGlyphIsVisibleOnBlack() {
        for kind in kinds {
            XCTAssertGreaterThanOrEqual(contrast(WidgetPalette.cameraBare(symbol: kind.symbolName), 0x000000), 3,
                                        kind.symbolName)
        }
        XCTAssertLessThan(contrast(CameraGlyph.tripod.fillRGB, 0x000000), 3, "поэтому и нужна светлая пара")
    }

    /// Окно тревоги тёмное: отметка водителей в нём — в облике тревоги
    /// (ApproachAlertView, alert: true), как на карте и в баннере CarPlay;
    /// графит треноги на графите окна не виден.
    func testDriverMarkOnTheAlertWindowUsesTheAlertLook() throws {
        let surface = WidgetPalette.alertSurface
        for kind in [CameraType.tripod, .mobileRadar] {
            XCTAssertGreaterThanOrEqual(contrast(CameraEmblem.fill(kind.glyph, alert: true), surface), 3, kind.symbolName)
            XCTAssertLessThan(contrast(CameraEmblem.fill(kind.glyph, alert: false), surface), 3, kind.symbolName)
        }
        let source = try String(contentsOfFile: Self.repo + "/RadarMap/Features/Map/ApproachAlertView.swift", encoding: .utf8)
        XCTAssertTrue(source.contains("CameraIcon(kind: camera.kind, side: side, dashedRim: true, alert: true)"),
                      "неподтверждённая отметка в окне тревоги — облик тревоги")
    }

    private static let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().path

    // MARK: - Помощники

    private struct Mask {
        let bits: [Bool]
        let width: Int
        let scale: CGFloat
        let side: CGFloat
        var count: Int { bits.filter { $0 }.count }

        func filled(_ point: (Double, Double)) -> Bool {
            let centre = Double(width) / 2
            let x = Int(centre + point.0 * Double(side * scale))
            let y = Int(centre + point.1 * Double(side * scale))
            // Холст круга — ровно его рамка: точка за ней не залита.
            guard (0..<width).contains(x), (0..<width).contains(y) else { return false }
            return bits[y * width + x]
        }
    }

    /// Силуэт основы (всё одного цвета) в @3x.
    private func silhouette(_ glyph: CameraGlyph, side: CGFloat) throws -> Mask {
        let scale: CGFloat = 3
        let image = CameraIconArt.image(glyph, side: side, fill: 0xFF0000, ink: 0xFF0000, rim: 0xFF0000,
                                        shadow: false, scale: scale)
        let cg = try XCTUnwrap(image.cgImage)
        let w = cg.width, h = cg.height
        XCTAssertEqual(w, h)
        var data = [UInt8](repeating: 0, count: w * h * 4)
        let context = try XCTUnwrap(CGContext(data: &data, width: w, height: h, bitsPerComponent: 8,
                                              bytesPerRow: w * 4, space: CGColorSpaceCreateDeviceRGB(),
                                              bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        context.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        let bits = (0..<(w * h)).map { data[$0 * 4 + 3] > 128 }
        return Mask(bits: bits, width: w, scale: scale, side: side)
    }

    private func luminance(_ hex: UInt32) -> Double {
        func channel(_ v: UInt32) -> Double {
            let c = Double(v) / 255
            return c <= 0.03928 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel((hex >> 16) & 0xFF) + 0.7152 * channel((hex >> 8) & 0xFF) + 0.0722 * channel(hex & 0xFF)
    }

    private func contrast(_ a: UInt32, _ b: UInt32) -> Double {
        let la = luminance(a), lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /// Евклидово расстояние в RGB (0…441).
    private func distance(_ a: UInt32, _ b: UInt32) -> Double {
        let d = [16, 8, 0].map { Double(Int((a >> $0) & 0xFF) - Int((b >> $0) & 0xFF)) }
        return (d.map { $0 * $0 }.reduce(0, +)).squareRoot()
    }

    private func hex(_ colour: Color, _ style: UIUserInterfaceStyle) -> UInt32 {
        let ui = UIColor(colour).resolvedColor(with: UITraitCollection(userInterfaceStyle: style))
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        ui.getRed(&r, green: &g, blue: &b, alpha: &a)
        return UInt32((r * 255).rounded()) << 16 | UInt32((g * 255).rounded()) << 8 | UInt32((b * 255).rounded())
    }
}
