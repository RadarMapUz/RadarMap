//
//  MapModeTests.swift
//  RadarMapTests
//
//  Правила видимости главного экрана. Раньше это была россыпь `if` по вёрстке,
//  и «что показываем» нельзя было ни прочитать целиком, ни проверить.
//

import XCTest
@testable import RadarMap

final class MapModeTests: XCTestCase {

    func testModeFromState() {
        XCTAssertEqual(MapMode.current(isTripActive: false, hasRoute: false), .idle)
        // Маршрут построен, но не поехали — это ещё выбор цели, а не движение.
        XCTAssertEqual(MapMode.current(isTripActive: false, hasRoute: true), .idle)
        XCTAssertEqual(MapMode.current(isTripActive: true, hasRoute: false), .driving)
        XCTAssertEqual(MapMode.current(isTripActive: true, hasRoute: true), .navigating)
    }

    func testIdleShowsDestinationTools() {
        let mode = MapMode.idle
        XCTAssertTrue(mode.showsQuickDestinations)
        XCTAssertTrue(mode.showsActionBar)
        XCTAssertTrue(mode.showsRoutePanel)
        XCTAssertFalse(mode.showsTripBar)
        XCTAssertFalse(mode.showsReportButton)
        XCTAssertFalse(mode.showsManeuver)
        XCTAssertFalse(mode.followsHeading)
        XCTAssertEqual(mode.focus, .destination)
    }

    /// За рулём справочное и «куда поедем» с экрана уходит.
    func testDrivingHidesPlanningTools() {
        let mode = MapMode.driving
        XCTAssertFalse(mode.showsQuickDestinations)
        XCTAssertFalse(mode.showsActionBar)
        XCTAssertTrue(mode.showsTripBar)
        XCTAssertTrue(mode.showsReportButton)
        XCTAssertFalse(mode.showsManeuver, "маршрута нет — поворачивать некуда")
        XCTAssertTrue(mode.followsHeading)
        XCTAssertEqual(mode.focus, .speed)
    }

    /// В навигации главный — манёвр, скорость уходит на второй план.
    func testNavigatingShowsManeuver() {
        let mode = MapMode.navigating
        XCTAssertTrue(mode.showsManeuver)
        XCTAssertTrue(mode.showsTripBar)
        XCTAssertFalse(mode.showsRoutePanel, "панель вариантов — до старта")
        XCTAssertEqual(mode.focus, .maneuver)
    }

    /// Главный элемент ровно один в каждом режиме — на этом держится иерархия.
    func testFocusIsUniquePerMode() {
        let focuses = [MapMode.idle, .driving, .navigating].map(\.focus)
        XCTAssertEqual(Set(focuses).count, focuses.count)
    }
}

// MARK: - Палитра

final class ThemePaletteTests: XCTestCase {

    /// Одна ситуация — один цвет: правило состояния общее для HUD телефона,
    /// панели CarPlay, строк проездов и Итогов.
    func testSpeedLevelFollowsFineTiers() {
        // Лимита нет — оценивать нечего.
        XCTAssertEqual(Theme.speedLevel(speedKmh: 120, limitKmh: nil), .neutral)
        // В пределах допуска.
        XCTAssertEqual(Theme.speedLevel(speedKmh: 60, limitKmh: 60), .normal)
        XCTAssertEqual(Theme.speedLevel(speedKmh: 62, limitKmh: 60), .normal)
        // Выше допуска, но штрафа ещё нет (камеры прощают ~5 км/ч).
        XCTAssertEqual(Theme.speedLevel(speedKmh: 64, limitKmh: 60), .attention)
        // Попали в штрафную ступень.
        XCTAssertEqual(Theme.speedLevel(speedKmh: 67, limitKmh: 60), .alarm)
        XCTAssertEqual(Theme.speedLevel(speedKmh: 120, limitKmh: 60), .alarm)
    }

    func testToleranceIsRespected() {
        // Свой допуск из настроек: 5 км/ч сверх лимита ещё «норма».
        XCTAssertEqual(Theme.speedLevel(speedKmh: 65, limitKmh: 60, tolerance: 5), .normal)
        XCTAssertEqual(Theme.speedLevel(speedKmh: 65, limitKmh: 60, tolerance: 0), .attention)
    }

    /// Цвет типа камеры не должен совпадать с цветом тревоги: иначе красный
    /// маркер читается как «ты нарушаешь». Ровно эта ошибка и была в палитре.
    func testCameraTypeTintIsNotAlarmColor() {
        XCTAssertNotEqual(CameraType.stationaryCamera.tint, Theme.danger)
        XCTAssertNotEqual(CameraType.stationaryRadar.tint, Theme.warning)
        // Исключение — ДТП: это событие, а не характеристика точки. На
        // маркере — постоянный дневной danger (29.C): ночной светлый danger
        // с белым глифом не дотягивал до 4,5:1.
        let light = UITraitCollection(userInterfaceStyle: .light)
        XCTAssertEqual(UIColor(CameraType.accident.tint).resolvedColor(with: light),
                       UIColor(Theme.danger).resolvedColor(with: light))
    }

