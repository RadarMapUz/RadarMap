//
//  HorizonHazeTests.swift
//  RadarMapTests
//
//  Дымка у горизонта (29.F): плоская карта — без неё, сила растёт с
//  наклоном плавно, у края не глухая, к низу — прозрачная.
//

import XCTest
@testable import RadarMap

final class HorizonHazeTests: XCTestCase {

    func testFlatMapHasNoHaze() {
        XCTAssertEqual(HorizonHaze.look(pitchDegrees: 0).opacity, 0)
        XCTAssertEqual(HorizonHaze.look(pitchDegrees: AppConfig.hazeStartPitch).opacity, 0)
    }

    func testHazeGrowsMonotonicallyWithPitch() {
        var last = HorizonHaze.look(pitchDegrees: 0)
        for pitch in stride(from: 0.0, through: 60, by: 1) {
            let look = HorizonHaze.look(pitchDegrees: pitch)
            XCTAssertGreaterThanOrEqual(look.opacity, last.opacity)
            XCTAssertGreaterThanOrEqual(look.heightShare, last.heightShare)
            XCTAssertLessThanOrEqual(look.opacity, 1)
            last = look
        }
        XCTAssertEqual(HorizonHaze.look(pitchDegrees: AppConfig.engineMapPitchDegrees).opacity, 1)
        XCTAssertLessThanOrEqual(last.heightShare, AppConfig.hazeMaxHeightShare)
    }

    func testStopsFadeDownAndNeverOpaque() {
        for daylight in [true, false] {
            for drive3D in [false, true] {
                let stops = HorizonHaze.stops(daylight: daylight, drive3D: drive3D)
                XCTAssertEqual(stops.first?.at, 0)
                XCTAssertEqual(stops.last?.at, 1)
                XCTAssertEqual(stops.last?.alpha, 0, "к низу дымка прозрачна — шва нет")
                XCTAssertLessThan(stops.first?.alpha ?? 1, 0.9, "у края не глухая стена")
                XCTAssertEqual(stops.map(\.at), stops.map(\.at).sorted())
                XCTAssertEqual(stops.map(\.alpha), stops.map(\.alpha).sorted(by: >), "плотность только убывает")
                // К середине дымки — не плотнее половины: камера у верха кадра видна.
                let middle = stops.first { $0.at >= 0.5 }
                XCTAssertLessThanOrEqual(middle?.alpha ?? 1, 0.5)
            }
        }
    }

    func testDrive3DHazeFadesIntoItsGround() {
        // План 29.11, 5.4: у земли дымка 3D — цвета её фона, без шва.
        XCTAssertEqual(HorizonHaze.stops(daylight: true, drive3D: true).last?.rgb, HorizonHaze.drive3DGround.day)
        XCTAssertEqual(HorizonHaze.stops(daylight: false, drive3D: true).last?.rgb, HorizonHaze.drive3DGround.night)
        XCTAssertEqual(HorizonHaze.stops(daylight: true), HorizonHaze.stops(daylight: true, drive3D: false))
        // Ступени между воздухом и землёй — смесь, а не зашитый под вариант цвет.
        let day = HorizonHaze.stops(daylight: true, drive3D: true)
        XCTAssertEqual(day[2].rgb, HorizonHaze.mix(day[0].rgb, HorizonHaze.drive3DGround.day, 0.8))
        XCTAssertEqual(HorizonHaze.mix(0x000000, 0xFFFFFF, 0), 0x000000)
        XCTAssertEqual(HorizonHaze.mix(0x000000, 0xFFFFFF, 1), 0xFFFFFF)
    }
}
