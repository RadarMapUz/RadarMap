//
//  MapCardQueueTests.swift
//  RadarMapTests
//
//  Одна справочная карточка над картой в покое: погода, сеть, новые камеры,
//  машина, карта без интернета и подсказки ждут друг друга.
//

import XCTest
@testable import RadarMap

final class MapCardQueueTests: XCTestCase {
    private typealias Queue = MapCardQueue

    private func idle(top: MapTopQueue.Item? = nil, newCameras: Bool = false, parkedCar: Bool = false,
                      offlineOffer: Bool = false, answer: Bool = false, menuOpen: Bool = false) -> Queue.Visible {
        Queue.visible(.init(top: top, newCameras: newCameras, parkedCar: parkedCar,
                            offlineOffer: offlineOffer, answer: answer, menuOpen: menuOpen))
    }

    /// Снимок 11.12: погода сверху и «Карта без интернета» снизу разом — теперь одна.
    func testWeatherAndOfflineOfferNeverTogether() {
        XCTAssertEqual(idle(top: .iceToday, offlineOffer: true), Queue.Visible(top: true))
        XCTAssertEqual(idle(top: .iceToday, newCameras: true), Queue.Visible(top: true))
    }

    /// Закрыли верхнюю — встаёт следующая по старшинству снизу.
    func testNextCardAfterTheCurrentIsClosed() {
        XCTAssertEqual(idle(newCameras: true, parkedCar: true, offlineOffer: true),
                       Queue.Visible(newCameras: true))
        XCTAssertEqual(idle(parkedCar: true, offlineOffer: true), Queue.Visible(parkedCar: true))
        XCTAssertEqual(idle(offlineOffer: true), Queue.Visible(offlineOffer: true))
        XCTAssertEqual(idle(), Queue.Visible())
    }

    /// Загрузка карты идёт или оборвалась — ответ на касание человека: не ждёт
    /// плашку «Всегда», но уступает «сломано главное» и меню.
    func testOfflineDownloadDoesNotQueueBehindNotices() {
        let busy = Queue.Wants(top: .accessAlways, offlineOffer: true, offlineBusy: true)
        XCTAssertEqual(Queue.visible(busy), Queue.Visible(offlineOffer: true))
        let critical = Queue.Wants(top: .access, offlineOffer: true, offlineBusy: true)
        XCTAssertEqual(Queue.visible(critical), Queue.Visible(top: true))
        let menu = Queue.Wants(offlineOffer: true, offlineBusy: true, menuOpen: true)
        XCTAssertEqual(Queue.visible(menu), Queue.Visible())
    }

    /// Разовая подсказка — младше всех: про жест, не про состояние.
    func testHintWaitsForEveryCard() {
        XCTAssertEqual(idle(top: .hint, offlineOffer: true), Queue.Visible(offlineOffer: true))
        XCTAssertEqual(idle(top: .hint), Queue.Visible(top: true))
    }

    /// Любая карточка не больше одной: перебор всех сочетаний.
    func testAtMostOneCardInIdle() {
        let tops: [MapTopQueue.Item?] = [nil] + MapTopQueue.Item.allCases
        for top in tops {
            for mask in 0..<16 {
                let visible = idle(top: top, newCameras: mask & 1 != 0, parkedCar: mask & 2 != 0,
                                   offlineOffer: mask & 4 != 0, menuOpen: mask & 8 != 0)
                let count = [visible.top, visible.newCameras, visible.parkedCar, visible.offlineOffer]
                    .filter { $0 }.count
                XCTAssertLessThanOrEqual(count, 1, "\(String(describing: top)) \(mask)")
            }
        }
    }

    /// Ответ внизу (вопрос, итог поездки) — справка ждёт, кроме «сломано главное».
    func testAnswerHoldsBackInfoButNotCriticalState() {
        XCTAssertEqual(idle(top: .iceToday, offlineOffer: true, answer: true), Queue.Visible())
        XCTAssertEqual(idle(top: .offline, answer: true), Queue.Visible())
        for item in Queue.critical {
            XCTAssertEqual(idle(top: item, offlineOffer: true, answer: true), Queue.Visible(top: true))
        }
    }

    /// Без доступа к геопозиции и без базы камер — плашка стоит, справка ждёт.
    func testCriticalTopHoldsBackBottomCards() {
        XCTAssertEqual(idle(top: .access, newCameras: true, parkedCar: true), Queue.Visible(top: true))
    }

    /// Меню открыто — нижняя справка не выглядывает из-под него, верх остаётся.
    func testMenuHidesBottomCardsOnly() {
        XCTAssertEqual(idle(offlineOffer: true, menuOpen: true), Queue.Visible())
        XCTAssertEqual(idle(newCameras: true, menuOpen: true), Queue.Visible())
        XCTAssertEqual(idle(top: .iceToday, offlineOffer: true, menuOpen: true), Queue.Visible(top: true))
        // Пока меню открыто, младшая подсказка не занимает место нижней карточки.
        XCTAssertEqual(idle(top: .hint, parkedCar: true, menuOpen: true), Queue.Visible())
    }

    /// В поездке очередь не вмешивается: верх — как решила MapTopQueue.
    func testTripKeepsTopQueueAsIs() {
        let visible = Queue.visible(.init(top: .jamAhead, answer: true, menuOpen: true, inTrip: true))
        XCTAssertEqual(visible, Queue.Visible(top: true))
        XCTAssertEqual(Queue.visible(.init(top: nil, inTrip: true)), Queue.Visible())
    }
}
