//
//  CarPlayOptionsPanelContent.swift
//  RadarMap
//
//  Что лежит в панели «…» плашки прибытия в машине (25.H1, iOS 27).
//
//  С iOS 27 у CPNavigationSession есть `optionsPanel` — CPMapPanel, которую
//  система открывает по «…» в оценках поездки (CPNavigationSession.h), поверх
//  карты, без ухода с неё. Это меню маршрута, и в нём то, что относится к
//  маршруту:
//    • «Камеры впереди» — ближайшие по маршруту с остатком пути
//      (`RouteCamerasAhead`), справочный;
//    • «Завершить маршрут» — главная кнопка панели; поездка и оповещения о
//      камерах остаются;
//    • «Весь маршрут» — значок рядом с ней.
//  Пока панель есть, тех же плиток в сетке «Куда» нет (CarPlaySearchEntry.grid),
//  а звука нет в панели: он один, кнопкой бара («дубликаты кнопки убрать»,
//  владелец, 08.12).
//
//  Каждое обновление панели — сообщение в машину, а расстояния меняются на
//  каждом фиксе: пока панель открыта — не чаще `carPlayOptionsPanelRefreshSeconds`,
//  закрыта — только при смене состава камер, чтобы открытая по «…» панель
//  сразу была верной.
//
//  Чистая логика; CarPlayOptionsPanelContentTests.
//

import CoreLocation

enum CarPlayOptionsPanelContent {

    struct Row: Equatable {
        let id: Int
        let title: String
        let detail: String
    }

    struct Content: Equatable {
        let cameras: [Row]

        /// Состав без цифр: какие камеры.
        var shape: [Int] { cameras.map(\.id) }
    }

    static func content(ahead: [RouteCamerasAhead.Item],
                        limit: Int = AppConfig.carPlayOptionsPanelCameras,
                        distance: ((Double) -> String)? = nil) -> Content {
        let distance = distance ?? { Formatting.distance($0) }
        return Content(cameras: ahead.prefix(max(0, limit)).map { item in
                    let text = CarPlayPanelText.cameraRow(distance: distance(item.meters),
                                                          kind: CarPlayPanelText.kindName(item.camera.kind),
                                                          location: item.camera.displayTitle)
                    return Row(id: item.camera.id, title: text.title, detail: text.detail)
                })
    }

    /// Пора ли переписать панель.
    static func shouldRefresh(shown: Content?, new: Content, sinceLast: TimeInterval, visible: Bool,
                              interval: TimeInterval = AppConfig.carPlayOptionsPanelRefreshSeconds) -> Bool {
        guard let shown else { return true }
        guard shown != new else { return false }
        if shown.shape != new.shape { return true }
        return visible && sinceLast >= interval
    }
}
