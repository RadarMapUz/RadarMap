//
//  CarPlayDockLayoutTests.swift
//  RadarMapTests
//
//  Раскладка экрана машины по вертикали и горизонтали — числами, а не глазами.
//
//  Резерв под док для схемы (carPlayDockReserve против carPlayDockBottomInset)
//  ушёл вместе со схемой (11.10) и картой Apple; остались высота и ширина
//  самого дока — экран машины меряется ими.
//
//  Второе — порог HUD для второй капсулы дока: он не должен снимать капсулу,
//  которую раскладка низа (CarPlaySurface.carDock) уже вмещает.
//

import XCTest
@testable import RadarMap

final class CarPlayDockLayoutTests: XCTestCase {

    /// Узкая голова — самый частый экран в машинах до 2020 года и главный
    /// записанный риск сборки 81: панель выросла на 12 точек в высоту и на 36
    /// в ширину, и съесть карту она может именно здесь.
    private let narrowHeadUnit = CGSize(width: 800, height: 480)

    /// Панель не имеет права съесть карту. Высота на экране машины — самый
    /// дорогой ресурс, и на самой тесной голове карте обязаны остаться две
    /// трети: ниже этого карта перестаёт показывать дорогу впереди.
    func testDockLeavesTheMapMostOfTheHeight() {
        // Док и его нижний отступ.
        let share = (narrowHeadUnit.height - AppConfig.carPlayDockHeight - 12) / narrowHeadUnit.height
        XCTAssertGreaterThanOrEqual(share, 0.66,
                                    "карте осталось \(Int(share * 100)) % высоты")
    }

    /// Порог HUD не спорит с раскладкой низа (09.12): где carDock вмещает
    /// вторую капсулу правее машины, `fitsRoute` её не снимает. До 09.12 здесь
    /// стоял порог дока на три зоны (570 pt), и в навигации — когда левую часть
    /// окна занимают системные карточки — на окнах 640–900 pt капсула молча
    /// пропадала при свободном месте.
    func testHudThresholdNeverDropsACapsuleTheLayoutHolds() {
        let trailing = 68.0
        for window in stride(from: 300.0, through: 1920, by: 10) {
            let band = CursorStyle.largestWidth / 2 + AppConfig.carPlayMeSideGapPoints
            // Безопасная зона слева (карточки системы) — не дальше машины.
            for safeLeading in stride(from: 0.0, through: max(0, window / 2 - band - 14), by: 20) {
                let dock = CarPlaySurface.carDock(windowWidth: window, hudLeading: safeLeading + 14,
                                                  dockTrailing: trailing)
                guard dock.secondWidth != nil else { continue }
                XCTAssertTrue(CarPlayOverlay.fitsRoute(hudWidth: CGFloat(window - safeLeading)),
                              "окно \(window), слева \(safeLeading)")
            }
        }
        // Окно 900 с карточками системы на 300 pt: место правее машины есть — капсула тоже.
        XCTAssertNotNil(CarPlaySurface.carDock(windowWidth: 900, hudLeading: 314, dockTrailing: trailing).secondWidth)
        XCTAssertTrue(CarPlayOverlay.fitsRoute(hudWidth: 600))
    }
}