    // MARK: - Ориентация карты и старт/стоп поездки (У10)

    /// Никто ничего не выбирал — режим вправе решать сам.
    func testOrientationFollowsTripWhenNobodyChose() {
        XCTAssertEqual(MapState.orientationOnTripChange(active: true, current: .following,
                                                        chosenByHand: false), .heading)
        XCTAssertEqual(MapState.orientationOnTripChange(active: false, current: .heading,
                                                        chosenByHand: false), .following)
    }

    /// Выбор пальцем сильнее режима — и на старте, и на стопе.
    ///
    /// Это ровно тот случай, что был с подложкой карты: правило выглядело
    /// разумным, а на деле дважды за поездку отменяло нажатую кнопку.
    func testHandChoiceSurvivesBothEndsOfTheTrip() {
        XCTAssertNil(MapState.orientationOnTripChange(active: true, current: .following,
                                                      chosenByHand: true))
        XCTAssertNil(MapState.orientationOnTripChange(active: false, current: .heading,
                                                      chosenByHand: true))
    }

    /// Свобода — не выбор: её наступление означает протяжку пальцем, а
    /// поехавшая машина делает брошенную карту бесполезной.
    func testFreeMapReturnsToTheDriverWhenTripStarts() {
        XCTAssertEqual(MapState.orientationOnTripChange(active: true, current: .free,
                                                        chosenByHand: true), .heading)
        XCTAssertEqual(MapState.orientationOnTripChange(active: false, current: .free,
                                                        chosenByHand: true), .following)
    }

    /// Характеризация поездки 10.12: поездку начали из машины (или Siri,
    /// автостарт в кармане), экран открыли потом — смены `isTripActive` он не
    /// видел, и карта всю дорогу ехала севером вверх.
    func testTripAlreadyRunningOnAppearTurnsCourseUp() {
        XCTAssertEqual(MapState.orientationOnAppear(isTripActive: true, current: .following,
                                                    chosenByHand: false), .heading)
        XCTAssertNil(MapState.orientationOnAppear(isTripActive: false, current: .following,
                                                  chosenByHand: false), "без поездки — обзор как был")
        XCTAssertNil(MapState.orientationOnAppear(isTripActive: true, current: .following,
                                                  chosenByHand: true), "выбранный рукой север держится")
        XCTAssertNil(MapState.orientationOnAppear(isTripActive: true, current: .free,
                                                  chosenByHand: false), "карту отодвинули — возврат в приложение её не дёргает")
        XCTAssertNil(MapState.orientationOnAppear(isTripActive: true, current: .heading,
                                                  chosenByHand: false))
    }

    /// Ревью 10.12: «север», нажатый на стоянке между поездками, не держит
    /// следующую поездку — ручным для поездки считается только выбор в ней.
    func testOnlyAChoiceMadeInTheTripHoldsTheTrip() {
        let fromParking = MapState.tripHandChoice(chosenByHand: true, chosenInTrip: false)
        XCTAssertFalse(fromParking)
        XCTAssertEqual(MapState.orientationOnTripChange(active: true, current: .following, chosenByHand: fromParking),
                       .heading, "поездка после выбора на стоянке — по ходу")
        XCTAssertEqual(MapState.orientationOnAppear(isTripActive: true, current: .following,
                                                    chosenByHand: fromParking), .heading)
        let inTrip = MapState.tripHandChoice(chosenByHand: true, chosenInTrip: true)
        XCTAssertTrue(inTrip)
        XCTAssertNil(MapState.orientationOnTripChange(active: false, current: .following, chosenByHand: inTrip),
                     "выбор в поездке держится до её конца")
        XCTAssertFalse(MapState.tripHandChoice(chosenByHand: false, chosenInTrip: true))
    }

    // MARK: - Кнопка «Начать поездку» (У3)

    /// Приложение умеет начать поездку само — значит не спрашивает.
    func testStartButtonStepsBackWhenTheTripStartsItself() {
        XCTAssertEqual(TripStartPrompt.prominence(startsByItself: true), .secondary)
    }

    /// Никто, кроме человека, поездку не начнёт — кнопка обязана быть главной.
    func testStartButtonStaysMainWhenNothingElseWillStartTheTrip() {
        XCTAssertEqual(TripStartPrompt.prominence(startsByItself: false), .primary)
    }

    /// Связь с настройкой: «авто» и «умный» стартуют сами, «ручной» — нет.
    func testEveryStartModeGetsTheRightProminence() {
        XCTAssertEqual(TripStartPrompt.prominence(startsByItself: TripStartMode.auto.usesMotion),
                       .secondary)
        XCTAssertEqual(TripStartPrompt.prominence(startsByItself: TripStartMode.smart.usesMotion),
                       .secondary)
        XCTAssertEqual(TripStartPrompt.prominence(startsByItself: TripStartMode.manual.usesMotion),
                       .primary)
    }
}
