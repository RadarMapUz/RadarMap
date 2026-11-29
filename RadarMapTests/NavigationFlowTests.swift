//
//  NavigationFlowTests.swift
//  RadarMapTests
//
//  Телефон и машина в одной фазе: стоп рукой снимает маршрут, выбор на
//  телефоне — выбор и в машине, ведение — только в поездке.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class NavigationFlowTests: XCTestCase {

    private typealias Flow = NavigationFlow

    func testPhases() {
        XCTAssertEqual(Flow.phase(hasRoute: false, isTripActive: false), .free)
        XCTAssertEqual(Flow.phase(hasRoute: false, isTripActive: true), .free, "едем без маршрута — ведения нет")
        XCTAssertEqual(Flow.phase(hasRoute: true, isTripActive: false), .choosing)
        XCTAssertEqual(Flow.phase(hasRoute: true, isTripActive: true), .guiding)
    }

    func testManualStopEndsTheRouteAutoStopKeepsIt() {
        // 12.10: «Стоп» в машине — «поездка завершена», а ведение осталось.
        XCTAssertFalse(Flow.keepsRoute(after: .manual))
        XCTAssertTrue(Flow.keepsRoute(after: .auto), "долгая стоянка в пути — тронулись и едем дальше")
        XCTAssertTrue(Flow.keepsRoute(after: .passenger))
    }

    func testCarNeverGuidesWithoutATrip() {
        // 12.10: телефон показывал «Поехали», машина — «поверните налево».
        XCTAssertFalse(Flow.carGuides(phase: .choosing, choosing: false))
        XCTAssertFalse(Flow.carGuides(phase: .free, choosing: false))
        XCTAssertTrue(Flow.carGuides(phase: .guiding, choosing: false))
        XCTAssertFalse(Flow.carGuides(phase: .guiding, choosing: true), "сессия — только после «Поехали»")
    }

    func testCarFollowsThePhoneChoice() {
        // Маршрут построен на телефоне — в машине тот же выбор с «Поехали».
        XCTAssertEqual(Flow.carChoice(from: .free, to: .choosing, showing: false, building: false), .show)
        // Машина подключилась, а на телефоне уже выбор.
        XCTAssertEqual(Flow.carChoice(from: nil, to: .choosing, showing: false, building: false), .show)
        // Автостоп посреди маршрута: тронемся — поедем дальше, пока — выбор.
        XCTAssertEqual(Flow.carChoice(from: .guiding, to: .choosing, showing: false, building: false), .show)
        // «Поехали» на телефоне или автостарт — выбор в машине закрывается.
        XCTAssertEqual(Flow.carChoice(from: .choosing, to: .guiding, showing: true, building: false), .close)
        // Крестик на телефоне — тоже.
        XCTAssertEqual(Flow.carChoice(from: .choosing, to: .free, showing: true, building: false), .close)
        XCTAssertEqual(Flow.carChoice(from: .guiding, to: .free, showing: true, building: false), .close)
    }

    /// Выбор, открытый из баннера поверх ведения (51): пока список на экране,
    /// сессии нет и фаза его не закрывает; закрыли — ведение снова машины.
    func testChoiceOpenedOverGuidanceStaysAndGuidanceReturns() {
        XCTAssertEqual(Flow.carChoice(from: .guiding, to: .guiding, showing: true, building: false), .none)
        XCTAssertFalse(Flow.carGuides(phase: .guiding, choosing: true), "список на экране — сессии нет")
        XCTAssertEqual(Flow.carChoice(from: .guiding, to: .guiding, showing: false, building: false), .none,
                       "закрыли — выбор сам не всплывает")
        XCTAssertTrue(Flow.carGuides(phase: .guiding, choosing: false), "и ведение возвращается")
    }

    /// Маршрут с телефона на ходу: в машине ни списка вариантов, ни старта
    /// без «Поехали» — решает телефон (аудит CarPlay 19.10; «я пассажир» на
    /// ходу оставляет маршрут, и автостарт сделал бы пассажира водителем).
    func testPhoneRouteOnTheMoveIsNotPreviewedNorStarted() {
        XCTAssertEqual(Flow.carChoice(from: .free, to: .choosing, showing: false,
                                      building: false, moving: true), .none)
        XCTAssertEqual(Flow.carChoice(from: .guiding, to: .choosing, showing: false,
                                      building: false, moving: true), .none, "«я пассажир» на ходу")
        // Свою постройку машина не перебивает и на ходу.
        XCTAssertEqual(Flow.carChoice(from: .free, to: .choosing, showing: false,
                                      building: true, moving: true), .none)
        // Выбор уже на экране — его судьбу решает MovingWatch, не переход.
        XCTAssertEqual(Flow.carChoice(from: .choosing, to: .choosing, showing: true,
                                      building: false, moving: true), .none)
    }

    func testCarOwnChoiceOverARunningTripStays() {
        // Стоя на светофоре, водитель выбирает в машине новый путь: поездка
        // идёт, фаза — ведение, но выбор закрывать не за что.
        XCTAssertEqual(Flow.carChoice(from: .guiding, to: .guiding, showing: true, building: false), .none)
        // Сценарий D1 (20.10): поездка без маршрута, водитель на светофоре
        // выбирает путь в машине — достроилось, фаза «свободно → ведение», а
        // выбор на экране его собственный. Не закрываем: до 20.10 он мигал и
        // пропадал, а ведение шло по первому варианту.
        XCTAssertEqual(Flow.carChoice(from: .free, to: .guiding, showing: true, building: false), .none)
        XCTAssertEqual(Flow.carChoice(from: nil, to: .guiding, showing: true, building: false), .none)
        // Закрытый выбор в той же фазе не открывается заново сам по себе.
        XCTAssertEqual(Flow.carChoice(from: .choosing, to: .choosing, showing: false, building: false), .none)
        XCTAssertEqual(Flow.carChoice(from: .guiding, to: .guiding, showing: false, building: false), .none)
        XCTAssertEqual(Flow.carChoice(from: .free, to: .free, showing: false, building: false), .none)
    }

    /// Р8 (план 29.11): другой навигатор забрал сессию — маршрут и фаза на
    /// телефоне те же (ведение), но машина к этой цели не ведёт и манёвры
    /// молчат. Водитель ушёл и вернулся на наш экран — ведение снова наше.
    func testSystemCancelKeepsTheRouteAndQuietsGuidance() {
        let home = CLLocationCoordinate2D(latitude: 41.3189, longitude: 69.2712)
        var yield = Flow.Yield()
        XCTAssertFalse(yield.isYielded(to: home))
        yield.systemCancelled(destination: home, onOurScreen: false)
        XCTAssertTrue(yield.isYielded(to: home))
        // Фаза — от маршрута и поездки: отмена её не трогает.
        XCTAssertEqual(Flow.phase(hasRoute: true, isTripActive: true), .guiding)
        XCTAssertFalse(Flow.carGuides(phase: .guiding, choosing: false, yielded: true), "сессию к этой цели не начинаем")
        XCTAssertFalse(Flow.speaksGuidance(yielded: true), "манёвры молчат")
        XCTAssertTrue(Flow.speaksGuidance(yielded: false))
        // Цель в пределах 30 м — та же; перестроение к ней уступку не снимает.
        yield.routeChanged(destination: CLLocationCoordinate2D(latitude: 41.31895, longitude: 69.27125))
        XCTAssertTrue(yield.isYielded(to: home))
        XCTAssertTrue(yield.driverReturned(), "водитель открыл наш экран — ведение наше")
        XCTAssertFalse(yield.isYielded(to: home))
        XCTAssertTrue(Flow.carGuides(phase: .guiding, choosing: false, yielded: false))
    }

    /// Отмена при нашем экране на виду (чужой навигатор запущен с телефона,
    /// Siri): ведение возвращается только после ухода и возврата водителя —
    /// иначе забрали бы его назад тут же (сценарий D1).
    func testCancelWhileOnOurScreenNeedsALeaveAndReturn() {
        let work = CLLocationCoordinate2D(latitude: 41.3205, longitude: 69.2647)
        var yield = Flow.Yield()
        yield.systemCancelled(destination: work, onOurScreen: true)
        XCTAssertFalse(yield.driverReturned(), "экран и так наш — не возврат")
        XCTAssertTrue(yield.isYielded(to: work))
        yield.leftOurScreen()
        XCTAssertTrue(yield.driverReturned())
        XCTAssertFalse(yield.isYielded(to: work))
    }

    func testYieldEndsWithTheRouteOrAnotherDestination() {
        let home = CLLocationCoordinate2D(latitude: 41.3189, longitude: 69.2712)
        var yield = Flow.Yield()
        yield.systemCancelled(destination: home, onOurScreen: false)
        yield.routeChanged(destination: CLLocationCoordinate2D(latitude: 41.35, longitude: 69.30))
        XCTAssertFalse(yield.isYielded(to: home), "другая цель — ведение снова наше")
        yield.systemCancelled(destination: home, onOurScreen: false)
        yield.routeChanged(destination: nil)
        XCTAssertFalse(yield.isYielded(to: home), "маршрут сняли — уступка кончилась")
        XCTAssertFalse(yield.isYielded(to: nil))
        yield.systemCancelled(destination: nil, onOurScreen: false)
        XCTAssertFalse(yield.driverReturned(), "без цели уступать нечего")
    }

    func testCarOwnBuildIsNotInterrupted() {
        // Машина строит маршрут на ходу «едем сразу»: маршрут уже есть, поездки
        // ещё нет — выбор в эту секунду перебил бы решение.
        let phases: [Flow.Phase?] = [nil, .free, .choosing, .guiding]
        for previous in phases {
            for phase in [Flow.Phase.free, .choosing, .guiding] {
                for showing in [false, true] {
                    XCTAssertEqual(Flow.carChoice(from: previous, to: phase, showing: showing, building: true), .none)
                }
            }
        }
    }
}
