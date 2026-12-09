//
//  CarPlayTileTests.swift
//  RadarMapTests
//
//  Плитка главного экрана машины: что на ней показывается и где. Прибор с
//  09.11 стоит справа внизу, и «держать камеру в кадре» обязан это знать;
//  машина с 29.11 — внизу по центру, и плашки низа оставляют ей место.
//

import XCTest
@testable import RadarMap

final class CarPlayTileTests: XCTestCase {

    private typealias Cam = DriveCamera
    private let latitude = 41.31
    /// Плитки разной формы: узкая высокая, узкая низкая, обычные, широкая и
    /// плитка владельца (672×463, снимки 29.11).
    private let tiles: [(w: Double, h: Double)] = [(280, 380), (320, 300), (375, 420), (480, 400), (672, 463)]

    /// «Я» на плитке при доле кадра `share` — то же правило, что у карты (tileMeY).
    private func tileY(_ w: Double, _ h: Double, safeBottom: Double = 0, cursor: CursorStyle = .pickup,
                       share: Double = AppConfig.carPlayDashboardMeY) -> Double {
        CarPlaySurface.tileMeY(width: w, height: h, safeLeading: 0, safeTrailing: 0, safeBottom: safeBottom,
                               cursor: cursor, share: share)
    }

    private func tileFrame(_ tile: (w: Double, h: Double), keep: Cam.Keep?, speedKmh: Double,
                           clear: Cam.Clear? = nil) -> Cam.Frame {
        Cam.target(speedKmh: speedKmh, maneuverDistance: nil, pitchAllowed: true,
                   maxPitch: AppConfig.carPlayDashboard3DMaxPitch, screen: .car, keep: keep,
                   viewHeight: tile.h, latitude: latitude,
                   clear: clear ?? CarPlaySurface.dashboardClear(width: tile.w, height: tile.h),
                   carY: { self.tileY(tile.w, tile.h, share: $0) })
    }

    /// Строка центра точки `forward` метров впереди машины на плитке, точки сверху.
    private func row(forward: Double, frame: Cam.Frame, tile: (w: Double, h: Double)) -> Double {
        let share = Cam.rowShare(forward: forward, zoom: frame.zoom, pitchDegrees: frame.pitchDegrees,
                                 viewHeight: tile.h, carY: tileY(tile.w, tile.h, share: frame.carShare),
                                 latitude: latitude)
        return (0.5 + share) * tile.h
    }

    /// Верхняя кромка прибора (отступ 10, высота до 49 — стенд на ImageRenderer).
    private func gaugeTop(_ height: Double) -> Double { height - 59 }

    /// Без курса (карта держит поворот, которого мы не знаем) камера рядом
    /// может быть и позади: машина поднимается на прежнюю долю, и камера,
    /// которую кадр держит (на ступень дальше она помещается), встаёт над прибором.
    func testCameraWithoutCourseStaysAboveTheGauge() {
        for tile in tiles {
            for distance in [20.0, 40] {
                let keep = Cam.Keep(forward: distance, right: 0, anyDirection: true)
                let frame = tileFrame(tile, keep: keep, speedKmh: 0)
                XCTAssertEqual(frame.carShare, AppConfig.carPlayNoCourseMeShare, "\(tile)")
                let plan = Cam.plan(speedKmh: 0, maneuverDistance: nil, pitchAllowed: true,
                                    maxPitch: AppConfig.carPlayDashboard3DMaxPitch, screen: .car, keep: keep,
                                    viewHeight: tile.h, latitude: latitude,
                                    clear: CarPlaySurface.dashboardClear(width: tile.w, height: tile.h),
                                    carY: { self.tileY(tile.w, tile.h, share: $0) })
                guard plan.keepZoom != nil else { continue }
                XCTAssertLessThanOrEqual(row(forward: -distance, frame: frame, tile: tile), gaugeTop(tile.h),
                                         "\(tile), позади \(distance) м")
            }
        }
    }

    /// Без запаса камера в 40 м позади вставала под прибор: это и есть дефект.
    func testWithoutTheReserveTheCameraWouldBeUnderTheGauge() {
        let tile = (w: 320.0, h: 300.0)
        let keep = Cam.Keep(forward: 40, right: 0, anyDirection: true)
        let frame = tileFrame(tile, keep: keep, speedKmh: 0, clear: Cam.Clear(width: tile.w))
        XCTAssertGreaterThan(row(forward: -40, frame: frame, tile: tile), gaugeTop(tile.h))
    }

    /// Курс известен, камера позади: при машине внизу позади видно десятки
    /// метров, и ради неё кадр отъезжал до района. Масштаб — как без неё.
    func testCameraBehindDoesNotZoomOutTheTile() {
        for tile in tiles where !CarPlaySurface.tileLayout(width: tile.w, height: tile.h).carAboveGauge {
            for kmh in [0.0, 3, 40] {
                for keep in [Cam.Keep(forward: -40, right: 0), Cam.Keep(forward: -20, right: 4),
                             Cam.Keep(forward: -120, right: 30)] {
                    let kept = tileFrame(tile, keep: keep, speedKmh: kmh)
                    let free = tileFrame(tile, keep: nil, speedKmh: kmh)
                    XCTAssertGreaterThanOrEqual(kept.zoom, free.zoom - 1e-9, "\(tile), \(kmh) км/ч, \(keep)")
                    XCTAssertEqual(kept.carShare, AppConfig.carPlayDashboardMeY, "машина остаётся внизу")
                }
            }
        }
    }

    /// Узкая плитка: машина над прибором, но курс известен — камера позади
    /// не держится и здесь (09.12: ни на какой скорости).
    func testNarrowTileDoesNotKeepTheCameraBehindEither() {
        for tile in tiles where CarPlaySurface.tileLayout(width: tile.w, height: tile.h).carAboveGauge {
            for keep in [Cam.Keep(forward: -40, right: 0), Cam.Keep(forward: -20, right: 4)] {
                XCTAssertEqual(tileFrame(tile, keep: keep, speedKmh: 0), tileFrame(tile, keep: nil, speedKmh: 0),
                               "\(tile), \(keep)")
            }
        }
    }

