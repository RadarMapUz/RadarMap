//
//  SearchMiss.swift
//  RadarMap
//
//  «Сообщить, что адреса нет» (этап 4 плана панели): на пустой выдаче поиска
//  водитель одним нажатием говорит, что искал и не нашёл. Уходит ТОЛЬКО по
//  нажатию и ТОЛЬКО два поля — текст запроса и клетка поиска 0,5° («row_col»,
//  ≈50 км: город, а не место). Ни точки водителя, ни устройства, ни времени.
//
//  Текст короче 3 или длиннее 60 знаков, текст без единой буквы и текст,
//  где цифр больше половины или есть серия из 6+ цифр (телефон, номер карты),
//  не отправляется: он мог оказаться чем угодно, только не
//  адресом. Без нажатия идёт лишь счётчик пустых выдач в суточной статистике.
//
//  Чистая логика; SearchMissTests.
//

import CoreLocation
import Foundation

nonisolated enum SearchMiss {

    static let minLength = 3
    static let maxLength = 60

    /// Что уходит на сервер: ровно эти два поля.
    struct Body: Equatable, Sendable {
        let q: String
        let cell: String

        var json: [String: Any] { ["q": q, "cell": cell] }
    }

    /// Клетка поиска 0,5° как «row_col» — те же ряд и столбец, что у ключа
    /// файлов поиска (`AddressBook.key` без буквы набора).
    static func cell(for coordinate: CLLocationCoordinate2D) -> String {
        let row = Int(floor((coordinate.latitude + 90) / AddressBook.cellDegrees))
        let column = Int(floor((coordinate.longitude + 180) / AddressBook.cellDegrees))
        return "\(row)_\(column)"
    }

    /// Запрос без лишних пробелов; nil — отправлять нельзя.
    static func cleaned(_ query: String) -> String? {
        let text = query.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard (minLength...maxLength).contains(text.count),
              text.contains(where: \.isLetter), !looksLikeNumber(text) else { return nil }
        return text
    }

    /// Похоже на телефон или карту: цифр больше половины знаков или 6+ цифр
    /// подряд (пробелы и дефисы между цифрами серию не рвут).
    static func looksLikeNumber(_ text: String) -> Bool {
        let digits = text.filter(\.isNumber).count
        if digits * 2 > text.count { return true }
        var run = 0
        for ch in text {
            if ch.isNumber { run += 1; if run >= 6 { return true } }
            else if ch == " " || ch == "-" || ch == "\u{2013}" || ch == "\u{2014}" { continue }
            else { run = 0 }
        }
        return false
    }

    /// Тело отправки или nil: запрос не годится или клетки нет.
    static func body(query: String, coordinate: CLLocationCoordinate2D?) -> Body? {
        guard let q = cleaned(query), let coordinate, CLLocationCoordinate2DIsValid(coordinate) else { return nil }
        return Body(q: q, cell: cell(for: coordinate))
    }
}
