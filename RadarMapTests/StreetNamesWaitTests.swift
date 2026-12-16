//
//  StreetNamesWaitTests.swift
//  RadarMapTests
//
//  Ревью 17.12: разбор ответа OSRM ждал сборки словаря имён улиц (sha256 и
//  JSON файлов поиска) — первый маршрут задерживался на неё. Теперь ожидание
//  ограничено (`valueWithin`), а сборка доходит до конца и ложится в кэш.
//

import XCTest
@testable import RadarMap

final class StreetNamesWaitTests: XCTestCase {

    func testReadyValueComesAtOnce() async {
        let ready = Task<String?, Never> { "словарь" }
        let value = await valueWithin(AppConfig.routeStreetNamesWaitSeconds, of: ready)
        XCTAssertEqual(value, "словарь", "готовый словарь из кэша маршрут берёт")
    }

    func testSlowBuildDoesNotHoldTheRouteAndStillFinishes() async {
        let slow = Task<String?, Never> {
            try? await Task.sleep(for: .seconds(1.5))
            return "собран позже"
        }
        let started = Date()
        let value = await valueWithin(AppConfig.routeStreetNamesWaitSeconds, of: slow)
        let waited = Date().timeIntervalSince(started)
        XCTAssertNil(value, "словаря нет к сроку — маршрут строится с транслитерацией")
        XCTAssertLessThan(waited, 1.0, "маршрут не ждёт сборки словаря")
        let late = await slow.value
        XCTAssertEqual(late, "собран позже", "сборка не отменена — словарь ляжет в кэш к следующему построению")
    }
}
