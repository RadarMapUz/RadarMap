import Testing
@testable import RadarMap

struct MarkerCourseTests {
    @Test("Без живого курса стрелка «я» смотрит туда же, куда повёрнута карта")
    func noLiveCourseFollowsRoute() {
        #expect(EngineMapPresentation.markerCourse(live: -1, route: 312) == 312)
    }

    @Test("Живой курс главнее маршрута")
    func liveCourseWins() {
        #expect(EngineMapPresentation.markerCourse(live: 90, route: 312) == 90)
    }

    @Test("Ни курса, ни маршрута — стрелка остаётся как была")
    func nothingKeepsPrevious() {
        let course = EngineMapPresentation.markerCourse(live: -1, route: nil)
        #expect(EngineMapPresentation.heading(course, near: 45) == 45)
    }
}
