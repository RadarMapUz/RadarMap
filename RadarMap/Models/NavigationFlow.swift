//
//  NavigationFlow.swift
//  RadarMap
//
//  Одна таблица переходов «маршрут ↔ поездка» для телефона и машины.
//
//  Маршрут и поездка у нас — две независимые вещи (RouteService и
//  LocationService), и каждый экран сам решал, что показать из их пары.
//  Телефон решал правильно: маршрут без поездки — это ВЫБОР («Поехали» /
//  крестик), маршрут с поездкой — ВЕДЕНИЕ. Машина смотрела только на
//  маршрут и вела всегда, когда он есть. Отсюда два случая 12.10:
//    * «Стоп» в машине: тост «Поездка завершена», кнопка ▶ — и при этом
//      карточка «Поверните налево», прибытие, стрелки: маршрут остался, и
//      машина продолжала по нему вести;
//    * на телефоне выбор «улица Беруни, 30а — Поехали», а на главном экране
//      машины — «40 м, поверните налево» и ETA.
//
//  Здесь — три фазы, общие для обоих экранов, и правила переходов:
//    * свободно (маршрута нет) — поездка может идти, ведения нет;
//    * выбор (маршрут есть, поездки нет) — телефон: панель «Поехали»;
//      машина: выбор маршрута CarPlay (CPTrip) с той же кнопкой;
//    * ведение (маршрут и поездка) — телефон: манёвр; машина: сессия.
//  «Стоп» рукой — конец маршрута на любом экране (как «Завершить» в Apple
//  Maps и Яндексе): иначе стоп на одном экране оставлял выбор с «Поехали»
//  на другом. Автостоп (CoreMotion, долгая стоянка в пути) и «я пассажир»
//  маршрут оставляют: тронулись — автостарт вернёт ведение к той же цели.
//
//  Ведение уступлено (Р8, план 29.11): другой навигатор забрал сессию
//  CarPlay — маршрут остаётся (линия, время), фаза та же, но машина сессию
//  к этой цели не начинает и манёвры молчат; камеры говорят как всегда.
//  Водитель вернулся на наш экран, маршрут сняли или цель другая — ведение
//  снова наше.
//
//  Чистая логика; NavigationFlowTests.
//

import CoreLocation
import Foundation

