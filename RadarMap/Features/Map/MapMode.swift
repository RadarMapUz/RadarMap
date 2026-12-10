//
//  MapMode.swift
//  RadarMap
//
//  Режим главного экрана — что водителю нужно прямо сейчас.
//
//  Экран рос наращиванием: каждая фича добавляла свой элемент поверх карты, а
//  видимость решалась россыпью `if` внутри одной вёрстки. В покое на карте
//  оказывалось девять элементов сразу (HUD, компас, локация, «радар здесь»,
//  легенда, Дом/Работа, «Начать поездку», бар действий, подсказка «похоже, вы
//  едете») — из них нужен один. Здесь правило «что показываем» становится
//  явным и проверяемым: режим один, набор элементов фиксирован.
//
//  Чистое перечисление без SwiftUI — покрыто тестами (MapModeTests).
//

import Foundation

nonisolated enum MapMode: Equatable {
    /// Стоим: поездки нет. Экран про «куда поедем».
    case idle
    /// Едем без маршрута. Экран про «что впереди».
    case driving
    /// Едем по маршруту. Экран про «куда поворачивать».
    case navigating

    static func current(isTripActive: Bool, hasRoute: Bool) -> MapMode {
        if isTripActive { return hasRoute ? .navigating : .driving }
        return .idle
    }

    // MARK: - Правила видимости
    //
    // Каждое свойство отвечает ровно на один вопрос и читается как чек-лист.
    // Добавляя элемент на экран, его место в этой таблице выбирается осознанно,
    // а не «ещё один if рядом с существующими».

    // Правила «какая подложка» здесь больше нет, и это главная правка экрана.
    //
    // Подложка одна — движок (11.10); режим решает только то, что показать
    // ПОВЕРХ карты.

    /// Дом/Работа и «Начать поездку» — только в покое: в движении это шум.
    var showsQuickDestinations: Bool { self == .idle }

    /// Нижний бар действий (поиск, список камер, настройки, Итоги).
    var showsActionBar: Bool { self == .idle }

    /// Отметить радар одним тапом — смысл имеет только на ходу.
    var showsReportButton: Bool { self != .idle }

    /// Компактная строка поездки внизу (прибытие · остаток · камера · стоп).
    var showsTripBar: Bool { self != .idle }

    /// Баннер манёвра сверху.
    var showsManeuver: Bool { self == .navigating }

    /// Панель маршрута с вариантами — до старта поездки.
    var showsRoutePanel: Bool { self == .idle }

    /// Карта разворачивается по ходу движения и наклоняется.
    var followsHeading: Bool { self != .idle }

    /// Слои, 3D, «весь маршрут» и разделы приложения — пунктами меню «…», а не кнопками.
    /// В поездке справа остаются три: звук, ориентация, «…». Семь кругов
    /// столбиком закрывали треть карты ровно там, где за рулём смотрят на
    /// дорогу (docs/plan_drive_ux_2026-10-07.md, п. 4).
    var keepsMapToolsInMenu: Bool { self != .idle }

    /// Где скорость. Вне поездки — прибор сверху («похоже, едем»). В поездке
    /// (10.12, владелец: «нижние компоненты наверх, машина максимально
    /// внизу») — компактная скорость со знаком в одной строке с чипом камеры
    /// под карточкой манёвра; без маршрута — та же строка без карточки. Низ
    /// экрана — только панель поездки, над ней машина и дорога впереди.
    var speedPlacement: SpeedPlacement {
        self == .idle ? .top : .tripRow
    }

    enum SpeedPlacement: Equatable {
        case top
        case tripRow
    }

    /// Главный элемент экрана: на нём держится иерархия внимания, всё
    /// остальное обязано быть тише. Двух «главных» одновременно не бывает.
    var focus: Focus {
        switch self {
        case .idle:       return .destination
        case .driving:    return .speed
        case .navigating: return .maneuver
        }
    }

    enum Focus: Equatable {
        case destination   // куда поедем
        case speed         // скорость и ближайшая камера
        case maneuver      // поворот
    }
}

