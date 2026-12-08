//
//  CarPlayTripToggle.swift
//  RadarMap
//
//  Кнопка ▶/■ «Поездка» в баре машины и второе нажатие сразу после первого.
//
//  Журнал 12.10 (carplay12): старт и через 0,6–0,9 с конец «0 м, не
//  сохранена», дважды подряд — смена значка доходит до машины не сразу,
//  водитель не видел ответа и жал ещё раз, а стоя второе нажатие завершает
//  без вопроса. Второе нажатие в пределах `carPlayTripToggleGuard` — это
//  вопрос «нажалось ли?»: поездку оно не переключает, а отвечает баннером
//  о том, что уже случилось (QA 05.11: до 48 оно только писало в журнал).
//  Баннер — подтверждение в общей очереди CarPlayBanners (`.info`).
//
//  Чистая логика; CarPlayTripToggleTests.
//

import Foundation

nonisolated enum CarPlayTripToggle {

    enum Tap: Equatable, Sendable {
        /// Переключить поездку.
        case toggle
        /// Повторное нажатие: не переключать, сказать баннером, что уже сделано.
        case repeated(message: String)
    }

    static func decide(lastToggle: Date?, now: Date, tripActive: Bool,
                       guardSeconds: TimeInterval = AppConfig.carPlayTripToggleGuard) -> Tap {
        guard let lastToggle, now.timeIntervalSince(lastToggle) < guardSeconds else { return .toggle }
        return .repeated(message: tripActive
            ? String(localized: "Поездка уже идёт — слежу за камерами")
            : String(localized: "Поездка уже завершена"))
    }

    /// Вопрос «Завершить?» на ходу. Камера на экране — вопрос ждёт её конца:
    /// модальное окно поверх закрыло бы саму камеру, а «Завершить» выключил бы
    /// её оповещение (аудит 08.12). Вопрос, отложенный дольше
    /// `carPlayEndConfirmDeferSeconds`, больше не задаём — водитель уже передумал
    /// или нажмёт ещё раз.
    static func deferredEndStillWanted(askedAt: Date?, now: Date, tripActive: Bool,
                                       window: TimeInterval = AppConfig.carPlayEndConfirmDeferSeconds) -> Bool {
        guard tripActive, let askedAt else { return false }
        let age = now.timeIntervalSince(askedAt)
        return age >= 0 && age < window
    }

    /// Заголовок вопроса: «■» завершает поездку, а с ней и маршрут
    /// (NavigationFlow), — так и говорим. До 08.12 с маршрутом вопрос звучал
    /// «Завершить маршрут?», а выключал и оповещения о камерах, тогда как те же
    /// слова в панели «…» поездку оставляют.
    static func endTitle(routeActive: Bool) -> String {
        routeActive ? String(localized: "Завершить поездку и маршрут?")
                    : String(localized: "Завершить поездку?")
    }
}
