//
//  MapPopoverTests.swift
//  RadarMapTests
//
//  Меню на карте (20.10): открыта одна карточка, касание мимо закрывает её,
//  а запоздавшее «своё» закрытие одной карточки не трогает другую.
//

import XCTest
@testable import RadarMap

final class MapPopoverTests: XCTestCase {

    func testButtonOpensAndSecondTapCloses() {
        for card in MapPopover.allCases {
            XCTAssertEqual(MapPopover.next(nil, on: .toggle(card)), card)
            XCTAssertNil(MapPopover.next(card, on: .toggle(card)))
        }
    }

    /// Вторая карточка встаёт вместо первой, а не поверх неё.
    func testOpeningAnotherCardReplacesTheFirst() {
        XCTAssertEqual(MapPopover.next(.tripMenu, on: .toggle(.quickToggles)), .quickToggles)
        XCTAssertEqual(MapPopover.next(.quickToggles, on: .toggle(.tripMenu)), .tripMenu)
    }

    /// Касание мимо, лист, старт или конец поездки, фон — закрывают любую.
    func testOutsideTouchAndContextChangesCloseAnyCard() {
        let closing: [MapPopover.Event] = [.outsideTouch, .sheetOpened, .tripStateChanged, .background,
                                           .promptShown]
        for card in MapPopover.allCases {
            for event in closing {
                XCTAssertNil(MapPopover.next(card, on: event), "\(event) не закрыл \(card)")
            }
        }
        for event in closing {
            XCTAssertNil(MapPopover.next(nil, on: event), "\(event) открыл карточку из ничего")
        }
    }

    /// Запоздавшее закрытие одной карточки, пришедшее после того, как
    /// открыли другую, её не закрывает: это не его карточка.
    func testOwnDismissClosesOnlyThatCard() {
        XCTAssertNil(MapPopover.next(.tripMenu, on: .dismissed(.tripMenu)))
        XCTAssertEqual(MapPopover.next(.quickToggles, on: .dismissed(.tripMenu)), .quickToggles)
        XCTAssertEqual(MapPopover.next(.tripMenu, on: .dismissed(.quickToggles)), .tripMenu)
        XCTAssertNil(MapPopover.next(nil, on: .dismissed(.tripMenu)))
    }

    /// Камера впереди закрывает плитки «Ещё» внизу, а меню сверху оставляет.
    func testCameraClosesOnlyTheTileMenu() {
        XCTAssertNil(MapPopover.next(.tripMenu, on: .cameraAlert))
        XCTAssertEqual(MapPopover.next(.quickToggles, on: .cameraAlert), .quickToggles)
    }

    /// Ни одно событие, кроме кнопки карточки, не открывает меню само.
    func testOnlyTheCardButtonOpensACard() {
        let events: [MapPopover.Event] = [.outsideTouch, .sheetOpened, .tripStateChanged, .background,
                                          .cameraAlert, .promptShown, .dismissed(.tripMenu), .dismissed(.quickToggles)]
        for event in events {
            XCTAssertNil(MapPopover.next(nil, on: event))
        }
    }
}
