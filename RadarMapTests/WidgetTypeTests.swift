//
//  WidgetTypeTests.swift
//  RadarMapTests
//
//  Мини-шкала кеглей виджетов и часов (Shared/WidgetType): любой кегль
//  прижимается к ступени 12/15/19/24/30/38.
//

import SwiftUI
import XCTest
@testable import RadarMap

final class WidgetTypeTests: XCTestCase {
    func testEverySizeSnapsToTheScale() {
        let scale = Set(Font.widgetScale)
        for size in stride(from: 6.0, through: 60.0, by: 0.5) {
            XCTAssertTrue(scale.contains(Font.widgetStep(CGFloat(size))), "\(size)")
        }
        XCTAssertEqual(Font.widgetStep(9), 12)
        XCTAssertEqual(Font.widgetStep(17), 15)
        XCTAssertEqual(Font.widgetStep(34), 30)
        XCTAssertEqual(Font.widgetStep(46), 38)
    }
}
