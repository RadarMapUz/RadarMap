//
//  DrivePitchTests.swift
//  RadarMapTests
//
//  Значок «я» под наклоном карты (25.D). Наклон самой камеры поездки с
//  09.12 — один угол (AppConfig.driveFollowPitchDegrees), его проверяет
//  DriveCameraTests.
//

import QuartzCore
import XCTest
@testable import RadarMap

/// Значок «я» под наклоном (25.D): сверху — прежний плоский поворот; под
/// наклоном — ложится на дорогу долей наклона, с перспективой, чуть крупнее.
final class CursorTiltTests: XCTestCase {

    @MainActor func testTopDownIsThePlainRotation() {
        let t = EngineMapView.Coordinator.cursorTransform(angle: 0.7, pitchDegrees: 0)
        XCTAssertTrue(CATransform3DEqualToTransform(t, CATransform3DMakeRotation(0.7, 0, 0, 1)))
    }

    @MainActor func testPitchedCursorLeansBackWithPerspective() {
        let t = EngineMapView.Coordinator.cursorTransform(angle: 0, pitchDegrees: AppConfig.engineMapPitchDegrees)
        XCTAssertLessThan(t.m34, 0, "перспектива есть")
        // Нос (верх значка) уходит вдаль: точка (0, -10) после преобразования ближе к центру.
        let w = -10 * t.m24 + t.m44
        let y = (-10 * t.m22 + t.m42) / w
        XCTAssertGreaterThan(y, -10 * (1 + AppConfig.engineCursorPitchGrow), "нос не вырос")
        XCTAssertLessThan(abs(y), 10 * (1 + AppConfig.engineCursorPitchGrow))
        // Не блин: высота значка — не меньше 80 % (наклон — доля, а не весь).
        XCTAssertGreaterThan(abs(y) / 10, 0.8)
    }

    func testTiltIsAShareNotTheWholePitch() {
        XCTAssertGreaterThan(AppConfig.engineCursorTiltShare, 0)
        XCTAssertLessThanOrEqual(AppConfig.engineCursorTiltShare, 0.6)
        XCTAssertLessThanOrEqual(AppConfig.engineCursorPitchGrow, 0.2)
    }
}
