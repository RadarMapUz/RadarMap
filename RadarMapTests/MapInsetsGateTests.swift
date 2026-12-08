//
//  MapInsetsGateTests.swift
//  RadarMapTests
//
//  Когда писать поля карты (этап 4 плана 09.12): у камеры подряд выезжают
//  чип, прибор и карточка тревоги, и без порога каждая кромка пересобирала
//  модель карты и звала движок ровно в момент голоса.
//

import CoreLocation
import XCTest
@testable import RadarMap

final class MapInsetsGateTests: XCTestCase {
    private typealias Insets = MapViewport.Insets

    private func gate() -> MapInsetsGate {
        MapInsetsGate(threshold: 0.015, coalesce: 0.05, settle: 0.3)
    }

    /// Освобождение места меньше порога — не повод будить карту.
    func testSmallShiftIsNotWritten() {
        XCTAssertFalse(MapInsetsGate.differs(Insets(top: 0.2, bottom: 0.25),
                                             Insets(top: 0.19, bottom: 0.24), threshold: 0.015))
        XCTAssertTrue(MapInsetsGate.differs(Insets(top: 0.2, bottom: 0.25),
                                            Insets(top: 0.2, bottom: 0.27), threshold: 0.015))
    }

    /// Панель заняла место — пишется всегда, даже на 8 pt: запас у кромки
    /// меньше порога, и камера ушла бы под панель.
    func testGrowthBelowThresholdIsWritten() {
        XCTAssertTrue(MapInsetsGate.differs(Insets(top: 0.2, bottom: 0.25),
                                            Insets(top: 0.21, bottom: 0.25), threshold: 0.015))
        XCTAssertTrue(MapInsetsGate.differs(Insets(top: 0.2, bottom: 0.25),
                                            Insets(top: 0.2, bottom: 0.26), threshold: 0.015))
        XCTAssertFalse(MapInsetsGate.differs(Insets(top: 0.2, bottom: 0.25),
                                             Insets(top: 0.19, bottom: 0.24), threshold: 0.015),
                       "освободили меньше порога — не будим карту")
        var g = MapInsetsGate(threshold: 0.015, coalesce: 0.05, settle: 0.3)
        _ = g.offer(Insets(top: 0.2, bottom: 0.25), now: 0)
        _ = g.fire(now: 0.05)
        XCTAssertNotNil(g.offer(Insets(top: 0.21, bottom: 0.25), now: 1))
        XCTAssertEqual(g.fire(now: 1.05), Insets(top: 0.21, bottom: 0.25))
    }

    /// «Есть панель / нет» — всегда заметно, даже если сама доля крошечная:
    /// ноль снизу значит «не мерили», и первый замер обязан дойти.
    func testPresenceChangeAlwaysCounts() {
        XCTAssertTrue(MapInsetsGate.differs(Insets(top: 0.2, bottom: 0),
                                            Insets(top: 0.2, bottom: 0.01), threshold: 0.015))
        XCTAssertTrue(MapInsetsGate.differs(.none, Insets(top: 0.005, bottom: 0), threshold: 0.015))
    }

    /// Пара кромок одного прохода раскладки ложится одной записью: запись
    /// назначается через склейку и берёт последний замер.
    func testEdgesOfOnePassAreWrittenOnce() {
        var g = gate()
        let due = g.offer(Insets(top: 0.2, bottom: 0), now: 10)
        XCTAssertEqual(due ?? 0, 10.05, accuracy: 1e-9)
        XCTAssertNil(g.offer(Insets(top: 0.2, bottom: 0.3), now: 10.01), "запись уже назначена")
        XCTAssertEqual(g.fire(now: 10.05), Insets(top: 0.2, bottom: 0.3))
        XCTAssertNil(g.dueAt)
    }

