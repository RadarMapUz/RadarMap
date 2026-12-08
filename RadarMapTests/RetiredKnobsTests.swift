//
//  RetiredKnobsTests.swift
//  RadarMapTests
//
//  Ручки, убранные из настроек 08.12, один раз сбрасываются к умолчанию и
//  больше не трогаются: выбранное после обновления не перетирается.
//

import XCTest
@testable import RadarMap

@MainActor
final class RetiredKnobsTests: XCTestCase {
    private let defaults = UserDefaults.standard
    private let flag = Storage.Key.retiredKnobsReset1.rawValue
    private var saved: [String: Any?] = [:]

    override func setUp() {
        super.setUp()
        for key in AppSettings.retiredKnobKeys + [flag] { saved[key] = defaults.object(forKey: key) }
    }

    override func tearDown() {
        for (key, value) in saved {
            if let value { defaults.set(value, forKey: key) } else { defaults.removeObject(forKey: key) }
        }
        super.tearDown()
    }

    private func storeOldChoices() {
        defaults.set(false, forKey: "adaptiveGPS")
        defaults.set(900.0, forKey: "alertRadius")
        defaults.set(!AppConfig.carPlayNavigationMetadata, forKey: "carPlayNavigationMetadata")
    }

    func testFirstLaunchAfterUpdateResetsToDefaults() {
        storeOldChoices()
        defaults.removeObject(forKey: flag)
        let settings = AppSettings()
        XCTAssertTrue(settings.adaptiveGPS, "без адаптивного GPS батарея горела бы без кнопки назад")
        XCTAssertEqual(settings.alertRadius, AppConfig.alertRadius)
        XCTAssertEqual(settings.carPlayNavigationMetadata, AppConfig.carPlayNavigationMetadata)
        XCTAssertTrue(defaults.bool(forKey: flag))
    }

    func testResetHappensOnlyOnce() {
        defaults.removeObject(forKey: flag)
        _ = AppSettings()
        storeOldChoices()
        let settings = AppSettings()
        XCTAssertFalse(settings.adaptiveGPS)
        XCTAssertEqual(settings.alertRadius, 900)
        XCTAssertEqual(settings.carPlayNavigationMetadata, !AppConfig.carPlayNavigationMetadata)
    }

    /// Радиус больше не едет через iCloud: старый телефон не вернёт убранное.
    func testRadiusLeftCloudWhitelist() {
        XCTAssertNil(AppSettings.cloudSettingKinds["alertRadius"])
        XCTAssertTrue(AppSettings.retiredCloudSettingKeys.contains("alertRadius"))
    }
}
