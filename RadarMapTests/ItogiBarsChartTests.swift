import XCTest
@testable import RadarMap

final class ItogiBarsChartTests: XCTestCase {
    private let calendar = Calendar(identifier: .gregorian)
    private var monday: Date { calendar.date(from: DateComponents(year: 2026, month: 12, day: 7))! }

    private func week(_ km: [Double]) -> [DayBar] {
        km.enumerated().map { index, value in
            DayBar(day: calendar.date(byAdding: .day, value: index, to: monday)!,
                   km: value, trips: value > 0 ? 1 : 0)
        }
    }

    func testAverageCountsEmptyPastDaysButNotFuture() {
        let bars = week([20, 0, 10, 0, 0, 0, 0])
        let wednesday = calendar.date(byAdding: .hour, value: 50, to: monday)!
        let average = ItogiBarsChart.dailyAverage(bars, unit: .weekday, now: wednesday, calendar: calendar)
        XCTAssertEqual(average ?? 0, 10, accuracy: 0.001)
    }

    func testNoAverageWithOneDrivingDay() {
        let bars = week([20, 0, 0, 0, 0, 0, 0])
        let sunday = calendar.date(byAdding: .day, value: 6, to: monday)!
        XCTAssertNil(ItogiBarsChart.dailyAverage(bars, unit: .weekday, now: sunday, calendar: calendar))
    }

    func testNoAverageForHours() {
        let bars = week([20, 10, 5, 0, 0, 0, 0])
        XCTAssertNil(ItogiBarsChart.dailyAverage(bars, unit: .hour, now: monday, calendar: calendar))
    }

    func testWeekLabelsEveryDrivingDay() {
        let bars = week([20, 0, 10, 4, 0, 0, 0])
        XCTAssertEqual(ItogiBarsChart.labeledColumns(bars, unit: .weekday), [0, 2, 3])
        XCTAssertEqual(ItogiBarsChart.labeledColumns(bars, unit: .day), [])
    }

    func testMonthLabelsOnlyItsPeak() {
        let bars = week([47, 0, 78, 12, 0, 0, 0])
        XCTAssertEqual(ItogiBarsChart.peakColumn(bars, unit: .day), 2)
        XCTAssertNil(ItogiBarsChart.peakColumn(bars, unit: .weekday))
        XCTAssertNil(ItogiBarsChart.peakColumn(week([0, 0, 0, 0, 0, 0, 0]), unit: .day))
    }

    func testHourLabelsSkipNeighbour() {
        let bars = week([5, 6, 7, 0, 3, 0, 2])
        XCTAssertEqual(ItogiBarsChart.labeledColumns(bars, unit: .hour), [0, 2, 4, 6])
    }

    func testValueDropsTenthsFromTenKilometres() {
        XCTAssertEqual(ItogiBarsChart.value(24.4), "24")
        XCTAssertEqual(ItogiBarsChart.value(3.0), "3")
        XCTAssertEqual(ItogiBarsChart.value(3.6).filter(\.isNumber), "36")
    }
}
