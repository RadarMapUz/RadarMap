import XCTest
@testable import RadarMap

final class ItogiBarsChartTests: XCTestCase {
    func testValueDropsTenthsFromTenKilometres() {
        XCTAssertEqual(ItogiBarsChart.value(24.4), "24")
        XCTAssertEqual(ItogiBarsChart.value(3.0), "3")
        XCTAssertEqual(ItogiBarsChart.value(3.6).filter(\.isNumber), "36")
    }
}
