//
//  CarPlayCameraBannerTests.swift
//  RadarMapTests
//
//  Баннер камеры в машине: расстояние есть в каждом варианте заголовка
//  (узкий экран берёт короткий), ограничение — первым в подзаголовке,
//  обновление — только когда цифра сменилась, и не чаще раза в секунду.
//

import XCTest
@testable import RadarMap

final class CarPlayCameraBannerTests: XCTestCase {

    private typealias T = CarPlayCameraBannerText

    func testEveryTitleVariantCarriesTheDistance() {
        let text = T.text(name: "Радар", kind: "Стационарный радар", distance: "300 м", limit: 60)
        XCTAssertEqual(text.titles.count, 3)
        for title in text.titles {
            XCTAssertTrue(title.contains("300 м"), "вариант «\(title)» без расстояния")
        }
        XCTAssertEqual(text.titles.last, "300 м", "самый короткий — одно расстояние")
    }

    /// iOS 18–26 (каркас C11a): картинки нет — вид в заголовке, лимит текстом.
    /// «■» на ходу под камерой: подпись отвечает на нажатие, ограничение
    /// остаётся в длинном варианте, заголовок не меняется.
    func testPendingEndIsSaidInTheSubtitle() {
        let base = T.text(name: "Радар", kind: "Стационарный радар", distance: "300 м", limit: 60)
        let pending = T.text(name: "Радар", kind: "Стационарный радар", distance: "300 м", limit: 60,
                             endPending: true)
        let note = String(localized: "Завершу после камеры")
        XCTAssertEqual(pending.titles, base.titles)
        XCTAssertEqual(pending.subtitles, ["\(base.subtitles[0]) · \(note)", note])
        let noLimit = T.text(name: "Радар", kind: "Стационарный радар", distance: "300 м", limit: nil,
                             endPending: true)
        XCTAssertEqual(noLimit.subtitles, [note])
    }

    func testWithoutPictureKindIsTitledAndLimitIsTheSubtitle() {
        let text = T.text(name: "Радар", kind: "Стационарный радар", distance: "300 м", limit: 60,
                          street: "ул. Лабзак")
        XCTAssertEqual(text.titles.first, "Стационарный радар · 300 м")
        XCTAssertEqual(text.subtitles.count, 1)
        XCTAssertTrue(text.subtitles[0].contains("60"))
        XCTAssertFalse(text.subtitles.contains { $0.contains("Лабзак") }, "лимит важнее улицы")
    }

    func testNoLimitWithoutPictureLeavesNoRepeatOfTheKind() {
        let text = T.text(name: "Тренога", kind: "Тренога", distance: "1,2 км", limit: nil)
        XCTAssertEqual(text.subtitles, [], "вид уже в заголовке")
    }

    /// iOS 27 (каркас C11b): знак на картинке — подзаголовок отдан улице.
    func testSignInPictureGivesTheSubtitleToTheStreet() {
        let text = T.text(name: "Радар", kind: "Стационарный радар", distance: "300 м", limit: 60,
                          street: "ул. Лабзак", signInImage: true)
        XCTAssertEqual(text.subtitles, ["ул. Лабзак"])
        let noStreet = T.text(name: "Радар", kind: "Стационарный радар", distance: "300 м", limit: 60,
                              street: "  ", signInImage: true)
        XCTAssertEqual(noStreet.subtitles.count, 1)
        XCTAssertTrue(noStreet.subtitles[0].contains("60"))
    }

    func testUpdatesOnlyOnANewNumberAndNotTooOften() {
        let a = T.text(name: "Камера", kind: "Стационарная камера", distance: "300 м", limit: nil)
        let b = T.text(name: "Камера", kind: "Стационарная камера", distance: "250 м", limit: nil)
        XCTAssertFalse(T.shouldUpdate(shown: a, new: a, sinceLast: 10, interval: 1), "та же цифра")
        XCTAssertFalse(T.shouldUpdate(shown: a, new: b, sinceLast: 0.4, interval: 1), "слишком часто")
        XCTAssertTrue(T.shouldUpdate(shown: a, new: b, sinceLast: 1.2, interval: 1))
        XCTAssertTrue(T.shouldUpdate(shown: nil, new: a, sinceLast: 5, interval: 1))
    }

    /// Мигание тревоги у той же камеры не снимает баннер; другая камера или
    /// долгая пропажа — снимают (аудит CarPlay 19.10).
    func testBannerSurvivesABriefDropoutOfTheSameCamera() {
        typealias T = CarPlayCameraBannerText
        XCTAssertTrue(T.keepsThroughDropout(sameCamera: true, lostFor: 0, grace: 2))
        XCTAssertTrue(T.keepsThroughDropout(sameCamera: true, lostFor: 1.9, grace: 2))
        XCTAssertFalse(T.keepsThroughDropout(sameCamera: true, lostFor: 2, grace: 2))
        XCTAssertFalse(T.keepsThroughDropout(sameCamera: false, lostFor: 0, grace: 2))
    }

    /// Баннер камеры, уступивший выбору отметки поверх неё, возвращается на
    /// том же экране; закрытый водителем — нет (10.12).
    func testDisplacedCameraBannerComesBack() {
        XCTAssertTrue(T.reshows(closedByDriver: false, sameScreen: true, displaced: true))
        XCTAssertFalse(T.reshows(closedByDriver: false, sameScreen: true, displaced: false), "истёк — не напоминаем")
        XCTAssertTrue(T.reshows(closedByDriver: false, sameScreen: false, displaced: false), "экран сменился")
        XCTAssertFalse(T.reshows(closedByDriver: true, sameScreen: false, displaced: true), "закрыт водителем")
    }

    /// «Отменить» поверх камеры — не дольше системного минимума, вне камеры — всё окно.
    func testUndoOverCameraIsCapped() {
        typealias C = CarPlayReportChoice
        XCTAssertEqual(C.sentBannerSeconds(remaining: 8, overCamera: true, minimum: 5, overCameraCap: 5), 5)
        XCTAssertEqual(C.sentBannerSeconds(remaining: 8, overCamera: false, minimum: 5, overCameraCap: 5), 8)
        XCTAssertEqual(C.sentBannerSeconds(remaining: 2, overCamera: false, minimum: 5, overCameraCap: 5), 5)
    }
}
