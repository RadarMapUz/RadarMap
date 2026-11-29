//
//  DriveFrameLineTests.swift
//  RadarMapTests
//
//  Строка «КАДР» — договор с tools/car_frames/check.py: тот же пример строки
//  разбирает tools/car_frames/test_check.py. Поменялся формат здесь — должен
//  поменяться и там.
//

import CoreGraphics
import XCTest
@testable import RadarMap

final class DriveFrameLineTests: XCTestCase {

    private func tileLine(shot: DriveFrameLine.Shot?) -> DriveFrameLine {
        DriveFrameLine(surface: "плитка", standing: false, maneuver: 118.4,
                       keep: .init(forward: 140.2, right: -3.6, anyDirection: false), also: 0,
                       targetZoom: 17.2, zoom: 17.1049, bias: 0, shot: shot)
    }

    private let shot = DriveFrameLine.Shot(
        scene: "city50", size: CGSize(width: 480, height: 400), daylight: true, speedKmh: 50.2,
        courseKnown: true, meY: 0.88, pitch: 45, ahead: 412.4, alertSide: nil, routeActive: true,
        line: true, ribbon: false, carAboveGauge: false,
        me: DriveFrameLine.me(width: 480, height: 400, meY: 0.88, cursorWidth: 30, cursorHalfHeight: 18),
        panels: [.init(name: "улица", rect: CGRect(x: 10, y: 341, width: 190, height: 37)),
                 .init(name: "прибор", rect: CGRect(x: 300, y: 341, width: 170, height: 49))])

    func testTileLineMatchesCheckerSample() {
        XCTAssertEqual(tileLine(shot: shot).text,
                       "КАДР поверхность=плитка сцена=city50 размер=480x400 тема=день скорость=50 курс=1 стоим=0 "
                       + "развилка=118 камера=140/-4 камера_любая=0 ещё=0 z_цель=17.20 z=17.10 сдвиг=0.0 "
                       + "meY=0.880 наклон=45.0 впереди=412 тревога=- маршрут=1 линия=1 лента=0 низ=рядом "
                       + "я=225,334,30,36 плашка.прибор=300,341,170,49 плашка.улица=10,341,190,37")
    }

    /// Телефон кадра целиком не пишет — строка короче, но того же вида.
    func testPhoneLineWithoutShot() {
        let line = DriveFrameLine(surface: "телефон", standing: true, maneuver: nil, keep: nil, also: 2,
                                  targetZoom: 16, zoom: 16.5, bias: -1, shot: nil)
        XCTAssertEqual(line.text, "КАДР поверхность=телефон стоим=1 развилка=- камера=- ещё=2 z_цель=16.00 z=16.50 сдвиг=-1.0")
    }

    /// Каждое слово после «КАДР» — `ключ=значение`, иначе check.py его потеряет.
    func testEveryTokenIsKeyValue() {
        var odd = shot
        odd.scene = "две сцены"
        odd.alertSide = 25.92
        odd.carAboveGauge = true
        odd.panels.append(.init(name: "имя с=пробелом", rect: CGRect(x: 1, y: 2, width: 3, height: 4)))
        let tokens = tileLine(shot: odd).text.split(separator: " ").dropFirst()
        for token in tokens {
            XCTAssertEqual(token.filter { $0 == "=" }.count, 1, String(token))
        }
        XCTAssertTrue(tokens.contains("тревога=25.9"))
        XCTAssertTrue(tokens.contains("низ=над"))
        XCTAssertTrue(tokens.contains("сцена=две_сцены"))
    }

    /// Значок «я» — по центру ширины, его центр на доле meY.
    func testMeRectIsCentred() {
        let rect = DriveFrameLine.me(width: 800, height: 480, meY: 0.86, cursorWidth: 32, cursorHalfHeight: 22)
        XCTAssertEqual(rect.midX, 400, accuracy: 0.001)
        XCTAssertEqual(rect.midY, 0.86 * 480, accuracy: 0.001)
        XCTAssertEqual(rect.height, 44, accuracy: 0.001)
    }
}