/// Насколько громко экран на стоянке предлагает начать поездку.
///
/// Большая зелёная кнопка «Начать поездку» была главным предметом экрана в
/// покое — то есть приложение спрашивало о том, что знает само: MotionService
/// распознаёт начало движения, и по умолчанию это включено. Спрашивать об
/// известном не только занимает главную точку внимания, но и врёт: человек
/// решает, что без нажатия ничего не запишется, и жмёт кнопку там, где она не
/// нужна.
///
/// Кнопку не отнимаем. Автостарт ошибается (пассажир, такси, парковка), и
/// кто-то хочет записать поездку раньше движения — но она перестаёт быть
/// главной. Прятать её в меню тоже нельзя: это меняет «спрашивает» на
/// «непонятно, где» (plan_app_ui.md, У3).
///
/// На вход — голый признак «поездка начнётся сама», а не сам режим: правило
/// от этого остаётся чистым и проверяется без настроек.
nonisolated enum TripStartPrompt: Equatable {
    /// Большая зелёная кнопка: сама поездка не начнётся, спросить обязаны.
    case primary
    /// Скромная капсула: запасной выход, а не главный предмет экрана.
    case secondary

    static func prominence(startsByItself: Bool) -> TripStartPrompt {
        startsByItself ? .secondary : .primary
    }
}

