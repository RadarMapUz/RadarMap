//
//  OnboardingPermissionsTests.swift
//  RadarMapTests
//
//  Разрешения по шагам: подсказка перед каждым окном iOS, путь через
//  Настройки, когда окна больше не будет, отказ не останавливает следующий
//  шаг. Картинки окон — с настоящими словами iOS и их порядком.
//

import XCTest
@testable import RadarMap

final class OnboardingPermissionsTests: XCTestCase {

    private typealias Step = OnboardingPermissions.Step

    private func step(_ location: LocationAccessStep, whenInUse: Bool = false, asked: Bool = false,
                      motion: Bool = true, skipped: Set<Step> = []) -> Step {
        OnboardingPermissions.step(location: location, whenInUse: whenInUse, notificationsAsked: asked,
                                   motionPending: motion, skipped: skipped)
    }

    func testOneWindowPerStepInOrder() {
        XCTAssertEqual(step(.askWhenInUse), .location)
        XCTAssertEqual(step(.askAlways, whenInUse: true), .always)
        XCTAssertEqual(step(.done), .notifications)
        XCTAssertEqual(step(.done, asked: true), .motion)
        XCTAssertEqual(step(.done, asked: true, motion: false), .done)
    }

    func testKeptWhileUsingLeadsToSettingsOnce() {
        XCTAssertEqual(step(.openSettings, whenInUse: true), .settings(.whenInUse))
        XCTAssertEqual(step(.openSettings, whenInUse: true, skipped: [.settings(.whenInUse)]), .notifications)
    }

    func testRefusalHasItsOwnPath() {
        XCTAssertEqual(step(.openSettings), .settings(.denied))
        XCTAssertEqual(step(.deviceLimited), .settings(.deviceLimited))
    }

    func testRefusalDoesNotStopTheNextStep() {
        XCTAssertEqual(step(.openSettings, skipped: [.settings(.denied)]), .notifications)
        XCTAssertEqual(step(.done, skipped: [.notifications]), .motion)
    }

    func testLaterOnLocationSkipsAlwaysToo() {
        XCTAssertEqual(step(.askWhenInUse, skipped: [.location]), .notifications)
        XCTAssertEqual(step(.askAlways, whenInUse: true, skipped: [.location]), .notifications)
    }

    func testStepNumbers() {
        XCTAssertEqual(OnboardingPermissions.number(of: .always, motionRelevant: true)?.index, 2)
        XCTAssertEqual(OnboardingPermissions.number(of: .always, motionRelevant: true)?.total, 4)
        XCTAssertEqual(OnboardingPermissions.number(of: .notifications, motionRelevant: false)?.total, 3)
        XCTAssertNil(OnboardingPermissions.number(of: .settings(.denied), motionRelevant: true))
        XCTAssertNil(OnboardingPermissions.number(of: .done, motionRelevant: true))
    }

    /// Порядок кнопок — как в iOS: «Однократно» первым, нужная — посередине.
    func testRussianWindowsMatchIOS() {
        let words = SystemDialogWords.forSystem("ru-UZ", app: "RadarMap")
        XCTAssertEqual(words.locationButtons, ["Однократно", "При использовании приложения", "Запретить"])
        XCTAssertEqual(words.whileUsing, "При использовании приложения")
        XCTAssertEqual(words.alwaysButtons.first, "Оставить «Только при использовании»")
        XCTAssertEqual(words.changeToAlways, "Изменить на «Разрешать всегда»")
        XCTAssertEqual(words.precise, "Высокоточно: вкл.")
        XCTAssertTrue(words.locationTitle.contains("«RadarMap»"))
    }

    /// Узбекского интерфейса у iOS нет: окно приходит на языке системы.
    func testOtherSystemLanguagesGetEnglishWindows() {
        XCTAssertEqual(SystemDialogWords.forSystem("en-US", app: "R").whileUsing, "Allow While Using App")
        XCTAssertEqual(SystemDialogWords.forSystem("uz-Latn-UZ", app: "R").locationButtons.first, "Allow Once")
    }
}
