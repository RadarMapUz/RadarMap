//
//  CarPlayReportChoice.swift
//  RadarMap
//
//  Выбор типа отметки в машине — баннером навигатора поверх карты
//  (вариант B, 02.11; спецификация CarPlay A4–A5).
//
//  iOS 27: все три типа кнопками в самом баннере — «Тренога» (выделена
//  цветом), «Пост ДПС», «ДТП» — и системный крестик (= «✕», не уходит
//  ничего). Число кнопок система сообщает только во время работы
//  (`maximumActionsCount`); не влезают все три — путь до iOS 27.
//
//  До iOS 27 у баннера две кнопки и крестика нет: «Пост · ДТП…» (сетка) и
//  «Отмена». Тренога — молчанием или вторым касанием «Отметить»: отдельной
//  кнопки ей не досталось, потому что обе отданы отмене (главное правило B:
//  ошибочное касание ничего не отправляет) и пути к посту и ДТП.
//
//  Чистая логика; CarPlayReportChoiceTests.
//

import CoreGraphics
import Foundation

nonisolated enum CarPlayReportChoice {

    enum Layout: Equatable {
        /// Типы — кнопками баннера (iOS 27, места хватает).
        case inBanner([ReportKind])
        /// «Пост · ДТП…» → сетка, «Отмена» (до iOS 27 или кнопок мало).
        case viaGrid
    }

    /// `maximumActions` — `CPNavigationAlert.maximumActionsCount`; nil — до
    /// iOS 27 (массива кнопок нет).
    static func layout(maximumActions: Int?) -> Layout {
        let kinds = ReportKind.chosenOnTheGo
        guard let maximumActions, maximumActions >= kinds.count else { return .viaGrid }
        return .inBanner(kinds)
    }

    /// Заголовок выбора — видом и живым отсчётом (каркас C12a/b): «Тренога ·
    /// через 3 с» → 2 → 1. «Радар!» — имя кнопки, а баннер говорит видом
    /// отметки: по умолчанию уходит тренога, и «Через 3 с отмечу треногу»
    /// одной статичной строкой через секунду уже врало.
    static func countdownTitles(kind: ReportKind, secondsLeft: Double) -> [String] {
        let seconds = max(1, Int(secondsLeft.rounded(.up)))
        let name = ReportWords.title(kind)
        return [String(format: String(localized: "%1$@ · через %2$lld с"), name, seconds),
                String(format: String(localized: "%1$@ · %2$lld с"), name, seconds)]
    }

    /// Кнопки баннера «Тренога отмечена». Словарь баннеров (каркас C12, C14):
    /// «Отменить» — без красного (отмена своей отметки не разрушение), второе
    /// — «Скрыть». На iOS 27 баннер переписывается на месте и гаснет сам —
    /// там одна «Отменить». Отменить уже нельзя — одна «Скрыть».
    enum SentActions: Equatable { case undoAndHide, undoOnly, hideOnly }

    static func sentActions(canUndo: Bool, rewritable: Bool) -> SentActions {
        guard canUndo else { return .hideOnly }
        return rewritable ? .undoOnly : .undoAndHide
    }

    /// Показывать ли баннер «отмечена · Отменить» после того, как экран
    /// освободился: система держит баннер не меньше 5 с, и «Отменить», которое
    /// исчезнет раньше, чем его прочтут, не нужно.
    static func showsUndoBanner(remaining: Double,
                                minimum: Double = AppConfig.reportUndoBannerMinSeconds) -> Bool {
        remaining >= minimum
    }

    /// Сколько держать «отмечена · Отменить». Поверх камеры — не дольше
    /// системного минимума баннера: камера впереди не пропадает на весь
    /// подъезд, после срока её баннер возвращается сам (10.12).
    static func sentBannerSeconds(remaining: Double, overCamera: Bool,
                                  minimum: Double = AppConfig.reportUndoBannerMinSeconds,
                                  overCameraCap: Double = AppConfig.carPlayReportOverCameraUndoSeconds) -> Double {
        let seconds = max(minimum, remaining)
        return overCamera ? min(seconds, max(minimum, overCameraCap)) : seconds
    }

    /// Самый мелкий кегль слова на диске кнопки карты, который читается за
    /// взгляд. «Отметить» и «Belgilash» в диске 40 pt выходят около 6 pt —
    /// тогда диск остаётся со значком без слова.
    static let minDiscTitlePoints: CGFloat = 9

    static func discShowsTitle(fittedPoints: CGFloat) -> Bool {
        fittedPoints >= minDiscTitlePoints
    }
}