    /// Кадры анимации перехода: не чаще одной записи за переход, последней
    /// кромкой — а не тридцать записей по кадру.
    func testAnimationFramesCoalesceToSettle() {
        var g = gate()
        _ = g.offer(Insets(top: 0.2, bottom: 0.25), now: 0)
        XCTAssertNotNil(g.fire(now: 0.05))
        var writes = 0
        var pending: TimeInterval?
        // Карточка выезжает 0,3 с при 60 Гц: нижняя кромка ползёт 0,25 → 0,5.
        for frame in 1...18 {
            let now = 1 + Double(frame) / 60
            if let due = pending, due <= now { if g.fire(now: due) != nil { writes += 1 }; pending = nil }
            let bottom = 0.25 + 0.25 * Double(frame) / 18
            if let due = g.offer(Insets(top: 0.2, bottom: bottom), now: now) { pending = due }
        }
        if let due = pending, g.fire(now: due) != nil { writes += 1 }
        XCTAssertLessThanOrEqual(writes, 2, "переход — одна-две записи, а не по кадру")
        XCTAssertEqual(g.published.bottom, 0.5, accuracy: 0.015, "последняя кромка дошла")
    }

    /// Вторая смена сразу за записью ждёт конца перехода, а не склейки.
    func testSecondChangeWaitsForSettle() {
        var g = gate()
        _ = g.offer(Insets(top: 0.2, bottom: 0.25), now: 0)
        _ = g.fire(now: 0.05)
        let due = g.offer(Insets(top: 0.2, bottom: 0.4), now: 0.1)
        XCTAssertEqual(due ?? 0, 0.35, accuracy: 1e-9)
    }

    /// Медленный дрейф копится от ЗАПИСАННОГО, а не от прошлого замера: шаги
    /// по 0,5 % вместе дойдут до карты.
    func testSlowDriftEventuallyWrites() {
        var g = gate()
        _ = g.offer(Insets(top: 0.2, bottom: 0.25), now: 0)
        _ = g.fire(now: 0.05)
        XCTAssertNil(g.offer(Insets(top: 0.2, bottom: 0.245), now: 1), "один шаг освобождения — меньше порога")
        var due: TimeInterval?
        for step in 2...4 where due == nil {
            due = g.offer(Insets(top: 0.2, bottom: 0.25 - 0.005 * Double(step)), now: Double(step))
        }
        XCTAssertNotNil(due)
    }

    /// Вернулись к записанному до срока — писать нечего.
    func testReturnBeforeDueWritesNothing() {
        var g = gate()
        _ = g.offer(Insets(top: 0.2, bottom: 0.25), now: 0)
        _ = g.fire(now: 0.05)
        _ = g.offer(Insets(top: 0.2, bottom: 0.4), now: 1)
        _ = g.offer(Insets(top: 0.2, bottom: 0.25), now: 1.02)
        XCTAssertNil(g.fire(now: 1.05))
    }
}

final class CoarseCoordinateTests: XCTestCase {
    private let base = CLLocationCoordinate2D(latitude: 41.31, longitude: 69.28)

    /// Шаг меньше порога — грубая точка стоит: док не пересобирается.
    func testSmallMoveKeepsPoint() {
        let near = CLLocationCoordinate2D(latitude: base.latitude + 0.0002, longitude: base.longitude)  // ~22 м
        XCTAssertFalse(CoarseCoordinate.moved(from: base, to: near, step: 50))
    }

    func testFarMoveUpdates() {
        let far = CLLocationCoordinate2D(latitude: base.latitude + 0.001, longitude: base.longitude)  // ~111 м
        XCTAssertTrue(CoarseCoordinate.moved(from: base, to: far, step: 50))
    }

    /// Появление и пропажа позиции — всегда: «у места» без позиции не бывает.
    func testPresenceChangeAlwaysUpdates() {
        XCTAssertTrue(CoarseCoordinate.moved(from: nil, to: base, step: 50))
        XCTAssertTrue(CoarseCoordinate.moved(from: base, to: nil, step: 50))
        XCTAssertFalse(CoarseCoordinate.moved(from: nil, to: nil, step: 50))
    }
}