nonisolated enum NavigationFlow {

    enum Phase: Equatable, Sendable {
        /// Маршрута нет.
        case free
        /// Маршрут построен, поездка не идёт: ждём «Поехали».
        case choosing
        /// Едем по маршруту.
        case guiding
    }

    static func phase(hasRoute: Bool, isTripActive: Bool) -> Phase {
        guard hasRoute else { return .free }
        return isTripActive ? .guiding : .choosing
    }

    /// Кто закончил поездку.
    enum TripEnd: Equatable, Sendable {
        /// Кнопка «Стоп» / «Завершить» (телефон, машина, Siri).
        case manual
        /// Автостоп по CoreMotion — человек ничего не решал.
        case auto
        /// «Я пассажир» — записи нет, но маршрут, возможно, нужен.
        case passenger
    }

    /// Остаётся ли маршрут после конца поездки.
    static func keepsRoute(after end: TripEnd) -> Bool {
        end != .manual
    }

    /// Что машине сделать со своим экраном выбора.
    enum CarChoice: Equatable, Sendable {
        case none
        /// Показать выбор маршрута, построенного не в машине (на телефоне)
        /// или оставшегося после автостопа.
        case show
        /// Закрыть: поехали (с телефона, автостартом) или маршрут сняли.
        case close
    }

    /// Решение — по ПЕРЕХОДУ фазы, а не по фазе: машина может сама держать
    /// выбор поверх идущей поездки (стоя на светофоре, выбирает новый путь),
    /// и фаза «ведение» в эти секунды не повод выбор закрывать.
    /// - Parameters:
    ///   - previous: фаза при прошлом решении; nil — машина только что
    ///     подключилась.
    ///   - showing: выбор уже на экране машины.
    ///   - building: машина сама строит маршрут — фаза в эти секунды
    ///     промежуточная (маршрут уже есть, поездки ещё нет), и показывать по
    ///     ней выбор значило бы перебить решение «едем сразу» на ходу.
    ///   - moving: машина едет быстрее порога выбора (`carPlayPreviewMaxKmh`).
    ///     Тогда маршрут с телефона в машине НЕ показывается выбором: до 19.10
    ///     список вариантов открывался на скорости и через 4 с принимался сам
    ///     (MovingWatch) — поездка стартовала без «Поехали» на телефоне, в том
    ///     числе сразу после «я пассажир». Решает телефон: «Поехали» там —
    ///     ведение в машине; машина водителю на ходу ничего не подсовывает.
    static func carChoice(from previous: Phase?, to phase: Phase,
                          showing: Bool, building: Bool, moving: Bool = false) -> CarChoice {
        guard !building else { return .none }
        if showing {
            // Маршрут сняли (крестик на телефоне) — выбирать нечего.
            if phase == .free { return .close }
            // Поехали не из выбора машины: «Поехали» на телефоне, автостарт —
            // то есть ведение пришло ИЗ выбора. Машина сама выбирает путь
            // поверх поездки без маршрута (свободно → ведение, пока выбор на
            // экране) — это её выбор, его не закрываем (сценарий D1, 20.10:
            // выбор мигал и пропадал, ведение шло по первому варианту).
            if phase == .guiding, previous == .choosing { return .close }
            return .none
        }
        // Маршрут построен на телефоне, остался после автостопа или ждал,
        // пока машина подключится, — тот же выбор и в машине.
        if phase == .choosing, previous != .choosing { return moving ? .none : .show }
        return .none
    }

    /// Вести ли машине (сессия CPNavigationSession, манёвр, ETA): только в
    /// ведении, не поверх выбора и не после того, как ведение уступлено.
    static func carGuides(phase: Phase, choosing: Bool, yielded: Bool = false) -> Bool {
        phase == .guiding && !choosing && !yielded
    }

    /// Говорить ли манёвры (повороты, «Маршрут перестроен», «Вы прибыли»):
    /// не говорим, пока ведение уступлено другому навигатору.
    static func speaksGuidance(yielded: Bool) -> Bool { !yielded }

    /// Ведение уступлено другому навигатору (Р8) — для какой цели. Вернуть
    /// его может только водитель, открывший наш экран ПОСЛЕ отмены: отмена,
    /// пришедшая, пока наш экран и так на виду (чужой навигатор запущен с
    /// телефона или Siri), сама себя не отменяет — иначе мы забрали бы ведение
    /// назад тут же, как до 20.10 (сценарий D1).
    struct Yield: Equatable, Sendable {
        private(set) var destination: Point?
        /// Водитель уходил с нашего экрана машины после отмены.
        private(set) var driverLeft = false

        struct Point: Equatable, Sendable {
            let latitude: Double
            let longitude: Double
        }

        /// Уступлено ли ведение к этой цели. Маршрута нет или цель другая — нет.
        func isYielded(to destination: CLLocationCoordinate2D?) -> Bool {
            guard let held = self.destination, let destination else { return false }
            return GeoMath.fastDistance(held.latitude, held.longitude, destination.latitude, destination.longitude)
                < AppConfig.carPlaySameDestinationMeters
        }

        /// Система отменила нашу сессию: маршрут остаётся, ведение — чужое.
        /// - Parameter onOurScreen: наш экран сейчас на экране машины.
        mutating func systemCancelled(destination: CLLocationCoordinate2D?, onOurScreen: Bool) {
            self.destination = destination.map { Point(latitude: $0.latitude, longitude: $0.longitude) }
            driverLeft = destination != nil && !onOurScreen
        }

        /// Водитель ушёл с нашего экрана машины (другое приложение, главный экран).
        mutating func leftOurScreen() {
            if destination != nil { driverLeft = true }
        }

        /// Водитель открыл наш экран машины: ведение снова наше, если он
        /// уходил с него после отмены. true — ведение вернулось.
        @discardableResult
        mutating func driverReturned() -> Bool {
            guard destination != nil, driverLeft else { return false }
            clear()
            return true
        }

        /// Маршрут снят или ведёт к другой цели: уступка к прежней цели кончилась.
        mutating func routeChanged(destination: CLLocationCoordinate2D?) {
            if !isYielded(to: destination) { clear() }
        }

        private mutating func clear() {
            destination = nil
            driverLeft = false
        }
    }
}
