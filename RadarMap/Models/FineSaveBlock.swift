//
//  FineSaveBlock.swift
//  RadarMap
//
//  Почему «Сохранить» в форме штрафа недоступна. Раньше кнопка гасла молча,
//  а причина — «выберите проезд» — стояла в середине формы (аудит, окно 30).
//  Теперь причина подписана под навбаром, и правило одно — здесь.
//
//  Чистая логика — FineSaveBlockTests.
//

import Foundation

nonisolated enum FineSaveBlock: Equatable, Sendable {
    /// Не указана дата нарушения — без неё нечего сверять и нечего хранить.
    case noDate
    /// Сверка нашла несколько похожих проездов, а человек не выбрал свой.
    case choosePass

    /// nil — сохранить можно. Дата важнее: без неё сверки нет вовсе.
    static func of(hasDay: Bool, needsChoice: Bool) -> FineSaveBlock? {
        if !hasDay { return .noDate }
        return needsChoice ? .choosePass : nil
    }

    var reason: String {
        switch self {
        case .noDate:     return String(localized: "Сохранить можно после даты нарушения — она в разделе «Когда и где»")
        case .choosePass: return String(localized: "Сохранить можно после выбора проезда")
        }
    }
}