    /// Машина в строке прибора (29.11): удерживаемая камера (впереди, в
    /// конусе) не заходит значком под прибор и под плашку улицы.
    func testCameraBesideTheCarStaysLeftOfTheGauge() {
        for tile in tiles where !CarPlaySurface.tileLayout(width: tile.w, height: tile.h).carAboveGauge {
            let layout = CarPlaySurface.tileLayout(width: tile.w, height: tile.h)
            let clear = CarPlaySurface.dashboardClear(width: tile.w, height: tile.h)
            let gaugeLeft = tile.w - clear.cornerWidth
            for kmh in [0.0, 20] {
                for forward in [10.0, 30, 60, 120, 200] {
                    for right in [-120.0, -60, 8, 30, 60, 120, 200] {
                        let keep = Cam.Keep(forward: forward, right: right)
                        // Позади и сбоку камера не держится вовсе (09.12).
                        guard !Cam.isPassed(keep) else { continue }
                        let frame = tileFrame(tile, keep: keep, speedKmh: kmh)
                        let plan = Cam.plan(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true,
                                            maxPitch: AppConfig.carPlayDashboard3DMaxPitch, screen: .car, keep: keep,
                                            viewHeight: tile.h, latitude: latitude, clear: clear,
                                            carY: { self.tileY(tile.w, tile.h, share: $0) })
                        guard plan.keepZoom != nil else { continue }
                        let share = Cam.rowShare(forward: forward, zoom: frame.zoom, pitchDegrees: frame.pitchDegrees,
                                                 viewHeight: tile.h, carY: tileY(tile.w, tile.h, share: frame.carShare),
                                                 latitude: latitude)
                        let y = (0.5 + share) * tile.h
                        let perPoint = Cam.metersPerPoint(zoom: frame.zoom, latitude: latitude)
                            * Cam.lateralScale(share: share, pitchDegrees: frame.pitchDegrees)
                        let x = tile.w / 2 + right / perPoint
                        let name = "\(tile), \(kmh) км/ч, \(forward)/\(right) м"
                        if y + Cam.keepMarginPoints >= layout.gaugeTop {
                            if right > 0 {
                                XCTAssertLessThanOrEqual(x + Cam.keepMarginPoints, gaugeLeft + 0.5, "прибор: \(name)")
                            } else {
                                XCTAssertGreaterThanOrEqual(x - Cam.keepMarginPoints, clear.cornerLeftWidth - 0.5,
                                                            "улица: \(name)")
                            }
                        }
                    }
                }
            }
        }
    }

    /// Сбоку с известным курсом камера не держится ни стоя, ни на ходу (09.12;
    /// до него «136 м до камеры» сбоку стоя уводила кадр мельче): ни на
    /// плитке, ни на экране машины с доком и плашкой улицы.
    func testCameraBesideIsNotKeptWhenTheCourseIsKnown() {
        for tile in tiles {
            for keep in [Cam.Keep(forward: 2, right: 136), Cam.Keep(forward: -2, right: 136),
                         Cam.Keep(forward: -12, right: 120), Cam.Keep(forward: 0, right: 120)] {
                XCTAssertEqual(tileFrame(tile, keep: keep, speedKmh: 0), tileFrame(tile, keep: nil, speedKmh: 0),
                               "\(tile), \(keep)")
            }
        }
        let corners = CarPlaySurface.carCorners(windowWidth: 940, hudLeading: 14, dockTrailing: 68, secondShown: true)
        let clear = CarPlaySurface.carClear(width: 940, height: 471, safeTop: 50, safeBottom: 0, side: 60,
                                            dock: corners.dock, street: corners.street)
        XCTAssertGreaterThan(clear.cornerWidth, 0)
        XCTAssertGreaterThan(clear.cornerLeftWidth, 0)
        func carFrame(_ keep: Cam.Keep?) -> Cam.Frame {
            Cam.target(speedKmh: 0, maneuverDistance: nil, pitchAllowed: true, screen: .car, keep: keep,
                       viewHeight: 471, latitude: latitude, clear: clear,
                       carY: { CarPlaySurface.carMeY(height: 471, safeTop: 50, safeBottom: 0, share: $0) })
        }
        XCTAssertEqual(carFrame(Cam.Keep(forward: -2, right: 136)), carFrame(nil))
        // Без курса сторона неизвестна — точка рядом держится (на ступень дальше она помещается).
        XCTAssertTrue(stride(from: 10.0, through: 200, by: 10).contains {
            carFrame(Cam.Keep(forward: $0, right: 0, anyDirection: true)).zoom < carFrame(nil).zoom
        })
    }

