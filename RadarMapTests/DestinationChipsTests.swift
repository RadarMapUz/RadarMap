//
//  DestinationChipsTests.swift
//  RadarMapTests
//
//  Чипы «Домой» / «Работа» главного экрана (docs/design_language.md, 4.1):
//  порядок постоянный, места, у которого стоим, нет, минуты — только у
//  догадки, ручной адрес старше выученного.
//

import XCTest
@testable import RadarMap

final class DestinationChipsTests: XCTestCase {

    private let learnedHome = FrequentPlaces.Place(kind: .home, lat: 41.30, lon: 69.20, days: 9)
    private let learnedWork = FrequentPlaces.Place(kind: .work, lat: 41.35, lon: 69.30, days: 6)

    private func make(manual: [FrequentPlaces.Kind: DestinationChips.Place] = [:],
                      learned: [FrequentPlaces.Place],
                      guess: (kind: FrequentPlaces.Kind, seconds: TimeInterval?)?,
                      here: (lat: Double, lon: Double)? = nil,
                      wasHere: Set<FrequentPlaces.Kind> = []) -> [DestinationChips.Chip] {
        let places = DestinationChips.places(manual: manual, learned: learned)
        let hidden = DestinationChips.hereKinds(places: places, here: here, wasHere: wasHere,
                                                atRadius: 150, leaveRadius: 250)
        return DestinationChips.make(places: places, guess: guess, hidden: hidden)
    }

    /// Порядок постоянный: «Домой», затем «Работа» — даже без мест.
    func testBothChipsAlwaysInPlace() {
        let empty = make(learned: [], guess: nil)
        XCTAssertEqual(empty.map(\.kind), [.home, .work])
        XCTAssertTrue(empty.allSatisfy { $0.place == nil && !$0.guessed && $0.minutes == nil })
    }

    /// Минуты — только у догадки; соседний чип — простой.
    func testGuessHighlightsOneChipWithMinutes() {
        let chips = make(learned: [learnedHome, learnedWork], guess: (.work, 25 * 60 + 20))
        XCTAssertFalse(chips[0].guessed)
        XCTAssertNil(chips[0].minutes)
        XCTAssertTrue(chips[1].guessed)
        XCTAssertEqual(chips[1].minutes, 25)
    }

    /// Догадка без времени — без «· N мин».
    func testGuessWithoutTime() {
        let chips = make(learned: [learnedHome], guess: (.home, nil))
        XCTAssertTrue(chips[0].guessed)
        XCTAssertNil(chips[0].minutes)
    }

    /// Стоим у дома — чипа «Домой» нет вовсе (дубль 15): ни «✓ Вы дома», ни
    /// маршрута из дома в дом. Работа остаётся.
    func testChipAtThePlaceIsNotShown() {
        let chips = make(learned: [learnedHome, learnedWork], guess: (.home, 600), here: (41.3001, 69.2001))
        XCTAssertEqual(chips.map(\.kind), [.work])
        XCTAssertFalse(chips[0].guessed)
        let atWork = make(learned: [learnedHome, learnedWork], guess: (.home, 600), here: (41.3501, 69.3001))
        XCTAssertEqual(atWork.map(\.kind), [.home], "у работы — только «Домой»")
        XCTAssertEqual(atWork[0].minutes, 10)
        XCTAssertEqual(make(learned: [learnedHome], guess: nil).map(\.kind), [.home, .work],
                       "без своей точки «у места» не бывает")
        XCTAssertEqual(make(learned: [], guess: nil, here: (41.3, 69.2)).count, 2, "места нет — нечему быть «здесь»")
    }

    /// Граница места с гистерезисом: вошли в 150 м — чип ушёл и не вернётся,
    /// пока не отошли за 250 м. Грубая точка у границы не прячет и не
    /// возвращает «Домой», и «Работа» не прыгает под пальцем.
    func testPlaceBoundaryHasHysteresis() {
        let places = DestinationChips.places(manual: [:], learned: [learnedHome, learnedWork])
        // ~200 м к северу от дома.
        let edge = (lat: 41.3018, lon: 69.20)
        XCTAssertEqual(DestinationChips.hereKinds(places: places, here: edge, wasHere: [],
                                                  atRadius: 150, leaveRadius: 250), [],
                       "подошли к 200 м — ещё не «дома»")
        XCTAssertEqual(DestinationChips.hereKinds(places: places, here: edge, wasHere: [.home],
                                                  atRadius: 150, leaveRadius: 250), [.home],
                       "были дома, отошли на 200 м — всё ещё дома")
        let far = (lat: 41.3030, lon: 69.20)   // ~330 м
        XCTAssertEqual(DestinationChips.hereKinds(places: places, here: far, wasHere: [.home],
                                                  atRadius: 150, leaveRadius: 250), [])
        XCTAssertEqual(make(learned: [learnedHome, learnedWork], guess: nil, here: edge, wasHere: [.home])
            .map(\.kind), [.work])
    }

    /// Адрес, заданный рукой, старше выученного.
    func testManualOutranksLearned() {
        let manual = DestinationChips.Place(lat: 41.0, lon: 69.0, title: "ул. Нурафшон, 5")
        let chips = make(manual: [.home: manual], learned: [learnedHome], guess: nil)
        XCTAssertEqual(chips[0].place, manual)
        XCTAssertNil(chips[1].place)
    }

    /// Док и «Мои места» строят чипы одним вызовом: те же минуты, то же
    /// «стоим здесь», и новое «здесь» уходит в гистерезис следующего раза.
    func testBuildIsTheSameChainAndCarriesHere() {
        let places = DestinationChips.places(manual: [:], learned: [learnedHome, learnedWork])
        let atHome = (lat: 41.3001, lon: 69.2001)
        let built = DestinationChips.build(places: places, guess: (.work, 39 * 60), here: atHome,
                                           atRadius: 150, leaveRadius: 250)
        XCTAssertEqual(built.here, [.home])
        XCTAssertEqual(built.chips, make(learned: [learnedHome, learnedWork], guess: (.work, 39 * 60), here: atHome))
        XCTAssertEqual(built.chips.map(\.minutes), [39])

        let edge = (lat: 41.3018, lon: 69.20)
        let stays = DestinationChips.build(places: places, guess: nil, here: edge, wasHere: built.here,
                                           atRadius: 150, leaveRadius: 250)
        XCTAssertEqual(stays.here, [.home], "отошли на 200 м — ещё дома")
        XCTAssertEqual(stays.chips.map(\.kind), [.work])
        XCTAssertEqual(DestinationChips.build(places: places, guess: nil, here: nil).here, [],
                       "без точки «здесь» не бывает")
    }
}
