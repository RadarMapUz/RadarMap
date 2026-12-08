//
//  NavigationFlowTests.swift
//  RadarMapTests
//
//  Телефон и машина в одной фазе: стоп рукой снимает маршрут, выбор на
//  телефоне — выбор и в машине, ведение — только в поездке.
//

import Foundation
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

    /// Р8 (план 29.11): другой навигатор забрал сессию — маршрут и фаза те же
    /// (ведение), но машина по этому маршруту не ведёт и манёвры молчат.
    func testSystemCancelKeepsTheRouteAndQuietsGuidance() {
        let route = NSObject()
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        var yield = Flow.Yield()
        XCTAssertFalse(yield.isYielded(route: route, routeActive: true, now: start))
        yield.systemCancelled(route: route, now: start)
        XCTAssertTrue(yield.isYielded(route: route, routeActive: true, now: start))
        XCTAssertEqual(Flow.phase(hasRoute: true, isTripActive: true), .guiding, "отмена фазу не трогает")
        XCTAssertFalse(Flow.carGuides(phase: .guiding, choosing: false, yielded: true), "сессию не начинаем")
        XCTAssertFalse(Flow.speaksGuidance(yielded: true), "манёвры молчат")
        XCTAssertTrue(Flow.speaksGuidance(yielded: false))
    }

    /// Новый маршрут к той же цели (перестроение, вариант, «Куда») — другой
    /// объект линии: не уступлен. Снятый маршрут — тоже.
    func testNewRouteToTheSameDestinationIsNotYielded() {
        let old = NSObject(), fresh = NSObject()
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        var yield = Flow.Yield()
        yield.systemCancelled(route: old, now: now)
        XCTAssertFalse(yield.isYielded(route: fresh, routeActive: true, now: now))
        yield.settle(route: fresh, routeActive: true, now: now)
        XCTAssertFalse(yield.isYielded(route: old, routeActive: true, now: now), "уступка снята, а не отложена")
        yield.systemCancelled(route: old, now: now)
        XCTAssertFalse(yield.isYielded(route: old, routeActive: false, now: now), "маршрут снят")
        XCTAssertFalse(yield.isYielded(route: nil, routeActive: true, now: now))
        yield.systemCancelled(route: nil, now: now)
        XCTAssertNil(yield.since, "без маршрута уступать нечего")
    }

    /// Наше перестроение или переход на дорогу водителя — не действие
    /// водителя: уступка переезжает на новую линию с прежним сроком, иначе мы
    /// сами забирали бы ведение у другого навигатора.
    func testOwnRerouteCarriesTheYield() {
        let old = NSObject(), rerouted = NSObject(), stranger = NSObject()
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        var yield = Flow.Yield()
        yield.systemCancelled(route: old, now: now)
        yield.carry(from: stranger, to: rerouted)
        XCTAssertTrue(yield.isYielded(route: old, routeActive: true, now: now), "чужая замена уступку не трогает")
        yield.carry(from: old, to: rerouted)
        XCTAssertTrue(yield.isYielded(route: rerouted, routeActive: true, now: now))
        XCTAssertFalse(yield.isYielded(route: old, routeActive: true, now: now))
        XCTAssertFalse(yield.isYielded(route: rerouted, routeActive: true,
                                       now: now.addingTimeInterval(AppConfig.guidanceYieldMaxSeconds + 1)),
                       "срок не продлевается")
        var none = Flow.Yield()
        none.carry(from: old, to: rerouted)
        XCTAssertNil(none.since, "без уступки переносить нечего")
    }

    /// Отключение машины, прибытие, старт и конец поездки, снятый маршрут —
    /// ведение снова наше: телефон говорит манёвры и «Вы прибыли».
    func testEveryEndReturnsTheVoice() {
        let route = NSObject()
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let ends: [Flow.Yield.End] = [.carDisconnected, .arrived, .tripStarted, .tripEnded, .routeCleared, .driverAsked]
        for end in ends {
            var yield = Flow.Yield()
            yield.systemCancelled(route: route, now: now)
            XCTAssertTrue(yield.end(end), "\(end)")
            XCTAssertFalse(yield.isYielded(route: route, routeActive: true, now: now), "\(end)")
            XCTAssertTrue(Flow.speaksGuidance(yielded: yield.isYielded(route: route, routeActive: true, now: now)))
            XCTAssertFalse(yield.end(end), "второй раз снимать нечего")
        }
    }

    /// Забытая уступка не глушит манёвры дольше получаса.
    func testYieldExpires() {
        let route = NSObject()
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        var yield = Flow.Yield()
        yield.systemCancelled(route: route, now: start)
        let almost = start.addingTimeInterval(AppConfig.guidanceYieldMaxSeconds - 1)
        XCTAssertTrue(yield.isYielded(route: route, routeActive: true, now: almost))
        let late = start.addingTimeInterval(AppConfig.guidanceYieldMaxSeconds)
        XCTAssertFalse(yield.isYielded(route: route, routeActive: true, now: late))
        yield.settle(route: route, routeActive: true, now: late)
        XCTAssertNil(yield.since)
    }

    /// Ушедший маршрут (объект освобождён) уступленным не остаётся: ссылка слабая.
    func testReleasedRouteIsNotYielded() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        var yield = Flow.Yield()
        do {
            let route = NSObject()
            yield.systemCancelled(route: route, now: now)
        }
        XCTAssertNil(yield.route)
        XCTAssertFalse(yield.isYielded(route: NSObject(), routeActive: true, now: now))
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