    func testCameraAheadDoesNotPayForTheGauge() {
        for tile in tiles {
            for (keep, kmh) in [(Cam.Keep(forward: 300, right: 0), 60.0), (Cam.Keep(forward: 150, right: 5), 40)] {
                let frame = { (clear: Cam.Clear) in
                    Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true, maxPitch: AppConfig.carPlayDashboard3DMaxPitch,
                               screen: .car, keep: keep, viewHeight: tile.h, latitude: self.latitude,
                               clear: clear, carY: { self.tileY(tile.w, tile.h, share: $0) })
                }
                XCTAssertEqual(frame(CarPlaySurface.dashboardClear(width: tile.w, height: tile.h)),
                               frame(Cam.Clear(width: tile.w, topKeepPoints: Cam.keepMarginPoints)), "\(tile)")
            }
        }
    }

    /// Прямоугольник значка «я» на плитке, точки: по центру ширины, на tileMeY.
    private func carRect(_ w: Double, _ h: Double, safeBottom: Double, cursor: CursorStyle) -> CGRect {
        let y = tileY(w, h, safeBottom: safeBottom, cursor: cursor) * h
        return CGRect(x: w / 2 - cursor.screenWidth / 2, y: y - cursor.screenHalfHeight,
                      width: cursor.screenWidth, height: cursor.screenHalfHeight * 2)
    }

    /// Машина внизу (Р1): на любой плитке значок не под прибором и не под
    /// улицей — ни по горизонтали, ни по вертикали, — и не ниже безопасной зоны.
    func testCarIsNeverUnderThePlates() {
        let shapes = tiles + stride(from: 280.0, through: 700, by: 20).flatMap { w in
            [300.0, 380, 463].map { (w: w, h: $0) }
        }
        for tile in shapes {
            for safeBottom in [0.0, 40] {
                for cursor in CursorStyle.allCases {
                    let layout = CarPlaySurface.tileLayout(width: tile.w, height: tile.h, safeBottom: safeBottom,
                                                           cursorWidth: cursor.screenWidth)
                    let car = carRect(tile.w, tile.h, safeBottom: safeBottom, cursor: cursor)
                    let name = "\(tile), низ \(safeBottom), \(cursor)"
                    XCTAssertLessThanOrEqual(car.maxY, tile.h - safeBottom - AppConfig.carPlayMeBottomGapPoints + 1e-6,
                                             name)
                    let inset = AppConfig.carPlayGaugeInset
                    let gaugeWidth = CarPlaySurface.tileGauge(room: layout.gaugeRoom, extra: false).width
                    let gauge = CGRect(x: tile.w - inset - min(gaugeWidth, layout.gaugeRoom), y: layout.gaugeTop,
                                       width: min(gaugeWidth, layout.gaugeRoom), height: AppConfig.carPlayGaugeHeight)
                    XCTAssertFalse(car.intersects(gauge), "прибор: \(name)")
                    if let street = layout.streetWidth {
                        let pill = CGRect(x: inset, y: layout.gaugeTop, width: street,
                                          height: AppConfig.carPlayGaugeHeight)
                        XCTAssertFalse(car.intersects(pill), "улица: \(name)")
                        XCTAssertFalse(pill.intersects(gauge), "улица и прибор: \(name)")
                    }
                    if !layout.carAboveGauge {
                        XCTAssertGreaterThanOrEqual(gauge.minX - car.maxX, AppConfig.carPlayMeSideGapPoints - 1e-6, name)
                    }
                }
            }
        }
    }

    /// Плитка владельца и обычная — машина на 0,86–0,90 высоты, как у Яндекса (0,91).
    func testCarSitsLowOnTheOwnersTile() {
        for tile in [(w: 672.0, h: 463.0), (w: 480, h: 400), (w: 375, h: 420)] {
            for cursor in CursorStyle.allCases {
                let y = tileY(tile.w, tile.h, cursor: cursor)
                XCTAssertTrue((0.86...0.90).contains(y), "\(tile), \(cursor): \(y)")
            }
        }
        // Системная полоса прибытия, если она в безопасной зоне, — машина над ней.
        let y = tileY(672, 463, safeBottom: 40) * 463
        XCTAssertLessThanOrEqual(y + CursorStyle.pickup.screenHalfHeight, 463 - 40 - AppConfig.carPlayMeBottomGapPoints)
    }

    /// Не хватает места — сначала уходит улица, затем прибор сжимается до
    /// «скорость + знак», и только на самой узкой машина встаёт над прибором.
    func testPlatesGiveWayInOrder() {
        let owner = CarPlaySurface.tileLayout(width: 672, height: 463)
        XCTAssertNotNil(owner.streetWidth)
        XCTAssertEqual(CarPlaySurface.tileGauge(room: owner.gaugeRoom, extra: false), .full, "скорость, знак, камера")
        XCTAssertFalse(owner.carAboveGauge)
        let medium = CarPlaySurface.tileLayout(width: 480, height: 400)
        XCTAssertEqual(CarPlaySurface.tileGauge(room: medium.gaugeRoom, extra: false), .compact)
        XCTAssertFalse(medium.carAboveGauge)
        let narrow = CarPlaySurface.tileLayout(width: 320, height: 300)
        XCTAssertNil(narrow.streetWidth)
        XCTAssertTrue(narrow.carAboveGauge)
        XCTAssertLessThan(tileY(320, 300), AppConfig.carPlayDashboardMeY, "машина над прибором")
    }

    /// Д.3: «камер впереди N» уходит раньше расстояния до камеры, встаёт только
    /// правее машины и не кладёт прибор на значок — на ширинах 280–700.
    func testCamerasAheadGiveWayBeforeTheCameraDistance() {
        for width in stride(from: 280.0, through: 700, by: 10) {
            for cursor in CursorStyle.allCases {
                let layout = CarPlaySurface.tileLayout(width: width, height: 400, cursorWidth: cursor.screenWidth)
                let name = "\(width), \(cursor)"
                for extra in [false, true] {
                    let gauge = CarPlaySurface.tileGauge(room: layout.gaugeRoom, extra: extra)
                    guard layout.fitsCamerasAhead(gauge) else { continue }
                    XCTAssertNotEqual(gauge, .compact, "без камеры нет и счётчика: \(name)")
                    XCTAssertFalse(layout.carAboveGauge, "узкую плитку не расширяет: \(name)")
                    XCTAssertLessThanOrEqual(gauge.width + AppConfig.carPlayGaugeAheadWidth, layout.gaugeRoom, name)
                }
                XCTAssertLessThanOrEqual(layout.widestGaugeWidth, layout.gaugeRoom, name)
            }
        }
        // Плитка владельца 672×463 — счётчик виден; 600 — камера с расстоянием остаётся, счётчик ушёл.
        let owner = CarPlaySurface.tileLayout(width: 672, height: 463)
        XCTAssertTrue(owner.fitsCamerasAhead(.full))
        let medium = CarPlaySurface.tileLayout(width: 600, height: 400)
        XCTAssertEqual(CarPlaySurface.tileGauge(room: medium.gaugeRoom, extra: false), .full)
        XCTAssertFalse(medium.fitsCamerasAhead(.full))
        // 320×300: машина над прибором, прибор не шире прежнего.
        let narrow = CarPlaySurface.tileLayout(width: 320, height: 300)
        XCTAssertFalse(narrow.fitsCamerasAhead(CarPlaySurface.tileGauge(room: narrow.gaugeRoom, extra: false)))
        XCTAssertEqual(narrow.widestGaugeWidth, CarPlaySurface.TileGauge.full.width)
    }

    /// 3.6: значок погоды в доке машины — низший приоритет: уходит первым,
    /// прибытие и круг скорости ради него не сжимаются и на машину он не ложится.
    func testDockWeatherGoesFirst() {
        for window in stride(from: 300.0, through: 1920, by: 20) {
            let trailing = 68.0
            let dock = CarPlaySurface.carDock(windowWidth: window, hudLeading: 14, dockTrailing: trailing)
            let carRight = window / 2 + CursorStyle.largestWidth / 2 + AppConfig.carPlayMeSideGapPoints
            for second in [nil, dock.secondUsed(arrival: true, ghost: false), dock.secondUsed(arrival: false, ghost: true)] {
                guard dock.fitsWeather(second: second) else { continue }
                let left = window - trailing - AppConfig.carPlaySpeedBadgeWidth - (second.map { $0 + 10 } ?? 0)
                    - AppConfig.carPlayDockWeatherWidth
                XCTAssertGreaterThanOrEqual(left, carRight - 1e-9, "\(window), вторая \(String(describing: second))")
                XCTAssertEqual(dock.speed, .full)
            }
        }
        // 800 с прибытием: места нет — уходит погода, прибытие остаётся; без маршрута — есть.
        let car = CarPlaySurface.carDock(windowWidth: 800, hudLeading: 14, dockTrailing: 68)
        XCTAssertNotNil(car.arrival)
        XCTAssertFalse(car.fitsWeather(second: car.secondUsed(arrival: true, ghost: false)))
        XCTAssertTrue(car.fitsWeather(second: nil))
        let wide = CarPlaySurface.carDock(windowWidth: 1280, hudLeading: 14, dockTrailing: 68)
        XCTAssertTrue(wide.fitsWeather(second: wide.secondUsed(arrival: true, ghost: false)))
        XCTAssertFalse(CarPlaySurface.carDock(windowWidth: 380, hudLeading: 14, dockTrailing: 68).fitsWeather(second: nil))
    }

    /// 09.12: поездка без маршрута — подпись широкого прибора; постройка и
    /// призрак старше, при маршруте подписи поездки нет (Р2).
    func testTileTripLineWithoutARoute() {
        XCTAssertEqual(CarPlaySurface.tileLine(building: false, hasRoute: false, hasGhost: false, tripActive: true), .trip)
        XCTAssertEqual(CarPlaySurface.tileLine(building: false, hasRoute: false, hasGhost: true, tripActive: true), .ghost)
        XCTAssertEqual(CarPlaySurface.tileLine(building: true, hasRoute: false, hasGhost: true, tripActive: true), .building)
        XCTAssertNil(CarPlaySurface.tileLine(building: false, hasRoute: true, hasGhost: false, tripActive: true),
                     "при ведении время рисует системная полоса плитки")
        XCTAssertNil(CarPlaySurface.tileLine(building: false, hasRoute: false, hasGhost: false, tripActive: false))
    }

    /// 09.12 (ревью): маршрут без навигационной сессии — выбор или уступленное
    /// ведение — плитка показывает своё прибытие, а не пустое место.
    func testTileArrivalWhenTheSystemDoesNotDrawIt() {
        func owns(_ phase: NavigationFlow.Phase, yielded: Bool = false) -> Bool {
            !CarPlaySurface.tileSystemDrawsArrival(phase: phase, yielded: yielded)
        }
        XCTAssertTrue(owns(.choosing), "маршрут без поездки — системной полосы нет")
        XCTAssertTrue(owns(.guiding, yielded: true), "ведёт другой навигатор")
        XCTAssertFalse(owns(.guiding), "навигационная сессия — время в системной полосе (Р2)")
        XCTAssertEqual(CarPlaySurface.tileLine(building: false, hasRoute: true, ownsArrival: owns(.choosing),
                                               hasGhost: false, tripActive: false), .arrival)
        XCTAssertNil(CarPlaySurface.tileLine(building: false, hasRoute: true, ownsArrival: owns(.guiding),
                                             hasGhost: false, tripActive: true))
        XCTAssertEqual(CarPlaySurface.tileLine(building: true, hasRoute: true, ownsArrival: true,
                                               hasGhost: false, tripActive: false), .building, "постройка старше")
        let owner = CarPlaySurface.tileLayout(width: 672, height: 463)
        let gauge = CarPlaySurface.tileGauge(room: owner.gaugeRoom, extra: true)
        XCTAssertEqual(CarPlaySurface.tileExtra(line: .arrival, gauge: gauge, layout: owner), .short,
                       "плитка 672: «09:12» в месте счётчика камер, камера с расстоянием остаётся")
        XCTAssertNil(CarPlaySurface.tileExtra(line: .ghost, gauge: gauge, layout: owner))
    }

    /// Плитка владельца 672×463: широкий прибор (340) правее машины не встаёт,
    /// поэтому пробег — в месте счётчика «камер впереди»; камеру с расстоянием
    /// поездка не вытесняет. Широкий прибор — км и время; узкая плитка — ничего.
    func testTileTripFitsBesideTheCamera() {
        func trip(_ width: Double, _ height: Double, line: CarPlaySurface.TileLine? = .trip) -> CarPlaySurface.TileExtra? {
            let layout = CarPlaySurface.tileLayout(width: width, height: height)
            let gauge = CarPlaySurface.tileGauge(room: layout.gaugeRoom, extra: line != nil)
            return CarPlaySurface.tileExtra(line: line, gauge: gauge, layout: layout)
        }
        XCTAssertEqual(trip(672, 463), .short)
        XCTAssertEqual(trip(1000, 463), .line)
        XCTAssertNil(trip(480, 400), "сжатый прибор — скорость и знак")
        XCTAssertNil(trip(320, 300), "машина над прибором — прибор не шире")
        XCTAssertNil(trip(1000, 463, line: .ghost), "догадка старше поездки")
        for width in stride(from: 280.0, through: 1200, by: 10) {
            let layout = CarPlaySurface.tileLayout(width: width, height: 400)
            let gauge = CarPlaySurface.tileGauge(room: layout.gaugeRoom, extra: true)
            switch CarPlaySurface.tileExtra(line: .trip, gauge: gauge, layout: layout) {
            case .short?:
                XCTAssertEqual(gauge, .full, "\(width): камера с расстоянием остаётся")
                XCTAssertLessThanOrEqual(gauge.width + AppConfig.carPlayGaugeAheadWidth, layout.widestGaugeWidth,
                                         "\(width): кадр плитки уже держит камеру левее такого прибора")
            case .line?:
                XCTAssertEqual(gauge, .wide)
                XCTAssertLessThanOrEqual(gauge.width, layout.gaugeRoom)
            case nil:
                break
            }
        }
    }

    /// Капсула поездки — та же ступень, что прибытие, и честно: её текст
    /// обрезается по ступени, поэтому погода, пущенная по этой оценке, не
    /// столкнёт док на машину даже с длинной узбекской подписью.
    func testDockTripCapsuleTakesTheArrivalStep() {
        let car = CarPlaySurface.carDock(windowWidth: 800, hudLeading: 14, dockTrailing: 68)
        XCTAssertEqual(car.arrival, .compact)
        XCTAssertEqual(car.secondUsed(arrival: false, ghost: false, trip: true),
                       CarPlaySurface.tripTextWidth(.compact) + 28, "сжатая: текст и поля капсулы")
        XCTAssertFalse(car.fitsWeather(second: car.secondUsed(arrival: false, ghost: false, trip: true)))
        let wide = CarPlaySurface.carDock(windowWidth: 1280, hudLeading: 14, dockTrailing: 68)
        XCTAssertEqual(wide.arrival, .full)
        XCTAssertEqual(wide.secondUsed(arrival: false, ghost: false, trip: true),
                       CarPlaySurface.tripTextWidth(.full) + 28 + 50, "целиком: текст, значок с зазором и поля")
        // Капсула по оценке не заходит в полосу «я» ни на одном окне.
        for window in stride(from: 300.0, through: 1920, by: 10) {
            let dock = CarPlaySurface.carDock(windowWidth: window, hudLeading: 14, dockTrailing: 68)
            guard let used = dock.secondUsed(arrival: false, ghost: false, trip: true) else { continue }
            XCTAssertLessThanOrEqual(used, dock.secondWidth ?? 0, "\(window)")
        }
        XCTAssertNil(CarPlaySurface.carDock(windowWidth: 380, hudLeading: 14, dockTrailing: 68)
            .secondUsed(arrival: false, ghost: false, trip: true), "узко — капсулы нет")
    }

    /// Р2: при ведении в приборе нет времени в пути — подпись только без маршрута и при месте.
    func testGaugeExtraOnlyWithRoom() {
        XCTAssertEqual(CarPlaySurface.tileGauge(room: 400, extra: true), .wide)
        XCTAssertEqual(CarPlaySurface.tileGauge(room: 400, extra: false), .full)
        XCTAssertEqual(CarPlaySurface.tileGauge(room: 288, extra: true), .full)
        XCTAssertEqual(CarPlaySurface.tileGauge(room: 150, extra: true), .compact)
    }

    /// Наклон плитки: один угол ведения (45°) и во «Вождении 3D» (потолок 52° выше него).
    func testTilePitchAt50() {
        for maxPitch in [CarPlaySurface.dashboard.maxPitch(drive3D: false),
                         CarPlaySurface.dashboard.maxPitch(drive3D: true)] {
            let frame = Cam.target(speedKmh: 50, maneuverDistance: nil, pitchAllowed: true, maxPitch: maxPitch,
                                   screen: .car, viewHeight: 463, latitude: latitude,
                                   clear: CarPlaySurface.dashboardClear(width: 672, height: 463),
                                   carY: { self.tileY(672, 463, share: $0) })
            XCTAssertEqual(frame.pitchDegrees, AppConfig.driveFollowPitchDegrees)
        }
        XCTAssertEqual(CarPlaySurface.dashboard.maxPitch(drive3D: true), AppConfig.driveFollowPitchDegrees)
        let hot = Cam.target(speedKmh: 50, maneuverDistance: nil,
                             pitchAllowed: CarPlaySurface.dashboard.pitchAllowed(performance: .reduced),
                             maxPitch: 52, screen: .car, viewHeight: 463, latitude: latitude, carY: { _ in 0.85 })
        XCTAssertEqual(hot.pitchDegrees, 0, "горячий телефон — плоско")
    }

    /// Плитка владельца: в городе (до 50 км/ч, 09.12) — масштаб полос, на
    /// быстрой дороге впереди не меньше 340 м, на магистрали — 480 м.
    func testOwnersTileSeesFarAhead() {
        func ahead(_ kmh: Double) -> Double {
            let frame = tileFrame((672, 463), keep: nil, speedKmh: kmh)
            return Cam.visibleAhead(zoom: frame.zoom, pitchDegrees: frame.pitchDegrees, viewHeight: 463,
                                    carY: tileY(672, 463, share: frame.carShare), latitude: latitude)
        }
        XCTAssertEqual(tileFrame((672, 463), keep: nil, speedKmh: 50).zoom, Cam.laneZoom)
        XCTAssertGreaterThanOrEqual(ahead(65), 340)
        XCTAssertGreaterThanOrEqual(ahead(100), 480)
    }

    /// Курс появился — машина плавно уходит вниз, а не прыгает (τ 2 с).
    func testCarGlidesDownWhenTheCourseArrives() {
        let tile = (w: 672.0, h: 463.0)
        let t0 = Date(timeIntervalSince1970: 1_000)
        var smoother = Cam.Smoother()
        let noCourse = tileFrame(tile, keep: Cam.Keep(forward: 40, right: 0, anyDirection: true), speedKmh: 0)
        _ = smoother.step(toward: noCourse, at: t0)
        let course = tileFrame(tile, keep: Cam.Keep(forward: 40, right: 0), speedKmh: 0)
        XCTAssertEqual(course.carShare, AppConfig.carPlayDashboardMeY)
        var last = noCourse.carShare
        for second in 1...12 {
            let share = smoother.step(toward: course, at: t0.addingTimeInterval(Double(second) * 0.5)).carShare
            XCTAssertGreaterThanOrEqual(share, last - 1e-9, "вниз, без отскока")
            XCTAssertLessThanOrEqual(share - last, 0.08, "без прыжка за полсекунды")
            last = share
        }
        XCTAssertEqual(smoother.step(toward: course, at: t0.addingTimeInterval(20)).carShare,
                       AppConfig.carPlayDashboardMeY, accuracy: 0.005)
    }

    func testNoSignalReplacesTheFrozenDistance() {
        typealias Cue = CarPlayCameraCue
        XCTAssertEqual(Cue.gaugeCamera(signalStale: true, distance: 250, straight: 240), .noSignal)
        XCTAssertEqual(Cue.gaugeCamera(signalStale: true, distance: nil, straight: 0), .noSignal)
        XCTAssertEqual(Cue.gaugeCamera(signalStale: false, distance: 250, straight: 240), .distance)
        XCTAssertEqual(Cue.gaugeCamera(signalStale: false, distance: nil, straight: 0), .hidden)
        XCTAssertEqual(Cue.gaugeCamera(signalStale: false, distance: 0, straight: 50), .hidden, "камера за спиной")
        XCTAssertEqual(Cue.gaugeCamera(signalStale: false, distance: AppConfig.carPlayNearestCameraMeters + 1,
                                       straight: 4000), .hidden)
    }

    /// План 03.12, 6.4: на плитке подпись внизу слева — не под карточкой
    /// манёвра сверху и не под прибором справа; над улицей, если та есть.
    func testAttributionLeavesTheGaugeAndManeuverCorners() {
        XCTAssertTrue(CarPlaySurface.dashboard.attributionAtLeading)
        XCTAssertFalse(CarPlaySurface.car.attributionAtLeading)
        let row = AppConfig.carPlayGaugeInset + AppConfig.carPlayGaugeHeight
        XCTAssertNotNil(CarPlaySurface.tileLayout(width: 800, height: 400).streetWidth)
        XCTAssertGreaterThan(CarPlaySurface.tileAttributionBottom(width: 800, height: 400), row, "над улицей")
        XCTAssertNil(CarPlaySurface.tileLayout(width: 375, height: 400).streetWidth)
        XCTAssertFalse(CarPlaySurface.tileLayout(width: 375, height: 400).carAboveGauge)
        XCTAssertEqual(CarPlaySurface.tileAttributionBottom(width: 375, height: 400), AppConfig.carPlayGaugeInset,
                       "угол свободен — у края")
        XCTAssertGreaterThan(CarPlaySurface.tileAttributionBottom(width: 320, height: 300), row,
                             "узкая плитка: строка низа на всю ширину — над ней")
    }

    func testStreetOnlyOnAWideTile() {
        func street(_ w: Double) -> Double? { CarPlaySurface.tileLayout(width: w, height: 400).streetWidth }
        XCTAssertNil(street(280))
        XCTAssertNil(street(375))
        XCTAssertNotNil(street(480))
        XCTAssertNotNil(street(672))
        // Улица не шире места левее машины.
        XCTAssertLessThanOrEqual(street(672) ?? 0, 336 - CursorStyle.largestWidth / 2 - 12 - 10 + 1e-9)
    }

    func testArrivalNeedsRoomForItsLongestText() {
        // Прибор «120 · знак · 1,2 км · 1 ч 20 мин» — 329 pt при крупном тексте.
        XCTAssertGreaterThanOrEqual(AppConfig.carPlayGaugeArrivalWidth, 329)
    }

    func testFuelOnTheTile() {
        func decide(_ surface: MapDetailPolicy.Surface, route: Bool,
                    level: Drive3D.TileLevel = .full) -> MapDetailPolicy.Decision {
            var c = MapDetailPolicy.Context(surface: surface, tripActive: true, standing: false, hasRoute: route)
            c.tile = level
            return MapDetailPolicy.decide(c)
        }
        XCTAssertEqual(decide(.dashboard, route: false).fuel, .nearby)
        // Р5 (план 29.11): заправки на плитке всегда — с маршрутом по пути;
        // на «лёгкой» ступени — как раньше, только линия и камеры.
        XCTAssertEqual(decide(.dashboard, route: true).fuel, .ahead(AppConfig.mapDetailFuelAheadCar))
        XCTAssertEqual(decide(.dashboard, route: true, level: .lite).fuel, .hidden)
        XCTAssertEqual(decide(.cluster, route: false).fuel, .hidden)
    }

    func testTileAloneMeansTheCarIsConnected() {
        var presence = CarPlayPresence()
        XCTAssertFalse(presence.isConnected)
        presence.dashboardChanged(connected: true)
        XCTAssertTrue(presence.isConnected, "плитка без основной сцены — машина подключена")
        presence.setMain(true)
        presence.setMain(false)
        XCTAssertTrue(presence.isConnected, "основная ушла, плитка осталась")
        presence.dashboardChanged(connected: false)
        XCTAssertFalse(presence.isConnected)
    }

    func testLateDisconnectOfAnOldTileDoesNotDropTheLiveOne() {
        var presence = CarPlayPresence()
        presence.dashboardChanged(connected: true)
        presence.dashboardChanged(connected: true)
        presence.dashboardChanged(connected: false)
        XCTAssertTrue(presence.isConnected)
    }

    // MARK: - Чип «нет сети»

    func testOfflineChipOnlyWhenTheMapHasNowhereToLoadFrom() {
        typealias Surface = CarPlaySurface
        let wide: CGFloat = 480
        XCTAssertNil(Surface.tileMapChip(isOnline: true, tileServerDown: false, hasOfflineArea: false, width: wide))
        XCTAssertNil(Surface.tileMapChip(isOnline: false, tileServerDown: false, hasOfflineArea: true, width: wide),
                     "скачанная область рисует карту")
        XCTAssertNil(Surface.tileMapChip(isOnline: true, tileServerDown: true, hasOfflineArea: true, width: wide))
        XCTAssertEqual(Surface.tileMapChip(isOnline: false, tileServerDown: false, hasOfflineArea: false, width: wide),
                       .noNetwork(compact: false))
        XCTAssertEqual(Surface.tileMapChip(isOnline: true, tileServerDown: true, hasOfflineArea: false, width: wide),
                       .serverDown(compact: false), "связь есть — «нет сети» было бы неправдой")
    }

    func testNarrowTileGetsOnlyTheGlyph() {
        for width: CGFloat in [0, 280, 320, AppConfig.carPlayTileChipTextWidth - 1] {
            XCTAssertEqual(CarPlaySurface.tileMapChip(isOnline: false, tileServerDown: false, hasOfflineArea: false,
                                                      width: width), .noNetwork(compact: true), "\(width)")
        }
        XCTAssertEqual(CarPlaySurface.tileMapChip(isOnline: false, tileServerDown: false, hasOfflineArea: false,
                                                  width: AppConfig.carPlayTileChipTextWidth),
                       .noNetwork(compact: false))
    }

    // MARK: - Камера у верхней кромки (09.11)

    private struct KeepScreen {
        let name: String
        let height: Double
        let clear: Cam.Clear
        let maxPitch: Double
        let carY: (Double) -> Double
    }

    /// Половина значка тревоги: 38 точек.
    private let iconHalf = 19.0

    private func carScreen(_ width: Double, _ height: Double) -> KeepScreen {
        let top = 50.0
        return KeepScreen(name: "машина \(Int(width))×\(Int(height))", height: height,
                          clear: CarPlaySurface.carClear(width: width, height: height, safeTop: top, safeBottom: 0,
                                                         side: 60),
                          maxPitch: AppConfig.engineMapPitchDegrees,
                          carY: { share in CarPlaySurface.carMeY(height: height, safeTop: top, safeBottom: 0,
                                                                 share: share) })
    }

    private func tileScreen(_ width: Double, _ height: Double) -> KeepScreen {
        KeepScreen(name: "плитка \(Int(width))×\(Int(height))", height: height,
                   clear: CarPlaySurface.dashboardClear(width: width, height: height),
                   maxPitch: AppConfig.carPlayDashboard3DMaxPitch,
                   carY: { share in self.tileY(width, height, share: share) })
    }

    private var keepScreens: [KeepScreen] {
        [carScreen(800, 480), carScreen(940, 471), carScreen(1000, 382),
         tileScreen(280, 380), tileScreen(375, 420), tileScreen(480, 400), tileScreen(320, 300),
         tileScreen(672, 463)]
    }

    private func keepFrame(_ s: KeepScreen, kmh: Double, forward: Double, turn: Double? = nil,
                           margin: Bool = true) -> Cam.Frame {
        var clear = s.clear
        if !margin { clear.topKeepPoints = 0 }
        return Cam.target(speedKmh: kmh, maneuverDistance: turn, pitchAllowed: true, maxPitch: s.maxPitch, screen: .car,
                          keep: Cam.Keep(forward: forward, right: 0), viewHeight: s.height, latitude: latitude,
                          clear: clear, carY: s.carY)
    }

    /// Камеру держит кадр (на ступень дальше она помещается).
    private func kept(_ s: KeepScreen, kmh: Double, forward: Double, margin: Bool = true) -> Bool {
        var clear = s.clear
        if !margin { clear.topKeepPoints = 0 }
        return Cam.plan(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true, maxPitch: s.maxPitch, screen: .car,
                        keep: Cam.Keep(forward: forward, right: 0), viewHeight: s.height, latitude: latitude,
                        clear: clear, carY: s.carY).keepZoom != nil
    }

    /// Запас от кромки до центра значка, точки экрана.
    private func topGap(_ s: KeepScreen, _ f: Cam.Frame, forward: Double) -> Double {
        let row = Cam.rowShare(forward: forward, zoom: f.zoom, pitchDegrees: f.pitchDegrees, viewHeight: s.height,
                               carY: s.carY(f.carShare), latitude: latitude)
        return (0.5 + row - s.clear.top) * s.height
    }

    func testCameraIconIsWholeUnderTheBarOnEveryRealScreen() {
        for s in keepScreens {
            for kmh in [40.0, 50, 60, 80, 100] {
                for forward in stride(from: 150.0, through: 480, by: 30) {
                    let f = keepFrame(s, kmh: kmh, forward: forward)
                    guard kept(s, kmh: kmh, forward: forward) else { continue }
                    XCTAssertGreaterThanOrEqual(topGap(s, f, forward: forward), iconHalf,
                                                "\(s.name), \(kmh) км/ч, камера в \(forward) м")
                }
            }
        }
    }

    /// Дефект, из-за которого всё это: метровый запас на наклоне давал 7–9
    /// точек, и значок стоял наполовину под баром.
    func testWithoutPointMarginTheIconWasHalfUnderTheBar() {
        let s = carScreen(940, 471)
        // Дальняя камера, которую кадр держит и с запасом, и без него (55°, 09.12).
        let shown = stride(from: 300.0, through: 495, by: 5).filter {
            kept(s, kmh: 60, forward: $0) && kept(s, kmh: 60, forward: $0, margin: false)
                && keepFrame(s, kmh: 60, forward: $0).zoom < Cam.zoom(.fast, screen: .car) - 1e-9
        }
        let forward = try? XCTUnwrap(shown.last)
        let d = forward ?? 0
        XCTAssertLessThan(topGap(s, keepFrame(s, kmh: 60, forward: d, margin: false), forward: d), iconHalf)
        XCTAssertEqual(topGap(s, keepFrame(s, kmh: 60, forward: d), forward: d), Cam.keepMarginPoints, accuracy: 0.5)
    }

    func testTopMarginNeverWorseThanBefore() {
        for s in keepScreens {
            for kmh in [15.0, 30, 40, 60, 90] {
                for forward in stride(from: 60.0, through: 495, by: 15) where kept(s, kmh: kmh, forward: forward) {
                    XCTAssertGreaterThanOrEqual(topGap(s, keepFrame(s, kmh: kmh, forward: forward), forward: forward) + 1e-6,
                                                topGap(s, keepFrame(s, kmh: kmh, forward: forward, margin: false),
                                                       forward: forward),
                                                "\(s.name), \(kmh) км/ч, \(forward) м")
                }
            }
        }
    }

    func testZoomDoesNotJumpAsTheCameraApproaches() {
        for s in keepScreens {
            for kmh in stride(from: 0.0, through: 110, by: 10) {
                var previous: Double?
                let tier = Cam.Tier.plain(speedKmh: kmh)
                // Без памяти единственный скачок — порог «на ступень дальше видна»
                // (не больше ступени; Director держит его до проезда камеры).
                let step = Cam.zoom(tier, screen: .car) - Cam.keepFloor(tier, screen: .car)
                for forward in stride(from: 495.0, through: 40, by: -5) {
                    let f = keepFrame(s, kmh: kmh, forward: forward)
                    if let previous {
                        XCTAssertLessThanOrEqual(abs(f.zoom - previous), step + 0.15,
                                                 "\(s.name), \(kmh) км/ч, \(forward) м")
                    }
                    previous = f.zoom
                    let before = keepFrame(s, kmh: kmh, forward: forward, margin: false)
                    // Узкая низкая плитка 320×300 при 55° (09.12) — 0,39 (при 52° было 0,32),
                    // остальные — до 0,31.
                    let limit = s.name == "плитка 320×300" ? 0.4 : 0.32
                    XCTAssertLessThanOrEqual(before.zoom - f.zoom, limit, "запас стоит доли уровня: \(s.name)")
                }
            }
        }
    }

    func testLanesAtAManeuverAreNotLost() {
        for s in keepScreens.prefix(3) {
            for kmh in [10.0, 20, 30, 40, 50, 60] {
                let window = min(Cam.maneuverWindowMax, max(Cam.maneuverWindowMin, kmh / 3.6 * Cam.maneuverLeadSeconds))
                for turn in stride(from: 40.0, to: window, by: 10) {
                    for forward in stride(from: 40.0, through: 480, by: 10) {
                        let before = keepFrame(s, kmh: kmh, forward: forward, turn: turn, margin: false)
                        let after = keepFrame(s, kmh: kmh, forward: forward, turn: turn)
                        let name = "\(s.name), \(kmh) км/ч, поворот \(turn), камера \(forward)"
                        XCTAssertGreaterThanOrEqual(after.zoom + 1e-9, min(before.zoom, Cam.laneZoom), name)
                        if turn <= Cam.maneuverCloseMeters {
                            XCTAssertGreaterThanOrEqual(after.zoom + 1e-9, Cam.laneZoom, name)
                        }
                    }
                }
            }
        }
    }

    // MARK: - Низ экрана машины (29.11)

    /// Окна CarPlay и левый край HUD: без навигации и с системными
    /// карточками слева (в навигации безопасная зона начинается за ними).
    private let carWindows: [Double] = [800, 940, 1015, 1280, 1920]

    /// Улица — в левом углу, док — правее машины: середина низа свободна,
    /// между плашками и значком не меньше 12 pt.
    func testCarScreenBottomLeavesTheMiddleToTheCar() {
        for window in carWindows {
            for leading in [14.0, 260] {
                for limitBadge in [false, true] {
                    let trailing = 68.0
                    let dock = CarPlaySurface.carDock(windowWidth: window, hudLeading: leading,
                                                      dockTrailing: trailing, limitBadge: limitBadge)
                    let half = CursorStyle.largestWidth / 2
                    let name = "\(window), слева \(leading), знак \(limitBadge)"
                    XCTAssertEqual(dock.speed, .full, name)
                    if let street = dock.streetWidth {
                        XCTAssertLessThanOrEqual(leading + street, window / 2 - half - 12 + 1e-9, name)
                        XCTAssertGreaterThanOrEqual(street, AppConfig.carPlayStreetMinWidth)
                        if limitBadge {
                            let badgeLeft = window / 2 - Double(AppConfig.limitBadgeGapPoints)
                                - AppConfig.carPlayLimitBadgeWidth
                            XCTAssertLessThanOrEqual(leading + street, badgeLeft, "знак лимита открыт: \(name)")
                        }
                    }
                    if let second = dock.secondWidth {
                        let left = window - trailing - AppConfig.carPlaySpeedBadgeWidth - 10 - second
                        XCTAssertGreaterThanOrEqual(left, window / 2 + half + 12 - 1e-9, name)
                    }
                }
            }
        }
        // Окно 800 с широкой колонкой кнопок: прибытие — хотя бы сжатое.
        let narrowButtons = CarPlaySurface.carDock(windowWidth: 800, hudLeading: 14, dockTrailing: 76)
        XCTAssertNotNil(narrowButtons.arrival)
        XCTAssertEqual(CarPlaySurface.carDock(windowWidth: 1280, hudLeading: 14, dockTrailing: 76).arrival, .full)
        // Обычный экран без навигации — улица есть; с карточками слева на 800 — уходит.
        XCTAssertNotNil(CarPlaySurface.carDock(windowWidth: 800, hudLeading: 14, dockTrailing: 68).streetWidth)
        XCTAssertNil(CarPlaySurface.carDock(windowWidth: 800, hudLeading: 260, dockTrailing: 68).streetWidth)
    }

    /// Узкое окно: круг скорости меньше или никак, но не на значке.
    func testSpeedBadgeNeverLandsOnTheCar() {
        for window in stride(from: 300.0, through: 900, by: 20) {
            let trailing = 68.0
            let dock = CarPlaySurface.carDock(windowWidth: window, hudLeading: 14, dockTrailing: trailing)
            let carRight = window / 2 + CursorStyle.largestWidth / 2 + AppConfig.carPlayMeSideGapPoints
            let badgeLeft = window - trailing - AppConfig.carPlaySpeedBadgeWidth * dock.speed.scale
            if dock.speed != .hidden { XCTAssertGreaterThanOrEqual(badgeLeft, carRight - 1e-9, "\(window)") }
            if dock.speed != .full { XCTAssertNil(dock.secondWidth, "\(window)") }
        }
        XCTAssertEqual(CarPlaySurface.carDock(windowWidth: 380, hudLeading: 14, dockTrailing: 68).speed, .compact)
        XCTAssertEqual(CarPlaySurface.carDock(windowWidth: 320, hudLeading: 14, dockTrailing: 68).speed, .hidden)
        XCTAssertEqual(CarPlaySurface.carDock(windowWidth: 800, hudLeading: 14, dockTrailing: 68).speed, .full)
    }

    /// Машина на экране машины — на 0,86–0,90 высоты, значок над полем HUD.
    func testCarScreenCarSitsLow() {
        for h in [480.0, 471, 382] {
            for cursor in CursorStyle.allCases {
                let y = CarPlaySurface.carMeY(height: h, safeTop: 50, safeBottom: 0,
                                              cursorHalf: cursor.screenHalfHeight)
                // Низкий экран 382 pt — 0,86 с округлением: низ значка упирается в поле HUD.
                XCTAssertTrue(((h < 400 ? 0.855 : 0.86)...0.90).contains(y), "\(h), \(cursor): \(y)")
                XCTAssertLessThanOrEqual(y * h + cursor.screenHalfHeight,
                                         h - 12 - AppConfig.carPlayMeBottomGapPoints + 1e-6)
            }
        }
    }

    /// Курс известен, камера позади — экран машины тоже не отъезжает ради неё.
    func testCameraBehindDoesNotZoomOutTheCarScreen() {
        for s in keepScreens.prefix(3) {
            for kmh in [0.0, 40] {
                for keep in [Cam.Keep(forward: -40, right: 0), Cam.Keep(forward: -120, right: 30)] {
                    func frame(_ keep: Cam.Keep?) -> Cam.Frame {
                        Cam.target(speedKmh: kmh, maneuverDistance: nil, pitchAllowed: true, maxPitch: s.maxPitch,
                                   screen: .car, keep: keep, viewHeight: s.height, latitude: latitude,
                                   clear: s.clear, carY: s.carY)
                    }
                    XCTAssertGreaterThanOrEqual(frame(keep).zoom, frame(nil).zoom - 1e-9, "\(s.name), \(kmh) км/ч")
                }
            }
        }
    }

    /// Значок «я» на экране: с полями и ростом под наклоном.
    func testCursorScreenSize() {
        XCTAssertEqual(CursorStyle.pickup.screenHalfHeight, 30 * (1 + AppConfig.engineCursorPitchGrow), accuracy: 1e-9)
        XCTAssertEqual(CursorStyle.arrow.screenWidth, 46 * (1 + AppConfig.engineCursorPitchGrow), accuracy: 1e-9)
        XCTAssertEqual(CursorStyle.largestHalfHeight, CursorStyle.pickup.screenHalfHeight, accuracy: 1e-9)
    }

    /// Телефон и приборка не меняются: запас в точках включают только
    /// экран машины и плитка.
    func testOtherSurfacesKeepTheOldMargin() {
        XCTAssertEqual(Cam.Clear().topKeepPoints, 0)
        XCTAssertEqual(CarPlaySurface.dashboardClear(width: 320, height: 300).topKeepPoints, Cam.keepMarginPoints)
        XCTAssertEqual(CarPlaySurface.carClear(width: 800, height: 480, safeTop: 50, safeBottom: 0, side: 60).topKeepPoints,
                       Cam.keepMarginPoints)
    }
}
