//
//  TripProgressTextTests.swift
//  RadarMapTests
//
//  Слова свободной поездки одни на телефоне, в доке машины и на плитке
//  (09.12): первую минуту — словами, ноль камер не показываем.
//

import XCTest
@testable import RadarMap

final class TripProgressTextTests: XCTestCase {

    func testFirstMinuteInWords() {
        XCTAssertEqual(TripProgressText.elapsed(0), String(localized: "в пути меньше минуты"))
        XCTAssertEqual(TripProgressText.elapsed(59.9), String(localized: "в пути меньше минуты"))
        XCTAssertEqual(TripProgressText.elapsed(-5), String(localized: "в пути меньше минуты"), "часы назад — не сбой")
        XCTAssertNotEqual(TripProgressText.elapsed(60), String(localized: "в пути меньше минуты"))
    }

    func testElapsedUsesTheCommonDuration() {
        for seconds: TimeInterval in [60, 1440, 4800] {
            XCTAssertEqual(TripProgressText.elapsed(seconds),
                           String(format: String(localized: "в пути %@"), Formatting.duration(seconds)))
        }
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        XCTAssertEqual(TripProgressText.elapsed(since: start, now: start.addingTimeInterval(24 * 60)),
                       TripProgressText.elapsed(24 * 60))
        XCTAssertEqual(TripProgressText.elapsed(since: start, now: start.addingTimeInterval(-30)),
                       TripProgressText.elapsed(0), "старт в будущем — меньше минуты")
    }

    func testDistanceIsTheCommonFormat() {
        XCTAssertEqual(TripProgressText.distance(12_400), Formatting.distance(12_400))
        XCTAssertEqual(TripProgressText.distance(-3), Formatting.distance(0), "отрицательного пробега не бывает")
    }

    /// Плитка, 46 pt: «1 234 км» с разделителем тысяч обрезался бы.
    func testShortDistanceHasNoThousandsSeparator() {
        XCTAssertEqual(TripProgressText.shortDistance(12_400), TripProgressText.distance(12_400), "до 100 км — как везде")
        let long = TripProgressText.shortDistance(1_234_400)
        XCTAssertTrue(long.contains("1234"), long)
        XCTAssertEqual(long, Formatting.unbreakable(String(format: String(localized: "%@ км"), "1234")))
        XCTAssertTrue(TripProgressText.shortDistance(150_600).contains("151"))
    }

    func testZeroCamerasAreNotShown() {
        XCTAssertNil(TripProgressText.cameras(0))
        XCTAssertEqual(TripProgressText.cameras(3), String(format: String(localized: "камер: %lld"), 3))
        XCTAssertEqual(TripProgressText.caption(elapsed: 24 * 60, cameras: 0), TripProgressText.elapsed(24 * 60))
        XCTAssertEqual(TripProgressText.caption(elapsed: 24 * 60, cameras: nil), TripProgressText.elapsed(24 * 60))
        XCTAssertEqual(TripProgressText.caption(elapsed: 24 * 60, cameras: 3),
                       TripProgressText.elapsed(24 * 60) + " · " + (TripProgressText.cameras(3) ?? ""))
    }

    func testRussianWords() throws {
        try XCTSkipUnless(Bundle.main.preferredLocalizations.first == "ru", "слова — по русскому каталогу")
        XCTAssertEqual(TripProgressText.elapsed(30), "в пути меньше минуты")
        XCTAssertEqual(TripProgressText.cameras(3), "камер: 3")
    }
}