/// Экран поездки поверх режима: прибытие, итог, чип камеры.
///
/// Режим (MapMode) знает только «стоим / едем / ведём». Карточка «Вы на месте»
/// и «Поездка сохранена» приходят поверх него — и раньше вставали ПОВЕРХ всего:
/// прибытие закрывало кнопки справа, а снизу одновременно висела панель поездки
/// со своим «стоп». Две кнопки «завершить» на одном экране — это вопрос, какая
/// из них настоящая (docs/plan_drive_ux_2026-10-07.md, п. 6).
nonisolated enum TripScreenLayout {

    /// Видна ли карточка прибытия. В поездке — пока её не закрыли. Поездка уже
    /// кончилась (автостоп у цели) — только если нет «Поездка сохранена»: те же
    /// цифры дважды подряд читаются как сбой.
    static func showsArrival(hasArrival: Bool, isTripActive: Bool,
                             showsTripEnd: Bool) -> Bool {
        guard hasArrival else { return false }
        return isTripActive || !showsTripEnd
    }

    /// Панель поездки внизу — пока на её месте не стоит прибытие: у карточки
    /// своя кнопка «Завершить поездку», и она должна быть единственной.
    static func showsTripBar(mode: MapMode, arrivalShown: Bool) -> Bool {
        mode.showsTripBar && !arrivalShown
    }

    /// Строка «Куда едем?» · «Домой» · «Мои места» над строкой панели поездки
    /// (09.12, владелец: «сел в машину — поиска нет»): поездка без маршрута и
    /// стоим — только сели, светофор, пробка. На ходу поиск — плиткой «…»:
    /// клавиатура за рулём — дело стоянки, как в машине (CarPlaySearchEntry),
    /// и панель на ходу не растёт. Вопрос на ходу занимает панель целиком.
    /// `standing` — строка по «стоим» кадра (`whereToRow`).
    static func showsTripDestinations(mode: MapMode, standing: Bool, promptShown: Bool) -> Bool {
        mode == .driving && standing && !promptShown
    }

    /// Строка «Куда едем?»: появляется, когда кадр заморожен
    /// (`DriveCamera.Director.parked`), уходит только от `leave` — в пробке
    /// 0→10→0 кадр трогается и встаёт, а строка не мигает.
    static func whereToRow(wasShown: Bool, frameParked: Bool, speedKmh: Double,
                           leave: Double = AppConfig.speakSpeedThresholdKmh) -> Bool {
        speedKmh < leave && (wasShown || frameParked)
    }

    /// Нижняя кромка кадра поездки (доля высоты): верх панели поездки, со
    /// строкой «Куда едем?», пока она видна. Одна на «держать в кадре»
    /// (DriveCamera.Clear.bottom) и на место машины (`phoneMeY`): машина
    /// стоит прямо над панелью, и строка накрыла бы её — на стоянке машина
    /// плавно поднимается над строкой (кадр заморожен, едет только якорь).
    static func frameClearBottom(base: Double, rowHeight: Double, viewHeight: Double,
                                 rowShown: Bool) -> Double {
        guard rowShown, viewHeight > 0 else { return base }
        return base + max(0, rowHeight) / viewHeight
    }

    /// На сколько поднять машину над строкой «Куда едем?», точки: только
    /// измеренная высота (без замера — 0, машина не прыгает дважды) и только
    /// пока строка на экране. Высота запомнена с прошлой стоянки — подъём
    /// начинается вместе с её появлением, одной анимацией.
    static func rowLift(rowShown: Bool, measured: Double) -> Double {
        rowShown && measured > 0 ? measured : 0
    }

    /// Где машина в поездке на телефоне (0 — верх вида, 1 — низ): прямо над
    /// нижней панелью, как в машине (CarPlaySurface.carMeY) — низ значка
    /// (`cursorHalf`, CursorStyle.screenHalfHeight) на `gap` выше кромки
    /// `clearBottom`. До 10.12 — 0,78 видимой части, и под машиной оставалось
    /// ~200 pt карты за спиной. Тесный экран (крупный шрифт, вопрос на ходу):
    /// машина не заходит под верхние панели — не выше середины просвета.
    static func phoneMeY(viewHeight: Double, clearTop: Double, clearBottom: Double,
                         cursorHalf: Double, gap: Double = AppConfig.phoneCarGapPoints) -> Double {
        guard viewHeight > 0 else { return AppConfig.mapMeY }
        let top = min(max(0, clearTop), 1) * viewHeight
        let bottom = (1 - min(max(0, clearBottom), 1)) * viewHeight
        let wanted = bottom - max(0, cursorHalf) - gap
        let lowest = top + max(0, cursorHalf) + gap
        let y = wanted >= lowest ? wanted : max(wanted, (top + bottom) / 2)
        return min(1, max(0, y / viewHeight))
    }

    /// Глаз «Видят: …» — в строке под манёвром, когда в панели поездки его
    /// не видно: панели нет (прибытие, добавление камеры) или она стала
    /// вопросом на ходу. Иначе — у времени прибытия в самой панели.
    static func familyMarkOnTop(tripBarShown: Bool, promptMorphsBar: Bool) -> Bool {
        !tripBarShown || promptMorphsBar
    }

    /// Колонка кнопок справа. Под прибытием прячется: карточка — последний
    /// экран поездки, и крутить карту в этот момент незачем.
    static func showsControlColumn(arrivalShown: Bool, isAddingCamera: Bool) -> Bool {
        !arrivalShown && !isAddingCamera
    }

    /// Кнопка колонки справа, которую можно убрать, когда места мало.
    enum ColumnExtra: Hashable, Sendable {
        case compass, overview, zoom
        /// Балл пробок города (33H) — только при включённых пробках.
        case trafficScore
    }

    /// Просвет колонки между панелями. Кромка `bottom` — без строки «Куда
    /// едем?» (её не видит кадр поездки), а колонке строка мешает: ★ стоит у
    /// правого края, ровно под кнопками. Её высота вычитается здесь, и
    /// необязательные кнопки уходят, пока строка видна. `nil` — не измерено.
    static func columnRoom(top: CGFloat, bottom: CGFloat, tripRow: CGFloat) -> CGFloat? {
        guard top > 0, bottom > 0 else { return nil }
        return bottom - tripRow - top
    }

    /// Сколько мест колонки помещается в просвет между панелями.
    /// `nil` — просвет ещё не измерен; измеренный, но нулевой или
    /// отрицательный (панели сошлись) — это 0 мест, а НЕ «не измерено»:
    /// путать их значило показать всю колонку ровно тогда, когда места нет.
    static func columnSlots(room: CGFloat?) -> Int? {
        guard let room else { return nil }
        return max(0, Int((room + AppConfig.mapColumnSpacing) / AppConfig.mapColumnSlotHeight))
    }

    /// Какие необязательные кнопки колонки помещаются в просвет.
    ///
    /// Колонка и нижние панели — разные слои экрана, и колонка не знала, где
    /// панели начинаются: в покое с маршрутом «весь маршрут», зум и звук
    /// уходили ПОД карточку маршрута (на SE — на ~250 pt) и не нажимались; в
    /// поездке на SE то же делали плашки «Радар ещё стоял?» и «Что это было?».
    /// Теперь колонка мерит просвет и раздаёт его по важности: обязательные
    /// кнопки (`fixed` — слои, звук, «к себе», «…») не прячутся никогда,
    /// остальные встают, пока есть место, самые нужные первыми. Чем платим:
    /// зум остаётся щипком, «весь маршрут» карта показывает сама при
    /// построении, а 3D в покое до следующего просторного экрана недоступна
    /// (в поездке она в меню «…»).
    ///
    /// - `slots` — мест в просвете (`columnSlots`); `nil` — ещё не измерен,
    ///   тогда показываем всё (первый кадр не должен мигать пустой колонкой).
    /// - `candidates` — (кнопка, сколько мест занимает), по убыванию важности.
    static func columnExtras(slots: Int?, fixed: Int,
                             candidates: [(ColumnExtra, Int)]) -> Set<ColumnExtra> {
        guard let slots else { return Set(candidates.map(\.0)) }
        var free = slots - fixed
        var shown = Set<ColumnExtra>()
        for (extra, slots) in candidates where slots <= free {
            shown.insert(extra)
            free -= slots
        }
        return shown
    }

    /// Чип камеры под манёвром: только на подходе или пока камера говорит.
    /// Потеря сигнала — тоже повод: в навигации HUD сверху нет, и «нет GPS»
    /// иначе было бы негде сказать.
    static func showsCameraChip(distance: Double?, isAlerting: Bool,
                                isSignalStale: Bool) -> Bool {
        if isSignalStale || isAlerting { return true }
        guard let distance else { return false }
        return distance <= AppConfig.tripCameraChipMeters
    }

    /// Панель оповещения на экране — чип молчит: её дистанция самая крупная, вторая
    /// такая же цифра сверху только спорит с ней. Панель закрыли «Скрыть» — чип
    /// снова виден. Устаревший сигнал — виден всегда: «нет GPS» говорит только он.
    /// `showsCameraChip` не меняется — по ней капсула внизу уступает чипу.
    static func hidesCameraChipUnderAlert(isAlertPanelShown: Bool, isSignalStale: Bool) -> Bool {
        isAlertPanelShown && !isSignalStale
    }

    /// Долгий тап по карте (точка «поеду сюда / радар здесь») — только стоя
    /// или медленно (5.4). На ходу это прицел пальцем в движущуюся карту и
    /// второй путь к отметке радара рядом с веером «Радар!», который для того
    /// и сделан, чтобы попадать вслепую.
    static func allowsMapLongPress(isTripActive: Bool, speedKmh: Double,
                                   isProbablyDriving: Bool) -> Bool {
        if isProbablyDriving { return false }
        return !(isTripActive && speedKmh >= AppConfig.speakSpeedThresholdKmh)
    }

    /// Меню «…» в поездке: «Итоги», «Настройки» и «Добавить камеру» — только
    /// стоя (5.3). Нижнего бара в поездке нет совсем, и без них единственным
    /// путём в настройки на заправке был «Стоп», то есть разрезанная поездка
    /// (ревью 19.10).
    static func tripMenuShowsParkedItems(speedKmh: Double) -> Bool {
        speedKmh < AppConfig.speakSpeedThresholdKmh
    }

    /// «Приехали» в поездке уходит сама, когда поехали дальше: быстрее порога
    /// или дальше от цели (`AppConfig.arrivalCardCollapse*`). Без поездки её
    /// гасит свой таймер.
    static func collapsesArrival(isTripActive: Bool, speedKmh: Double, metersFromTarget: Double?) -> Bool {
        guard isTripActive else { return false }
        if speedKmh >= AppConfig.arrivalCardCollapseKmh { return true }
        if let metersFromTarget, metersFromTarget > AppConfig.arrivalCardCollapseMeters { return true }
        return false
    }

    /// Свежа ли сохранённая поездка для карточки «Поездка сохранена».
    /// Отсчёт — от момента сохранения, а не от последнего фикса записи.
    static func isTripEndFresh(savedAt: Date?, now: Date) -> Bool {
        guard let savedAt else { return false }
        let age = now.timeIntervalSince(savedAt)
        return age >= 0 && age < AppConfig.tripEndCardFreshSeconds
    }
}
